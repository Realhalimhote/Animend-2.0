package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import com.example.domain.model.CatalogFacets
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class CatalogRefreshStatusKind {
    UPDATED,
    ALREADY_CURRENT,
    ERROR
}

data class CatalogRefreshFeedback(
    val kind: CatalogRefreshStatusKind,
    val message: String,
    val id: Long = System.nanoTime()
)

data class DiscoverUiState(
    val criteria: FilterCriteria = FilterCriteria(),
    val facets: CatalogFacets = CatalogFacets(),
    val results: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val isRefreshing: Boolean = false,
    val refreshFeedback: CatalogRefreshFeedback? = null,
    val hasMore: Boolean = true,
    val currentPage: Int = 0
)

@OptIn(FlowPreview::class)
class DiscoverViewModel(
    private val repository: AnimeRepository
) : ViewModel() {

    private val baseState = MutableStateFlow(DiscoverUiState())
    val uiState: StateFlow<DiscoverUiState> = combine(
        baseState,
        repository.coverUpdates
    ) { state, updates ->
        if (updates.isEmpty() || state.results.isEmpty()) {
            state
        } else {
            state.copy(
                results = state.results.map { item ->
                    val updated = updates[item.animeId]
                    if (item.coverUrl.isNullOrBlank() && !updated.isNullOrBlank()) {
                        item.copy(coverUrl = updated)
                    } else {
                        item
                    }
                }
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DiscoverUiState()
    )

    private val criteriaFlow = MutableStateFlow(FilterCriteria())
    private val includeExplicitFlow = repository.userPreferences
        .map { it.includeExplicitContent == true }
        .distinctUntilChanged()
    private var searchJob: Job? = null
    @Volatile
    private var refreshInFlight: Boolean = false
    @Volatile
    private var lastLoadedSignature: Pair<FilterCriteria, Long>? = null

    init {
        viewModelScope.launch {
            combine(includeExplicitFlow, repository.catalogRevision) { includeExplicit, _ ->
                includeExplicit
            }.collect { includeExplicit ->
                val facets = repository.getCatalogFacets(includeExplicit = includeExplicit)
                baseState.update { it.copy(facets = facets) }
            }
        }
        viewModelScope.launch {
            combine(
                criteriaFlow.debounce(220),
                includeExplicitFlow,
                repository.catalogRevision
            ) { criteria, includeExplicit, revision ->
                val sanitizedGenres = if (includeExplicit) {
                    criteria.genres
                } else {
                    criteria.genres.filterNot {
                        it.equals("Hentai", ignoreCase = true) || it.equals("Erotica", ignoreCase = true)
                    }.toSet()
                }
                criteria.copy(
                    genres = sanitizedGenres,
                    includeExplicitContent = includeExplicit
                ) to revision
            }
                .distinctUntilChanged()
                .collect { (effectiveCriteria, revision) ->
                    baseState.update { it.copy(criteria = effectiveCriteria) }
                    if (lastLoadedSignature != effectiveCriteria to revision) {
                        loadFirstPage(effectiveCriteria, revision)
                    }
                }
        }
    }

    fun refreshCatalog() {
        if (refreshInFlight || baseState.value.isRefreshing) return
        refreshInFlight = true
        baseState.update { it.copy(isRefreshing = true) }

        viewModelScope.launch {
            try {
                when (val result = repository.syncCatalogUpdateOnce()) {
                    is CatalogUpdateSyncResult.Applied -> {
                        val currentCriteria = baseState.value.criteria
                        val targetRevision = repository.catalogRevision.value
                        val refreshedFacets = repository.getCatalogFacets(
                            includeExplicit = currentCriteria.includeExplicitContent
                        )
                        val refreshedFirstPage = repository.discoverAnimePaged(
                            criteria = currentCriteria,
                            page = 0,
                            pageSize = PAGE_SIZE
                        )
                        lastLoadedSignature = currentCriteria to targetRevision
                        searchJob?.cancel()
                        val changedCount = result.applyResult.insertedCount + result.applyResult.updatedCount
                        val feedbackMessage = if (changedCount > 0) {
                            "Catalogue updated ($changedCount items refreshed)."
                        } else {
                            "Catalogue updated to sequence ${result.applyResult.newCatalogVersion}."
                        }
                        baseState.update { current ->
                            current.copy(
                                facets = refreshedFacets,
                                results = refreshedFirstPage,
                                isLoading = false,
                                isLoadingMore = false,
                                hasMore = refreshedFirstPage.size >= PAGE_SIZE,
                                currentPage = 0,
                                isRefreshing = false,
                                refreshFeedback = CatalogRefreshFeedback(
                                    kind = CatalogRefreshStatusKind.UPDATED,
                                    message = feedbackMessage
                                )
                            )
                        }
                    }

                    is CatalogUpdateSyncResult.AlreadyApplied,
                    is CatalogUpdateSyncResult.NoUpdateAvailable -> {
                        baseState.update {
                            it.copy(
                                isRefreshing = false,
                                refreshFeedback = CatalogRefreshFeedback(
                                    kind = CatalogRefreshStatusKind.ALREADY_CURRENT,
                                    message = "Catalogue is already up to date."
                                )
                            )
                        }
                    }

                    is CatalogUpdateSyncResult.Failed -> {
                        baseState.update {
                            it.copy(
                                isRefreshing = false,
                                refreshFeedback = CatalogRefreshFeedback(
                                    kind = CatalogRefreshStatusKind.ERROR,
                                    message = formatConciseFailureMessage(result.failure)
                                )
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                baseState.update { it.copy(isRefreshing = false) }
                throw ce
            } catch (_: Exception) {
                baseState.update {
                    it.copy(
                        isRefreshing = false,
                        refreshFeedback = CatalogRefreshFeedback(
                            kind = CatalogRefreshStatusKind.ERROR,
                            message = "Unable to refresh catalogue right now."
                        )
                    )
                }
            } finally {
                refreshInFlight = false
            }
        }
    }

    fun dismissRefreshFeedback() {
        baseState.update { it.copy(refreshFeedback = null) }
    }

    fun updateQuery(query: String) {
        updateCriteria { it.copy(query = query) }
    }

    fun toggleGenre(genre: String) {
        updateCriteria { current ->
            val next = if (genre in current.genres) current.genres - genre else current.genres + genre
            current.copy(genres = next)
        }
    }

    fun toggleTheme(theme: String) {
        updateCriteria { current ->
            val next = if (theme in current.themes) current.themes - theme else current.themes + theme
            current.copy(themes = next)
        }
    }

    fun toggleDemographic(demographic: String) {
        updateCriteria { current ->
            val next = if (demographic in current.demographics) {
                current.demographics - demographic
            } else {
                current.demographics + demographic
            }
            current.copy(demographics = next)
        }
    }

    fun setStudio(studio: String?) {
        updateCriteria { it.copy(studio = studio) }
    }

    fun setType(type: String?) {
        updateCriteria { it.copy(type = type) }
    }

    fun setYear(year: Int?) {
        updateCriteria { it.copy(year = year) }
    }

    fun setSortBy(sortBy: SortOption) {
        updateCriteria { it.copy(sortBy = sortBy) }
    }

    fun applyPreset(genre: String? = null, sortBy: SortOption? = null) {
        updateCriteria {
            FilterCriteria(
                genres = if (!genre.isNullOrBlank()) setOf(genre) else emptySet(),
                sortBy = sortBy ?: SortOption.POPULARITY
            )
        }
    }

    fun clearAllFilters() {
        updateCriteria { FilterCriteria(query = it.query, sortBy = it.sortBy) }
    }

    fun resetEverything() {
        updateCriteria { FilterCriteria() }
    }

    fun loadNextPage() {
        val state = baseState.value
        if (state.isLoading || state.isLoadingMore || !state.hasMore) return

        val nextPage = state.currentPage + 1
        baseState.update { it.copy(isLoadingMore = true) }

        viewModelScope.launch {
            val pageItems = repository.discoverAnimePaged(
                criteria = state.criteria,
                page = nextPage,
                pageSize = PAGE_SIZE
            )
            baseState.update { current ->
                current.copy(
                    results = (current.results + pageItems).distinctBy { it.animeId },
                    isLoadingMore = false,
                    hasMore = pageItems.size >= PAGE_SIZE,
                    currentPage = nextPage
                )
            }
        }
    }

    fun requestCoverIfVisible(animeId: Int) {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId)
        }
    }

    private fun updateCriteria(transform: (FilterCriteria) -> FilterCriteria) {
        val currentExplicit = baseState.value.criteria.includeExplicitContent
        val updated = transform(criteriaFlow.value).copy(includeExplicitContent = currentExplicit)
        criteriaFlow.value = updated
        baseState.update { it.copy(criteria = updated) }
    }

    private fun loadFirstPage(criteria: FilterCriteria, revision: Long) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            baseState.update { it.copy(isLoading = true, currentPage = 0, hasMore = true) }
            val firstPage = repository.discoverAnimePaged(
                criteria = criteria,
                page = 0,
                pageSize = PAGE_SIZE
            )
            lastLoadedSignature = criteria to revision
            baseState.update { current ->
                current.copy(
                    results = firstPage,
                    isLoading = false,
                    isLoadingMore = false,
                    hasMore = firstPage.size >= PAGE_SIZE,
                    currentPage = 0
                )
            }
        }
    }

    private fun formatConciseFailureMessage(failure: CatalogUpdateFailure): String = when (failure) {
        is CatalogUpdateFailure.NetworkUnavailable ->
            "Offline. Connect to the internet to check for catalogue updates."
        is CatalogUpdateFailure.HttpFailure ->
            "Catalogue server returned HTTP ${failure.httpCode}. Try again later."
        is CatalogUpdateFailure.DownloadInterrupted ->
            "Update download interrupted. Pull to refresh to try again."
        is CatalogUpdateFailure.IncompatibleAppVersion ->
            "A newer AniMend app version is needed for this catalogue update."
        is CatalogUpdateFailure.UnsupportedManifest,
        is CatalogUpdateFailure.InvalidPackageMetadata,
        is CatalogUpdateFailure.PackageTooLarge,
        is CatalogUpdateFailure.ChecksumMismatch,
        is CatalogUpdateFailure.InvalidDeltaPackage,
        is CatalogUpdateFailure.SequenceMismatch ->
            "Unable to verify catalogue update. Existing catalogue kept intact."
    }

    companion object {
        private const val PAGE_SIZE = 40
    }
}
