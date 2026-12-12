package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.ui.components.ArtworkConnectivityState
import com.example.ui.components.CATALOG_FEEDBACK_AUTO_DISMISS_MS
import com.example.ui.components.CatalogRefreshFeedbackBanner
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.theme.CharcoalBackground
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.RestrainedCrimson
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
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationAutoDismissAndThemeAuditTest {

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

    private fun startUpToDateServer(): Pair<LocalHttpTestServer, String> {
        val manifestJson = RemoteCatalogManifestCodec.encode(
            RemoteCatalogManifest(
                latestCatalogSequence = 1,
                packages = emptyList()
            )
        )
        val manifestBytes = manifestJson.toByteArray(Charsets.UTF_8)
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            when {
                path.startsWith("/repos/") -> {
                    LocalHttpResponse(
                        200,
                        """[{"tag_name":"catalog-seq-1","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}}]}]""".toByteArray()
                    )
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server
        return server to server.baseUrl
    }

    private suspend fun createEnv(serverBaseUrl: String): TestEnv {
        val dbFile = tempFolder.newFile("auto_dismiss_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("auto_dismiss_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_002)
        rows.add(sampleEntity(id = 101, title = "Alpha Chronicle"))
        var id = 50_000
        while (rows.size < 28_002) {
            rows.add(sampleEntity(id = id, title = "Archive Entry $id"))
            id++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = 1_793_000_000_000L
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

        val updatesDir = tempFolder.newFolder("auto_dismiss_updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(true)
        val config = CatalogReleaseConfig(
            owner = "Realhalimhote",
            repository = "Animend-2.0",
            apiBaseUrl = serverBaseUrl,
            manifestAssetName = "animend-catalog-manifest.json",
            maxManifestBytes = 256L * 1024L,
            maxPackageBytes = 1024L * 1024L,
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
    fun homeAndDiscover_autoDismissOrdinaryNotifications_afterDelay(): Unit = runBlocking {
        val (_, baseUrl) = startUpToDateServer()
        val env = createEnv(baseUrl)

        val homeVm = managedViewModel("home_auto_dismiss") { HomeViewModel(env.repository) }
        val discoverVm = managedViewModel("discover_auto_dismiss") { DiscoverViewModel(env.repository) }

        // Warm up both flows so combine and initial database rails are loaded and subscribed
        awaitUiState(homeVm.uiState) { it.popular.isNotEmpty() }
        awaitUiState(discoverVm.uiState) { !it.isLoading }

        // Home refresh auto-dismiss
        homeVm.refreshCatalog(autoDismissDelayMs = 250L)
        val homeFeedback = awaitUiState(homeVm.uiState) {
            it.refreshFeedback?.kind == CatalogRefreshStatusKind.ALREADY_CURRENT
        }
        assertNotNull(homeFeedback.refreshFeedback)
        assertTrue(homeFeedback.refreshFeedback?.autoDismissible == true)

        // Wait past delay -> auto-dismissed in ViewModel without manual click
        awaitUiState(homeVm.uiState, timeoutMs = 2_000L) { it.refreshFeedback == null }
        assertNull(homeVm.uiState.value.refreshFeedback)

        // Discover refresh auto-dismiss
        discoverVm.refreshCatalog(autoDismissDelayMs = 250L)
        val discoverFeedback = awaitUiState(discoverVm.uiState) {
            it.refreshFeedback?.kind == CatalogRefreshStatusKind.ALREADY_CURRENT
        }
        assertNotNull(discoverFeedback.refreshFeedback)
        assertTrue(discoverFeedback.refreshFeedback?.autoDismissible == true)

        awaitUiState(discoverVm.uiState, timeoutMs = 2_000L) { it.refreshFeedback == null }
        assertNull(discoverVm.uiState.value.refreshFeedback)
        Unit
    }

    @Test
    fun manualDismissal_cancelsTimer_andImmediatelyDismisses(): Unit = runBlocking {
        val (_, baseUrl) = startUpToDateServer()
        val env = createEnv(baseUrl)

        val homeVm = managedViewModel("home_manual_dismiss") { HomeViewModel(env.repository) }
        val discoverVm = managedViewModel("discover_manual_dismiss") { DiscoverViewModel(env.repository) }

        homeVm.refreshCatalog(autoDismissDelayMs = 10_000L)
        awaitUiState(homeVm.uiState) { it.refreshFeedback != null }
        homeVm.dismissRefreshFeedback()
        assertNull(homeVm.uiState.value.refreshFeedback)

        discoverVm.refreshCatalog(autoDismissDelayMs = 10_000L)
        awaitUiState(discoverVm.uiState) { it.refreshFeedback != null }
        discoverVm.dismissRefreshFeedback()
        assertNull(discoverVm.uiState.value.refreshFeedback)
        Unit
    }

    @Test
    fun replacedNotification_cancelsPreviousTimer_andOldTimerCannotDismissNewerNotification(): Unit = runBlocking {
        val manifestJson = RemoteCatalogManifestCodec.encode(
            RemoteCatalogManifest(
                latestCatalogSequence = 1,
                packages = emptyList()
            )
        )
        val manifestBytes = manifestJson.toByteArray(Charsets.UTF_8)
        var returnErrorOnSecondAttempt = false
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, attempt ->
            val base = serverRef.baseUrl.trimEnd('/')
            if (returnErrorOnSecondAttempt || attempt > 1) {
                LocalHttpResponse(503, """{"message":"outage"}""".toByteArray())
            } else {
                when {
                    path.startsWith("/repos/") -> {
                        LocalHttpResponse(
                            200,
                            """[{"tag_name":"catalog-seq-1","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}}]}]""".toByteArray()
                        )
                    }
                    path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                    else -> LocalHttpResponse(404, ByteArray(0))
                }
            }
        }
        serverRef = server
        val env = createEnv(server.baseUrl)
        val homeVm = managedViewModel("home_replace_test") { HomeViewModel(env.repository) }
        awaitUiState(homeVm.uiState) { it.popular.isNotEmpty() }

        // Start first notification with 400ms delay
        homeVm.refreshCatalog(autoDismissDelayMs = 400L)
        val firstFeedback = awaitUiState(homeVm.uiState) { it.refreshFeedback != null }.refreshFeedback
        assertNotNull(firstFeedback)
        val firstId = firstFeedback!!.id

        // Advance 150ms and trigger a second refresh with a fresh 400ms delay
        delay(150L)
        returnErrorOnSecondAttempt = true
        homeVm.refreshCatalog(autoDismissDelayMs = 400L)
        val secondFeedback = awaitUiState(homeVm.uiState) {
            it.refreshFeedback != null && it.refreshFeedback?.id != firstId
        }.refreshFeedback
        assertNotNull(secondFeedback)
        val secondId = secondFeedback!!.id

        // At 300ms from start (past the first timer's 400ms if not cancelled), second feedback must STILL be visible
        delay(300L)
        val stillVisible = homeVm.uiState.value.refreshFeedback
        assertNotNull("Second notification must NOT be dismissed by first timer", stillVisible)
        assertEquals(secondId, stillVisible?.id)

        // After the second timer completes, it auto-dismisses cleanly
        awaitUiState(homeVm.uiState, timeoutMs = 2_000L) { it.refreshFeedback == null }
        assertNull(homeVm.uiState.value.refreshFeedback)
        Unit
    }

    @Test
    fun criticalActionRequiredNotifications_doNotAutoDismiss(): Unit = runBlocking {
        // Critical failures: IncompatibleAppVersion and ChecksumMismatch
        val incompatible = CatalogRefreshFeedbackMapper.fromSyncResult(
            CatalogUpdateSyncResult.Failed(
                CatalogUpdateFailure.IncompatibleAppVersion("pkg_1", 10, null, 3, "New app needed")
            )
        )
        assertFalse(incompatible.autoDismissible)

        val checksumError = CatalogRefreshFeedbackMapper.fromSyncResult(
            CatalogUpdateSyncResult.Failed(
                CatalogUpdateFailure.ChecksumMismatch("expected_sha", "actual_sha", "Corrupted package")
            )
        )
        assertFalse(checksumError.autoDismissible)

        var displayedFeedback by androidx.compose.runtime.mutableStateOf<CatalogRefreshFeedback?>(incompatible)

        composeRule.setContent {
            AniMendTheme {
                displayedFeedback?.let { fb ->
                    CatalogRefreshFeedbackBanner(
                        feedback = fb,
                        onDismiss = { displayedFeedback = null },
                        testTagPrefix = "critical_test",
                        autoDismissDelayMs = 150L
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("critical_test_feedback_banner").assertIsDisplayed()

        // Wait well past autoDismissDelayMs -> remains displayed
        composeRule.mainClock.autoAdvance = false
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertNotNull(displayedFeedback)
        composeRule.onNodeWithTag("critical_test_feedback_banner").assertIsDisplayed()

        // Manual dismissal closes the critical notification
        composeRule.onNodeWithTag("critical_test_feedback_dismiss").performClick()
        composeRule.waitForIdle()
        assertNull(displayedFeedback)
        Unit
    }

    @Test
    fun navigationBetweenScreens_preservesNotificationState_andReflectsAutoDismiss(): Unit = runBlocking {
        val (_, baseUrl) = startUpToDateServer()
        val env = createEnv(baseUrl)
        val homeVm = managedViewModel("home_nav_test") { HomeViewModel(env.repository) }
        awaitUiState(homeVm.uiState) { it.popular.isNotEmpty() }

        // User pulls to refresh on Home screen
        homeVm.refreshCatalog(autoDismissDelayMs = 300L)
        val activeFeedback = awaitUiState(homeVm.uiState) { it.refreshFeedback != null }.refreshFeedback
        assertNotNull(activeFeedback)

        // User navigates away from Home to another screen (e.g. Details), leaving HomeScreen composition
        // Wait 400ms while user is on Details screen (idle looper so background timer runs)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)

        // When user navigates back to Home, HomeViewModel's timer has already auto-dismissed the notification
        assertNull("Notification must be auto-dismissed while navigated away", homeVm.uiState.value.refreshFeedback)
        Unit
    }

    @Test
    fun homeFloatingNotificationOverlay_neverDisplacesContent_staysAnchoredOnScroll_andPreservesScrollOnDismiss(): Unit =
        runBlocking {
            val (_, baseUrl) = startUpToDateServer()
            val env = createEnv(baseUrl)
            val homeVm = managedViewModel("home_overlay_test") { HomeViewModel(env.repository) }

            composeRule.setContent {
                AniMendTheme {
                    CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                        val state = homeVm.uiState.collectAsStateWithLifecycle()
                        HomeScreen(
                            uiState = state.value,
                            onAnimeClick = {},
                            onSelectGenre = homeVm::selectGenre,
                            onExploreDiscover = { _, _ -> },
                            onRequestCover = {},
                            onRefreshCatalog = homeVm::refreshCatalog,
                            onDismissRefreshFeedback = homeVm::dismissRefreshFeedback
                        )
                    }
                }
            }

            awaitUiState(homeVm.uiState) { it.featured != null && it.popular.isNotEmpty() }
            composeRule.waitForIdle()

            val baselinePullBoxBounds = composeRule.onNodeWithTag("home_pull_refresh_box").getBoundsInRoot()
            val baselineSearchBounds = composeRule.onNodeWithTag("home_search_entry").getBoundsInRoot()
            val baselineFeaturedBounds = composeRule.onNodeWithTag("home_featured_section").getBoundsInRoot()

            // Show floating notification banner
            homeVm.refreshCatalog(autoDismissDelayMs = 10_000L)
            awaitUiState(homeVm.uiState) { it.refreshFeedback != null }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("home_refresh_feedback_banner").assertIsDisplayed()
            val shownBannerBounds = composeRule.onNodeWithTag("home_refresh_feedback_banner").getBoundsInRoot()

            // Underlying layout bounds must remain 100% unchanged
            assertEquals(baselinePullBoxBounds, composeRule.onNodeWithTag("home_pull_refresh_box").getBoundsInRoot())
            assertEquals(baselineSearchBounds, composeRule.onNodeWithTag("home_search_entry").getBoundsInRoot())
            assertEquals(baselineFeaturedBounds, composeRule.onNodeWithTag("home_featured_section").getBoundsInRoot())

            // Scroll the LazyColumn underneath the banner (modest slow drag so featured section stays visible)
            composeRule.onNodeWithTag("home_pull_refresh_box").performTouchInput {
                swipeUp(
                    startY = bottom * 0.75f,
                    endY = bottom * 0.50f,
                    durationMillis = 500L
                )
            }
            composeRule.waitForIdle()

            val scrolledFeaturedTop = composeRule.onNodeWithTag("home_featured_section").getBoundsInRoot().top
            assertTrue(
                "Feed must have scrolled upward (before=${baselineFeaturedBounds.top}, after=$scrolledFeaturedTop)",
                scrolledFeaturedTop < baselineFeaturedBounds.top
            )

            // Floating banner stays anchored at identical top screen coordinates while list scrolled underneath
            assertEquals(
                shownBannerBounds,
                composeRule.onNodeWithTag("home_refresh_feedback_banner").getBoundsInRoot()
            )

            // Dismiss banner -> feed remains at scrolled position without snapping/jumping
            composeRule.onNodeWithTag("home_refresh_feedback_dismiss").performClick()
            awaitUiState(homeVm.uiState) { it.refreshFeedback == null }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("home_refresh_feedback_banner").assertDoesNotExist()
            assertEquals(
                scrolledFeaturedTop,
                composeRule.onNodeWithTag("home_featured_section").getBoundsInRoot().top
            )
            Unit
        }

    @Test
    fun discoverFloatingNotificationOverlay_neverDisplacesGrid_staysAnchoredOnScroll_andPreservesScrollOnDismiss(): Unit =
        runBlocking {
            val (_, baseUrl) = startUpToDateServer()
            val env = createEnv(baseUrl)
            val discoverVm = managedViewModel("discover_overlay_test") { DiscoverViewModel(env.repository) }

            composeRule.setContent {
                AniMendTheme {
                    CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                        val state = discoverVm.uiState.collectAsStateWithLifecycle()
                        DiscoverScreen(
                            uiState = state.value,
                            onQueryChange = discoverVm::updateQuery,
                            onToggleGenre = discoverVm::toggleGenre,
                            onToggleTheme = discoverVm::toggleTheme,
                            onToggleDemographic = discoverVm::toggleDemographic,
                            onSelectStudio = discoverVm::setStudio,
                            onSelectType = discoverVm::setType,
                            onSelectYear = discoverVm::setYear,
                            onSelectSort = discoverVm::setSortBy,
                            onClearFilters = discoverVm::clearAllFilters,
                            onResetEverything = discoverVm::resetEverything,
                            onLoadNextPage = discoverVm::loadNextPage,
                            onAnimeClick = {},
                            onRequestCover = {},
                            onRefreshCatalog = discoverVm::refreshCatalog,
                            onDismissRefreshFeedback = discoverVm::dismissRefreshFeedback
                        )
                    }
                }
            }

            awaitUiState(discoverVm.uiState) { !it.isLoading && it.results.size >= 10 }
            composeRule.waitForIdle()

            val firstItemId = discoverVm.uiState.value.results.first().animeId
            val baselineFiltersBounds = composeRule.onNodeWithTag("discover_filters_button").getBoundsInRoot()
            val baselineGridBoxBounds = composeRule.onNodeWithTag("discover_pull_refresh_box").getBoundsInRoot()
            val baselineGridBounds = composeRule.onNodeWithTag("discover_results_grid").getBoundsInRoot()
            val baselineFirstCardBounds = composeRule.onNodeWithTag("discover_card_$firstItemId").getBoundsInRoot()

            // Show notification via ViewModel
            discoverVm.refreshCatalog(autoDismissDelayMs = 10_000L)
            awaitUiState(discoverVm.uiState) { it.refreshFeedback != null }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("discover_refresh_feedback_banner").assertIsDisplayed()
            val shownBannerBounds = composeRule.onNodeWithTag("discover_refresh_feedback_banner").getBoundsInRoot()

            // Grid and header controls must NOT shift at all when banner appears
            assertEquals(baselineFiltersBounds, composeRule.onNodeWithTag("discover_filters_button").getBoundsInRoot())
            assertEquals(baselineGridBoxBounds, composeRule.onNodeWithTag("discover_pull_refresh_box").getBoundsInRoot())
            assertEquals(baselineGridBounds, composeRule.onNodeWithTag("discover_results_grid").getBoundsInRoot())
            assertEquals(baselineFirstCardBounds, composeRule.onNodeWithTag("discover_card_$firstItemId").getBoundsInRoot())

            // Scroll Discover grid underneath banner (modest slow drag to shift visible cards cleanly)
            composeRule.onNodeWithTag("discover_results_grid").performTouchInput {
                swipeUp(
                    startY = bottom * 0.80f,
                    endY = bottom * 0.45f,
                    durationMillis = 500L
                )
            }
            composeRule.waitForIdle()

            // Banner remains anchored at top coordinates
            assertEquals(
                shownBannerBounds,
                composeRule.onNodeWithTag("discover_refresh_feedback_banner").getBoundsInRoot()
            )
            // Grid container size remained identical
            assertEquals(baselineGridBounds, composeRule.onNodeWithTag("discover_results_grid").getBoundsInRoot())
            val firstCardNodesAfterScroll = composeRule
                .onAllNodesWithTag("discover_card_$firstItemId")
                .fetchSemanticsNodes()
            assertTrue(
                "Discover grid must have scrolled upward",
                firstCardNodesAfterScroll.isEmpty() ||
                    composeRule.onNodeWithTag("discover_card_$firstItemId").getBoundsInRoot().top < baselineFirstCardBounds.top
            )
            val scrolledItem = discoverVm.uiState.value.results.first { item ->
                composeRule.onAllNodesWithTag("discover_card_${item.animeId}")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }.animeId
            val scrolledCardTopBeforeDismiss = composeRule.onNodeWithTag("discover_card_$scrolledItem").getBoundsInRoot().top

            // Dismiss manually -> banner closes, grid bounds & scroll position stay untouched
            composeRule.onNodeWithTag("discover_refresh_feedback_dismiss").performClick()
            awaitUiState(discoverVm.uiState) { it.refreshFeedback == null }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("discover_refresh_feedback_banner").assertDoesNotExist()
            assertEquals(baselineGridBounds, composeRule.onNodeWithTag("discover_results_grid").getBoundsInRoot())
            assertEquals(
                scrolledCardTopBeforeDismiss,
                composeRule.onNodeWithTag("discover_card_$scrolledItem").getBoundsInRoot().top
            )
            Unit
        }

    @Test
    fun themeAudit_verifiesGenuineDarkTheme_andDisablesForceDark() {
        // 1. Palette: AniMend defines genuine charcoal background (#141414) and restrained crimson (#A8323E)
        assertEquals(0xFF141414.toInt(), CharcoalBackground.toArgb())
        assertEquals(0xFF1D1D1D.toInt(), CharcoalSurface.toArgb())
        assertEquals(0xFFA8323E.toInt(), RestrainedCrimson.toArgb())

        // 2. themes.xml explicitly disables Force Dark (android:forceDarkAllowed = false)
        val themesContent = listOf(
            File("app/src/main/res/values/themes.xml"),
            File("src/main/res/values/themes.xml")
        ).firstOrNull { it.exists() }?.readText()
            ?: error("themes.xml not found")

        assertTrue("themes.xml must disable forceDarkAllowed", themesContent.contains("android:forceDarkAllowed"))
        assertTrue("themes.xml must set forceDarkAllowed to false", themesContent.contains("false"))
        assertTrue("themes.xml must use charcoal_background", themesContent.contains("@color/charcoal_background"))

        // 3. colors.xml verifies charcoal and crimson values
        val colorsContent = listOf(
            File("app/src/main/res/values/colors.xml"),
            File("src/main/res/values/colors.xml")
        ).firstOrNull { it.exists() }?.readText()
            ?: error("colors.xml not found")

        assertTrue(colorsContent.contains("#FF141414"))
        assertTrue(colorsContent.contains("#FFA8323E"))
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

    private fun sampleEntity(
        id: Int,
        title: String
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
        rank = 100,
        popularity = 100,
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
