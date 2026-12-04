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
    private var loadedSimilarForId: Int? = null

    val uiState: StateFlow<DetailsUiState> = combine(
        repository.observeAnimeDetail(animeId),
        similarAnime,
        loadingSimilar
    ) { detail, similar, isSimLoading ->
        DetailsUiState(
            anime = detail,
            similarAnime = similar,
            isLoading = detail == null,
            isLoadingSimilar = isSimLoading
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DetailsUiState()
    )

    init {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId)
        }
        viewModelScope.launch {
            repository.observeAnimeDetail(animeId).collect { detail ->
                if (detail != null && loadedSimilarForId != detail.animeId) {
                    loadedSimilarForId = detail.animeId
                    loadingSimilar.value = true
                    val recs = repository.getSimilarAnime(detail)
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
            repository.fetchCoverIfMissing(targetAnimeId)
        }
    }
}
