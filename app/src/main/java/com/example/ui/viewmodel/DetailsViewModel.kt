package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import com.example.domain.model.WatchStatus
import com.example.domain.recommendation.RecommendationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class DetailsUiState(
    val anime: AnimeDetail? = null,
    val similarAnime: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingSimilar: Boolean = false
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class DetailsViewModel(
    private val animeId: Int,
    private val repository: AnimeRepository
) : ViewModel() {

    private data class LibraryExclusionState(
        val hardExcludedIds: Set<Int> = emptySet(),
        val droppedIds: Set<Int> = emptySet()
    )

    private data class SimilarLoadKey(
        val animeId: Int,
        val includeExplicit: Boolean,
        val hardExcludedIds: Set<Int>,
        val droppedIds: Set<Int>,
        val resurfaceWindow: Long,
        val catalogRevision: Long
    )

    private data class RecommendationContext(
        val includeExplicit: Boolean,
        val hardExcludedIds: Set<Int>,
        val droppedIds: Set<Int>,
        val resurfaceWindow: Long,
        val catalogRevision: Long
    )

    private data class SimilarTrigger(
        val key: SimilarLoadKey,
        val detail: AnimeDetail
    )

    private data class SimilarCacheState(
        val validKey: SimilarLoadKey? = null,
        val lastItems: List<AnimeSummary> = emptyList(),
        val lastIncludeExplicit: Boolean = false,
        val lastCatalogRevision: Long = 0L
    )

    private data class SimilarPipelineState(
        val items: List<AnimeSummary> = emptyList(),
        val isLoading: Boolean = true,
        val evaluatedKey: SimilarLoadKey? = null,
        val previousIncludeExplicit: Boolean = false,
        val previousCatalogRevision: Long = 0L
    )

    private val latestRequestId = AtomicLong(0L)
    private val cacheState = AtomicReference(SimilarCacheState())

    private val sharedDetailFlow = repository.observeAnimeDetail(animeId)
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0L, replayExpirationMillis = 0L),
            replay = 1
        )

    private val exclusionFlow: Flow<LibraryExclusionState> = repository.observeWatchlistItems()
        .map { items ->
            val hardExcluded = HashSet<Int>()
            val dropped = HashSet<Int>()
            for (item in items) {
                when (item.status) {
                    WatchStatus.WATCHED, WatchStatus.WATCHING -> hardExcluded.add(item.anime.animeId)
                    WatchStatus.DROPPED -> dropped.add(item.anime.animeId)
                    WatchStatus.PLANNED, WatchStatus.ON_HOLD, WatchStatus.NONE -> Unit
                }
            }
            LibraryExclusionState(
                hardExcludedIds = hardExcluded,
                droppedIds = dropped
            )
        }
        .distinctUntilChanged()

    private val includeExplicitFlow: Flow<Boolean> = repository.userPreferences
        .map { it.includeExplicitContent == true }
        .distinctUntilChanged()

    private val resurfaceWindowFlow: Flow<Long> = flow {
        while (true) {
            val nowMs = repository.currentTimeMillis()
            val window = repository.resurfaceBucketFor(nowMs)
            emit(window)
            val nextBoundaryMs = (window + 1L) * RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
            val waitMs = (nextBoundaryMs - nowMs).coerceAtLeast(1L)
            delay(waitMs)
        }
    }.distinctUntilChanged()

    private val recommendationContextFlow: Flow<RecommendationContext> = combine(
        includeExplicitFlow,
        exclusionFlow,
        resurfaceWindowFlow,
        repository.catalogRevision
    ) { includeExplicit, exclusions, window, catalogRevision ->
        RecommendationContext(
            includeExplicit = includeExplicit,
            hardExcludedIds = exclusions.hardExcludedIds,
            droppedIds = exclusions.droppedIds,
            resurfaceWindow = if (exclusions.droppedIds.isNotEmpty()) window else 0L,
            catalogRevision = catalogRevision
        )
    }.distinctUntilChanged()

    private val similarFlow: Flow<SimilarPipelineState> = combine(
        sharedDetailFlow,
        recommendationContextFlow
    ) { detail, context ->
        detail?.let {
            SimilarTrigger(
                key = SimilarLoadKey(
                    animeId = it.animeId,
                    includeExplicit = context.includeExplicit,
                    hardExcludedIds = context.hardExcludedIds,
                    droppedIds = context.droppedIds,
                    resurfaceWindow = context.resurfaceWindow,
                    catalogRevision = context.catalogRevision
                ),
                detail = it
            )
        }
    }
        .filterNotNull()
        .distinctUntilChanged { old, new -> old.key == new.key }
        .debounce(SIMILAR_DEBOUNCE_MS)
        .flatMapLatest { trigger ->
            flow {
                val requestKey = trigger.key
                val snapshot = cacheState.get()
                if (snapshot.validKey == requestKey) {
                    emit(
                        SimilarPipelineState(
                            items = snapshot.lastItems,
                            isLoading = false,
                            evaluatedKey = requestKey,
                            previousIncludeExplicit = snapshot.lastIncludeExplicit,
                            previousCatalogRevision = snapshot.lastCatalogRevision
                        )
                    )
                    return@flow
                }

                val requestId = latestRequestId.incrementAndGet()
                // Clear validKey atomically before suspending so a cancelled or failed request
                // never leaves an older key masquerading as loaded for a newer transition.
                val previousSnapshot = cacheState.getAndUpdate { it.copy(validKey = null) }

                val safeInFlightItems = filterSafeFallbackItems(
                    items = previousSnapshot.lastItems,
                    previousIncludeExplicit = previousSnapshot.lastIncludeExplicit,
                    previousCatalogRevision = previousSnapshot.lastCatalogRevision,
                    nextKey = requestKey
                )
                emit(
                    SimilarPipelineState(
                        items = safeInFlightItems,
                        isLoading = true,
                        evaluatedKey = requestKey,
                        previousIncludeExplicit = previousSnapshot.lastIncludeExplicit,
                        previousCatalogRevision = previousSnapshot.lastCatalogRevision
                    )
                )

                try {
                    val recs = repository.getSimilarAnime(
                        detail = trigger.detail,
                        includeExplicit = requestKey.includeExplicit,
                        excludedAnimeIds = requestKey.hardExcludedIds,
                        droppedAnimeIds = requestKey.droppedIds,
                        resurfaceBucket = if (requestKey.droppedIds.isNotEmpty()) {
                            requestKey.resurfaceWindow
                        } else {
                            repository.resurfaceBucketFor()
                        }
                    )
                    currentCoroutineContext().ensureActive()
                    if (latestRequestId.get() == requestId) {
                        cacheState.set(
                            SimilarCacheState(
                                validKey = requestKey,
                                lastItems = recs,
                                lastIncludeExplicit = requestKey.includeExplicit,
                                lastCatalogRevision = requestKey.catalogRevision
                            )
                        )
                        emit(
                            SimilarPipelineState(
                                items = recs,
                                isLoading = false,
                                evaluatedKey = requestKey,
                                previousIncludeExplicit = requestKey.includeExplicit,
                                previousCatalogRevision = requestKey.catalogRevision
                            )
                        )
                    }
                } catch (ce: CancellationException) {
                    if (latestRequestId.get() == requestId) {
                        cacheState.getAndUpdate { it.copy(validKey = null) }
                    }
                    throw ce
                } catch (_: Exception) {
                    if (latestRequestId.get() == requestId) {
                        cacheState.getAndUpdate { it.copy(validKey = null) }
                        emit(
                            SimilarPipelineState(
                                items = safeInFlightItems,
                                isLoading = false,
                                evaluatedKey = requestKey,
                                previousIncludeExplicit = previousSnapshot.lastIncludeExplicit,
                                previousCatalogRevision = previousSnapshot.lastCatalogRevision
                            )
                        )
                    }
                }
            }
        }
        .onStart {
            val snapshot = cacheState.get()
            if (snapshot.validKey != null) {
                emit(
                    SimilarPipelineState(
                        items = snapshot.lastItems,
                        isLoading = false,
                        evaluatedKey = snapshot.validKey,
                        previousIncludeExplicit = snapshot.lastIncludeExplicit,
                        previousCatalogRevision = snapshot.lastCatalogRevision
                    )
                )
            } else {
                emit(SimilarPipelineState(isLoading = true))
            }
        }

    val uiState: StateFlow<DetailsUiState> = combine(
        sharedDetailFlow,
        recommendationContextFlow,
        similarFlow,
        repository.coverUpdates
    ) { detail, context, similarState, updates ->
        val currentKey = detail?.let {
            SimilarLoadKey(
                animeId = it.animeId,
                includeExplicit = context.includeExplicit,
                hardExcludedIds = context.hardExcludedIds,
                droppedIds = context.droppedIds,
                resurfaceWindow = context.resurfaceWindow,
                catalogRevision = context.catalogRevision
            )
        }
        val keyMismatch = currentKey != null && currentKey != similarState.evaluatedKey
        val effectiveLoadingSimilar = similarState.isLoading || keyMismatch
        val baseSimilar = if (keyMismatch) {
            filterSafeFallbackItems(
                items = similarState.items,
                previousIncludeExplicit = similarState.previousIncludeExplicit,
                previousCatalogRevision = similarState.previousCatalogRevision,
                nextKey = currentKey
            )
        } else {
            similarState.items
        }
        val updatedSimilar = if (updates.isEmpty()) {
            baseSimilar
        } else {
            baseSimilar.map { rec ->
                val updated = updates[rec.animeId]
                if (rec.coverUrl.isNullOrBlank() && !updated.isNullOrBlank()) {
                    rec.copy(coverUrl = updated)
                } else {
                    rec
                }
            }
        }
        val detailWithCover = if (detail != null && detail.coverUrl.isNullOrBlank()) {
            val updated = updates[detail.animeId]
            if (!updated.isNullOrBlank()) detail.copy(coverUrl = updated) else detail
        } else {
            detail
        }
        DetailsUiState(
            anime = detailWithCover,
            similarAnime = updatedSimilar,
            isLoading = detailWithCover == null,
            isLoadingSimilar = effectiveLoadingSimilar
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = 5000L,
            replayExpirationMillis = 0L
        ),
        initialValue = DetailsUiState(isLoading = true, isLoadingSimilar = true)
    )

    init {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId, highPriority = true)
        }
    }

    private fun filterSafeFallbackItems(
        items: List<AnimeSummary>,
        previousIncludeExplicit: Boolean,
        previousCatalogRevision: Long,
        nextKey: SimilarLoadKey
    ): List<AnimeSummary> {
        if (items.isEmpty()) return emptyList()
        if (previousIncludeExplicit && !nextKey.includeExplicit) return emptyList()
        if (previousCatalogRevision != nextKey.catalogRevision) return emptyList()
        return items.filterNot {
            it.animeId in nextKey.hardExcludedIds || it.animeId in nextKey.droppedIds
        }
    }

    companion object {
        private const val SIMILAR_DEBOUNCE_MS = 150L
    }

    fun setWatchStatus(status: WatchStatus) {
        viewModelScope.launch {
            repository.setWatchStatus(animeId, status)
        }
    }

    fun toggleFavourite() {
        viewModelScope.launch {
            repository.toggleFavourite(animeId)
        }
    }

    fun setUserRating(rating: Int?) {
        viewModelScope.launch {
            repository.setUserRating(animeId, rating)
        }
    }

    fun requestCoverIfVisible(targetAnimeId: Int) {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(
                animeId = targetAnimeId,
                highPriority = (targetAnimeId == animeId)
            )
        }
    }
}
