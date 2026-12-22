package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.AnimePatchRecord
import com.example.data.catalog.CatalogDeltaApplier
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaCounts
import com.example.data.catalog.CatalogDeltaManifest
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.remote.CatalogPackageDownloadResult
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateCoordinator
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.GitHubCatalogReleaseClient
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteDeltaPackageDescriptor
import com.example.data.catalog.remote.StreamingCatalogDownloader
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.query.TitleSearchNormalizer
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.FilterCriteria
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.DiscoverUiState
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class PartKAndMBehaviorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AniMendDatabase
    private lateinit var prefsScope: CoroutineScope
    private lateinit var prefsManager: UserPreferencesManager
    private lateinit var updatesDir: File
    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefsScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefsFile = File(context.cacheDir, "part_km_${System.nanoTime()}.preferences_pb")
        prefsManager = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = prefsScope, produceFile = { prefsFile })
        )
        updatesDir = File(context.cacheDir, "part_km_updates_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        db.close()
        prefsScope.cancel()
        updatesDir.deleteRecursively()
    }

    private inline fun <reified T : ViewModel> managedViewModel(
        key: String,
        crossinline creator: () -> T
    ): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    private fun entity(
        id: Int,
        title: String,
        year: Int?,
        season: String? = null,
        status: String? = "Finished Airing",
        popularity: Int = id,
        genres: List<String> = listOf("Action"),
        rating: String? = "PG-13"
    ) = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Synopsis",
        type = "TV",
        source = "Original",
        episodes = 12,
        status = status,
        duration = "24 min",
        rating = rating,
        year = year,
        season = season,
        score = null,
        scoredBy = null,
        members = null,
        favorites = null,
        rank = null,
        popularity = popularity,
        genresCsv = genres.joinToString("|"),
        themesCsv = "",
        demographicsCsv = "",
        studiosCsv = "",
        genresToken = genres.joinToString("|", prefix = "|", postfix = "|") { it.lowercase() },
        themesToken = "",
        demographicsToken = "",
        studiosToken = "",
        coverUrl = null,
        searchNormalized = TitleSearchNormalizer.buildSearchNormalized(title, title, null)
    )

    @Test
    fun recentReleasesExcludesNotYetAiredNullYearAndFutureSeasonUsingInjectableClock(): Unit = runBlocking {
        // Spring 2026 (May 2026): Winter & Spring 2026 allowed; Summer & Fall 2026 excluded.
        val fixedClock = Clock.fixed(Instant.parse("2026-05-15T12:00:00Z"), ZoneOffset.UTC)
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefsManager,
            clock = fixedClock
        )
        db.animeDao().insertBatchRaw(
            listOf(
                entity(1, "Past Year", year = 2025, season = "Fall"),
                entity(2, "Winter 2026", year = 2026, season = "Winter"),
                entity(3, "Spring 2026", year = 2026, season = "Spring"),
                entity(4, "Summer 2026 Future", year = 2026, season = "Summer"),
                entity(5, "Fall 2026 Future", year = 2026, season = "Fall"),
                entity(6, "Not Yet Aired", year = 2026, season = "Spring", status = "Not yet aired"),
                entity(7, "Null Year", year = null, season = null),
                entity(8, "Next Year 2027", year = 2027, season = "Winter"),
                entity(9, "Adult Spring 2026", year = 2026, season = "Spring", genres = listOf("Hentai"), rating = "Rx - Hentai")
            )
        )

        val recentIds = repo.observeRecentAnime(limit = 20, includeExplicit = false).first().map { it.animeId }
        assertTrue(1 in recentIds)
        assertTrue(2 in recentIds)
        assertTrue(3 in recentIds)
        assertFalse("Summer 2026 is future relative to May 2026", 4 in recentIds)
        assertFalse("Fall 2026 is future relative to May 2026", 5 in recentIds)
        assertFalse("Not yet aired must be excluded", 6 in recentIds)
        assertFalse("Null year must be excluded", 7 in recentIds)
        assertFalse("Future year must be excluded", 8 in recentIds)
        assertFalse("Explicit filter must still hide Rx titles", 9 in recentIds)
    }

    @Test
    fun discoverSeasonFilterMatchesRequestedSeasonAndCountsAsActiveFilter(): Unit = runBlocking {
        val repo = AnimeRepository(context = context, database = db, preferencesManager = prefsManager)
        db.animeDao().insertBatchRaw(
            listOf(
                entity(1, "Winter Show", year = 2025, season = "Winter"),
                entity(2, "Summer Show", year = 2025, season = "Summer"),
                entity(3, "Fall Show", year = 2025, season = "Fall")
            )
        )
        val criteria = FilterCriteria(season = "Summer")
        assertEquals(1, criteria.activeFilterCount)
        val results = repo.discoverAnimePaged(criteria = criteria, page = 0, pageSize = 20)
        assertEquals(listOf(2), results.map { it.animeId })
    }

    @Test
    fun discoverScreenLabelsDuplicateTitlesWithYear(): Unit = runBlocking {
        val repo = AnimeRepository(context = context, database = db, preferencesManager = prefsManager)
        db.animeDao().insertBatchRaw(
            listOf(
                entity(1, "Shared Title", year = 1998),
                entity(2, "Shared Title", year = 2024),
                entity(3, "Unique Title", year = 2022)
            )
        )
        val items = repo.discoverAnimePaged(FilterCriteria(), page = 0, pageSize = 20)
        composeRule.setContent {
            AniMendTheme {
                DiscoverScreen(
                    uiState = DiscoverUiState(results = items, isLoading = false, hasMore = false),
                    onQueryChange = {},
                    onToggleGenre = {},
                    onToggleTheme = {},
                    onToggleDemographic = {},
                    onSelectStudio = {},
                    onSelectType = {},
                    onSelectYear = {},
                    onSelectSeason = {},
                    onSelectSort = {},
                    onClearFilters = {},
                    onResetEverything = {},
                    onLoadNextPage = {},
                    onAnimeClick = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Shared Title (1998)").assertIsDisplayed()
        composeRule.onNodeWithText("Shared Title (2024)").assertIsDisplayed()
        composeRule.onNodeWithText("Unique Title").assertIsDisplayed()
    }

    @Test
    fun appliedCatalogPackagesPrunesOldestReceiptsToAtMost20(): Unit = runBlocking {
        val dao = db.catalogSyncDao()
        for (i in 1..25) {
            dao.insertAppliedPackage(
                AppliedCatalogPackageEntity(
                    packageId = "pkg-$i",
                    packageVersion = 1,
                    requiredBaseCatalogVersion = i,
                    targetCatalogVersion = i + 1,
                    payloadSha256 = "sha-$i",
                    appliedAtMs = 1000L + i
                )
            )
            dao.pruneAppliedPackages(CatalogDeltaApplier.MAX_APPLIED_RECEIPTS)
        }
        val remaining = dao.getAppliedPackages()
        assertEquals(20, remaining.size)
        assertEquals("pkg-6", remaining.first().packageId)
        assertEquals("pkg-25", remaining.last().packageId)
    }

    @Test
    fun coordinatorDeletesDownloadedFilesAndInvokesBaseSnapshotFallbackOnRejectedDelta(): Unit = runBlocking {
        prefsManager.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        db.catalogSyncDao().upsertSyncState(
            CatalogSyncStateEntity(
                id = CatalogSyncStateEntity.SINGLETON_ID,
                baseCatalogVersion = 1,
                currentCatalogVersion = 1,
                baselineInitialized = true,
                lastPatchId = null,
                baselineInitializedAtMs = 1000L,
                lastUpdatedAtMs = 1000L
            )
        )

        val deltaFile = File(updatesDir, "bad_v1_seq2.delta.json")
        val strayTmp = File(updatesDir, "leftover.delta.tmp")
        val straySnap = File(updatesDir, "old.snapshot.json")
        deltaFile.writeText("{invalid json")
        strayTmp.writeText("tmp")
        straySnap.writeText("{}")

        val config = CatalogReleaseConfig(allowLoopbackHttpForTesting = true)
        val httpClient = OkHttpClient()
        val onlineMonitor = MutableConnectivityMonitor(true)
        var fallbackCalls = 0
        val applier = CatalogDeltaApplier(db, prefsManager, appVersionCode = 10)
        val coordinator = CatalogUpdateCoordinator(
            catalogSyncDao = db.catalogSyncDao(),
            preferencesManager = prefsManager,
            releaseClient = GitHubCatalogReleaseClient(config, httpClient, onlineMonitor),
            downloader = StreamingCatalogDownloader(updatesDir, config, httpClient, onlineMonitor, 10),
            catalogDeltaApplier = applier,
            appVersionCode = 10,
            onFallbackToBaseSnapshot = {
                fallbackCalls++
                true
            }
        )

        val dummyVerified = CatalogPackageDownloadResult.Verified(
            packageFile = deltaFile,
            manifest = RemoteCatalogManifest(latestCatalogSequence = 2, packages = emptyList()),
            packageDescriptor = RemoteDeltaPackageDescriptor(
                packageId = "bad",
                packageVersion = 1,
                requiredBaseSequence = 1,
                targetSequence = 2,
                minAppVersionCode = 1,
                assetName = "bad.delta.json",
                downloadUrl = "https://example.invalid/bad.delta.json",
                sizeBytes = deltaFile.length(),
                sha256 = sha256Hex(deltaFile.readBytes())
            ),
            deltaManifest = CatalogDeltaManifest(
                packageId = "bad",
                packageVersion = 1,
                requiredBaseCatalogVersion = 1,
                targetCatalogVersion = 2,
                minCompatibleAppVersionCode = 1,
                payloadSha256 = "0".repeat(64),
                counts = CatalogDeltaCounts(0, 0, 0, 0)
            ),
            downloadedBytes = deltaFile.length(),
            fileSha256 = sha256Hex(deltaFile.readBytes())
        )
        coordinator.applyVerifiedUpdate(dummyVerified)
        assertFalse("delta file must be deleted after apply", deltaFile.exists())
        assertFalse("stray tmp file must be deleted", strayTmp.exists())
        assertFalse("stray snapshot file must be deleted", straySnap.exists())

        val deltaBytes = CatalogDeltaCodec.encode(
            packageId = "ghost-delta",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 1,
            releaseNotes = "Bad target test",
            operations = CatalogDeltaOperations(
                patches = listOf(
                    AnimePatchRecord(
                        animeId = 999_999,
                        title = FieldPatch.Set("Ghost")
                    )
                )
            )
        ).toByteArray(Charsets.UTF_8)
        val deltaSha = sha256Hex(deltaBytes)

        lateinit var baseUrl: String
        val server = LocalHttpTestServer { path, _ ->
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "ghost-delta",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "ghost-delta-v1-delta.json",
                            downloadUrl = "$baseUrl/ghost-delta-v1-delta.json",
                            sizeBytes = deltaBytes.size.toLong(),
                            sha256 = deltaSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)
            when {
                path.startsWith("/repos/") -> {
                    val releasesJson = """[{"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$baseUrl/manifest.json","size":${manifestBytes.size}},{"name":"ghost-delta-v1-delta.json","browser_download_url":"$baseUrl/ghost-delta-v1-delta.json","size":${deltaBytes.size}}]}]"""
                    LocalHttpResponse(body = releasesJson.toByteArray())
                }
                path == "/manifest.json" -> LocalHttpResponse(body = manifestBytes)
                path == "/ghost-delta-v1-delta.json" -> LocalHttpResponse(body = deltaBytes)
                else -> LocalHttpResponse(statusCode = 404, body = ByteArray(0))
            }
        }
        baseUrl = server.baseUrl.trimEnd('/')
        try {
            val srvConfig = CatalogReleaseConfig(
                apiBaseUrl = server.baseUrl,
                allowLoopbackHttpForTesting = true
            )
            val srvCoordinator = CatalogUpdateCoordinator(
                catalogSyncDao = db.catalogSyncDao(),
                preferencesManager = prefsManager,
                releaseClient = GitHubCatalogReleaseClient(srvConfig, httpClient, onlineMonitor),
                downloader = StreamingCatalogDownloader(updatesDir, srvConfig, httpClient, onlineMonitor, 10),
                catalogDeltaApplier = applier,
                appVersionCode = 10,
                onFallbackToBaseSnapshot = {
                    fallbackCalls++
                    true
                }
            )
            val syncResult = srvCoordinator.syncCatalogUpdateOnce()
            assertTrue(syncResult is CatalogUpdateSyncResult.Failed)
            assertEquals(1, fallbackCalls)
            assertTrue("updatesDir should have no leftover delta files", updatesDir.listFiles().isNullOrEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun offlinePullToRefreshRefreshesLocalDataWithNoErrorBanner(): Unit = runBlocking {
        prefsManager.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        db.catalogSyncDao().upsertSyncState(
            CatalogSyncStateEntity(
                id = CatalogSyncStateEntity.SINGLETON_ID,
                baseCatalogVersion = 1,
                currentCatalogVersion = 1,
                baselineInitialized = true,
                lastPatchId = null,
                baselineInitializedAtMs = 1000L,
                lastUpdatedAtMs = 1000L
            )
        )
        db.animeDao().insertBatchRaw(listOf(entity(1, "Local Title", year = 2025, season = "Spring")))
        val offlineMonitor = MutableConnectivityMonitor(false)
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefsManager,
            connectivityMonitor = offlineMonitor
        )
        val discoverVm = managedViewModel("offline_discover") { DiscoverViewModel(repo) }
        val homeVm = managedViewModel("offline_home") { HomeViewModel(repo) }

        awaitUiState(discoverVm.uiState) { !it.isLoading && it.results.any { a -> a.animeId == 1 } }
        discoverVm.refreshCatalog()
        val discoverAfter = awaitUiState(discoverVm.uiState) { !it.isRefreshing }
        assertNull("Offline pull-to-refresh on Discover must not show an error banner", discoverAfter.refreshFeedback)
        assertTrue(discoverAfter.results.any { it.animeId == 1 })

        homeVm.refreshCatalog()
        val homeAfter = awaitUiState(homeVm.uiState) { !it.isRefreshing }
        assertNull("Offline pull-to-refresh on Home must not show an error banner", homeAfter.refreshFeedback)
    }

    private suspend fun <T> awaitUiState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 10_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = CoroutineScope(Dispatchers.Default).launch { stateFlow.collect { } }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                val current = stateFlow.value
                if (predicate(current)) return current
                delay(20)
            }
            val finalVal = stateFlow.value
            if (predicate(finalVal)) return finalVal
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for StateFlow; last value = $finalVal")
        } finally {
            collectorJob.cancel()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }

    private data class LocalHttpResponse(
        val statusCode: Int = 200,
        val body: ByteArray
    )

    private class LocalHttpTestServer(
        private val handler: (String, Int) -> LocalHttpResponse
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val attempts = AtomicInteger(0)
        private val workerThreads = CopyOnWriteArrayList<Thread>()
        @Volatile
        private var closed = false

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}/"

        private val acceptThread = Thread {
            while (!closed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                val worker = Thread { handleClient(client) }.apply { isDaemon = true }
                workerThreads.add(worker)
                worker.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handleClient(socket: Socket) {
            socket.use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                val resp = handler(path, attempts.incrementAndGet())
                val out = client.getOutputStream()
                val headers = StringBuilder()
                    .append("HTTP/1.1 ${resp.statusCode} Status\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Connection: close\r\n")
                    .append("Content-Length: ${resp.body.size}\r\n")
                    .append("\r\n")
                    .toString()
                out.write(headers.toByteArray(Charsets.US_ASCII))
                if (resp.body.isNotEmpty()) {
                    out.write(resp.body)
                }
                out.flush()
            }
        }

        override fun close() {
            closed = true
            runCatching { serverSocket.close() }
            runCatching { acceptThread.join(500) }
            workerThreads.forEach { runCatching { it.join(200) } }
        }
    }
}
