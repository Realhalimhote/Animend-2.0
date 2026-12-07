package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import com.example.domain.model.CatalogFacets
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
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

data class DiscoverUiState(
    val criteria: FilterCriteria = FilterCriteria(),
    val facets: CatalogFacets = CatalogFacets(),
    val results: List<AnimeSummary> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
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

    init {
        viewModelScope.launch {
            includeExplicitFlow.collect { includeExplicit ->
                val facets = repository.getCatalogFacets(includeExplicit = includeExplicit)
                baseState.update { it.copy(facets = facets) }
            }
        }
        viewModelScope.launch {
            combine(criteriaFlow, includeExplicitFlow) { criteria, includeExplicit ->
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
                )
            }
                .debounce(220)
                .distinctUntilChanged()
                .collect { effectiveCriteria ->
                    baseState.update { it.copy(criteria = effectiveCriteria) }
                    loadFirstPage(effectiveCriteria)
                }
        }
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

    private fun loadFirstPage(criteria: FilterCriteria) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            baseState.update { it.copy(isLoading = true, currentPage = 0, hasMore = true) }
            val firstPage = repository.discoverAnimePaged(
                criteria = criteria,
                page = 0,
                pageSize = PAGE_SIZE
            )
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

    companion object {
        private const val PAGE_SIZE = 40
    }
}
