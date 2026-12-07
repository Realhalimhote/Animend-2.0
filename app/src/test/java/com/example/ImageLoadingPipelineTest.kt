package com.example

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoaderFactory
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.AniListArtworkService
import com.example.data.remote.ArtworkBatchService
import com.example.data.remote.CoverUrlUtils
import com.example.data.remote.JikanAnimeData
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.JikanImageUrls
import com.example.data.remote.JikanImages
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.WatchlistViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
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
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImageLoadingPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: AniMendDatabase
    private lateinit var preferencesManager: UserPreferencesManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefsFile = tempFolder.newFile("test_prefs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        preferencesManager = UserPreferencesManager(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun coverUrlUtils_normalizesHttpsAndFiltersMalPlaceholders() {
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/4/19644l.jpg",
            CoverUrlUtils.normalizeCoverUrl("http://cdn.myanimelist.net/images/anime/4/19644l.jpg")
        )
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/1223/96541l.jpg",
            CoverUrlUtils.normalizeCoverUrl("  //cdn.myanimelist.net/images/anime/1223/96541l.jpg  ")
        )
        assertNull(CoverUrlUtils.normalizeCoverUrl("https://cdn.myanimelist.net/images/qm_50.gif"))
        assertNull(CoverUrlUtils.normalizeCoverUrl("   "))

        val fallbackSelection = CoverUrlUtils.selectBestCoverUrl(
            JikanAnimeResponse(
                data = JikanAnimeData(
                    malId = 1,
                    images = JikanImages(
                        jpg = JikanImageUrls(
                            imageUrl = "https://cdn.myanimelist.net/images/qm_50.gif",
                            smallImageUrl = null,
                            largeImageUrl = null
                        ),
                        webp = JikanImageUrls(
                            imageUrl = "http://cdn.myanimelist.net/images/anime/4/19644.webp",
                            smallImageUrl = null,
                            largeImageUrl = "http://cdn.myanimelist.net/images/anime/4/19644l.webp"
                        )
                    )
                )
            )
        )
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/4/19644l.webp",
            fallbackSelection
        )
    }

    @Test
    fun jikanService_deserializesKnownAnimeTitlesAndSendsHeaders() = runBlocking {
        val samplePayloads = mapOf(
            1 to "https://cdn.myanimelist.net/images/anime/4/19644l.jpg",
            5114 to "https://cdn.myanimelist.net/images/anime/1208/94745l.jpg",
            9253 to "https://cdn.myanimelist.net/images/anime/1935/127974l.jpg",
            20 to "https://cdn.myanimelist.net/images/anime/13/17405l.jpg",
            16498 to "https://cdn.myanimelist.net/images/anime/10/47347l.jpg"
        )
        val capturedUserAgents = mutableListOf<String?>()
        val capturedAccepts = mutableListOf<String?>()

        val client = JikanApiService.defaultOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUserAgents.add(req.header("User-Agent"))
                capturedAccepts.add(req.header("Accept"))
                val id = req.url.pathSegments.last().toInt()
                val imgUrl = samplePayloads.getValue(id)
                val json = """
                    {
                      "data": {
                        "mal_id": $id,
                        "images": {
                          "jpg": {
                            "image_url": "$imgUrl",
                            "small_image_url": "$imgUrl",
                            "large_image_url": "$imgUrl"
                          },
                          "webp": {
                            "image_url": "$imgUrl",
                            "small_image_url": "$imgUrl",
                            "large_image_url": "$imgUrl"
                          }
                        }
                      }
                    }
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val service = JikanApiService.create(client = client)
        for ((id, expectedUrl) in samplePayloads) {
            val res = service.getAnimeById(id)
            assertEquals(expectedUrl, CoverUrlUtils.selectBestCoverUrl(res))
        }
        assertTrue(capturedUserAgents.all { !it.isNullOrBlank() && it.contains("AniMend") })
        assertTrue(capturedAccepts.all { it == "application/json" })
    }

    @Test
    fun repository_fetchesMoreThanSixConcurrentVisibleItemsAndHandles429Retry() = runBlocking {
        val ids = listOf(1, 5114, 9253, 20, 16498, 1535, 11061, 30276, 32281, 38000, 40748, 52991)
        val entities = ids.mapIndexed { idx, id ->
            createAnimeEntity(
                id = id,
                title = "Anime $id",
                popularity = idx + 1,
                score = 9.0 - (idx * 0.05)
            )
        }
        database.animeDao().insertBatch(entities)

        val callCounts = ConcurrentHashMap<Int, AtomicInteger>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                val attempt = callCounts.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                // Simulate HTTP 429 on first attempt for Steins;Gate (9253)
                if (id == 9253 && attempt == 1) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .header("Retry-After", "1")
                        .message("Too Many Requests")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    val imgUrl = "https://cdn.myanimelist.net/images/anime/1/${id}l.jpg"
                    val json = """
                        {"data":{"mal_id":$id,"images":{"jpg":{"large_image_url":"$imgUrl","image_url":"$imgUrl"}}}}
                    """.trimIndent()
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(json.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val repository = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = client),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true)
        )

        // Previously Semaphore(6).tryAcquire() silently dropped requests 7..12!
        ids.map { id ->
            async { repository.fetchCoverIfMissing(id) }
        }.awaitAll()

        val updates = repository.coverUpdates.value
        assertEquals(ids.size, updates.size)
        for (id in ids) {
            val expected = "https://cdn.myanimelist.net/images/anime/1/${id}l.jpg"
            assertEquals(expected, updates[id])
            assertEquals(expected, database.animeDao().getAnimeById(id)?.coverUrl)
        }
        assertEquals(2, callCounts[9253]?.get())
    }

    @Test
    fun viewModels_propagateCoverUpdatesToHomeDiscoverDetailsAndWatchlist() = runBlocking {
        database.animeDao().insertBatch(
            listOf(
                createAnimeEntity(1, "Cowboy Bebop", popularity = 1, score = 8.75),
                createAnimeEntity(400, "Outlaw Star", popularity = 2, score = 7.84)
            )
        )
        preferencesManager.saveOnboardingPreferences(setOf("Action"), setOf("Space"))
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                val imgUrl = "https://cdn.myanimelist.net/images/anime/4/${id}l.jpg"
                val json = """{"data":{"mal_id":$id,"images":{"jpg":{"large_image_url":"$imgUrl"}}}}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repository = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = client),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true)
        )

        val homeVm = HomeViewModel(repository)
        val homeLoaded = awaitState(homeVm.uiState) { it.featured != null && it.popular.isNotEmpty() }
        assertEquals(1, homeLoaded.featured?.animeId)
        assertNull(homeLoaded.featured?.coverUrl)
        assertFalse(homeLoaded.recommended.any { it.animeId == 1 })

        val discoverVm = DiscoverViewModel(repository)
        val discoverLoaded = awaitState(discoverVm.uiState) { !it.isLoading && it.results.size == 2 }
        assertNull(discoverLoaded.results.first { it.animeId == 1 }.coverUrl)

        val detailsVm = DetailsViewModel(1, repository)
        val detailsUpdated = awaitState(detailsVm.uiState) {
            it.anime?.coverUrl == "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
        }
        assertEquals("https://cdn.myanimelist.net/images/anime/4/1l.jpg", detailsUpdated.anime?.coverUrl)

        val homeUpdated = awaitState(homeVm.uiState) {
            it.featured?.coverUrl == "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
        }
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/4/1l.jpg",
            homeUpdated.featured?.coverUrl
        )

        repository.fetchCoverIfMissing(400)
        val discoverUpdated = awaitState(discoverVm.uiState) { state ->
            state.results.all { !it.coverUrl.isNullOrBlank() }
        }
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/4/400l.jpg",
            discoverUpdated.results.first { it.animeId == 400 }.coverUrl
        )

        repository.setWatchStatus(1, WatchStatus.WATCHING)
        val watchlistVm = WatchlistViewModel(repository)
        val watchlistState = awaitState(watchlistVm.uiState) { it.allItems.isNotEmpty() }
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/4/1l.jpg",
            watchlistState.allItems.first().anime.coverUrl
        )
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

    @Test
    fun application_configuresCoilImageLoaderFactoryWithCacheAndImageHeaders() {
        val app = context.applicationContext as AniMendApplication
        assertTrue(app is ImageLoaderFactory)
        val loader = (app as ImageLoaderFactory).newImageLoader()
        assertNotNull(loader.memoryCache)
        assertNotNull(loader.diskCache)

        var capturedRequest: Request? = null
        val inspectClient = app.defaultImageHttpClient().newBuilder()
            .addInterceptor { chain ->
                capturedRequest = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(0).toResponseBody("image/webp".toMediaType()))
                    .build()
            }
            .build()

        inspectClient.newCall(
            Request.Builder().url("https://cdn.myanimelist.net/images/anime/4/19644l.jpg").build()
        ).execute().close()

        val req = capturedRequest
        assertNotNull(req)
        val accept = req?.header("Accept").orEmpty()
        val userAgent = req?.header("User-Agent").orEmpty()
        assertFalse("Must not advertise image/avif on Android 11+", accept.contains("image/avif", ignoreCase = true))
        assertTrue(accept.contains("image/webp"))
        assertTrue(accept.contains("image/jpeg"))
        assertTrue(userAgent.startsWith("AniMend/"))
        assertFalse("Must not spoof desktop Chrome User-Agent", userAgent.contains("Chrome/"))
        assertNull("Must not send spoofed MAL Referer header", req?.header("Referer"))
    }

    @Test
    fun aniListArtworkService_deserializesNormalizesAndRespectsSizePriority() = runBlocking {
        var capturedUserAgent: String? = null
        var capturedAccept: String? = null

        val client = AniListArtworkService.defaultOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUserAgent = req.header("User-Agent")
                capturedAccept = req.header("Accept")
                val json = """
                    {
                      "data": {
                        "Page": {
                          "media": [
                            {
                              "idMal": 1,
                              "coverImage": {
                                "extraLarge": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx1-xl.png",
                                "large": "http://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx1-lg.png",
                                "medium": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/small/bx1-md.png"
                              }
                            },
                            {
                              "idMal": 5114,
                              "coverImage": {
                                "extraLarge": "//s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx5114-xl.jpg",
                                "large": null,
                                "medium": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/small/bx5114-md.jpg"
                              }
                            },
                            {
                              "idMal": 9993,
                              "coverImage": {
                                "large": "https://cdn.myanimelist.net/images/qm_50.gif",
                                "medium": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/small/bx9993-md.jpg"
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val service = AniListArtworkService.create(client = client)
        val result = service.fetchCoversByMalIds(listOf(1, 5114, 9993))

        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx1-lg.png",
            result[1]
        )
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/bx5114-xl.jpg",
            result[5114]
        )
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/small/bx9993-md.jpg",
            result[9993]
        )
        assertTrue(capturedUserAgent.orEmpty().startsWith("AniMend/"))
        assertEquals("application/json", capturedAccept)
    }

    @Test
    fun repository_batchesCoverLookupsAndFallsBackToJikanForMissingOrFailedBatches() = runBlocking {
        val ids = listOf(1, 5114, 9253, 20)
        database.animeDao().insertBatch(
            ids.mapIndexed { index, id ->
                createAnimeEntity(id = id, title = "Anime $id", popularity = index + 1, score = 9.0)
            }
        )

        val jikanCalls = CopyOnWriteArrayList<Int>()
        val failBatch = AtomicBoolean(false)
        val batchCallCount = AtomicInteger(0)

        val jikanClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val id = req.url.pathSegments.last().toInt()
                jikanCalls.add(id)
                val imgUrl = "https://cdn.myanimelist.net/images/anime/7/${id}l.jpg"
                val json = """{"data":{"mal_id":$id,"images":{"jpg":{"large_image_url":"$imgUrl"}}}}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val batchService = object : ArtworkBatchService {
            override suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String> {
                batchCallCount.incrementAndGet()
                if (failBatch.get()) {
                    throw IllegalStateException("Batch upstream timeout")
                }
                // Intentionally omit 9253 so repository must fall back to Jikan only for 9253
                return malIds
                    .filter { it != 9253 }
                    .associateWith { id -> "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx$id.jpg" }
            }
        }

        val repo = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = JikanApiService.create(client = jikanClient),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true),
            artworkBatchService = batchService
        )

        ids.map { id ->
            async { repo.fetchCoverIfMissing(id) }
        }.awaitAll()

        assertTrue("Expected concurrent calls to coalesce into fewer batch requests", batchCallCount.get() <= 2)
        assertEquals(listOf(9253), jikanCalls.toList())
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx1.jpg",
            database.animeDao().getAnimeById(1)?.coverUrl
        )
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx5114.jpg",
            database.animeDao().getAnimeById(5114)?.coverUrl
        )
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/7/9253l.jpg",
            database.animeDao().getAnimeById(9253)?.coverUrl
        )
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx20.jpg",
            database.animeDao().getAnimeById(20)?.coverUrl
        )

        // Now verify full fallback to Jikan when batch service throws
        val extraId = 16498
        database.animeDao().insertBatch(
            listOf(createAnimeEntity(id = extraId, title = "Attack on Titan", popularity = 5, score = 8.9))
        )
        failBatch.set(true)
        repo.fetchCoverIfMissing(extraId, highPriority = true)

        assertTrue(jikanCalls.contains(extraId))
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/7/${extraId}l.jpg",
            database.animeDao().getAnimeById(extraId)?.coverUrl
        )
    }

    private fun createAnimeEntity(
        id: Int,
        title: String,
        popularity: Int,
        score: Double
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Space bounty hunters explore distant galaxies.",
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
        coverUrl = null
    )
}
