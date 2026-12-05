package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val recommended: List<AnimeSummary> = emptyList(),
    val popular: List<AnimeSummary> = emptyList(),
    val topRated: List<AnimeSummary> = emptyList(),
    val recent: List<AnimeSummary> = emptyList(),
    val spotlightGenres: List<String> = DEFAULT_SPOTLIGHT_GENRES,
    val selectedGenre: String = DEFAULT_SPOTLIGHT_GENRES.first(),
    val genreSpotlightAnime: List<AnimeSummary> = emptyList(),
    val continueExploring: List<AnimeSummary> = emptyList(),
    val hasTasteSignals: Boolean = false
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

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val repository: AnimeRepository
) : ViewModel() {

    private val selectedGenre = MutableStateFlow(HomeUiState.DEFAULT_SPOTLIGHT_GENRES.first())
    private val recommendedState = MutableStateFlow<List<AnimeSummary>>(emptyList())

    private val genreSpotlightFlow = selectedGenre.flatMapLatest { genre ->
        repository.observeByGenre(genre, limit = 16)
    }

    val uiState: StateFlow<HomeUiState> = combine(
        recommendedState,
        repository.observePopularAnime(18),
        repository.observeTopRatedAnime(18),
        repository.observeRecentAnime(18),
        selectedGenre,
        genreSpotlightFlow,
        repository.observeContinueExploring(16),
        repository.userPreferences,
        repository.observeWatchlistItems(),
        repository.coverUpdates
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val recommended = values[0] as List<AnimeSummary>
        @Suppress("UNCHECKED_CAST")
        val popular = values[1] as List<AnimeSummary>
        @Suppress("UNCHECKED_CAST")
        val topRated = values[2] as List<AnimeSummary>
        @Suppress("UNCHECKED_CAST")
        val recent = values[3] as List<AnimeSummary>
        val genre = values[4] as String
        @Suppress("UNCHECKED_CAST")
        val genreList = values[5] as List<AnimeSummary>
        @Suppress("UNCHECKED_CAST")
        val continueList = values[6] as List<AnimeSummary>
        val prefs = values[7] as com.example.domain.model.UserPreferences
        @Suppress("UNCHECKED_CAST")
        val watchlist = values[8] as List<com.example.domain.model.WatchlistItem>
        @Suppress("UNCHECKED_CAST")
        val coverUpdates = values[9] as Map<Int, String>

        val hasSignals = prefs.preferredGenres.isNotEmpty() ||
            prefs.preferredThemes.isNotEmpty() ||
            watchlist.isNotEmpty()

        val effectiveRecommended = if (recommended.isNotEmpty()) {
            recommended
        } else {
            topRated.take(12)
        }

        HomeUiState(
            recommended = effectiveRecommended.withCoverUpdates(coverUpdates),
            popular = popular.withCoverUpdates(coverUpdates),
            topRated = topRated.withCoverUpdates(coverUpdates),
            recent = recent.withCoverUpdates(coverUpdates),
            spotlightGenres = HomeUiState.DEFAULT_SPOTLIGHT_GENRES,
            selectedGenre = genre,
            genreSpotlightAnime = genreList.withCoverUpdates(coverUpdates),
            continueExploring = continueList.withCoverUpdates(coverUpdates),
            hasTasteSignals = hasSignals
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = HomeUiState()
    )

    private fun List<AnimeSummary>.withCoverUpdates(updates: Map<Int, String>): List<AnimeSummary> {
        if (updates.isEmpty()) return this
        return map { item ->
            val updated = updates[item.animeId]
            if (item.coverUrl.isNullOrBlank() && !updated.isNullOrBlank()) {
                item.copy(coverUrl = updated)
            } else {
                item
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(
                repository.userPreferences,
                repository.observeWatchlistItems()
            ) { prefs, watchlist -> prefs to watchlist }
                .collect { (prefs, watchlist) ->
                    recommendedState.value = repository.getPersonalizedHomeAnime(prefs, watchlist)
                }
        }
    }

    fun selectGenre(genre: String) {
        selectedGenre.value = genre
    }

    fun requestCoverIfVisible(animeId: Int) {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId)
        }
    }
}
