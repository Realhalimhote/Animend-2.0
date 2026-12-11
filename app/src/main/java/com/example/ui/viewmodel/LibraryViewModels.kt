package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.repository.AnimeRepository
import com.example.data.update.AppReleaseNotes
import com.example.data.update.AppUpdateCoordinator
import com.example.data.update.AppUpdateUiState
import com.example.data.update.RemoteAppRelease
import com.example.domain.model.CatalogFacets
import com.example.domain.model.ProfileStats
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class WatchlistFilterTab(val label: String) {
    ALL("All"),
    WATCHING("Watching"),
    PLANNED("Planned"),
    ON_HOLD("On Hold"),
    WATCHED("Watched"),
    DROPPED("Dropped"),
    FAVOURITES("Favourites")
}

data class WatchlistUiState(
    val selectedTab: WatchlistFilterTab = WatchlistFilterTab.ALL,
    val allItems: List<WatchlistItem> = emptyList(),
    val filteredItems: List<WatchlistItem> = emptyList(),
    val tabCounts: Map<WatchlistFilterTab, Int> = emptyMap()
)

class WatchlistViewModel(
    private val repository: AnimeRepository
) : ViewModel() {

    private val selectedTab = MutableStateFlow(WatchlistFilterTab.ALL)

    val uiState: StateFlow<WatchlistUiState> = combine(
        selectedTab,
        repository.observeWatchlistItems(),
        repository.coverUpdates
    ) { tab, rawItems, updates ->
        val items = if (updates.isEmpty()) {
            rawItems
        } else {
            rawItems.map { item ->
                val updated = updates[item.anime.animeId]
                if (!updated.isNullOrBlank() && item.anime.coverUrl != updated) {
                    item.copy(anime = item.anime.copy(coverUrl = updated))
                } else {
                    item
                }
            }
        }
        val counts = mapOf(
            WatchlistFilterTab.ALL to items.size,
            WatchlistFilterTab.WATCHING to items.count { it.status == WatchStatus.WATCHING },
            WatchlistFilterTab.PLANNED to items.count { it.status == WatchStatus.PLANNED },
            WatchlistFilterTab.ON_HOLD to items.count { it.status == WatchStatus.ON_HOLD },
            WatchlistFilterTab.WATCHED to items.count { it.status == WatchStatus.WATCHED },
            WatchlistFilterTab.DROPPED to items.count { it.status == WatchStatus.DROPPED },
            WatchlistFilterTab.FAVOURITES to items.count { it.isFavourite }
        )
        val filtered = when (tab) {
            WatchlistFilterTab.ALL -> items
            WatchlistFilterTab.WATCHING -> items.filter { it.status == WatchStatus.WATCHING }
            WatchlistFilterTab.PLANNED -> items.filter { it.status == WatchStatus.PLANNED }
            WatchlistFilterTab.ON_HOLD -> items.filter { it.status == WatchStatus.ON_HOLD }
            WatchlistFilterTab.WATCHED -> items.filter { it.status == WatchStatus.WATCHED }
            WatchlistFilterTab.DROPPED -> items.filter { it.status == WatchStatus.DROPPED }
            WatchlistFilterTab.FAVOURITES -> items.filter { it.isFavourite }
        }
        WatchlistUiState(
            selectedTab = tab,
            allItems = items,
            filteredItems = filtered,
            tabCounts = counts
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = WatchlistUiState()
    )

    fun selectTab(tab: WatchlistFilterTab) {
        selectedTab.value = tab
    }

    fun updateStatus(animeId: Int, status: WatchStatus) {
        viewModelScope.launch {
            repository.setWatchStatus(animeId, status)
        }
    }

    fun toggleFavourite(animeId: Int) {
        viewModelScope.launch {
            repository.toggleFavourite(animeId)
        }
    }

    fun updateRating(animeId: Int, rating: Int?) {
        viewModelScope.launch {
            repository.setUserRating(animeId, rating)
        }
    }

    fun remove(animeId: Int) {
        viewModelScope.launch {
            repository.removeFromWatchlist(animeId)
        }
    }

    fun requestCoverIfVisible(animeId: Int) {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId)
        }
    }
}

data class ProfileUiState(
    val stats: ProfileStats = ProfileStats(),
    val preferredGenres: List<String> = emptyList(),
    val preferredThemes: List<String> = emptyList(),
    val availableGenres: List<String> = emptyList(),
    val availableThemes: List<String> = emptyList(),
    val favouriteAnime: List<WatchlistItem> = emptyList(),
    val ratedAnime: List<WatchlistItem> = emptyList(),
    val includeExplicitContent: Boolean = false,
    val lastBackupAtMs: Long? = null,
    val appUpdate: AppUpdateUiState = AppUpdateUiState(
        currentVersionCode = BuildConfig.VERSION_CODE,
        currentVersionName = BuildConfig.VERSION_NAME
    )
)

class ProfileViewModel(
    private val repository: AnimeRepository,
    private val appUpdateCoordinator: AppUpdateCoordinator? = null
) : ViewModel() {

    private val facetsState = MutableStateFlow(CatalogFacets())
    private val fallbackAppUpdateFlow = MutableStateFlow(
        AppUpdateUiState(
            currentVersionCode = BuildConfig.VERSION_CODE,
            currentVersionName = BuildConfig.VERSION_NAME
        )
    )

    val uiState: StateFlow<ProfileUiState> = combine(
        repository.userPreferences,
        repository.observeWatchlistItems(),
        facetsState,
        repository.coverUpdates,
        appUpdateCoordinator?.uiState ?: fallbackAppUpdateFlow
    ) { prefs, rawItems, facets, updates, appUpdate ->
        val items = if (updates.isEmpty()) {
            rawItems
        } else {
            rawItems.map { item ->
                val updated = updates[item.anime.animeId]
                if (!updated.isNullOrBlank() && item.anime.coverUrl != updated) {
                    item.copy(anime = item.anime.copy(coverUrl = updated))
                } else {
                    item
                }
            }
        }
        val watchedCount = items.count { it.status == WatchStatus.WATCHED }
        val watchingCount = items.count { it.status == WatchStatus.WATCHING }
        val plannedCount = items.count { it.status == WatchStatus.PLANNED }
        val onHoldCount = items.count { it.status == WatchStatus.ON_HOLD }
        val droppedCount = items.count { it.status == WatchStatus.DROPPED }
        val favourites = items.filter { it.isFavourite }
        val rated = items.filter { it.userRating != null }.sortedByDescending { it.userRating }
        val avgRating = if (rated.isNotEmpty()) {
            rated.mapNotNull { it.userRating }.average()
        } else {
            null
        }

        ProfileUiState(
            stats = ProfileStats(
                totalWatched = watchedCount,
                totalWatchlist = items.size,
                totalWatching = watchingCount,
                totalPlanned = plannedCount,
                totalOnHold = onHoldCount,
                totalDropped = droppedCount,
                totalFavourites = favourites.size,
                averagePersonalRating = avgRating
            ),
            preferredGenres = prefs.preferredGenres,
            preferredThemes = prefs.preferredThemes,
            availableGenres = facets.genres,
            availableThemes = facets.themes.take(28),
            favouriteAnime = favourites,
            ratedAnime = rated,
            includeExplicitContent = prefs.includeExplicitContent == true,
            lastBackupAtMs = prefs.lastBackupAtMs,
            appUpdate = appUpdate
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ProfileUiState()
    )

    init {
        viewModelScope.launch {
            combine(
                repository.userPreferences
                    .map { it.includeExplicitContent == true }
                    .distinctUntilChanged(),
                repository.catalogRevision
            ) { includeExplicit, _ -> includeExplicit }
                .collect { includeExplicit ->
                    facetsState.value = repository.getCatalogFacets(includeExplicit = includeExplicit)
                }
        }
    }

    fun setIncludeExplicitContent(includeExplicit: Boolean) {
        viewModelScope.launch {
            repository.setIncludeExplicitContent(includeExplicit)
        }
    }

    fun toggleGenre(genre: String) {
        viewModelScope.launch {
            repository.togglePreferredGenre(genre)
        }
    }

    fun toggleTheme(theme: String) {
        viewModelScope.launch {
            repository.togglePreferredTheme(theme)
        }
    }

    fun requestCoverIfVisible(animeId: Int) {
        viewModelScope.launch {
            repository.fetchCoverIfMissing(animeId)
        }
    }

    fun checkForAppUpdates() {
        viewModelScope.launch {
            appUpdateCoordinator?.checkForUpdates(force = true)
        }
    }

    fun downloadAppUpdate(release: RemoteAppRelease) {
        appUpdateCoordinator?.startUpdateDownload(release)
    }

    fun installReadyAppUpdate() {
        appUpdateCoordinator?.installReadyUpdate()
    }

    fun cancelAppUpdateDownload() {
        appUpdateCoordinator?.cancelDownload()
    }

    fun openInstallPermissionSettings() {
        appUpdateCoordinator?.openInstallPermissionSettings()
    }

    fun openPatchNotes(notes: AppReleaseNotes? = null) {
        appUpdateCoordinator?.openWhatsNew(notes)
    }
}
