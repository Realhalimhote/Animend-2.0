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

    private val similarAnime = MutableStateFlow<List<AnimeSummary>>(emptyList())
    private val loadingSimilar = MutableStateFlow(true)
    private var loadedSimilarKey: Pair<Int, Boolean>? = null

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
            combine(
                repository.observeAnimeDetail(animeId),
                repository.userPreferences
                    .map { it.includeExplicitContent == true }
                    .distinctUntilChanged()
            ) { detail, includeExplicit -> detail to includeExplicit }
                .collect { (detail, includeExplicit) ->
                    val key = detail?.let { it.animeId to includeExplicit }
                    if (detail != null && loadedSimilarKey != key) {
                        loadedSimilarKey = key
                        loadingSimilar.value = true
                        val recs = repository.getSimilarAnime(detail, includeExplicit = includeExplicit)
                        similarAnime.value = recs
                        loadingSimilar.value = false
                    }
                }
        }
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
