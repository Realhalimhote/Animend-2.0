package com.example.di

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.data.catalog.remote.CatalogUpdateScheduler
import com.example.data.local.AniMendDatabase
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.AndroidConnectivityMonitor
import com.example.data.remote.AniListArtworkService
import com.example.data.remote.ArtworkBatchService
import com.example.data.remote.ConnectivityMonitor
import com.example.data.remote.JikanApiService
import com.example.data.repository.AnimeRepository
import com.example.data.update.AppUpdateCoordinator

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: AniMendDatabase = AniMendDatabase.getInstance(appContext)
    val preferencesManager: UserPreferencesManager = UserPreferencesManager(appContext)
    val jikanApiService: JikanApiService = JikanApiService.create()
    val artworkBatchService: ArtworkBatchService = AniListArtworkService.create()
    val connectivityMonitor: ConnectivityMonitor = AndroidConnectivityMonitor(appContext)
    val repository: AnimeRepository = AnimeRepository(
        context = appContext,
        database = database,
        preferencesManager = preferencesManager,
        jikanApiService = jikanApiService,
        connectivityMonitor = connectivityMonitor,
        artworkBatchService = artworkBatchService
    )
    val catalogUpdateScheduler: CatalogUpdateScheduler = CatalogUpdateScheduler(
        context = appContext,
        repository = repository,
        preferencesManager = preferencesManager
    )
    val appUpdateCoordinator: AppUpdateCoordinator = AppUpdateCoordinator.createDefault(
        context = appContext,
        preferencesManager = preferencesManager,
        connectivityMonitor = connectivityMonitor
    )
}

class RepositoryViewModelFactory<T : ViewModel>(
    private val creator: () -> T
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
        return creator() as VM
    }
}
