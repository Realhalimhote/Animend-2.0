package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
import com.example.ui.components.ArtworkConnectivityState
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.CatalogRefreshStatusKind
import com.example.ui.viewmodel.DiscoverViewModel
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
@Config(sdk = [36])
class DiscoverPullToRefreshTest {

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
        val dbFile = tempFolder.newFile("discover_ptr_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("discover_ptr_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_002)
        rows.add(sampleEntity(id = 201, title = "Discover Initial Star", popularity = 1))
        rows.add(sampleEntity(id = 202, title = "Deactivated Promo Film", popularity = 2))
        var id = 50_000
        while (rows.size < 28_002) {
            rows.add(sampleEntity(id = id, title = "Archive Entry $id", popularity = id))
            id++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = 1_792_000_000_000L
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

        val updatesDir = tempFolder.newFolder("ptr_updates_${System.nanoTime()}")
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
    fun pullToRefresh_updatesGridAndFacets_preventsDuplicates_andShowsConciseFeedback(): Unit = runBlocking {
        val deltaBytes = CatalogDeltaCodec.encode(
            packageId = "ptr_delta_1_2",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 1,
            releaseNotes = "Discover pull-to-refresh update",
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 930_001,
                        title = "Freshly Pulled Anime",
                        type = "TV",
                        year = 2026,
                        score = 9.1,
                        popularity = 1,
                        genres = listOf("Space Opera"),
                        metadataSource = "synthetic_ptr_v1",
                        metadataUpdatedAt = 1_792_000_050_000L
                    )
                ),
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 202,
                        metadataSource = FieldPatch.Set("synthetic_ptr_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_792_000_050_000L)
                    )
                )
            )
        ).toByteArray(Charsets.UTF_8)
        val deltaSha = sha256Hex(deltaBytes)
        val releaseListCalls = AtomicInteger(0)

        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "ptr_delta_1_2",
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
                    releaseListCalls.incrementAndGet()
                    Thread.sleep(60)
                    LocalHttpResponse(
                        200,
                        """[{"tag_name":"seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                    )
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(server.baseUrl)
        val vm = managedViewModel("discover_ptr_1") { DiscoverViewModel(env.repository) }

        composeRule.setContent {
            AniMendTheme {
                CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                    val state = vm.uiState.collectAsStateWithLifecycle()
                    DiscoverScreen(
                        uiState = state.value,
                        onQueryChange = vm::updateQuery,
                        onToggleGenre = vm::toggleGenre,
                        onToggleTheme = vm::toggleTheme,
                        onToggleDemographic = vm::toggleDemographic,
                        onSelectStudio = vm::setStudio,
                        onSelectType = vm::setType,
                        onSelectYear = vm::setYear,
                        onSelectSort = vm::setSortBy,
                        onClearFilters = vm::clearAllFilters,
                        onResetEverything = vm::resetEverything,
                        onLoadNextPage = vm::loadNextPage,
                        onAnimeClick = {},
                        onRequestCover = {},
                        onRefreshCatalog = vm::refreshCatalog,
                        onDismissRefreshFeedback = vm::dismissRefreshFeedback
                    )
                }
            }
        }

        awaitUiState(vm.uiState) { !it.isLoading && it.results.any { a -> a.animeId == 202 } }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("discover_pull_refresh_box").assertIsDisplayed()
        composeRule.onNodeWithTag("discover_results_grid").assertIsDisplayed()

        // Swipe down on the grid triggers pull-to-refresh; calling duplicate refreshCatalog() while
        // in progress must not trigger a second sync batch.
        composeRule.onNodeWithTag("discover_results_grid").performTouchInput {
            swipeDown(startY = 80f, endY = 900f)
        }
        composeRule.waitForIdle()
        vm.refreshCatalog() // Duplicate call if already refreshing

        val updatedState = awaitUiState(vm.uiState) {
            !it.isRefreshing &&
                it.refreshFeedback?.kind == CatalogRefreshStatusKind.UPDATED &&
                it.results.any { a -> a.animeId == 930_001 }
        }
        assertFalse(updatedState.results.any { it.animeId == 202 })
        assertTrue("Space Opera" in updatedState.facets.genres)
        assertEquals(1, releaseListCalls.get())

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("discover_refresh_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Freshly Pulled Anime").assertIsDisplayed()

        // Dismiss feedback banner cleanly
        composeRule.onNodeWithTag("discover_refresh_feedback_dismiss").performClick()
        awaitUiState(vm.uiState) { it.refreshFeedback == null }
        assertNull(vm.uiState.value.refreshFeedback)

        // Subsequent manual refresh when sequence matches -> "already up to date"
        vm.refreshCatalog()
        val upToDateState = awaitUiState(vm.uiState) {
            !it.isRefreshing && it.refreshFeedback?.kind == CatalogRefreshStatusKind.ALREADY_CURRENT
        }
        assertEquals("Catalogue is already up to date.", upToDateState.refreshFeedback?.message)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Catalogue is already up to date.").assertIsDisplayed()
        Unit
    }

    @Test
    fun pullToRefresh_errorShowsNonBlockingFeedback_andKeepsDiscoverUsable(): Unit = runBlocking {
        val server = startServer { _, _ ->
            LocalHttpResponse(503, """{"message":"Upstream outage"}""".toByteArray())
        }

        val env = createEnv(server.baseUrl)
        val vm = managedViewModel("discover_ptr_err") { DiscoverViewModel(env.repository) }

        composeRule.setContent {
            AniMendTheme {
                CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                    val state = vm.uiState.collectAsStateWithLifecycle()
                    DiscoverScreen(
                        uiState = state.value,
                        onQueryChange = vm::updateQuery,
                        onToggleGenre = vm::toggleGenre,
                        onToggleTheme = vm::toggleTheme,
                        onToggleDemographic = vm::toggleDemographic,
                        onSelectStudio = vm::setStudio,
                        onSelectType = vm::setType,
                        onSelectYear = vm::setYear,
                        onSelectSort = vm::setSortBy,
                        onClearFilters = vm::clearAllFilters,
                        onResetEverything = vm::resetEverything,
                        onLoadNextPage = vm::loadNextPage,
                        onAnimeClick = {},
                        onRequestCover = {},
                        onRefreshCatalog = vm::refreshCatalog,
                        onDismissRefreshFeedback = vm::dismissRefreshFeedback
                    )
                }
            }
        }

        awaitUiState(vm.uiState) { !it.isLoading && it.results.any { a -> a.animeId == 201 } }

        vm.refreshCatalog()
        val errorState = awaitUiState(vm.uiState) {
            !it.isRefreshing && it.refreshFeedback?.kind == CatalogRefreshStatusKind.ERROR
        }
        assertNotNull(errorState.refreshFeedback)
        assertTrue(errorState.results.any { it.animeId == 201 })
        assertEquals(1, env.db.catalogSyncDao().getSyncState()?.currentCatalogVersion)

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("discover_refresh_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Discover Initial Star").assertIsDisplayed()
        Unit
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
        popularity: Int
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Synopsis for $title",
        type = "TV",
        source = "Original",
        episodes = 12,
        status = "Finished Airing",
        duration = "24 min",
        rating = "PG-13",
        year = 2024,
        season = "Spring",
        score = 8.0,
        scoredBy = 15_000,
        members = 50_000,
        favorites = 900,
        rank = popularity,
        popularity = popularity,
        genresCsv = "Action",
        themesCsv = "",
        demographicsCsv = "",
        studiosCsv = "Sunrise",
        genresToken = "|Action|",
        themesToken = "",
        demographicsToken = "",
        studiosToken = "|Sunrise|",
        coverUrl = null,
        searchNormalized = title.lowercase(Locale.ROOT)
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
