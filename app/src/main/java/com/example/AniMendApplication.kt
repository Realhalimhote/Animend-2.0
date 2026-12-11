package com.example

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import coil.EventListener
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import com.example.data.catalog.remote.CatalogUpdateWorker
import com.example.di.AppContainer
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AniMendApplication : Application(), ImageLoaderFactory, Configuration.Provider {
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

    override fun newImageLoader(): ImageLoader = buildImageLoader(defaultImageHttpClient())

    internal fun defaultImageHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val original = chain.request()
            val builder = original.newBuilder()
                .header("User-Agent", IMAGE_USER_AGENT)
                .header("Accept", "image/webp,image/jpeg,image/png,image/*;q=0.8")
            chain.proceed(builder.build())
        }
        .build()

    internal fun buildImageLoader(
        httpClient: OkHttpClient,
        diskCacheMaxBytes: Long = DISK_CACHE_MAX_BYTES,
        diskCacheDirName: String = DISK_CACHE_DIR_NAME
    ): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(httpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(MEMORY_CACHE_MAX_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(diskCacheDirName))
                    .maxSizeBytes(diskCacheMaxBytes)
                    .build()
            }
            .allowRgb565(true)
            .networkObserverEnabled(true)
            .respectCacheHeaders(false)
            .crossfade(true)
            .eventListener(object : EventListener {
                override fun onError(request: ImageRequest, result: ErrorResult) {
                    Log.w(
                        TAG,
                        "Coil image load failed for ${request.data}: ${result.throwable.message}",
                        result.throwable
                    )
                }
            })
            .build()
    }

    companion object {
        private const val TAG = "AniMendCoil"
        const val DISK_CACHE_DIR_NAME = "image_cache"
        const val DISK_CACHE_MAX_BYTES = 128L * 1024L * 1024L
        const val MEMORY_CACHE_MAX_PERCENT = 0.18
        private val IMAGE_USER_AGENT = "AniMend/${BuildConfig.VERSION_NAME} (Android)"
    }
}
