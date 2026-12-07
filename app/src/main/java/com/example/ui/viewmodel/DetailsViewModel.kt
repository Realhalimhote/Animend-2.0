package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DetailsUiState(
    val anime: AnimeDetail? = null,
    val similarAnime: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingSimilar: Boolean = false
)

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
        val droppedIds: Set<Int>
    )

    private val similarAnime = MutableStateFlow<List<AnimeSummary>>(emptyList())
    private val loadingSimilar = MutableStateFlow(true)
    private var loadedSimilarKey: SimilarLoadKey? = null

    val uiState: StateFlow<DetailsUiState> = combine(
        repository.observeAnimeDetail(animeId),
        similarAnime,
        loadingSimilar,
        repository.coverUpdates
    ) { detail, similar, isSimLoading, updates ->
        val updatedSimilar = if (updates.isEmpty()) {
            similar
        } else {
            similar.map { rec ->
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
            isLoadingSimilar = isSimLoading
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DetailsUiState()
    )

    init {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId, highPriority = true)
        }
        viewModelScope.launch {
            val exclusionFlow = repository.observeWatchlistItems()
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

            combine(
                repository.observeAnimeDetail(animeId),
                repository.userPreferences
                    .map { it.includeExplicitContent == true }
                    .distinctUntilChanged(),
                exclusionFlow
            ) { detail, includeExplicit, exclusions ->
                detail?.let {
                    SimilarTrigger(
                        key = SimilarLoadKey(
                            animeId = it.animeId,
                            includeExplicit = includeExplicit,
                            hardExcludedIds = exclusions.hardExcludedIds,
                            droppedIds = exclusions.droppedIds
                        ),
                        detail = it
                    )
                }
            }
                .distinctUntilChanged { old, new -> old?.key == new?.key }
                .collectLatest { trigger ->
                    if (trigger != null && loadedSimilarKey != trigger.key) {
                        loadingSimilar.value = true
                        val recs = repository.getSimilarAnime(
                            detail = trigger.detail,
                            includeExplicit = trigger.key.includeExplicit,
                            excludedAnimeIds = trigger.key.hardExcludedIds,
                            droppedAnimeIds = trigger.key.droppedIds
                        )
                        similarAnime.value = recs
                        loadedSimilarKey = trigger.key
                        loadingSimilar.value = false
                    }
                }
        }
    }

    private data class SimilarTrigger(
        val key: SimilarLoadKey,
        val detail: AnimeDetail
    )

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
