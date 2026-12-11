package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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

    val uiState: StateFlow<HomeUiState> = combine(
        recommendedState,
        popularFlow,
        topRatedFlow,
        recentFlow,
        selectedGenre,
        genreSpotlightFlow,
        continueExploringFlow,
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

        val featuredAnime = recommended.firstOrNull() ?: topRated.firstOrNull()
        val featuredId = featuredAnime?.animeId
        val deduplicatedRecommended = if (recommended.isNotEmpty()) {
            if (featuredId != null) recommended.filterNot { it.animeId == featuredId } else recommended
        } else {
            if (featuredId != null) {
                topRated.filterNot { it.animeId == featuredId }.take(12)
            } else {
                topRated.take(12)
            }
        }

        HomeUiState(
            featured = featuredAnime?.withCoverUpdate(coverUpdates),
            recommended = deduplicatedRecommended.withCoverUpdates(coverUpdates),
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

    private fun AnimeSummary.withCoverUpdate(updates: Map<Int, String>): AnimeSummary {
        if (updates.isEmpty()) return this
        val updated = updates[animeId]
        return if (coverUrl.isNullOrBlank() && !updated.isNullOrBlank()) {
            copy(coverUrl = updated)
        } else {
            this
        }
    }

    private fun List<AnimeSummary>.withCoverUpdates(updates: Map<Int, String>): List<AnimeSummary> {
        if (updates.isEmpty()) return this
        return map { it.withCoverUpdate(updates) }
    }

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
