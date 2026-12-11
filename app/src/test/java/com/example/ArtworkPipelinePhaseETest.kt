package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.ArtworkBatchService
import com.example.data.remote.CoverUrlUtils
import com.example.data.remote.JikanAnimeData
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.JikanImageUrls
import com.example.data.remote.JikanImages
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ArtworkPipelinePhaseETest {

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
        val prefsFile = tempFolder.newFile("artwork_phase_e.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        preferencesManager = UserPreferencesManager(dataStore)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun stoneOceanPart2_51367_resolvesViaBatchAndExposesMultipleCandidates() = runBlocking {
        database.animeDao().insertBatch(
            listOf(
                sampleEntity(
                    id = 51367,
                    title = "JoJo no Kimyou na Bouken Part 6: Stone Ocean Part 2",
                    popularity = 410
                )
            )
        )
        val batchService = object : ArtworkBatchService {
            override suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String> {
                return if (51367 in malIds) {
                    mapOf(51367 to "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx146722-hiZU7M33fBhn.jpg")
                } else {
                    emptyMap()
                }
            }
        }
        val jikan = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse {
                throw SocketTimeoutException("Simulated Jikan timeout for $animeId")
            }
        }
        val repo = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = jikan,
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true),
            artworkBatchService = batchService
        )

        repo.fetchCoverIfMissing(51367, highPriority = true)

        val expected = "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx146722-hiZU7M33fBhn.jpg"
        assertEquals(expected, database.animeDao().getAnimeById(51367)?.coverUrl)
        assertEquals(expected, repo.coverUpdates.value[51367])

        val candidates = CoverUrlUtils.selectCoverCandidates(
            JikanAnimeResponse(
                data = JikanAnimeData(
                    malId = 51367,
                    images = JikanImages(
                        jpg = JikanImageUrls(
                            imageUrl = "https://cdn.myanimelist.net/images/anime/100/51367.jpg",
                            largeImageUrl = "https://cdn.myanimelist.net/images/anime/100/51367l.jpg"
                        ),
                        webp = JikanImageUrls(
                            imageUrl = "https://cdn.myanimelist.net/images/anime/100/51367.webp",
                            largeImageUrl = "https://cdn.myanimelist.net/images/anime/100/51367l.webp"
                        )
                    )
                )
            )
        )
        assertEquals(4, candidates.size)
        assertEquals("https://cdn.myanimelist.net/images/anime/100/51367l.jpg", candidates[0])
        assertEquals("https://cdn.myanimelist.net/images/anime/100/51367l.webp", candidates[2])
    }

    @Test
    fun jikanFallback_isolatesPerItemTimeoutAndContinuesBatch() = runBlocking {
        val ids = listOf(51367, 51368)
        database.animeDao().insertBatch(
            ids.mapIndexed { idx, id -> sampleEntity(id = id, title = "Show $id", popularity = idx + 1) }
        )

        val emptyBatch = object : ArtworkBatchService {
            override suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String> = emptyMap()
        }
        val jikan = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse {
                if (animeId == 51367) {
                    throw IOException("Simulated timeout on first Jikan item")
                }
                return JikanAnimeResponse(
                    data = JikanAnimeData(
                        malId = animeId,
                        images = JikanImages(
                            jpg = JikanImageUrls(
                                imageUrl = "https://cdn.myanimelist.net/images/anime/9/$animeId.jpg",
                                largeImageUrl = "https://cdn.myanimelist.net/images/anime/9/${animeId}l.jpg"
                            ),
                            webp = null
                        )
                    )
                )
            }
        }

        val repo = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = jikan,
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true),
            artworkBatchService = emptyBatch
        )

        ids.map { id -> async { repo.fetchCoverIfMissing(id) } }.awaitAll()

        assertEquals(
            "https://cdn.myanimelist.net/images/anime/9/51368l.jpg",
            database.animeDao().getAnimeById(51368)?.coverUrl
        )
        assertEquals(
            "https://cdn.myanimelist.net/images/anime/9/51368l.jpg",
            repo.coverUpdates.value[51368]
        )
    }

    @Test
    fun onlineSemaphoreSaturation_drainsQueuedRequestsWithoutOfflineToggle() = runBlocking {
        val ids = (1..18).map { 70_000 + it }
        database.animeDao().insertBatch(
            ids.mapIndexed { idx, id -> sampleEntity(id = id, title = "Queued $id", popularity = idx + 1) }
        )

        val slowBatch = object : ArtworkBatchService {
            override suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String> {
                delay(40)
                return malIds.associateWith { id ->
                    "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/bx$id.jpg"
                }
            }
        }
        val jikan = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
        }

        val repo = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = jikan,
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true),
            artworkBatchService = slowBatch
        )

        // Fire all 18 simultaneously at default priority so >6 saturate the semaphore while online
        ids.map { id -> async { repo.fetchCoverIfMissing(id, highPriority = false) } }.awaitAll()

        // Wait up to 4s for bounded drainPendingCoversWhileOnline coroutine to finish remaining IDs
        val deadline = System.currentTimeMillis() + 4_000L
        while (repo.coverUpdates.value.size < ids.size && System.currentTimeMillis() < deadline) {
            delay(40)
        }

        assertEquals(ids.size, repo.coverUpdates.value.size)
        ids.forEach { id ->
            assertNotNull("Expected cover for $id", database.animeDao().getAnimeById(id)?.coverUrl)
        }
    }

    @Test
    fun reportCoverLoadFailed_recoversAlternateOnPermanent404_andPreservesCacheOfflineOrTransient() = runBlocking {
        val brokenJpg = "https://cdn.myanimelist.net/images/anime/10/999l.jpg"
        val workingWebp = "https://cdn.myanimelist.net/images/anime/10/999l.webp"
        database.animeDao().insertBatch(
            listOf(sampleEntity(id = 51367, title = "Stone Ocean Part 2", popularity = 1, coverUrl = brokenJpg))
        )

        val connectivity = MutableConnectivityMonitor(initialOnline = true)
        val jikanCalls = AtomicInteger(0)
        val jikan = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse {
                jikanCalls.incrementAndGet()
                return JikanAnimeResponse(
                    data = JikanAnimeData(
                        malId = animeId,
                        images = JikanImages(
                            jpg = JikanImageUrls(imageUrl = brokenJpg, largeImageUrl = brokenJpg),
                            webp = JikanImageUrls(imageUrl = workingWebp, largeImageUrl = workingWebp)
                        )
                    )
                )
            }
        }

        val repo = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = preferencesManager,
            jikanApiService = jikan,
            connectivityMonitor = connectivity,
            artworkBatchService = null
        )

        // Transient error must NOT overwrite valid cached cover or hit network
        repo.reportCoverLoadFailed(51367, brokenJpg, isPermanentHttpOrDecodeFailure = false)
        assertEquals(0, jikanCalls.get())
        assertEquals(brokenJpg, database.animeDao().getAnimeById(51367)?.coverUrl)

        // Offline must NOT overwrite valid cached cover or hit network
        connectivity.setOnline(false)
        repo.reportCoverLoadFailed(51367, brokenJpg, isPermanentHttpOrDecodeFailure = true)
        assertEquals(0, jikanCalls.get())
        assertEquals(brokenJpg, database.animeDao().getAnimeById(51367)?.coverUrl)

        // Permanent 404 while online must try recovery once and switch to alternate WebP URL
        connectivity.setOnline(true)
        repo.reportCoverLoadFailed(51367, brokenJpg, isPermanentHttpOrDecodeFailure = true)
        assertEquals(1, jikanCalls.get())
        assertEquals(workingWebp, database.animeDao().getAnimeById(51367)?.coverUrl)
        assertEquals(workingWebp, repo.coverUpdates.value[51367])

        // Re-reporting the same confirmed-dead URL must be deduped without hitting Jikan again
        repo.reportCoverLoadFailed(51367, brokenJpg, isPermanentHttpOrDecodeFailure = true)
        assertEquals(1, jikanCalls.get())
        assertTrue(repo.coverUpdates.value[51367] == workingWebp)
    }

    private fun sampleEntity(
        id: Int,
        title: String,
        popularity: Int,
        coverUrl: String? = null
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Synopsis",
        type = "ONA",
        source = "Manga",
        episodes = 12,
        status = "Finished Airing",
        duration = "24 min",
        rating = "R - 17+",
        year = 2022,
        season = "Fall",
        score = 8.4,
        scoredBy = 50_000,
        members = 150_000,
        favorites = 1_500,
        rank = popularity,
        popularity = popularity,
        genresCsv = "Action",
        themesCsv = "",
        demographicsCsv = "Shounen",
        studiosCsv = "David Production",
        genresToken = "|Action|",
        themesToken = "",
        demographicsToken = "|Shounen|",
        studiosToken = "|David Production|",
        coverUrl = coverUrl
    )
}
