package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteDeltaPackageDescriptor
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.data.local.query.TitleSearchNormalizer
import com.example.ui.components.ArtworkConnectivityState
import com.example.ui.components.CatalogRefreshFeedbackBanner
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.CatalogRefreshFeedback
import com.example.ui.viewmodel.CatalogRefreshFeedbackMapper
import com.example.ui.viewmodel.CatalogRefreshStatusKind
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedReader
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
@Config(sdk = [36])
class HomeSearchAndRefreshTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openServers = mutableListOf<LocalHttpTestServer>()
    private val viewModelStore = ViewModelStore()

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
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

    private fun startServer(
        handler: (requestPath: String, attempt: Int) -> LocalHttpResponse
    ): LocalHttpTestServer = LocalHttpTestServer(handler).also { openServers += it }

    private suspend fun createEnv(serverBaseUrl: String): TestEnv {
        val dbFile = tempFolder.newFile("home_e_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("home_e_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_005)
        rows.add(
            sampleEntity(
                id = 51367,
                title = "JoJo no Kimyou na Bouken Part 6: Stone Ocean Part 2",
                englishTitle = "JoJo's Bizarre Adventure STONE OCEAN Part 2",
                japaneseTitle = "ジョジョの奇妙な冒険 ストーンオーシャン",
                popularity = 1,
                score = 8.45
            )
        )
        rows.add(
            sampleEntity(
                id = 102,
                title = "Retired Home Spotlight",
                englishTitle = "Retired Home Spotlight",
                popularity = 2,
                score = 8.20
            )
        )
        rows.add(
            sampleEntity(
                id = 103,
                title = "Explicit Title Masked",
                englishTitle = "Explicit Stone Chronicles",
                rating = "Rx - Hentai",
                genresCsv = "Hentai",
                genresToken = "|Hentai|",
                popularity = 3,
                score = 7.9
            )
        )
        rows.add(
            sampleEntity(
                id = 104,
                title = "Inactive Archived Anime",
                englishTitle = "Stone Ghost Entry",
                popularity = 4,
                score = 8.1,
                isActive = false
            )
        )
        var id = 60_000
        while (rows.size < 28_005) {
            rows.add(sampleEntity(id = id, title = "Archive Entry $id", popularity = id))
            id++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = 1_795_000_000_000L
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action"), emptySet())
        prefs.setIncludeExplicitContent(false)
        db.catalogSyncDao().upsertSyncState(
            CatalogSyncStateEntity(
                id = CatalogSyncStateEntity.SINGLETON_ID,
                baseCatalogVersion = 1,
                currentCatalogVersion = 1,
                baselineInitialized = true,
                lastPatchId = null,
                baselineInitializedAtMs = nowMs - 10_000L,
                lastUpdatedAtMs = nowMs - 10_000L
            )
        )

        val updatesDir = tempFolder.newFolder("home_ptr_updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(true)
        val config = CatalogReleaseConfig(
            owner = "Realhalimhote",
            repository = "Animend-2.0",
            apiBaseUrl = serverBaseUrl,
            manifestAssetName = "animend-catalog-manifest.json",
            maxManifestBytes = 256L * 1024L,
            maxPackageBytes = 1024L * 1024L,
            connectTimeoutMs = 3_000L,
            readTimeoutMs = 3_000L,
            writeTimeoutMs = 3_000L,
            allowLoopbackHttpForTesting = true
        )
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = dummyJikan,
            connectivityMonitor = connectivity,
            clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC),
            catalogReleaseConfig = config,
            catalogUpdatesDir = updatesDir
        )
        return TestEnv(db, repo)
    }

    private data class TestEnv(
        val db: AniMendDatabase,
        val repository: AnimeRepository
    )

    @Test
    fun homeDirectSearch_findsActiveMatchesAndExitsCleanlyWithoutAlteringDiscover(): Unit = runBlocking {
        val server = startServer { _, _ -> LocalHttpResponse(404, ByteArray(0)) }
        val env = createEnv(server.baseUrl)

        val homeVm = managedViewModel("home_search_vm") { HomeViewModel(env.repository) }
        val discoverVm = managedViewModel("discover_independent_vm") { DiscoverViewModel(env.repository) }

        composeRule.setContent {
            AniMendTheme {
                CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                    val homeState = homeVm.uiState.collectAsStateWithLifecycle()
                    HomeScreen(
                        uiState = homeState.value,
                        onAnimeClick = {},
                        onSelectGenre = homeVm::selectGenre,
                        onExploreDiscover = { _, _ -> },
                        onRequestCover = {},
                        onActivateSearch = homeVm::activateSearch,
                        onSearchQueryChange = homeVm::updateSearchQuery,
                        onClearSearchQuery = homeVm::clearSearchQuery,
                        onExitSearch = homeVm::exitSearch,
                        onLoadNextSearchPage = homeVm::loadNextSearchPage,
                        onRefreshCatalog = homeVm::refreshCatalog,
                        onDismissRefreshFeedback = homeVm::dismissRefreshFeedback
                    )
                }
            }
        }

        awaitUiState(homeVm.uiState) { it.featured != null && it.popular.isNotEmpty() }
        val initialDiscover = awaitUiState(discoverVm.uiState) { !it.isLoading && it.results.isNotEmpty() }
        assertEquals("", initialDiscover.criteria.query)

        composeRule.onNodeWithTag("home_search_entry").performClick()
        awaitUiState(homeVm.uiState) { it.isSearchActive }

        composeRule.onNodeWithTag("home_search_input").performTextInput("Stone Ocean")
        val searched = awaitUiState(homeVm.uiState) {
            it.isSearchActive && !it.isSearching && it.searchResults.any { a -> a.animeId == 51367 }
        }
        assertFalse("Inactive entries must be excluded", searched.searchResults.any { it.animeId == 104 })
        assertFalse("Explicit entries must be excluded when disabled", searched.searchResults.any { it.animeId == 103 })
        assertEquals("Discover query must remain independent", "", discoverVm.uiState.value.criteria.query)

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_search_results").assertIsDisplayed()

        // Clear query keeps search active and restores rails until a non-blank query is typed
        composeRule.onNodeWithTag("home_search_clear").performClick()
        val cleared = awaitUiState(homeVm.uiState) {
            it.isSearchActive && it.searchQuery.isEmpty() && it.searchResults.isEmpty()
        }
        assertTrue(cleared.popular.isNotEmpty())

        // Re-type Japanese title query, then exit back to normal Home
        composeRule.onNodeWithTag("home_search_input").performTextInput("ストーンオーシャン")
        awaitUiState(homeVm.uiState) { !it.isSearching && it.searchResults.any { a -> a.animeId == 51367 } }

        composeRule.onNodeWithTag("home_search_exit").performClick()
        val exited = awaitUiState(homeVm.uiState) { !it.isSearchActive && it.searchQuery.isEmpty() }
        assertTrue(exited.popular.isNotEmpty())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_featured_section").assertIsDisplayed()
        Unit
    }

    @Test
    fun homePullToRefresh_updatesRailsAndSearchResults_preventsDuplicates_andHandlesErrors(): Unit = runBlocking {
        val deltaBytes = CatalogDeltaCodec.encode(
            packageId = "home_ptr_delta_1_2",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 1,
            releaseNotes = "Home pull-to-refresh update",
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 940_001,
                        title = "Fresh Stone Chronicle",
                        type = "TV",
                        year = 2026,
                        score = 9.3,
                        popularity = 1,
                        genres = listOf("Action"),
                        metadataSource = "synthetic_home_ptr",
                        metadataUpdatedAt = 1_795_000_050_000L
                    )
                ),
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 102,
                        metadataSource = FieldPatch.Set("synthetic_home_ptr"),
                        metadataUpdatedAt = FieldPatch.Set(1_795_000_050_000L)
                    )
                )
            )
        ).toByteArray(Charsets.UTF_8)
        val deltaSha = sha256Hex(deltaBytes)
        val releaseCalls = AtomicInteger(0)

        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "home_ptr_delta_1_2",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "delta-1-2.json",
                            downloadUrl = "$base/assets/delta.json",
                            sizeBytes = deltaBytes.size.toLong(),
                            sha256 = deltaSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)
            when {
                path.startsWith("/repos/") -> {
                    releaseCalls.incrementAndGet()
                    Thread.sleep(60)
                    LocalHttpResponse(
                        200,
                        """[{"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                    )
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(server.baseUrl)
        val vm = managedViewModel("home_ptr_vm") { HomeViewModel(env.repository) }

        composeRule.setContent {
            AniMendTheme {
                CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                    val state = vm.uiState.collectAsStateWithLifecycle()
                    HomeScreen(
                        uiState = state.value,
                        onAnimeClick = {},
                        onSelectGenre = vm::selectGenre,
                        onExploreDiscover = { _, _ -> },
                        onRequestCover = {},
                        onActivateSearch = vm::activateSearch,
                        onSearchQueryChange = vm::updateSearchQuery,
                        onClearSearchQuery = vm::clearSearchQuery,
                        onExitSearch = vm::exitSearch,
                        onLoadNextSearchPage = vm::loadNextSearchPage,
                        onRefreshCatalog = vm::refreshCatalog,
                        onDismissRefreshFeedback = vm::dismissRefreshFeedback
                    )
                }
            }
        }

        awaitUiState(vm.uiState) { it.featured != null && it.popular.any { a -> a.animeId == 102 } }

        // Keep an inline search active during refresh so search results also update immediately
        vm.activateSearch()
        vm.updateSearchQuery("Stone")
        awaitUiState(vm.uiState) { !it.isSearching && it.searchResults.any { a -> a.animeId == 51367 } }

        vm.refreshCatalog()
        vm.refreshCatalog() // Duplicate call while in flight must coalesce

        val updated = awaitUiState(vm.uiState) {
            !it.isRefreshing &&
                it.refreshFeedback?.kind == CatalogRefreshStatusKind.UPDATED &&
                it.popular.any { a -> a.animeId == 940_001 }
        }
        assertEquals(1, releaseCalls.get())
        assertFalse(updated.popular.any { it.animeId == 102 })
        assertTrue(updated.searchResults.any { it.animeId == 940_001 })
        assertTrue(updated.refreshFeedback?.autoDismissible == true)

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_refresh_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("home_refresh_feedback_dismiss").performClick()
        awaitUiState(vm.uiState) { it.refreshFeedback == null }

        // Second refresh when already up to date shows ALREADY_CURRENT
        vm.refreshCatalog()
        val upToDate = awaitUiState(vm.uiState) {
            !it.isRefreshing && it.refreshFeedback?.kind == CatalogRefreshStatusKind.ALREADY_CURRENT
        }
        assertEquals("Catalogue is already up to date.", upToDate.refreshFeedback?.message)
        assertTrue(upToDate.refreshFeedback?.autoDismissible == true)
        Unit
    }

    @Test
    fun catalogRefreshBanner_autoDismissesSuccessAndTransient_resetsOnNewFeedback_andPreservesCriticalErrors() {
        var currentFeedback by mutableStateOf<CatalogRefreshFeedback?>(
            CatalogRefreshFeedbackMapper.fromSyncResult(
                CatalogUpdateSyncResult.NoUpdateAvailable(1, 1, "up to date")
            )
        )
        assertTrue(currentFeedback?.autoDismissible == true)

        // Verify failure auto-dismissibility classification
        assertTrue(
            CatalogRefreshFeedbackMapper.fromSyncResult(
                CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.NetworkUnavailable("offline"))
            ).autoDismissible
        )
        assertTrue(
            CatalogRefreshFeedbackMapper.fromSyncResult(
                CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.HttpFailure(503, "https://example.test", "down"))
            ).autoDismissible
        )
        assertFalse(
            CatalogRefreshFeedbackMapper.fromSyncResult(
                CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.ChecksumMismatch("a", "b", "bad hash"))
            ).autoDismissible
        )
        assertFalse(
            CatalogRefreshFeedbackMapper.fromSyncResult(
                CatalogUpdateSyncResult.Failed(
                    CatalogUpdateFailure.IncompatibleAppVersion("pkg", 5, null, 4, "upgrade")
                )
            ).autoDismissible
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AniMendTheme {
                currentFeedback?.let { fb ->
                    CatalogRefreshFeedbackBanner(
                        feedback = fb,
                        onDismiss = { currentFeedback = null },
                        testTagPrefix = "banner_test",
                        autoDismissDelayMs = 200L
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("banner_test_feedback_banner").assertIsDisplayed()

        // Advance partway, then push a new feedback to verify timer resets cleanly
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.waitForIdle()
        assertNotNull(currentFeedback)

        currentFeedback = CatalogRefreshFeedbackMapper.fromSyncResult(
            CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.NetworkUnavailable("offline"))
        )
        composeRule.waitForIdle()

        // 120ms after replacement: still displayed because timer restarted at replacement
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.waitForIdle()
        assertNotNull(currentFeedback)

        // Past 200ms after replacement: auto-dismissed
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.waitForIdle()
        assertNull(currentFeedback)

        // Critical error must NOT auto-dismiss even well past delay
        currentFeedback = CatalogRefreshFeedbackMapper.fromSyncResult(
            CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.ChecksumMismatch("a", "b", "bad checksum"))
        )
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertNotNull("Critical verification banner must stay visible", currentFeedback)
        composeRule.onNodeWithTag("banner_test_feedback_banner").assertIsDisplayed()

        // Manual dismiss still closes critical banner
        composeRule.onNodeWithTag("banner_test_feedback_dismiss").performClick()
        composeRule.waitForIdle()
        assertNull(currentFeedback)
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
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.ROOT, b) }

    private fun sampleEntity(
        id: Int,
        title: String,
        englishTitle: String? = title,
        japaneseTitle: String? = null,
        rating: String = "PG-13",
        genresCsv: String = "Action",
        genresToken: String = "|Action|",
        popularity: Int,
        score: Double = 8.0,
        isActive: Boolean = true
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = englishTitle,
        japaneseTitle = japaneseTitle,
        synopsis = "Synopsis for $title",
        type = "TV",
        source = "Manga",
        episodes = 14,
        status = "Finished Airing",
        duration = "24 min",
        rating = rating,
        year = 2022,
        season = "Fall",
        score = score,
        scoredBy = 40_000,
        members = 120_000,
        favorites = 2_400,
        rank = popularity,
        popularity = popularity,
        genresCsv = genresCsv,
        themesCsv = "",
        demographicsCsv = "",
        studiosCsv = "David Production",
        genresToken = genresToken,
        themesToken = "",
        demographicsToken = "",
        studiosToken = "|David Production|",
        coverUrl = null,
        searchNormalized = TitleSearchNormalizer.buildSearchNormalized(title, englishTitle, japaneseTitle),
        isActive = isActive
    )

    private data class LocalHttpResponse(
        val statusCode: Int,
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
