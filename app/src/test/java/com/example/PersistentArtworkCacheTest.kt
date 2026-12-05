package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Scale
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.CoverUrlUtils
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.WatchlistViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PersistentArtworkCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AniMendApplication
    private lateinit var database: AniMendDatabase
    private lateinit var preferencesManager: UserPreferencesManager
    private lateinit var testCacheDirName: String
    private val activeLoaders = mutableListOf<ImageLoader>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        testCacheDirName = "test_image_cache_${UUID.randomUUID()}"
        database = Room.inMemoryDatabaseBuilder(app, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefsFile = tempFolder.newFile("cache_test_prefs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        preferencesManager = UserPreferencesManager(dataStore)
    }

    @After
    fun tearDown() {
        activeLoaders.forEach { loader ->
            runCatching { loader.shutdown() }
        }
        activeLoaders.clear()
        app.cacheDir.resolve(testCacheDirName).deleteRecursively()
        database.close()
    }

    @Test
    fun imageDownload_persistsToDiskCache_evenWithNoStoreHeader(): Unit = runBlocking {
        val url = CoverUrlUtils.normalizeCoverUrl("https://cdn.myanimelist.net/images/anime/4/19644l.jpg")!!
        val networkHits = AtomicInteger(0)
        val pngBytes = createTestPngBytes(Color.RED, width = 100, height = 150)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkHits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .header("Cache-Control", "no-store")
                    .message("OK")
                    .body(pngBytes.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val loader = trackedLoader(client)
        val result = executePosterRequest(loader, buildPosterRequest(url))

        assertTrue("Expected SuccessResult, got $result", result is SuccessResult)
        assertEquals(DataSource.NETWORK, (result as SuccessResult).dataSource)
        assertEquals(1, networkHits.get())

        val snapshot = loader.diskCache?.openSnapshot(url)
        assertNotNull("Expected persisted disk snapshot for $url", snapshot)
        snapshot?.use { snap ->
            assertTrue(snap.data.toFile().length() > 0L)
        }
    }

    @Test
    fun imageLoad_persistsAcrossImageLoaderShutdownAndRecreation(): Unit = runBlocking {
        val url = "https://cdn.myanimelist.net/images/anime/1208/94745l.jpg"
        val firstClientHits = AtomicInteger(0)
        val pngBytes = createTestPngBytes(Color.BLUE, width = 80, height = 120)

        val onlineClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                firstClientHits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(pngBytes.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val loader1 = trackedLoader(onlineClient)
        val initialResult = executePosterRequest(loader1, buildPosterRequest(url))
        assertTrue(initialResult is SuccessResult)
        assertEquals(1, firstClientHits.get())
        loader1.shutdown()

        val secondClientHits = AtomicInteger(0)
        val failingNetworkClient = OkHttpClient.Builder()
            .addInterceptor {
                secondClientHits.incrementAndGet()
                throw IOException("Offline after app restart")
            }
            .build()

        val loader2 = trackedLoader(failingNetworkClient)
        val restoredResult = executePosterRequest(loader2, buildPosterRequest(url))

        assertTrue("Expected cached poster after ImageLoader recreation, got $restoredResult", restoredResult is SuccessResult)
        assertEquals(DataSource.DISK, (restoredResult as SuccessResult).dataSource)
        assertEquals(0, secondClientHits.get())
    }

    @Test
    fun offlineMode_servesCachedArtworkFromDiskWithoutNetworkAndFailsGracefullyWhenUncached(): Unit = runBlocking {
        val cachedUrl = "https://cdn.myanimelist.net/images/anime/1935/127974l.jpg"
        val uncachedUrl = "https://cdn.myanimelist.net/images/anime/13/17405l.jpg"
        val allowNetwork = AtomicBoolean(true)
        val networkCalls = AtomicInteger(0)
        val pngBytes = createTestPngBytes(Color.DKGRAY, width = 80, height = 120)

        val toggleableClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkCalls.incrementAndGet()
                if (!allowNetwork.get()) {
                    throw IOException("Device is offline")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(pngBytes.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val warmLoader = trackedLoader(toggleableClient)
        assertTrue(executePosterRequest(warmLoader, buildPosterRequest(cachedUrl)) is SuccessResult)
        assertEquals(1, networkCalls.get())
        warmLoader.shutdown()

        // Simulate airplane mode with a fresh memory cache
        allowNetwork.set(false)
        val offlineLoader = trackedLoader(toggleableClient)

        val cachedOfflineResult = executePosterRequest(offlineLoader, buildPosterRequest(cachedUrl))
        assertTrue(cachedOfflineResult is SuccessResult)
        assertEquals(DataSource.DISK, (cachedOfflineResult as SuccessResult).dataSource)
        assertEquals(1, networkCalls.get()) // Zero additional network calls for cached poster

        val uncachedOfflineResult = executePosterRequest(offlineLoader, buildPosterRequest(uncachedUrl))
        assertTrue(uncachedOfflineResult is ErrorResult)
        assertTrue((uncachedOfflineResult as ErrorResult).throwable is IOException)
    }

    @Test
    fun failedNetworkRefresh_preservesExistingDiskCacheEntry(): Unit = runBlocking {
        val url = "https://cdn.myanimelist.net/images/anime/10/47347l.jpg"
        val returnServerError = AtomicBoolean(false)
        val pngBytes = createTestPngBytes(Color.MAGENTA, width = 80, height = 120)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (returnServerError.get()) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(500)
                        .message("Internal Server Error")
                        .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(pngBytes.toResponseBody("image/png".toMediaType()))
                        .build()
                }
            }
            .build()

        val loader = trackedLoader(client)
        assertTrue(executePosterRequest(loader, buildPosterRequest(url)) is SuccessResult)

        // Force a network attempt via diskCachePolicy = WRITE_ONLY while server fails with 500
        returnServerError.set(true)
        val refreshAttempt = executePosterRequest(
            loader,
            buildPosterRequest(url).newBuilder()
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.WRITE_ONLY)
                .build()
        )
        assertTrue(refreshAttempt is ErrorResult)

        // Snapshot on disk must remain intact and loadable offline
        val snapshot = loader.diskCache?.openSnapshot(url)
        assertNotNull("Failed refresh must not wipe cached snapshot", snapshot)
        snapshot?.close()

        val cachedLoad = executePosterRequest(
            loader,
            buildPosterRequest(url).newBuilder()
                .memoryCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        )
        assertTrue(cachedLoad is SuccessResult)
        assertEquals(DataSource.DISK, (cachedLoad as SuccessResult).dataSource)
    }

    @Test
    fun urlCanonicalization_avoidsRepeatedDownloadsAcrossVariantsAndSizes(): Unit = runBlocking {
        val rawVariants = listOf(
            "http://CDN.MyAnimeList.net/images/anime/4/19644l.jpg",
            "https://cdn.myanimelist.net/images/anime/4/19644l.jpg#poster",
            " //cdn.myanimelist.net/images/anime/4/19644l.jpg "
        )
        val canonicalKeys = rawVariants.map { CoverUrlUtils.normalizeCoverUrl(it) }
        assertTrue(canonicalKeys.all { it == "https://cdn.myanimelist.net/images/anime/4/19644l.jpg" })

        val networkHits = AtomicInteger(0)
        val pngBytes = createTestPngBytes(Color.GREEN, width = 120, height = 180)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                networkHits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(pngBytes.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        val loader = trackedLoader(client)
        val first = executePosterRequest(loader, buildPosterRequest(canonicalKeys[0]!!, width = 136, height = 204))
        assertTrue(first is SuccessResult)

        // Even with memory cache disabled and a different size request, normalized diskCacheKey hits disk cache
        val second = executePosterRequest(
            loader,
            buildPosterRequest(canonicalKeys[1]!!, width = 280, height = 420).newBuilder()
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()
        )
        assertTrue(second is SuccessResult)
        assertEquals(DataSource.DISK, (second as SuccessResult).dataSource)
        assertEquals(1, networkHits.get())
    }

    @Test
    fun unavailableImages_404AndPlaceholdersAreHandledWithoutCrashingOrSpammingNetwork(): Unit = runBlocking {
        database.animeDao().insertBatch(
            listOf(
                createAnimeEntity(9991, "Missing 404", 1, 7.0),
                createAnimeEntity(9992, "Empty Jikan", 2, 7.0),
                createAnimeEntity(9993, "Placeholder Gif", 3, 7.0)
            )
        )
        val connectivity = MutableConnectivityMonitor(initialOnline = true)
        val jikanHits = ConcurrentHashMap<Int, AtomicInteger>()

        val jikanClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                jikanHits.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                when (id) {
                    9991 -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1)
                        .code(404).message("Not Found")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                    9992 -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body("""{"data":{"mal_id":9992,"images":{}}}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(
                            """{"data":{"mal_id":9993,"images":{"jpg":{"image_url":"https://cdn.myanimelist.net/images/qm_50.gif"}}}}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            }
            .build()

        val repo = AnimeRepository(
            context = app,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = jikanClient),
            connectivityMonitor = connectivity
        )

        listOf(9991, 9992, 9993).forEach { repo.fetchCoverIfMissing(it) }
        // Even after reconnecting, non-transient 404 / empty-image cooldowns prevent immediate retry spam
        connectivity.setOnline(false)
        delay(50)
        connectivity.setOnline(true)
        delay(100)
        listOf(9991, 9992, 9993).forEach { repo.fetchCoverIfMissing(it) }

        assertEquals(1, jikanHits[9991]?.get())
        assertEquals(1, jikanHits[9992]?.get())
        assertEquals(1, jikanHits[9993]?.get())
        assertNull(database.animeDao().getAnimeById(9991)?.coverUrl)
        assertNull(database.animeDao().getAnimeById(9992)?.coverUrl)
        assertNull(database.animeDao().getAnimeById(9993)?.coverUrl)

        // Coil HTTP 404 image response yields ErrorResult cleanly
        val image404Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(404).message("Not Found")
                    .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        val loader = trackedLoader(image404Client)
        val imageResult = executePosterRequest(
            loader,
            buildPosterRequest("https://cdn.myanimelist.net/images/anime/9/missing.jpg")
        )
        assertTrue(imageResult is ErrorResult)
    }

    @Test
    fun transientNetworkFailures_recoverWhenConnectivityRestores(): Unit = runBlocking {
        database.animeDao().insertBatch(listOf(createAnimeEntity(5114, "Fullmetal Alchemist", 1, 9.1)))
        val connectivity = MutableConnectivityMonitor(initialOnline = true)
        val attemptCount = AtomicInteger(0)
        val expectedUrl = "https://cdn.myanimelist.net/images/anime/1208/94745l.jpg"

        val jikanClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (attemptCount.incrementAndGet() == 1) {
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1)
                        .code(503).message("Service Unavailable")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body("""{"data":{"mal_id":5114,"images":{"jpg":{"large_image_url":"$expectedUrl"}}}}"""
                            .toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val repo = AnimeRepository(
            context = app,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = jikanClient),
            connectivityMonitor = connectivity
        )

        repo.fetchCoverIfMissing(5114)
        assertNull(database.animeDao().getAnimeById(5114)?.coverUrl)

        // Bounce connectivity to simulate transient failure recovery -> clears transient cooldown
        connectivity.setOnline(false)
        delay(50)
        connectivity.setOnline(true)
        delay(50)
        repo.fetchCoverIfMissing(5114)

        assertEquals(expectedUrl, database.animeDao().getAnimeById(5114)?.coverUrl)
        assertEquals(expectedUrl, repo.coverUpdates.value[5114])

        // Coil transient 503 on image CDN also succeeds on retry and caches to disk
        val cdnAttempt = AtomicInteger(0)
        val pngBytes = createTestPngBytes(Color.RED, width = 60, height = 90)
        val cdnClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (cdnAttempt.incrementAndGet() == 1) {
                    Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(503).message("Temporary Failure")
                        .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(pngBytes.toResponseBody("image/png".toMediaType()))
                        .build()
                }
            }
            .build()

        val loader = trackedLoader(cdnClient)
        assertTrue(executePosterRequest(loader, buildPosterRequest(expectedUrl)) is ErrorResult)
        val retryResult = executePosterRequest(
            loader,
            buildPosterRequest(expectedUrl).newBuilder()
                .setParameter("retry_attempt", 1, memoryCacheKey = null)
                .build()
        )
        assertTrue(retryResult is SuccessResult)
        val snap = loader.diskCache?.openSnapshot(expectedUrl)
        assertNotNull(snap)
        snap?.close()
    }

    @Test
    fun repository_queuesMissingCoversOfflineAndResumesOnlineWithoutRedownloadingCached(): Unit = runBlocking {
        val preCachedUrl = "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
        val fetchedOnlineUrl = "https://cdn.myanimelist.net/images/anime/13/20l.jpg"
        database.animeDao().insertBatch(
            listOf(
                createAnimeEntity(1, "Cowboy Bebop", 1, 8.75, coverUrl = preCachedUrl),
                createAnimeEntity(20, "Naruto", 2, 7.99, coverUrl = null)
            )
        )

        val connectivity = MutableConnectivityMonitor(initialOnline = false)
        val fetchedIds = ConcurrentHashMap<Int, AtomicInteger>()
        val jikanClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                fetchedIds.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""{"data":{"mal_id":$id,"images":{"jpg":{"large_image_url":"$fetchedOnlineUrl"}}}}"""
                        .toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = AnimeRepository(
            context = app,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = jikanClient),
            connectivityMonitor = connectivity
        )

        // Request both while offline
        repo.fetchCoverIfMissing(1)
        repo.fetchCoverIfMissing(20)

        assertFalse(repo.isOnline.value)
        assertEquals(preCachedUrl, repo.coverUpdates.value[1])
        assertNull(repo.coverUpdates.value[20])
        assertEquals(0, fetchedIds.values.sumOf { it.get() })

        // Reconnect -> repository drains queued missing IDs (20) without touching cached ID (1)
        connectivity.setOnline(true)
        awaitState(repo.coverUpdates) { it[20] == fetchedOnlineUrl }

        assertEquals(0, fetchedIds[1]?.get() ?: 0)
        assertEquals(1, fetchedIds[20]?.get() ?: 0)
        assertEquals(fetchedOnlineUrl, database.animeDao().getAnimeById(20)?.coverUrl)
    }

    @Test
    fun allViewModels_keepCachedCoversOfflineAndUpdateProfileAndDetailsOnReconnect(): Unit = runBlocking {
        val urlA = "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
        val urlB = "https://cdn.myanimelist.net/images/anime/4/9253l.jpg"
        database.animeDao().insertBatch(
            listOf(
                createAnimeEntity(1, "Cowboy Bebop", 1, 8.75, coverUrl = urlA),
                createAnimeEntity(9253, "Steins;Gate", 2, 9.07, coverUrl = null)
            )
        )
        preferencesManager.saveOnboardingPreferences(setOf("Action", "Sci-Fi"), setOf("Space"))
        val connectivity = MutableConnectivityMonitor(initialOnline = false)
        val jikanClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                val img = if (id == 1) urlA else urlB
                Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body("""{"data":{"mal_id":$id,"images":{"jpg":{"large_image_url":"$img"}}}}"""
                        .toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = AnimeRepository(
            context = app,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = jikanClient),
            connectivityMonitor = connectivity
        )
        repo.setWatchStatus(1, WatchStatus.WATCHED)
        repo.toggleFavourite(1)
        repo.setWatchStatus(9253, WatchStatus.PLANNED)
        repo.toggleFavourite(9253)

        val homeVm = HomeViewModel(repo)
        val discoverVm = DiscoverViewModel(repo)
        val watchlistVm = WatchlistViewModel(repo)
        val profileVm = ProfileViewModel(repo)
        val detailsVm = DetailsViewModel(9253, repo)

        val profileOffline = awaitState(profileVm.uiState) { it.favouriteAnime.size == 2 }
        assertEquals(urlA, profileOffline.favouriteAnime.first { it.anime.animeId == 1 }.anime.coverUrl)
        assertNull(profileOffline.favouriteAnime.first { it.anime.animeId == 9253 }.anime.coverUrl)

        val discoverOffline = awaitState(discoverVm.uiState) { !it.isLoading && it.results.size == 2 }
        assertEquals(urlA, discoverOffline.results.first { it.animeId == 1 }.coverUrl)

        awaitState(watchlistVm.uiState) { it.allItems.size == 2 }
        awaitState(homeVm.uiState) { it.popular.size == 2 }
        awaitState(detailsVm.uiState) { it.anime?.animeId == 9253 }

        // Restore connectivity -> pending Details highPriority fetch (9253) completes and propagates everywhere
        connectivity.setOnline(true)
        awaitState(detailsVm.uiState) { it.anime?.coverUrl == urlB }
        awaitState(profileVm.uiState) { state ->
            state.favouriteAnime.firstOrNull { it.anime.animeId == 9253 }?.anime?.coverUrl == urlB
        }
        awaitState(watchlistVm.uiState) { state ->
            state.allItems.firstOrNull { it.anime.animeId == 9253 }?.anime?.coverUrl == urlB
        }
    }

    @Test
    fun diskCacheEvictionAndClear_neverTouchCatalogWatchlistOrPreferences(): Unit = runBlocking {
        val dbUrl1 = "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
        val dbUrl2 = "https://cdn.myanimelist.net/images/anime/1208/5114l.jpg"
        database.animeDao().insertBatch(
            listOf(
                createAnimeEntity(1, "Cowboy Bebop", 1, 8.75, coverUrl = dbUrl1),
                createAnimeEntity(5114, "Fullmetal Alchemist", 2, 9.10, coverUrl = dbUrl2)
            )
        )
        preferencesManager.saveOnboardingPreferences(setOf("Action"), setOf("Space"))

        val repo = AnimeRepository(
            context = app,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false)
        )
        repo.setWatchStatus(1, WatchStatus.WATCHED)
        repo.toggleFavourite(1)
        repo.setUserRating(1, 9)

        val pngBytes = createTestPngBytes(Color.CYAN, width = 120, height = 180)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(pngBytes.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

        // Use a tiny 2 KB disk cache so the second poster evicts the first via LRU, then clear explicitly
        val loader = trackedLoader(client, diskCacheMaxBytes = 2 * 1024L)
        assertTrue(executePosterRequest(loader, buildPosterRequest(dbUrl1)) is SuccessResult)
        assertTrue(executePosterRequest(loader, buildPosterRequest(dbUrl2)) is SuccessResult)
        loader.diskCache?.clear()
        assertNull(loader.diskCache?.openSnapshot(dbUrl1))
        assertNull(loader.diskCache?.openSnapshot(dbUrl2))

        // Verify Room catalog, coverUrl columns, watchlist, and DataStore preferences are untouched
        assertEquals(2, database.animeDao().getAnimeCount())
        assertEquals(dbUrl1, database.animeDao().getAnimeById(1)?.coverUrl)
        assertEquals(dbUrl2, database.animeDao().getAnimeById(5114)?.coverUrl)
        val watchlist = database.watchlistDao().getAllEntriesSnapshot()
        assertEquals(1, watchlist.size)
        assertEquals(WatchStatus.WATCHED.name, watchlist.first().status)
        assertTrue(watchlist.first().isFavourite)
        assertEquals(9, watchlist.first().userRating)
        val prefs = preferencesManager.preferencesFlow.first()
        assertEquals(listOf("Action"), prefs.preferredGenres)
        assertEquals(listOf("Space"), prefs.preferredThemes)
    }

    private suspend fun executePosterRequest(
        loader: ImageLoader,
        request: ImageRequest
    ): ImageResult = coroutineScope {
        val deferred = async(Dispatchers.IO) {
            loader.execute(request)
        }
        val deadline = System.currentTimeMillis() + 10_000L
        while (!deferred.isCompleted && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(15)
        }
        assertTrue("Timed out executing Coil request ${request.data}", deferred.isCompleted)
        deferred.await()
    }

    private fun trackedLoader(
        client: OkHttpClient,
        diskCacheMaxBytes: Long = AniMendApplication.DISK_CACHE_MAX_BYTES
    ): ImageLoader {
        return app.buildImageLoader(
            httpClient = client,
            diskCacheMaxBytes = diskCacheMaxBytes,
            diskCacheDirName = testCacheDirName
        ).also { activeLoaders.add(it) }
    }

    private fun buildPosterRequest(url: String, width: Int = 136, height: Int = 204): ImageRequest {
        return ImageRequest.Builder(app)
            .data(url)
            .diskCacheKey(url)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .size(width, height)
            .scale(Scale.FILL)
            .build()
    }

    private fun createTestPngBytes(color: Int, width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private suspend fun <T> kotlinx.coroutines.CoroutineScope.awaitState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 8000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            stateFlow.collect {}
        }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
                val current = stateFlow.value
                if (predicate(current)) {
                    return current
                }
                delay(50)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            val finalValue = stateFlow.value
            assertTrue("Timed out awaiting StateFlow condition; last value=$finalValue", predicate(finalValue))
            return finalValue
        } finally {
            collectorJob.cancel()
        }
    }

    private fun createAnimeEntity(
        id: Int,
        title: String,
        popularity: Int,
        score: Double,
        coverUrl: String? = null
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Editorial catalog dossier.",
        type = "TV",
        source = "Original",
        episodes = 26,
        status = "Finished Airing",
        duration = "24 min",
        rating = "PG-13",
        year = 1998,
        season = "Spring",
        score = score,
        scoredBy = 100000,
        members = 200000,
        favorites = 10000,
        rank = popularity,
        popularity = popularity,
        genresCsv = "Action|Sci-Fi",
        themesCsv = "Space",
        demographicsCsv = "",
        studiosCsv = "Sunrise",
        genresToken = "|Action|Sci-Fi|",
        themesToken = "|Space|",
        demographicsToken = "",
        studiosToken = "|Sunrise|",
        coverUrl = coverUrl
    )
}
