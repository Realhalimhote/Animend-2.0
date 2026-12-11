package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.catalog.remote.CatalogUpdateScheduler
import com.example.data.repository.AnimeRepository
import com.example.data.repository.ImportStatus
import com.example.domain.model.CatalogFacets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AppGateUiState {
    data object Loading : AppGateUiState
    data class Importing(val importedCount: Int, val totalEstimated: Int) : AppGateUiState
    data class ImportError(val message: String) : AppGateUiState
    data class Onboarding(
        val availableGenres: List<String>,
        val availableThemes: List<String>,
        val selectedGenres: Set<String>,
        val selectedThemes: Set<String>
    ) : AppGateUiState
    data object ExplicitContentPrompt : AppGateUiState
    data object Ready : AppGateUiState
}

class MainGateViewModel(
    private val repository: AnimeRepository,
    private val catalogUpdateScheduler: CatalogUpdateScheduler? = null
) : ViewModel() {

    private var baselineOrchestrated = false
    private val facetsState = MutableStateFlow<CatalogFacets?>(null)
    private val selectedGenres = MutableStateFlow<Set<String>>(emptySet())
    private val selectedThemes = MutableStateFlow<Set<String>>(emptySet())

    val uiState: StateFlow<AppGateUiState> = combine(
        repository.importStatus,
        repository.userPreferences,
        facetsState,
        selectedGenres,
        selectedThemes
    ) { importStatus, prefs, facets, genres, themes ->
        when (importStatus) {
            ImportStatus.Checking -> AppGateUiState.Loading
            is ImportStatus.Importing -> AppGateUiState.Importing(
                importedCount = importStatus.importedCount,
                totalEstimated = importStatus.totalEstimated
            )
            is ImportStatus.Error -> AppGateUiState.ImportError(importStatus.message)
            ImportStatus.Ready -> {
                if (!prefs.onboardingCompleted) {
                    val loadedFacets = facets
                    if (loadedFacets == null) {
                        AppGateUiState.Loading
                    } else {
                        AppGateUiState.Onboarding(
                            availableGenres = loadedFacets.genres,
                            availableThemes = loadedFacets.themes.take(24),
                            selectedGenres = genres,
                            selectedThemes = themes
                        )
                    }
                } else if (prefs.includeExplicitContent == null) {
                    AppGateUiState.ExplicitContentPrompt
                } else {
                    AppGateUiState.Ready
                }
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppGateUiState.Loading
    )

    init {
        startImport()
        viewModelScope.launch {
            repository.importStatus.collect { status ->
                if (status == ImportStatus.Ready) {
                    if (facetsState.value == null) {
                        facetsState.value = repository.getCatalogFacets(includeExplicit = false)
                    }
                    if (!baselineOrchestrated) {
                        baselineOrchestrated = true
                        catalogUpdateScheduler?.onBaselineReady()
                    }
                }
            }
        }
    }

    fun startImport() {
        viewModelScope.launch {
            repository.ensureCatalogImported()
        }
    }

    fun toggleGenre(genre: String) {
        selectedGenres.update { current ->
            if (genre in current) current - genre else current + genre
        }
    }

    fun toggleTheme(theme: String) {
        selectedThemes.update { current ->
            if (theme in current) current - theme else current + theme
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            repository.saveOnboardingPreferences(
                genres = selectedGenres.value,
                themes = selectedThemes.value
            )
        }
    }

    fun skipOnboarding() {
        viewModelScope.launch {
            repository.skipOnboarding()
        }
    }

    fun setIncludeExplicitContent(includeExplicit: Boolean) {
        viewModelScope.launch {
            repository.setIncludeExplicitContent(includeExplicit)
        }
    }
}
