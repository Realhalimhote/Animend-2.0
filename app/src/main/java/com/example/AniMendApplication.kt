package com.example

import android.app.Application
import android.util.Log
import coil.EventListener
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ErrorResult
import coil.request.ImageRequest
import com.example.di.AppContainer
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

class AniMendApplication : Application(), ImageLoaderFactory {
    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
    }

    override fun newImageLoader(): ImageLoader = buildImageLoader(defaultImageHttpClient())

    internal fun defaultImageHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val original = chain.request()
            val host = original.url.host.lowercase(Locale.ROOT)
            val builder = original.newBuilder()
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            if (host == "myanimelist.net" || host.endsWith(".myanimelist.net")) {
                builder.header("Referer", "https://myanimelist.net/")
            }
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
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }
}
