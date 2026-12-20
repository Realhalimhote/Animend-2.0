package com.example

import android.app.Application
import androidx.work.Configuration
import com.example.data.catalog.remote.CatalogUpdateWorker
import com.example.di.AppContainer

class AniMendApplication : Application(), Configuration.Provider {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(CatalogUpdateWorker.Factory { appContainer.repository })
            .build()
}
