package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import com.example.ui.components.CATALOG_FEEDBACK_AUTO_DISMISS_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val featured: AnimeSummary? = null,
    val recommended: List<AnimeSummary> = emptyList(),
    val popular: List<AnimeSummary> = emptyList(),
    val topRated: List<AnimeSummary> = emptyList(),
    val recent: List<AnimeSummary> = emptyList(),
    val spotlightGenres: List<String> = DEFAULT_SPOTLIGHT_GENRES,
    val selectedGenre: String = DEFAULT_SPOTLIGHT_GENRES.first(),
    val genreSpotlightAnime: List<AnimeSummary> = emptyList(),
    val continueExploring: List<AnimeSummary> = emptyList(),
    val hasTasteSignals: Boolean = false,
    val isRefreshing: Boolean = false,
    val refreshFeedback: CatalogRefreshFeedback? = null,
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val isLoadingMoreSearch: Boolean = false,
    val hasMoreSearchResults: Boolean = false,
    val searchResults: List<AnimeSummary> = emptyList()
) {
    companion object {
        val DEFAULT_SPOTLIGHT_GENRES = listOf(
            "Action",
            "Drama",
            "Fantasy",
            "Sci-Fi",
            "Mystery",
            "Romance",
            "Slice of Life",
            "Adventure",
            "Sports",
            "Suspense"
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class HomeViewModel(
    private val repository: AnimeRepository
) : ViewModel() {

    private val selectedGenre = MutableStateFlow(HomeUiState.DEFAULT_SPOTLIGHT_GENRES.first())
    private val recommendedState = MutableStateFlow<List<AnimeSummary>>(emptyList())
    private val refreshState = MutableStateFlow(RefreshSlice())
    private val searchState = MutableStateFlow(SearchSlice())
    private val searchQueryFlow = MutableStateFlow("")
    private var searchJob: Job? = null
    @Volatile
    private var refreshInFlight: Boolean = false
    @Volatile
    private var currentSearchPage: Int = 0
    @Volatile
    private var lastSearchSignature: Triple<String, Boolean, Long>? = null
    private var feedbackDismissJob: Job? = null

    private val includeExplicitFlow = repository.userPreferences
        .map { it.includeExplicitContent == true }
        .distinctUntilChanged()

    private val popularFlow = includeExplicitFlow.flatMapLatest { includeExplicit ->
        repository.observePopularAnime(18, includeExplicit = includeExplicit)
    }

    private val topRatedFlow = includeExplicitFlow.flatMapLatest { includeExplicit ->
        repository.observeTopRatedAnime(18, includeExplicit = includeExplicit)
    }

    private val recentFlow = includeExplicitFlow.flatMapLatest { includeExplicit ->
        repository.observeRecentAnime(18, includeExplicit = includeExplicit)
    }

    private val genreSpotlightFlow = combine(selectedGenre, includeExplicitFlow) { genre, includeExplicit ->
        genre to includeExplicit
    }.flatMapLatest { (genre, includeExplicit) ->
        repository.observeByGenre(genre, limit = 16, includeExplicit = includeExplicit)
    }

    private val continueExploringFlow = includeExplicitFlow.flatMapLatest { includeExplicit ->
        repository.observeContinueExploring(16, includeExplicit = includeExplicit)
    }

    private val railsSliceFlow = combine(
        recommendedState,
        popularFlow,
        topRatedFlow,
        recentFlow,
        selectedGenre
    ) { recommended, popular, topRated, recent, genre ->
        RailsSlice(
            recommended = recommended,
            popular = popular,
            topRated = topRated,
            recent = recent,
            selectedGenre = genre
        )
    }

    private val extraRailsFlow = combine(
        genreSpotlightFlow,
        continueExploringFlow,
        repository.userPreferences,
        repository.observeWatchlistItems()
    ) { genreList, continueList, prefs, watchlist ->
        ExtraRailsSlice(
            genreList = genreList,
            continueList = continueList,
            prefs = prefs,
            watchlist = watchlist
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        railsSliceFlow,
        extraRailsFlow,
        refreshState,
        searchState
    ) { rails, extra, refresh, search ->
        val hasSignals = extra.prefs.preferredGenres.isNotEmpty() ||
            extra.prefs.preferredThemes.isNotEmpty() ||
            extra.watchlist.isNotEmpty()

        val fallbackRail = rails.topRated
            .ifEmpty { rails.popular }
            .ifEmpty { rails.recent }
        val featuredAnime = rails.recommended.firstOrNull() ?: fallbackRail.firstOrNull()
        val featuredId = featuredAnime?.animeId
        val deduplicatedRecommended = if (rails.recommended.isNotEmpty()) {
            if (featuredId != null) rails.recommended.filterNot { it.animeId == featuredId } else rails.recommended
        } else {
            if (featuredId != null) {
                fallbackRail.filterNot { it.animeId == featuredId }.take(12)
            } else {
                fallbackRail.take(12)
            }
        }

        HomeUiState(
            featured = featuredAnime,
            recommended = deduplicatedRecommended,
            popular = rails.popular,
            topRated = rails.topRated,
            recent = rails.recent,
            spotlightGenres = HomeUiState.DEFAULT_SPOTLIGHT_GENRES,
            selectedGenre = rails.selectedGenre,
            genreSpotlightAnime = extra.genreList,
            continueExploring = extra.continueList,
            hasTasteSignals = hasSignals,
            isRefreshing = refresh.isRefreshing,
            refreshFeedback = refresh.feedback,
            isSearchActive = search.isSearchActive,
            searchQuery = search.query,
            isSearching = search.isSearching,
            isLoadingMoreSearch = search.isLoadingMore,
            hasMoreSearchResults = search.hasMore,
            searchResults = search.results
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = HomeUiState()
    )

    init {
        viewModelScope.launch {
            combine(
                repository.userPreferences,
                repository.observeWatchlistItems(),
                repository.catalogRevision
            ) { prefs, watchlist, revision ->
                Triple(buildTasteKey(prefs, watchlist, revision), prefs, watchlist)
            }
                .distinctUntilChangedBy { it.first }
                .collect { (_, prefs, watchlist) ->
                    recommendedState.value = repository.getPersonalizedHomeAnime(prefs, watchlist)
                }
        }

        viewModelScope.launch {
            combine(
                searchQueryFlow.debounce(SEARCH_DEBOUNCE_MS),
                includeExplicitFlow,
                repository.catalogRevision
            ) { query, includeExplicit, revision ->
                Triple(query.trim(), includeExplicit, revision)
            }
                .distinctUntilChanged()
                .collect { (trimmedQuery, includeExplicit, revision) ->
                    if (trimmedQuery.isEmpty()) {
                        searchJob?.cancel()
                        currentSearchPage = 0
                        lastSearchSignature = null
                        searchState.update {
                            it.copy(
                                isSearching = false,
                                isLoadingMore = false,
                                hasMore = false,
                                results = emptyList()
                            )
                        }
                    } else {
                        val sig = Triple(trimmedQuery, includeExplicit, revision)
                        if (lastSearchSignature != sig) {
                            runHomeSearchFirstPage(trimmedQuery, includeExplicit, sig)
                        }
                    }
                }
        }
    }

    fun selectGenre(genre: String) {
        selectedGenre.value = genre
    }


    fun refreshCatalog(autoDismissDelayMs: Long = CATALOG_FEEDBACK_AUTO_DISMISS_MS) {
        if (refreshInFlight || refreshState.value.isRefreshing) return
        refreshInFlight = true
        refreshState.update { it.copy(isRefreshing = true) }

        viewModelScope.launch {
            try {
                val result = repository.syncCatalogUpdateOnce()
                if (result is CatalogUpdateSyncResult.Failed &&
                    result.failure is CatalogUpdateFailure.NetworkUnavailable
                ) {
                    repository.invalidateCatalogDerivedCaches()
                    val query = searchState.value.query.trim()
                    if (searchState.value.isSearchActive && query.isNotEmpty()) {
                        val includeExplicit = repository.getCurrentIncludeExplicitContent()
                        val rev = repository.catalogRevision.value
                        val sig = Triple(query, includeExplicit, rev)
                        runHomeSearchFirstPage(query, includeExplicit, sig).join()
                    }
                    refreshState.update {
                        it.copy(
                            isRefreshing = false,
                            feedback = null
                        )
                    }
                    return@launch
                }
                if (result is CatalogUpdateSyncResult.Applied) {
                    val query = searchState.value.query.trim()
                    if (searchState.value.isSearchActive && query.isNotEmpty()) {
                        val includeExplicit = repository.getCurrentIncludeExplicitContent()
                        val rev = repository.catalogRevision.value
                        val sig = Triple(query, includeExplicit, rev)
                        runHomeSearchFirstPage(query, includeExplicit, sig).join()
                    }
                }
                val newFeedback = CatalogRefreshFeedbackMapper.fromSyncResult(result)
                refreshState.update {
                    it.copy(
                        isRefreshing = false,
                        feedback = newFeedback
                    )
                }
                scheduleFeedbackAutoDismiss(newFeedback, autoDismissDelayMs)
            } catch (ce: CancellationException) {
                refreshState.update { it.copy(isRefreshing = false) }
                throw ce
            } catch (e: Exception) {
                val errorFeedback = CatalogRefreshFeedbackMapper.unexpectedError(e.javaClass.simpleName)
                refreshState.update {
                    it.copy(
                        isRefreshing = false,
                        feedback = errorFeedback
                    )
                }
                scheduleFeedbackAutoDismiss(errorFeedback, autoDismissDelayMs)
            } finally {
                refreshInFlight = false
            }
        }
    }

    private fun scheduleFeedbackAutoDismiss(
        feedback: CatalogRefreshFeedback,
        delayMs: Long = CATALOG_FEEDBACK_AUTO_DISMISS_MS
    ) {
        feedbackDismissJob?.cancel()
        if (!feedback.autoDismissible || delayMs <= 0L) {
            feedbackDismissJob = null
            return
        }
        feedbackDismissJob = viewModelScope.launch {
            delay(delayMs)
            refreshState.update { current ->
                if (current.feedback?.id == feedback.id) {
                    current.copy(feedback = null)
                } else {
                    current
                }
            }
        }
    }

    fun dismissRefreshFeedback() {
        feedbackDismissJob?.cancel()
        feedbackDismissJob = null
        refreshState.update { it.copy(feedback = null) }
    }

    fun activateSearch() {
        searchState.update { it.copy(isSearchActive = true) }
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
        searchState.update { current ->
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                searchJob?.cancel()
                currentSearchPage = 0
                lastSearchSignature = null
                current.copy(
                    isSearchActive = true,
                    query = query,
                    isSearching = false,
                    isLoadingMore = false,
                    hasMore = false,
                    results = emptyList()
                )
            } else {
                current.copy(
                    isSearchActive = true,
                    query = query,
                    isSearching = true
                )
            }
        }
    }

    fun clearSearchQuery() {
        searchJob?.cancel()
        searchQueryFlow.value = ""
        currentSearchPage = 0
        lastSearchSignature = null
        searchState.update {
            it.copy(
                isSearchActive = true,
                query = "",
                isSearching = false,
                isLoadingMore = false,
                hasMore = false,
                results = emptyList()
            )
        }
    }

    fun exitSearch() {
        searchJob?.cancel()
        searchQueryFlow.value = ""
        currentSearchPage = 0
        lastSearchSignature = null
        searchState.value = SearchSlice()
    }

    fun loadNextSearchPage() {
        val current = searchState.value
        val trimmed = current.query.trim()
        if (!current.isSearchActive || trimmed.isEmpty() ||
            current.isSearching || current.isLoadingMore || !current.hasMore
        ) {
            return
        }
        val nextPage = currentSearchPage + 1
        searchState.update { it.copy(isLoadingMore = true) }
        viewModelScope.launch {
            val includeExplicit = repository.getCurrentIncludeExplicitContent()
            val pageItems = repository.discoverAnimePaged(
                criteria = FilterCriteria(
                    query = trimmed,
                    sortBy = SortOption.POPULARITY,
                    includeExplicitContent = includeExplicit
                ),
                page = nextPage,
                pageSize = SEARCH_PAGE_SIZE
            )
            currentSearchPage = nextPage
            searchState.update { state ->
                if (state.query.trim() != trimmed) {
                    state
                } else {
                    state.copy(
                        results = (state.results + pageItems).distinctBy { it.animeId },
                        isLoadingMore = false,
                        hasMore = pageItems.size >= SEARCH_PAGE_SIZE
                    )
                }
            }
        }
    }

    private fun runHomeSearchFirstPage(
        trimmedQuery: String,
        includeExplicit: Boolean,
        signature: Triple<String, Boolean, Long>
    ): Job {
        searchJob?.cancel()
        val job = viewModelScope.launch {
            currentSearchPage = 0
            searchState.update { it.copy(isSearching = true, isLoadingMore = false) }
            val results = repository.discoverAnimePaged(
                criteria = FilterCriteria(
                    query = trimmedQuery,
                    sortBy = SortOption.POPULARITY,
                    includeExplicitContent = includeExplicit
                ),
                page = 0,
                pageSize = SEARCH_PAGE_SIZE
            )
            lastSearchSignature = signature
            searchState.update { state ->
                if (state.query.trim() != trimmedQuery) {
                    state
                } else {
                    state.copy(
                        isSearching = false,
                        isLoadingMore = false,
                        hasMore = results.size >= SEARCH_PAGE_SIZE,
                        results = results
                    )
                }
            }
        }
        searchJob = job
        return job
    }


    private data class RefreshSlice(
        val isRefreshing: Boolean = false,
        val feedback: CatalogRefreshFeedback? = null
    )

    private data class SearchSlice(
        val isSearchActive: Boolean = false,
        val query: String = "",
        val isSearching: Boolean = false,
        val isLoadingMore: Boolean = false,
        val hasMore: Boolean = false,
        val results: List<AnimeSummary> = emptyList()
    )

    private data class RailsSlice(
        val recommended: List<AnimeSummary>,
        val popular: List<AnimeSummary>,
        val topRated: List<AnimeSummary>,
        val recent: List<AnimeSummary>,
        val selectedGenre: String
    )

    private data class ExtraRailsSlice(
        val genreList: List<AnimeSummary>,
        val continueList: List<AnimeSummary>,
        val prefs: UserPreferences,
        val watchlist: List<WatchlistItem>
    )

    private data class SeedSignature(
        val animeId: Int,
        val status: WatchStatus,
        val isFavourite: Boolean,
        val userRating: Int?
    )

    private data class TasteSignalKey(
        val preferredGenres: List<String>,
        val preferredThemes: List<String>,
        val watchlistSignatures: List<SeedSignature>,
        val includeExplicit: Boolean,
        val catalogRevision: Long
    )

    private fun buildTasteKey(
        prefs: UserPreferences,
        watchlist: List<WatchlistItem>,
        catalogRevision: Long
    ): TasteSignalKey = TasteSignalKey(
        preferredGenres = prefs.preferredGenres.sorted(),
        preferredThemes = prefs.preferredThemes.sorted(),
        watchlistSignatures = watchlist
            .map {
                SeedSignature(
                    animeId = it.anime.animeId,
                    status = it.status,
                    isFavourite = it.isFavourite,
                    userRating = it.userRating
                )
            }
            .sortedBy { it.animeId },
        includeExplicit = prefs.includeExplicitContent == true,
        catalogRevision = catalogRevision
    )

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 220L
        private const val SEARCH_PAGE_SIZE = 30
    }
}
