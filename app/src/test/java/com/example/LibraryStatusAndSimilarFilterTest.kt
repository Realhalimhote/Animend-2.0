package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupCodec
import com.example.data.backup.RestoreMode
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeData
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.JikanImageUrls
import com.example.data.remote.JikanImages
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeDetail
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.example.domain.recommendation.RecommendationEngine
import com.example.ui.screens.AnimeDetailsScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.WatchlistScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.DetailsUiState
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.WatchlistFilterTab
import com.example.ui.viewmodel.WatchlistViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryStatusAndSimilarFilterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private val openDatabases = mutableListOf<AniMendDatabase>()
    private val viewModelStore = ViewModelStore()

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        openDatabases.forEach { it.close() }
        openDatabases.clear()
    }

    private fun createInMemoryDb(): AniMendDatabase =
        Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { openDatabases.add(it) }

    private class MutableTestClock(initialMs: Long) : Clock() {
        private val nowMs = AtomicLong(initialMs)

        fun setMillis(epochMs: Long) {
            nowMs.set(epochMs)
        }

        fun advanceMillis(deltaMs: Long) {
            nowMs.addAndGet(deltaMs)
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(nowMs.get())
        override fun millis(): Long = nowMs.get()
    }

    private fun createRepository(
        db: AniMendDatabase,
        prefsFile: File,
        jikan: JikanApiService = dummyJikan,
        recommendationEngine: RecommendationEngine? = null,
        clock: Clock = Clock.systemUTC()
    ): Pair<AnimeRepository, UserPreferencesManager> {
        val prefs = UserPreferencesManager(
            UserPreferencesManager.createResilientDataStore(produceFile = { prefsFile })
        )
        val engine = recommendationEngine ?: RecommendationEngine(db.animeDao(), clock)
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = jikan,
            connectivityMonitor = MutableConnectivityMonitor(true),
            recommendationEngine = engine,
            clock = clock
        )
        return repo to prefs
    }

    private class FakeDelayedRecommendationEngine(
        db: AniMendDatabase,
        private val artificialDelayMs: Long = 0L,
        clock: Clock = Clock.systemUTC()
    ) : RecommendationEngine(db.animeDao(), clock) {
        val startedCount = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val cancelledCount = AtomicInteger(0)
        val shouldThrowError = AtomicBoolean(false)
        val startedGate = AtomicReference<CompletableDeferred<Unit>?>(null)
        val releaseGate = AtomicReference<CompletableDeferred<Unit>?>(null)

        override suspend fun getSimilarAnime(
            source: AnimeDetail,
            limit: Int,
            includeExplicit: Boolean,
            excludedAnimeIds: Set<Int>,
            droppedAnimeIds: Set<Int>,
            resurfaceBucket: Long,
            previouslySurfacedDroppedIds: List<Int>,
            lastResurfacedWindow: Long?
        ): List<com.example.domain.model.AnimeSummary> {
            startedCount.incrementAndGet()
            val holdGate = releaseGate.getAndSet(null)
            startedGate.getAndSet(null)?.complete(Unit)
            try {
                if (holdGate != null) {
                    holdGate.await()
                } else if (artificialDelayMs > 0L) {
                    delay(artificialDelayMs)
                }
                if (shouldThrowError.get()) {
                    throw IllegalStateException("Simulated recommendation engine failure")
                }
                val result = super.getSimilarAnime(
                    source = source,
                    limit = limit,
                    includeExplicit = includeExplicit,
                    excludedAnimeIds = excludedAnimeIds,
                    droppedAnimeIds = droppedAnimeIds,
                    resurfaceBucket = resurfaceBucket,
                    previouslySurfacedDroppedIds = previouslySurfacedDroppedIds,
                    lastResurfacedWindow = lastResurfacedWindow
                )
                completedCount.incrementAndGet()
                return result
            } catch (ce: CancellationException) {
                cancelledCount.incrementAndGet()
                throw ce
            }
        }
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        message: String,
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
            if (condition()) return
            delay(15)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertTrue(message, condition())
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

    private suspend fun <T> CoroutineScope.awaitState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 10_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            stateFlow.collect {}
        }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                val current = stateFlow.value
                if (predicate(current)) return current
                delay(20)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
            val finalValue = stateFlow.value
            if (predicate(finalValue)) return finalValue
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for StateFlow; last value=$finalValue")
        } finally {
            withContext(NonCancellable) {
                collectorJob.cancelAndJoin()
            }
        }
    }

    private fun animeEntity(
        id: Int,
        title: String,
        genres: String = "Action|Sci-Fi",
        themes: String = "Space",
        studios: String = "Sunrise",
        score: Double = 8.4,
        popularity: Int = id,
        synopsis: String = "Space bounty hunters explore distant colonies and orbital stations.",
        coverUrl: String? = "https://cdn.myanimelist.net/images/anime/$id.jpg"
    ): AnimeEntity {
        val genresList = genres.split("|").filter { it.isNotBlank() }
        val themesList = themes.split("|").filter { it.isNotBlank() }
        val studiosList = studios.split("|").filter { it.isNotBlank() }
        return AnimeEntity(
            animeId = id,
            title = title,
            englishTitle = title,
            japaneseTitle = null,
            synopsis = synopsis,
            type = "TV",
            source = "Original",
            episodes = 24,
            status = "Finished Airing",
            duration = "24 min",
            rating = "R - 17+",
            year = 2015,
            season = "Spring",
            score = score,
            scoredBy = 150000,
            members = 350000,
            favorites = 12000,
            rank = id,
            popularity = popularity,
            genresCsv = genresList.joinToString("|"),
            themesCsv = themesList.joinToString("|"),
            demographicsCsv = "",
            studiosCsv = studiosList.joinToString("|"),
            genresToken = if (genresList.isEmpty()) "" else "|${genresList.joinToString("|")}|",
            themesToken = if (themesList.isEmpty()) "" else "|${themesList.joinToString("|")}|",
            demographicsToken = "",
            studiosToken = if (studiosList.isEmpty()) "" else "|${studiosList.joinToString("|")}|",
            searchNormalized = title.lowercase(),
            coverUrl = coverUrl
        )
    }

    @Test
    fun allFiveLibraryStatuses_persistFilterCountAndDisplayInUi(): Unit = runBlocking {
        val db = createInMemoryDb()
        val (repo, _) = createRepository(db, tempFolder.newFile("status_ui_prefs.preferences_pb"))

        db.animeDao().insertBatch(
            listOf(
                animeEntity(1, "Alpha Planned"),
                animeEntity(2, "Beta Watching"),
                animeEntity(3, "Gamma Watched"),
                animeEntity(4, "Delta On Hold"),
                animeEntity(5, "Epsilon Dropped")
            )
        )

        // Preserve existing user entries alongside new statuses
        db.watchlistDao().upsertEntry(WatchlistEntryEntity(1, WatchStatus.PLANNED.name, false, null, 100L))
        db.watchlistDao().upsertEntry(WatchlistEntryEntity(2, WatchStatus.WATCHING.name, true, 8, 200L))
        db.watchlistDao().upsertEntry(WatchlistEntryEntity(3, WatchStatus.WATCHED.name, true, 9, 300L))
        repo.setWatchStatus(4, WatchStatus.ON_HOLD)
        repo.setWatchStatus(5, WatchStatus.DROPPED)

        assertEquals(WatchStatus.ON_HOLD, WatchStatus.fromStorage("ON_HOLD"))
        assertEquals(WatchStatus.ON_HOLD, WatchStatus.fromStorage("On Hold"))
        assertEquals(WatchStatus.DROPPED, WatchStatus.fromStorage("DROPPED"))

        val watchlistVm = managedViewModel("watchlist") { WatchlistViewModel(repo) }
        val profileVm = managedViewModel("profile") { ProfileViewModel(repo) }

        val allState = awaitState(watchlistVm.uiState) { it.allItems.size == 5 }
        assertEquals(5, allState.tabCounts[WatchlistFilterTab.ALL])
        assertEquals(1, allState.tabCounts[WatchlistFilterTab.PLANNED])
        assertEquals(1, allState.tabCounts[WatchlistFilterTab.WATCHING])
        assertEquals(1, allState.tabCounts[WatchlistFilterTab.ON_HOLD])
        assertEquals(1, allState.tabCounts[WatchlistFilterTab.WATCHED])
        assertEquals(1, allState.tabCounts[WatchlistFilterTab.DROPPED])
        assertEquals(2, allState.tabCounts[WatchlistFilterTab.FAVOURITES])

        watchlistVm.selectTab(WatchlistFilterTab.ON_HOLD)
        val onHoldState = awaitState(watchlistVm.uiState) {
            it.selectedTab == WatchlistFilterTab.ON_HOLD && it.filteredItems.size == 1
        }
        assertEquals(4, onHoldState.filteredItems.single().anime.animeId)

        watchlistVm.selectTab(WatchlistFilterTab.DROPPED)
        val droppedState = awaitState(watchlistVm.uiState) {
            it.selectedTab == WatchlistFilterTab.DROPPED && it.filteredItems.size == 1
        }
        assertEquals(5, droppedState.filteredItems.single().anime.animeId)

        val profileState = awaitState(profileVm.uiState) { it.stats.totalWatchlist == 5 }
        assertEquals(1, profileState.stats.totalWatched)
        assertEquals(1, profileState.stats.totalWatching)
        assertEquals(1, profileState.stats.totalPlanned)
        assertEquals(1, profileState.stats.totalOnHold)
        assertEquals(1, profileState.stats.totalDropped)
        assertEquals(5, profileState.stats.totalWatchlist)

        // Verify Details UI renders all 5 status controls
        val detail4 = repo.observeAnimeDetail(4).first()
        assertNotNull(detail4)
        composeRule.setContent {
            AniMendTheme {
                AnimeDetailsScreen(
                    uiState = DetailsUiState(anime = detail4, isLoading = false, isLoadingSimilar = false),
                    onBack = {},
                    onSetWatchStatus = {},
                    onToggleFavourite = {},
                    onSetUserRating = {},
                    onAnimeClick = {},
                    onRequestCover = {}
                )
            }
        }
        composeRule.onNodeWithTag("details_status_planned").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("details_status_watching").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("details_status_watched").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("details_status_on_hold").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("details_status_dropped").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun watchlistAndProfileUi_displayTabsCountsAndBreakdownStats(): Unit = runBlocking {
        val db = createInMemoryDb()
        val (repo, _) = createRepository(db, tempFolder.newFile("watchlist_profile_ui.preferences_pb"))
        db.animeDao().insertBatch(
            listOf(
                animeEntity(10, "Hold Title"),
                animeEntity(11, "Dropped Title"),
                animeEntity(12, "Planned Title")
            )
        )
        repo.setWatchStatus(10, WatchStatus.ON_HOLD)
        repo.setWatchStatus(11, WatchStatus.DROPPED)
        repo.setWatchStatus(12, WatchStatus.PLANNED)

        val watchlistVm = managedViewModel("wl_ui") { WatchlistViewModel(repo) }
        val profileVm = managedViewModel("pf_ui") { ProfileViewModel(repo) }
        val wlState = awaitState(watchlistVm.uiState) { it.allItems.size == 3 }
        val pfState = awaitState(profileVm.uiState) { it.stats.totalWatchlist == 3 }

        var selectedTab: WatchlistFilterTab? = null
        var showProfile by mutableStateOf(false)
        composeRule.setContent {
            AniMendTheme {
                if (!showProfile) {
                    WatchlistScreen(
                        uiState = wlState,
                        onSelectTab = { selectedTab = it },
                        onAnimeClick = {},
                        onUpdateStatus = { _, _ -> },
                        onToggleFavourite = {},
                        onRemove = {},
                        onBrowseCatalog = {}
                    )
                } else {
                    ProfileScreen(
                        uiState = pfState,
                        onToggleExplicitContent = {},
                        onToggleGenre = {},
                        onToggleTheme = {},
                        onAnimeClick = {},
                        onOpenBackupRestore = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("watchlist_tabs_row")
            .performScrollToNode(hasTestTag("watchlist_tab_on_hold"))
        composeRule.onNodeWithTag("watchlist_tab_on_hold").assertTextContains("On Hold (1)")
        composeRule.onNodeWithTag("watchlist_tabs_row")
            .performScrollToNode(hasTestTag("watchlist_tab_dropped"))
        composeRule.onNodeWithTag("watchlist_tab_dropped").assertTextContains("Dropped (1)")
        composeRule.onNodeWithTag("watchlist_tab_dropped").performClick()
        assertEquals(WatchlistFilterTab.DROPPED, selectedTab)

        // Switch to ProfileScreen and verify On Hold, Dropped, and Planned counts render
        showProfile = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_stat_on_hold").assertTextContains("1")
        composeRule.onNodeWithTag("profile_stat_dropped").assertTextContains("1")
        composeRule.onNodeWithTag("profile_stat_planned").assertTextContains("1")
    }

    @Test
    fun similarAnime_enforcesStatusEligibilityAndBackfillsUpToLimit(): Unit = runBlocking {
        val db = createInMemoryDb()
        val (repo, _) = createRepository(db, tempFolder.newFile("eligibility_prefs.preferences_pb"))

        val source = animeEntity(100, "Source Space Opera", score = 9.0, popularity = 1)
        val watchedTop = animeEntity(101, "Watched Space Classic", score = 9.4, popularity = 2)
        val watchingTop = animeEntity(102, "Watching Space Hit", score = 9.3, popularity = 3)
        val droppedStrong = animeEntity(103, "Dropped Strong Match", score = 9.2, popularity = 4)
        val plannedMatch = animeEntity(104, "Planned Space Odyssey", score = 8.9, popularity = 5)
        val onHoldMatch = animeEntity(105, "On Hold Space Patrol", score = 8.8, popularity = 6)

        // Add 15 extra eligible unwatchlisted titles with distinct names so 14 slots always backfill cleanly
        val unwatchlistedExtras = (106..120).map { idx ->
            animeEntity(
                id = idx,
                title = "Galaxy Fleet $idx",
                score = 8.7 - (idx - 106) * 0.05,
                popularity = idx
            )
        }

        db.animeDao().insertBatch(
            listOf(source, watchedTop, watchingTop, droppedStrong, plannedMatch, onHoldMatch) + unwatchlistedExtras
        )
        repo.setWatchStatus(101, WatchStatus.WATCHED)
        repo.setWatchStatus(102, WatchStatus.WATCHING)
        repo.setWatchStatus(103, WatchStatus.DROPPED)
        repo.setWatchStatus(104, WatchStatus.PLANNED)
        repo.setWatchStatus(105, WatchStatus.ON_HOLD)

        val detail100 = repo.observeAnimeDetail(100).first()!!
        val nonResurfaceBucket = (0L..32L).first { bucket ->
            !repo.recommendationEngine.shouldAllowDroppedResurface(100, bucket)
        }

        val similar = repo.getSimilarAnime(detail100, resurfaceBucket = nonResurfaceBucket)
        val ids = similar.map { it.animeId }

        assertEquals(14, similar.size)
        assertFalse(100 in ids)
        assertFalse("WATCHED must be excluded", 101 in ids)
        assertFalse("WATCHING must be excluded", 102 in ids)
        assertFalse("DROPPED must be excluded on normal bucket", 103 in ids)
        assertTrue("PLANNED must remain eligible", 104 in ids)
        assertTrue("ON_HOLD must remain eligible", 105 in ids)
        assertTrue("NONE entries must backfill remaining slots", ids.any { it >= 106 })
    }

    @Test
    fun similarAnime_occasionallyResurfacesAtMostOneStrongDroppedEntry(): Unit = runBlocking {
        val db = createInMemoryDb()
        val (repo, _) = createRepository(db, tempFolder.newFile("dropped_resurface_prefs.preferences_pb"))

        val source = animeEntity(200, "Orbital Vanguard", score = 8.8, popularity = 1)
        val droppedStrong1 = animeEntity(201, "Dropped Strong A", score = 9.2, popularity = 2)
        val droppedStrong2 = animeEntity(202, "Dropped Strong B", score = 9.0, popularity = 3)
        val droppedWeak = animeEntity(
            id = 203,
            title = "Dropped Weak Comedy",
            genres = "Action|Comedy",
            themes = "School",
            studios = "OtherStudio",
            synopsis = "High school comedy club organizes local festival games.",
            score = 6.0,
            popularity = 400
        )
        val normalEligible = (204..210).map { idx ->
            animeEntity(idx, "Starlight Squadron $idx", score = 8.6 - (idx - 204) * 0.05, popularity = idx)
        }

        db.animeDao().insertBatch(
            listOf(source, droppedStrong1, droppedStrong2, droppedWeak) + normalEligible
        )
        repo.setWatchStatus(201, WatchStatus.DROPPED)
        repo.setWatchStatus(202, WatchStatus.DROPPED)
        repo.setWatchStatus(203, WatchStatus.DROPPED)

        val detail200 = repo.observeAnimeDetail(200).first()!!
        val resurfaceBucket = (0L..32L).first { bucket ->
            repo.recommendationEngine.shouldAllowDroppedResurface(200, bucket)
        }
        val nonResurfaceBucket = (0L..32L).first { bucket ->
            !repo.recommendationEngine.shouldAllowDroppedResurface(200, bucket)
        }

        val normalRun = repo.getSimilarAnime(detail200, resurfaceBucket = nonResurfaceBucket)
        assertFalse(normalRun.any { it.animeId in setOf(201, 202, 203) })

        val resurfaceRun = repo.getSimilarAnime(detail200, resurfaceBucket = resurfaceBucket)
        val droppedReturned = resurfaceRun.filter { it.animeId in setOf(201, 202, 203) }
        assertEquals("At most 1 strong dropped entry should resurface", 1, droppedReturned.size)
        assertEquals(201, droppedReturned.single().animeId)
        assertTrue(droppedReturned.single().matchReason?.startsWith("Revisit") == true)
        assertFalse("Weak dropped entry should not resurface", resurfaceRun.any { it.animeId == 203 })

        // If only a weak dropped entry exists, even on a resurface bucket nothing weak resurfaces
        val weakOnlyRecs = repo.getSimilarAnime(
            detail = detail200,
            excludedAnimeIds = emptySet(),
            droppedAnimeIds = setOf(203),
            resurfaceBucket = resurfaceBucket
        )
        assertFalse(weakOnlyRecs.any { it.animeId == 203 })
    }

    @Test
    fun detailsViewModel_reactsToLibraryStatusChangesAndIgnoresCoverOnlyUpdates(): Unit = runBlocking {
        val db = createInMemoryDb()
        val jikanCalls = AtomicInteger(0)
        val countingJikan = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse {
                jikanCalls.incrementAndGet()
                return JikanAnimeResponse(
                    JikanAnimeData(
                        malId = animeId,
                        images = JikanImages(
                            jpg = JikanImageUrls(
                                imageUrl = "https://cdn.myanimelist.net/images/anime/$animeId.jpg",
                                smallImageUrl = null,
                                largeImageUrl = "https://cdn.myanimelist.net/images/anime/${animeId}l.jpg"
                            ),
                            webp = null
                        )
                    )
                )
            }
        }
        val (repo, _) = createRepository(db, tempFolder.newFile("reactive_details.preferences_pb"), countingJikan)

        db.animeDao().insertBatch(
            listOf(
                animeEntity(300, "Source Gundam Seed", coverUrl = null),
                animeEntity(301, "Neighbor Star Wing", score = 9.0, coverUrl = null),
                animeEntity(302, "Backup Nebula Zero", score = 8.5, coverUrl = "https://cdn.myanimelist.net/images/anime/302.jpg")
            )
        )

        val detailsVm = managedViewModel("details_300") { DetailsViewModel(300, repo) }
        val initial = awaitState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
        }
        assertTrue(initial.similarAnime.any { it.animeId == 301 })
        assertTrue(initial.similarAnime.any { it.animeId == 302 })

        // Cover-only update preserves recommendation set & updates cover without invalidating
        repo.fetchCoverIfMissing(301, highPriority = true)
        val afterCover = awaitState(detailsVm.uiState) {
            it.similarAnime.firstOrNull { rec -> rec.animeId == 301 }?.coverUrl ==
                "https://cdn.myanimelist.net/images/anime/301l.jpg"
        }
        assertEquals(listOf(301, 302), afterCover.similarAnime.map { it.animeId })

        // Marking 301 as WATCHED immediately removes it from Similar Anime
        repo.setWatchStatus(301, WatchStatus.WATCHED)
        val afterWatched = awaitState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.none { rec -> rec.animeId == 301 }
        }
        assertEquals(listOf(302), afterWatched.similarAnime.map { it.animeId })

        // Moving 301 to ON_HOLD immediately restores it to Similar Anime
        repo.setWatchStatus(301, WatchStatus.ON_HOLD)
        val afterOnHold = awaitState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
        }
        assertEquals(listOf(301, 302), afterOnHold.similarAnime.map { it.animeId })
    }

    @Test
    fun detailsViewModel_rapidStatusChanges_coalesceCancelObsoleteAndMatchFinalStatus(): Unit = runBlocking {
        val db = createInMemoryDb()
        val fakeEngine = FakeDelayedRecommendationEngine(db = db)
        val coverService = object : JikanApiService {
            override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(
                JikanAnimeData(
                    malId = animeId,
                    images = JikanImages(
                        jpg = JikanImageUrls(
                            imageUrl = "https://cdn.myanimelist.net/images/anime/$animeId.jpg",
                            smallImageUrl = null,
                            largeImageUrl = "https://cdn.myanimelist.net/images/anime/${animeId}l.jpg"
                        ),
                        webp = null
                    )
                )
            )
        }
        val (repo, _) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("rapid_status_prefs.preferences_pb"),
            jikan = coverService,
            recommendationEngine = fakeEngine
        )

        db.animeDao().insertBatch(
            listOf(
                animeEntity(300, "Source Gundam Seed", coverUrl = null),
                animeEntity(301, "Neighbor Star Wing", score = 9.0, coverUrl = null),
                animeEntity(302, "Backup Nebula Zero", score = 8.5),
                animeEntity(303, "Frontier Zeta Orbit", score = 8.2)
            )
        )

        val detailsVm = managedViewModel("rapid_details_300") { DetailsViewModel(300, repo) }
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect {}
        }
        try {
            val initial = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
            }
            assertEquals(listOf(301, 302, 303), initial.similarAnime.map { it.animeId })
            val callsAfterInitial = fakeEngine.startedCount.get()

            // Cover-only Room updates on the detail anime itself (300) and neighbor (301) must NOT trigger recomputation
            repo.fetchCoverIfMissing(300, highPriority = true)
            repo.fetchCoverIfMissing(301, highPriority = true)
            val afterCovers = awaitState(detailsVm.uiState) {
                it.anime?.coverUrl == "https://cdn.myanimelist.net/images/anime/300l.jpg" &&
                    it.similarAnime.firstOrNull { rec -> rec.animeId == 301 }?.coverUrl ==
                    "https://cdn.myanimelist.net/images/anime/301l.jpg"
            }
            assertEquals(listOf(301, 302, 303), afterCovers.similarAnime.map { it.animeId })
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
            assertEquals(
                "Cover-only Room updates must not recompute Similar Anime",
                callsAfterInitial,
                fakeEngine.startedCount.get()
            )

            // Phase 1: Hold WATCHING computation deterministically on releaseGate, then rapidly toggle 7 times ending in WATCHED
            val watchingStarted = CompletableDeferred<Unit>()
            val watchingRelease = CompletableDeferred<Unit>()
            fakeEngine.startedGate.set(watchingStarted)
            fakeEngine.releaseGate.set(watchingRelease)
            repo.setWatchStatus(301, WatchStatus.WATCHING)
            awaitCondition(message = "Timed out waiting for WATCHING computation to start") {
                watchingStarted.isCompleted
            }

            // While WATCHING computation is suspended, 301 must already be excluded from visible items
            val loadingState = awaitState(detailsVm.uiState) { it.isLoadingSimilar }
            assertFalse(
                "WATCHING entry must never remain visible during loading",
                loadingState.similarAnime.any { it.animeId == 301 }
            )

            // Rapidly toggle status 7 times while WATCHING is held suspended, ending on WATCHED
            val rapidStatuses = listOf(
                WatchStatus.PLANNED,
                WatchStatus.ON_HOLD,
                WatchStatus.DROPPED,
                WatchStatus.WATCHED,
                WatchStatus.PLANNED,
                WatchStatus.WATCHING,
                WatchStatus.WATCHED
            )
            for (status in rapidStatuses) {
                repo.setWatchStatus(301, status)
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(15, TimeUnit.MILLISECONDS)
            }

            // Hold the replacement WATCHED computation too, so we can prove obsolete WATCHING was cancelled BEFORE WATCHED finishes
            val watchedStarted = CompletableDeferred<Unit>()
            val watchedRelease = CompletableDeferred<Unit>()
            fakeEngine.startedGate.set(watchedStarted)
            fakeEngine.releaseGate.set(watchedRelease)
            awaitCondition(message = "Expected obsolete WATCHING computation to be cancelled") {
                fakeEngine.cancelledCount.get() >= 1 && watchedStarted.isCompleted
            }
            watchedRelease.complete(Unit)

            val settledWatched = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar &&
                    it.anime?.animeId == 300 &&
                    it.similarAnime.none { rec -> rec.animeId == 301 } &&
                    it.similarAnime.any { rec -> rec.animeId == 302 }
            }
            assertFalse(settledWatched.isLoadingSimilar)
            assertFalse(settledWatched.similarAnime.any { it.animeId == 301 })
            assertEquals(listOf(302, 303), settledWatched.similarAnime.map { it.animeId })
            assertTrue(
                "Debounce + cancellation should prevent completing all 7 intermediate statuses",
                fakeEngine.completedCount.get() <= 4
            )

            // Phase 2: Exact K1 -> K2 (held suspended & proven cancelled BEFORE K1 is released) -> K1
            repo.setWatchStatus(301, WatchStatus.PLANNED)
            awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
            }

            val k2Started = CompletableDeferred<Unit>()
            val k2Release = CompletableDeferred<Unit>()
            fakeEngine.startedGate.set(k2Started)
            fakeEngine.releaseGate.set(k2Release)
            val cancellationsBefore = fakeEngine.cancelledCount.get()
            repo.setWatchStatus(301, WatchStatus.WATCHED)
            awaitCondition(message = "Timed out waiting for K2 recomputation to start") {
                k2Started.isCompleted
            }

            // Arm release gate for replacement K1 request so we verify K2 is cancelled before K1 completes
            val k1Started = CompletableDeferred<Unit>()
            val k1Release = CompletableDeferred<Unit>()
            fakeEngine.startedGate.set(k1Started)
            fakeEngine.releaseGate.set(k1Release)
            repo.setWatchStatus(301, WatchStatus.PLANNED)

            awaitCondition(message = "K2 must be cancelled before replacement K1 completes") {
                fakeEngine.cancelledCount.get() > cancellationsBefore && k1Started.isCompleted
            }
            k1Release.complete(Unit)

            val restoredK1 = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
            }
            assertFalse(restoredK1.isLoadingSimilar)
            assertEquals(listOf(301, 302, 303), restoredK1.similarAnime.map { it.animeId })
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun detailsViewModel_recommendationErrorCompletesCleanlyWithoutStaleExclusionsOrPermanentLoading(): Unit = runBlocking {
        val db = createInMemoryDb()
        val fakeEngine = FakeDelayedRecommendationEngine(db = db, artificialDelayMs = 40L)
        val (repo, _) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("error_recovery_prefs.preferences_pb"),
            recommendationEngine = fakeEngine
        )

        db.animeDao().insertBatch(
            listOf(
                animeEntity(300, "Source Gundam Seed"),
                animeEntity(301, "Neighbor Star Wing", score = 9.0),
                animeEntity(302, "Backup Nebula Zero", score = 8.5)
            )
        )

        val detailsVm = managedViewModel("error_details_300") { DetailsViewModel(300, repo) }
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect {}
        }
        try {
            val initial = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
            }
            assertEquals(listOf(301, 302), initial.similarAnime.map { it.animeId })
            val callsBeforeError = fakeEngine.startedCount.get()

            // Force recommendation engine error when marking 301 WATCHED
            fakeEngine.shouldThrowError.set(true)
            repo.setWatchStatus(301, WatchStatus.WATCHED)

            val afterError = awaitState(detailsVm.uiState) {
                fakeEngine.startedCount.get() > callsBeforeError && !it.isLoadingSimilar
            }
            assertFalse("Error must clear isLoadingSimilar instead of hanging", afterError.isLoadingSimilar)
            assertFalse(
                "WATCHED title 301 must not remain in visible recommendations after error",
                afterError.similarAnime.any { it.animeId == 301 }
            )

            // Recover on subsequent valid status transition back to PLANNED
            fakeEngine.shouldThrowError.set(false)
            repo.setWatchStatus(301, WatchStatus.PLANNED)
            val recovered = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 301 }
            }
            assertEquals(listOf(301, 302), recovered.similarAnime.map { it.animeId })
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun detailsViewModel_resubscriptionAfterStopTimeout_preventsStaleReplayAndEmptyRailFlicker(): Unit = runBlocking {
        val db = createInMemoryDb()
        val fakeEngine = FakeDelayedRecommendationEngine(db = db, artificialDelayMs = 40L)
        val (repo, prefs) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("reentry_prefs.preferences_pb"),
            recommendationEngine = fakeEngine
        )
        prefs.setIncludeExplicitContent(true)

        db.animeDao().insertBatch(
            listOf(
                animeEntity(300, "Source Gundam Seed"),
                animeEntity(301, "Neighbor Star Wing", score = 9.0),
                animeEntity(302, "Backup Nebula Zero", score = 8.5),
                AnimeEntity(
                    animeId = 303,
                    title = "Explicit Space OAV",
                    englishTitle = "Explicit Space OAV",
                    japaneseTitle = null,
                    synopsis = "Space bounty hunters explore orbital stations.",
                    type = "OVA",
                    source = "Original",
                    episodes = 2,
                    status = "Finished Airing",
                    duration = "25 min",
                    rating = "Rx - Hentai",
                    year = 2015,
                    season = "Spring",
                    score = 8.1,
                    scoredBy = 10000,
                    members = 25000,
                    favorites = 500,
                    rank = 900,
                    popularity = 400,
                    genresCsv = "Action|Sci-Fi|Hentai",
                    themesCsv = "Space",
                    demographicsCsv = "",
                    studiosCsv = "Sunrise",
                    genresToken = "|Action|Sci-Fi|Hentai|",
                    themesToken = "|Space|",
                    demographicsToken = "",
                    studiosToken = "|Sunrise|",
                    searchNormalized = "explicit space oav",
                    coverUrl = "https://cdn.myanimelist.net/images/anime/303.jpg"
                )
            )
        )

        val detailsVm = managedViewModel("reentry_details_300") { DetailsViewModel(300, repo) }

        // 1. Initial load includes 301 (NONE) and 303 (explicit allowed)
        val firstPass = awaitState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.map { r -> r.animeId }.containsAll(listOf(301, 302, 303))
        }
        assertEquals(listOf(301, 302, 303), firstPass.similarAnime.map { it.animeId })
        val callsAfterInitial = fakeEngine.startedCount.get()

        // Allow WhileSubscribed(5000, replayExpirationMillis = 0) to expire completely
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(5200, TimeUnit.MILLISECONDS)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "Expired replay should reset cached uiState to loading with no stale items",
            detailsVm.uiState.value.similarAnime.isEmpty() && detailsVm.uiState.value.isLoadingSimilar
        )

        // 2. Re-enter when NOTHING changed: must show existing items immediately without empty-rail flicker or recomputation
        val observedUnchanged = mutableListOf<DetailsUiState>()
        val unchangedJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect { observedUnchanged.add(it) }
        }
        try {
            val settledUnchanged = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.map { r -> r.animeId } == listOf(301, 302, 303)
            }
            assertEquals(listOf(301, 302, 303), settledUnchanged.similarAnime.map { it.animeId })

            // Keep unchangedJob actively collecting past SIMILAR_DEBOUNCE_MS (150ms) to verify flatMapLatest cache-hit path
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(50)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val nonInitialStates = observedUnchanged.filter { !it.isLoading }
            assertTrue("Expected loaded UI states on re-entry", nonInitialStates.isNotEmpty())
            assertTrue(
                "Unchanged re-entry must never flash an empty Similar Anime rail",
                nonInitialStates.all { it.similarAnime.map { r -> r.animeId } == listOf(301, 302, 303) && !it.isLoadingSimilar }
            )
            assertEquals(
                "Unchanged re-entry must not recompute recommendations",
                callsAfterInitial,
                fakeEngine.startedCount.get()
            )
        } finally {
            withContext(NonCancellable) {
                unchangedJob.cancelAndJoin()
            }
        }

        // Expire WhileSubscribed(5000) again, then mutate WATCHED + explicit OFF while away
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(5200, TimeUnit.MILLISECONDS)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        repo.setWatchStatus(301, WatchStatus.WATCHED)
        prefs.setIncludeExplicitContent(false)

        // 3. Re-enter after mutations: no emission may ever contain WATCHED 301 or disallowed explicit 303
        val observedMutated = mutableListOf<DetailsUiState>()
        val mutatedJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect { observedMutated.add(it) }
        }
        try {
            val settledMutated = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.map { r -> r.animeId } == listOf(302)
            }
            assertEquals(listOf(302), settledMutated.similarAnime.map { it.animeId })
            assertTrue(
                "No emission upon re-entry may expose stale WATCHED 301 or disallowed explicit 303",
                observedMutated.none { state ->
                    state.similarAnime.any { it.animeId == 301 || it.animeId == 303 }
                }
            )
        } finally {
            withContext(NonCancellable) {
                mutatedJob.cancelAndJoin()
            }
        }
    }

    @Test
    fun detailsViewModel_stopTimeoutDuringInFlightComputation_cancelsResetsAndRecoversOnResubscribe(): Unit = runBlocking {
        val db = createInMemoryDb()
        val fakeEngine = FakeDelayedRecommendationEngine(db = db)
        val (repo, _) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("timeout_inflight_prefs.preferences_pb"),
            recommendationEngine = fakeEngine
        )

        db.animeDao().insertBatch(
            listOf(
                animeEntity(300, "Source Gundam Seed"),
                animeEntity(301, "Neighbor Star Wing", score = 9.0),
                animeEntity(302, "Backup Nebula Zero", score = 8.5),
                animeEntity(303, "Frontier Zeta Orbit", score = 8.2)
            )
        )

        val detailsVm = managedViewModel("timeout_inflight_300") { DetailsViewModel(300, repo) }

        // 1. Start collecting uiState and settle initial K1 load (with no flatMapLatest cancellations)
        val activeCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect {}
        }
        try {
            val initial = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.map { r -> r.animeId } == listOf(301, 302, 303)
            }
            assertEquals(listOf(301, 302, 303), initial.similarAnime.map { it.animeId })
            assertEquals(0, fakeEngine.cancelledCount.get())
            assertEquals(1, fakeEngine.completedCount.get())

            // 2-3. Trigger a fresh status change (WATCHED -> K2) and hold its computation suspended via releaseGate
            val k2Started = CompletableDeferred<Unit>()
            val k2Release = CompletableDeferred<Unit>()
            fakeEngine.startedGate.set(k2Started)
            fakeEngine.releaseGate.set(k2Release)
            repo.setWatchStatus(301, WatchStatus.WATCHED)
            awaitCondition(message = "Timed out waiting for K2 computation to start") {
                k2Started.isCompleted
            }
            // Confirm no flatMapLatest status cancellation occurred when starting K2 after settled K1
            assertEquals(
                "No flatMapLatest cancellation should occur before stop timeout",
                0,
                fakeEngine.cancelledCount.get()
            )
        } finally {
            // 4. Cancel all uiState collectors cleanly
            withContext(NonCancellable) {
                activeCollector.cancelAndJoin()
            }
        }

        // Within the 5000ms grace period, the active computation must remain suspended and uncancelled
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1000, TimeUnit.MILLISECONDS)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "In-flight computation must not be cancelled before 5000ms stop timeout",
            0,
            fakeEngine.cancelledCount.get()
        )

        // 5. Advance beyond 5000ms WhileSubscribed stop timeout (1000 + 4200 = 5200ms total)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(4200, TimeUnit.MILLISECONDS)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // 6. Verify WhileSubscribed lifecycle timeout cancelled the active computation
        awaitCondition(message = "Expected WhileSubscribed timeout to cancel active in-flight computation") {
            fakeEngine.cancelledCount.get() == 1
        }
        assertEquals(1, fakeEngine.completedCount.get())

        // 7. Verify uiState resets to initial loading state with no stale Similar Anime entries
        assertTrue(
            "Expired WhileSubscribed replay must reset uiState to initial loading state with empty recommendations",
            detailsVm.uiState.value.anime == null &&
                detailsVm.uiState.value.isLoading &&
                detailsVm.uiState.value.isLoadingSimilar &&
                detailsVm.uiState.value.similarAnime.isEmpty()
        )

        // 8. Re-subscribe with a fresh gate on the replacement computation
        val freshStarted = CompletableDeferred<Unit>()
        val freshRelease = CompletableDeferred<Unit>()
        fakeEngine.startedGate.set(freshStarted)
        fakeEngine.releaseGate.set(freshRelease)

        val observedResubscribed = mutableListOf<DetailsUiState>()
        val resubscribedJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect { observedResubscribed.add(it) }
        }
        try {
            awaitCondition(message = "Timed out waiting for fresh computation after re-subscribe") {
                freshStarted.isCompleted
            }
            assertTrue(
                "Cancelled K2 and pre-departure K1 item 301 must remain invisible while fresh computation is in-flight",
                observedResubscribed.none { state -> state.similarAnime.any { it.animeId == 301 } }
            )

            // 9. Allow the fresh computation to complete
            freshRelease.complete(Unit)

            // 10. Verify correct recommendations appear, loading ends, and cancelled request never overwrites result
            val settledFresh = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.map { r -> r.animeId } == listOf(302, 303)
            }
            assertFalse(settledFresh.isLoadingSimilar)
            assertEquals(listOf(302, 303), settledFresh.similarAnime.map { it.animeId })
            assertEquals(2, fakeEngine.completedCount.get())
            assertEquals(1, fakeEngine.cancelledCount.get())
            assertTrue(
                "No emission after re-subscription may expose WATCHED 301",
                observedResubscribed.none { state -> state.similarAnime.any { it.animeId == 301 } }
            )
        } finally {
            withContext(NonCancellable) {
                resubscribedJob.cancelAndJoin()
            }
        }
    }

    @Test
    fun droppedResurfaceHistory_persistsAcrossRecreation_preventsSameWindowRepeat_andStaysOutOfBackups(): Unit = runBlocking {
        val db = createInMemoryDb()
        val prefsFile = tempFolder.newFile("dropped_persist.preferences_pb")
        val source = animeEntity(400, "Orbital Vanguard", score = 8.9, popularity = 1)
        val droppedA = animeEntity(401, "Dropped Alpha", score = 9.2, popularity = 2)
        val droppedB = animeEntity(402, "Dropped Beta", score = 9.0, popularity = 3)
        val normalTitles = (403..408).map { id ->
            animeEntity(id, "Starlight Wing $id", score = 8.5 - (id - 403) * 0.05, popularity = id)
        }
        db.animeDao().insertBatch(listOf(source, droppedA, droppedB) + normalTitles)

        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val activeWindow = (10L..60L).first { w ->
            RecommendationEngine(db.animeDao()).shouldAllowDroppedResurface(400, w)
        }
        val testClock = MutableTestClock(activeWindow * windowMs + 60_000L)

        // Use a dedicated DataStore instance closed cleanly via scope before recreating repository/ViewModel
        val scope1 = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()
        )
        try {
            val prefs1 = UserPreferencesManager(
                UserPreferencesManager.createResilientDataStore(produceFile = { prefsFile }, scope = scope1)
            )
            val repo1 = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs1,
                jikanApiService = dummyJikan,
                connectivityMonitor = MutableConnectivityMonitor(true),
                recommendationEngine = RecommendationEngine(db.animeDao(), testClock),
                clock = testClock
            )
            repo1.setWatchStatus(401, WatchStatus.DROPPED)
            repo1.setWatchStatus(402, WatchStatus.DROPPED)

            val vm1 = DetailsViewModel(400, repo1)
            val collector1 = launch(start = CoroutineStart.UNDISPATCHED) { vm1.uiState.collect {} }
            try {
                val settled1 = awaitState(vm1.uiState) {
                    !it.isLoadingSimilar && it.similarAnime.isNotEmpty()
                }
                val droppedInFirst = settled1.similarAnime.filter { it.animeId in setOf(401, 402) }
                assertEquals("Exactly one Dropped title should resurface on initial visit", 1, droppedInFirst.size)
                assertEquals(401, droppedInFirst.single().animeId)

                val persisted1 = prefs1.getDroppedResurfaceHistory()
                assertEquals(listOf(401), persisted1.lastDroppedSurfacedIds)
                assertEquals(activeWindow, persisted1.lastDroppedWindow)

                // Backups must never include ephemeral Dropped resurfacing history
                val (backupJson, _) = repo1.backupCoordinator.exportJson(testClock.millis())
                assertFalse(backupJson.contains("lastDroppedSurfacedIds"))
                assertFalse(backupJson.contains("lastDroppedWindow"))
                assertFalse(backupJson.contains("last_dropped_surfaced_ids"))
                assertFalse(backupJson.contains("last_dropped_window"))
            } finally {
                withContext(NonCancellable) { collector1.cancelAndJoin() }
            }
        } finally {
            withContext(NonCancellable) {
                scope1.coroutineContext[Job]?.cancelAndJoin()
            }
        }

        // Simulate app restart / ordinary details-screen re-entry in the SAME 6-hour window
        val scope2 = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()
        )
        try {
            val prefs2 = UserPreferencesManager(
                UserPreferencesManager.createResilientDataStore(produceFile = { prefsFile }, scope = scope2)
            )
            val repo2 = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs2,
                jikanApiService = dummyJikan,
                connectivityMonitor = MutableConnectivityMonitor(true),
                recommendationEngine = RecommendationEngine(db.animeDao(), testClock),
                clock = testClock
            )
            val persistedAfterRestart = prefs2.getDroppedResurfaceHistory()
            assertEquals(listOf(401), persistedAfterRestart.lastDroppedSurfacedIds)
            assertEquals(activeWindow, persistedAfterRestart.lastDroppedWindow)

            val vm2 = DetailsViewModel(400, repo2)
            val settled2 = awaitState(vm2.uiState) {
                !it.isLoadingSimilar && it.similarAnime.isNotEmpty()
            }
            assertFalse(
                "Ordinary re-entry in same 6-hour window must not repeatedly resurface Dropped items",
                settled2.similarAnime.any { it.animeId in setOf(401, 402) }
            )
        } finally {
            withContext(NonCancellable) {
                scope2.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun droppedResurfaceHistory_rotatesAcrossWindows_andHandlesSingleOrNoEligibleCandidate(): Unit = runBlocking {
        val db = createInMemoryDb()
        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val activeWindows = (1L..120L).filter { w ->
            RecommendationEngine(db.animeDao()).shouldAllowDroppedResurface(450, w)
        }
        assertTrue("Need at least 3 active resurfacing windows for test", activeWindows.size >= 3)
        val w1 = activeWindows[0]
        val w2 = activeWindows[1]
        val w3 = activeWindows[2]

        val testClock = MutableTestClock(w1 * windowMs + 10_000L)
        val (repo, prefs) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("rotation_prefs.preferences_pb"),
            clock = testClock
        )

        val source = animeEntity(450, "Valkyrie Horizon", score = 8.8, popularity = 1)
        val dropped1 = animeEntity(451, "Dropped Top One", score = 9.2, popularity = 2)
        val dropped2 = animeEntity(452, "Dropped Second Two", score = 9.0, popularity = 3)
        val droppedWeak = animeEntity(
            id = 453,
            title = "Dropped Weak Slice",
            genres = "Comedy|Slice of Life",
            themes = "School",
            studios = "Kyoto Animation",
            synopsis = "Lighthearted school bake sale.",
            score = 5.8,
            popularity = 900
        )
        val droppedSameFranchise = animeEntity(454, "Valkyrie Horizon: Special Edition", score = 9.4, popularity = 4)
        val normalTitles = (455..462).map { id ->
            animeEntity(id, "Comet Division $id", score = 8.4 - (id - 455) * 0.05, popularity = id)
        }
        db.animeDao().insertBatch(
            listOf(source, dropped1, dropped2, droppedWeak, droppedSameFranchise) + normalTitles
        )
        val detail450 = repo.observeAnimeDetail(450).first()!!

        // Edge case 1: No eligible strong non-franchise candidate (only weak + same-franchise dropped)
        repo.setWatchStatus(453, WatchStatus.DROPPED)
        repo.setWatchStatus(454, WatchStatus.DROPPED)
        val noEligibleRecs = repo.getSimilarAnime(detail450)
        assertFalse(noEligibleRecs.any { it.animeId in setOf(453, 454) })
        assertTrue(
            "History must remain untouched when no Dropped candidate qualifies",
            prefs.getDroppedResurfaceHistory().lastDroppedSurfacedIds.isEmpty() &&
                prefs.getDroppedResurfaceHistory().lastDroppedWindow == null
        )

        // Add eligible dropped1 & dropped2: W1 picks highest-scoring dropped1 (451)
        repo.setWatchStatus(451, WatchStatus.DROPPED)
        repo.setWatchStatus(452, WatchStatus.DROPPED)
        val w1Recs = repo.getSimilarAnime(detail450)
        val w1Dropped = w1Recs.filter { it.animeId in setOf(451, 452, 453, 454) }
        assertEquals(listOf(451), w1Dropped.map { it.animeId })

        // W2 excludes 451 from previous window and rotates to 452
        testClock.setMillis(w2 * windowMs + 10_000L)
        val w2Recs = repo.getSimilarAnime(detail450)
        val w2Dropped = w2Recs.filter { it.animeId in setOf(451, 452, 453, 454) }
        assertEquals(listOf(452), w2Dropped.map { it.animeId })
        assertEquals(listOf(451, 452), prefs.getDroppedResurfaceHistory().lastDroppedSurfacedIds)

        // W3 has all eligible candidates in history, so excludes most recent (452) and rotates back to 451
        testClock.setMillis(w3 * windowMs + 10_000L)
        val w3Recs = repo.getSimilarAnime(detail450)
        val w3Dropped = w3Recs.filter { it.animeId in setOf(451, 452, 453, 454) }
        assertEquals(listOf(451), w3Dropped.map { it.animeId })

        // Edge case 2: Only ONE eligible Dropped candidate (no-repeat-eligible-candidate) -> still resurfaces cleanly on a new window
        repo.setWatchStatus(452, WatchStatus.WATCHED)
        val w4 = activeWindows[3]
        testClock.setMillis(w4 * windowMs + 10_000L)
        val singleCandidateRecs = repo.getSimilarAnime(detail450)
        assertEquals(listOf(451), singleCandidateRecs.filter { it.animeId == 451 }.map { it.animeId })

        // Determinism check: identical fixed Clock inputs produce identical recommendation output
        val fixedClockA = Clock.fixed(Instant.ofEpochMilli(w2 * windowMs + 5000L), ZoneOffset.UTC)
        val fixedClockB = Clock.fixed(Instant.ofEpochMilli(w2 * windowMs + 5000L), ZoneOffset.UTC)
        val engineA = RecommendationEngine(db.animeDao(), fixedClockA)
        val engineB = RecommendationEngine(db.animeDao(), fixedClockB)
        val fixedOutA = engineA.getSimilarAnime(
            source = detail450,
            excludedAnimeIds = setOf(452),
            droppedAnimeIds = setOf(451),
            previouslySurfacedDroppedIds = listOf(452),
            lastResurfacedWindow = w1
        )
        val fixedOutB = engineB.getSimilarAnime(
            source = detail450,
            excludedAnimeIds = setOf(452),
            droppedAnimeIds = setOf(451),
            previouslySurfacedDroppedIds = listOf(452),
            lastResurfacedWindow = w1
        )
        assertEquals(fixedOutA.map { it.animeId }, fixedOutB.map { it.animeId })
    }

    @Test
    fun detailsViewModel_windowBoundaryCrossingWhileOpen_refreshesDroppedResurfaceEligibility(): Unit = runBlocking {
        val db = createInMemoryDb()
        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val helperEngine = RecommendationEngine(db.animeDao())
        // Find boundary w0 (inactive) -> w1 = w0 + 1 (active), followed by next active window w2
        val w0 = (1L..120L).first { w ->
            !helperEngine.shouldAllowDroppedResurface(500, w) &&
                helperEngine.shouldAllowDroppedResurface(500, w + 1L)
        }
        val w1 = w0 + 1L
        val w2 = (w1 + 1L..240L).first { w ->
            helperEngine.shouldAllowDroppedResurface(500, w)
        }

        // Start 1 minute before the boundary between w0 and w1
        val initialTimeMs = (w0 + 1L) * windowMs - 60_000L
        val testClock = MutableTestClock(initialTimeMs)
        val (repo, _) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("open_window_refresh.preferences_pb"),
            clock = testClock
        )

        db.animeDao().insertBatch(
            listOf(
                animeEntity(500, "Astral Anchor", score = 8.9, popularity = 1),
                animeEntity(501, "Dropped Window One", score = 9.2, popularity = 2),
                animeEntity(502, "Dropped Window Two", score = 9.0, popularity = 3)
            ) + (503..508).map { id ->
                animeEntity(id, "Orbit Patrol $id", score = 8.4 - (id - 503) * 0.05, popularity = id)
            }
        )
        repo.setWatchStatus(501, WatchStatus.DROPPED)
        repo.setWatchStatus(502, WatchStatus.DROPPED)

        val detailsVm = managedViewModel("open_window_500") { DetailsViewModel(500, repo) }
        val activeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            detailsVm.uiState.collect {}
        }
        try {
            // In non-resurfacing w0, neither Dropped candidate appears
            val settledW0 = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.isNotEmpty()
            }
            assertTrue(settledW0.similarAnime.none { it.animeId in setOf(501, 502) })

            // Cross boundary into w1 while screen remains open: 501 resurfaces automatically
            testClock.setMillis(w1 * windowMs + 1_000L)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(70_000L, TimeUnit.MILLISECONDS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val settledW1 = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar && it.similarAnime.any { rec -> rec.animeId == 501 }
            }
            assertEquals(listOf(501), settledW1.similarAnime.filter { it.animeId in setOf(501, 502) }.map { it.animeId })

            // Advance injected Clock across subsequent 6-hour boundaries to w2 while keeping ViewModel open
            val deltaToW2Ms = (w2 - w1) * windowMs
            testClock.setMillis(w2 * windowMs + 1_000L)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(deltaToW2Ms, TimeUnit.MILLISECONDS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val settledW2 = awaitState(detailsVm.uiState) {
                !it.isLoadingSimilar &&
                    it.similarAnime.any { rec -> rec.animeId == 502 } &&
                    it.similarAnime.none { rec -> rec.animeId == 501 }
            }
            assertFalse(settledW2.isLoadingSimilar)
            assertEquals(listOf(502), settledW2.similarAnime.filter { it.animeId in setOf(501, 502) }.map { it.animeId })
        } finally {
            withContext(NonCancellable) {
                activeJob.cancelAndJoin()
            }
        }
    }

    @Test
    fun droppedResurfaceHistory_corruptedDataStoreFile_recoversSafelyWithoutLosingWatchlist(): Unit = runBlocking {
        val db = createInMemoryDb()
        val prefsFile = tempFolder.newFile("corrupted_prefs.preferences_pb")
        // Write genuine invalid protobuf bytes into the persisted DataStore file
        prefsFile.writeBytes("CORRUPTED_PROTOBUF_PAYLOAD_\u0000\u00FF\u007F_NOT_VALID".toByteArray())

        val source = animeEntity(600, "Corrupt Recovery Anchor", score = 8.9, popularity = 1)
        val watchedTitle = animeEntity(601, "Watched Preserved", score = 9.3, popularity = 2)
        val droppedTitle = animeEntity(602, "Dropped Recovery Candidate", score = 9.2, popularity = 3)
        val onHoldTitle = animeEntity(603, "OnHold Preserved", score = 8.8, popularity = 4)
        val normalTitles = (604..610).map { id ->
            animeEntity(id, "Clean Fleet $id", score = 8.5 - (id - 604) * 0.05, popularity = id)
        }
        db.animeDao().insertBatch(listOf(source, watchedTitle, droppedTitle, onHoldTitle) + normalTitles)

        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val activeWindow = (1L..60L).first { w ->
            RecommendationEngine(db.animeDao()).shouldAllowDroppedResurface(600, w)
        }
        val testClock = MutableTestClock(activeWindow * windowMs + 5_000L)

        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob()
        )
        try {
            val prefs = UserPreferencesManager(
                UserPreferencesManager.createResilientDataStore(produceFile = { prefsFile }, scope = scope)
            )
            val repo = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs,
                jikanApiService = dummyJikan,
                connectivityMonitor = MutableConnectivityMonitor(true),
                recommendationEngine = RecommendationEngine(db.animeDao(), testClock),
                clock = testClock
            )

            // Pre-existing Room library entries must remain untouched when DataStore is corrupted
            repo.setWatchStatus(601, WatchStatus.WATCHED)
            repo.setWatchStatus(602, WatchStatus.DROPPED)
            repo.setWatchStatus(603, WatchStatus.ON_HOLD)

            // Reading corrupted DataStore must not crash and must fall back to empty history & default prefs
            val recoveredHistory = prefs.getDroppedResurfaceHistory()
            val recoveredPrefs = prefs.getSnapshot()
            assertTrue(recoveredHistory.lastDroppedSurfacedIds.isEmpty())
            assertEquals(null, recoveredHistory.lastDroppedWindow)
            assertEquals(null, recoveredPrefs.includeExplicitContent)

            // Watchlist entries remain intact
            val watchlistStatuses = repo.observeWatchlistItems().first().associate { it.anime.animeId to it.status }
            assertEquals(WatchStatus.WATCHED, watchlistStatuses[601])
            assertEquals(WatchStatus.DROPPED, watchlistStatuses[602])
            assertEquals(WatchStatus.ON_HOLD, watchlistStatuses[603])

            // Resurfacing continues working and persists fresh valid history over the repaired DataStore
            val detail600 = repo.observeAnimeDetail(600).first()!!
            val recs = repo.getSimilarAnime(detail600)
            assertTrue(recs.any { it.animeId == 602 })
            assertFalse(recs.any { it.animeId == 601 })

            val persistedAfterRecovery = prefs.getDroppedResurfaceHistory()
            assertEquals(listOf(602), persistedAfterRecovery.lastDroppedSurfacedIds)
            assertEquals(activeWindow, persistedAfterRecovery.lastDroppedWindow)
        } finally {
            withContext(NonCancellable) {
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun droppedResurfaceHistory_concurrentRepositoriesShareLock_andRejectStaleWindowOverwrites(): Unit = runBlocking {
        val db = createInMemoryDb()
        val helperEngine = RecommendationEngine(db.animeDao())
        val w1 = (1L..200L).first { w ->
            helperEngine.shouldAllowDroppedResurface(700, w) &&
                helperEngine.shouldAllowDroppedResurface(705, w)
        }
        val w2 = (w1 + 1L..400L).first { w ->
            helperEngine.shouldAllowDroppedResurface(705, w)
        }
        val w3 = (w2 + 1L..600L).first { w ->
            helperEngine.shouldAllowDroppedResurface(700, w)
        }

        val sourceA = animeEntity(700, "Nebula Citadel", score = 8.9, popularity = 1)
        val sourceB = animeEntity(705, "Solaris Frontier", score = 8.8, popularity = 2)
        val dropped1 = animeEntity(701, "Dropped Vanguard Alpha", score = 9.3, popularity = 3)
        val dropped2 = animeEntity(702, "Dropped Odyssey Beta", score = 9.1, popularity = 4)
        val normalNeighbors = (706..718).map { id ->
            animeEntity(id, "Orbital Escort $id", score = 8.5 - (id - 706) * 0.04, popularity = id)
        }
        db.animeDao().insertBatch(listOf(sourceA, sourceB, dropped1, dropped2) + normalNeighbors)

        val prefsFile = tempFolder.newFile("concurrent_shared_prefs.preferences_pb")
        val scope = CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        try {
            val sharedDataStore = UserPreferencesManager.createResilientDataStore(
                produceFile = { prefsFile },
                scope = scope
            )
            val prefs1 = UserPreferencesManager(sharedDataStore)
            val prefs2 = UserPreferencesManager(sharedDataStore)

            val engine1 = FakeDelayedRecommendationEngine(db = db)
            val engine2 = FakeDelayedRecommendationEngine(db = db)

            val repo1 = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs1,
                jikanApiService = dummyJikan,
                connectivityMonitor = MutableConnectivityMonitor(true),
                recommendationEngine = engine1
            )
            val repo2 = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs2,
                jikanApiService = dummyJikan,
                connectivityMonitor = MutableConnectivityMonitor(true),
                recommendationEngine = engine2
            )

            repo1.setWatchStatus(701, WatchStatus.DROPPED)
            repo1.setWatchStatus(702, WatchStatus.DROPPED)
            val detailA = repo1.observeAnimeDetail(700).first()!!
            val detailB = repo2.observeAnimeDetail(705).first()!!

            // Hold repo1 inside the shared Dropped resurface lock while repo2 requests a different source anime in W1
            val req1Started = CompletableDeferred<Unit>()
            val req1Release = CompletableDeferred<Unit>()
            engine1.startedGate.set(req1Started)
            engine1.releaseGate.set(req1Release)

            val deferred1 = async { repo1.getSimilarAnime(detailA, resurfaceBucket = w1) }
            awaitCondition(message = "Timed out waiting for repo1 to enter getSimilarAnime") {
                req1Started.isCompleted
            }

            val deferred2 = async { repo2.getSimilarAnime(detailB, resurfaceBucket = w1) }
            delay(80)
            assertEquals(
                "repo2 sharing the same DataStore must wait on the shared lock while repo1 is computing",
                0,
                engine2.startedCount.get()
            )

            req1Release.complete(Unit)
            val recs1 = deferred1.await()
            val recs2 = deferred2.await()

            val surfacedInReq1 = recs1.filter { it.animeId in setOf(701, 702) }
            val surfacedInReq2 = recs2.filter { it.animeId in setOf(701, 702) }
            assertEquals(listOf(701), surfacedInReq1.map { it.animeId })
            assertTrue(
                "Second concurrent repository request in the same window must not surface a second Dropped title",
                surfacedInReq2.isEmpty()
            )
            assertEquals(listOf(701), prefs2.getDroppedResurfaceHistory().lastDroppedSurfacedIds)
            assertEquals(w1, prefs2.getDroppedResurfaceHistory().lastDroppedWindow)

            // Verify cancelling a locked request releases the shared lock cleanly for subsequent callers
            val cancelStarted = CompletableDeferred<Unit>()
            val cancelRelease = CompletableDeferred<Unit>()
            engine1.startedGate.set(cancelStarted)
            engine1.releaseGate.set(cancelRelease)
            val cancelledDeferred = async { repo1.getSimilarAnime(detailA, resurfaceBucket = w2) }
            awaitCondition(message = "Timed out waiting for cancellable request to acquire lock") {
                cancelStarted.isCompleted
            }
            cancelledDeferred.cancelAndJoin()
            assertEquals(1, engine1.cancelledCount.get())

            // Next active window W2 proceeds cleanly through repo2 and rotates to 702
            val w2Recs = repo2.getSimilarAnime(detailB, resurfaceBucket = w2)
            assertEquals(listOf(702), w2Recs.filter { it.animeId in setOf(701, 702) }.map { it.animeId })
            assertEquals(listOf(701, 702), prefs1.getDroppedResurfaceHistory().lastDroppedSurfacedIds)
            assertEquals(w2, prefs1.getDroppedResurfaceHistory().lastDroppedWindow)

            // Late completion from older window W1 or duplicate write on consumed window W2 must not return Dropped items, move window backwards, or mutate history
            val staleRecs = repo1.getSimilarAnime(detailA, resurfaceBucket = w1)
            assertTrue(
                "Stale request for older window w1 must not return any Dropped candidate after w2 is persisted",
                staleRecs.none { it.animeId in setOf(701, 702) }
            )
            prefs1.recordDroppedResurface(animeId = 701, window = w1)
            prefs2.recordDroppedResurface(animeId = 799, window = w2)

            val historyAfterStale = prefs2.getDroppedResurfaceHistory()
            assertEquals(w2, historyAfterStale.lastDroppedWindow)
            assertEquals(listOf(701, 702), historyAfterStale.lastDroppedSurfacedIds)

            // Valid strictly newer window W3 (> W2) still resurfaces an eligible candidate cleanly
            val w3Recs = repo1.getSimilarAnime(detailA, resurfaceBucket = w3)
            assertEquals(listOf(701), w3Recs.filter { it.animeId in setOf(701, 702) }.map { it.animeId })
            val finalHistory = prefs2.getDroppedResurfaceHistory()
            assertEquals(w3, finalHistory.lastDroppedWindow)
            assertEquals(listOf(702, 701), finalHistory.lastDroppedSurfacedIds)
        } finally {
            withContext(NonCancellable) {
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun droppedResurfaceHistory_enforcesCrossAnimeSameWindowCooldown_untilNextEligibleWindow(): Unit = runBlocking {
        val db = createInMemoryDb()
        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val helperEngine = RecommendationEngine(db.animeDao())
        val w1 = (1L..200L).first { w ->
            helperEngine.shouldAllowDroppedResurface(720, w) &&
                helperEngine.shouldAllowDroppedResurface(724, w)
        }
        val w2 = (w1 + 1L..400L).first { w ->
            helperEngine.shouldAllowDroppedResurface(724, w)
        }

        val testClock = MutableTestClock(w1 * windowMs + 15_000L)
        val (repo, prefs) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("cross_anime_cooldown.preferences_pb"),
            clock = testClock
        )

        val sourceA = animeEntity(720, "Astral Anchor Alpha", score = 8.9, popularity = 1)
        val sourceB = animeEntity(724, "Crimson Horizon Bravo", score = 8.8, popularity = 2)
        val dropped1 = animeEntity(721, "Dropped Nova Prime", score = 9.3, popularity = 3)
        val dropped2 = animeEntity(722, "Dropped Eclipse Two", score = 9.1, popularity = 4)
        val normalNeighbors = (726..738).map { id ->
            animeEntity(id, "Starlight Sector $id", score = 8.4 - (id - 726) * 0.04, popularity = id)
        }
        db.animeDao().insertBatch(listOf(sourceA, sourceB, dropped1, dropped2) + normalNeighbors)
        repo.setWatchStatus(721, WatchStatus.DROPPED)
        repo.setWatchStatus(722, WatchStatus.DROPPED)

        val detailA = repo.observeAnimeDetail(720).first()!!
        val detailB = repo.observeAnimeDetail(724).first()!!

        // Source A surfaces 721 in W1
        val recsA = repo.getSimilarAnime(detailA)
        assertEquals(listOf(721), recsA.filter { it.animeId in setOf(721, 722) }.map { it.animeId })
        assertEquals(listOf(721), prefs.getDroppedResurfaceHistory().lastDroppedSurfacedIds)
        assertEquals(w1, prefs.getDroppedResurfaceHistory().lastDroppedWindow)

        // Different source B in the SAME window W1 must be suppressed even though shouldAllowDroppedResurface(724, w1) is true
        val recsBSameWindow = repo.getSimilarAnime(detailB)
        assertTrue(
            "Source B must not resurface a Dropped title in the same window already consumed by Source A",
            recsBSameWindow.none { it.animeId in setOf(721, 722) }
        )

        // Advancing to a later eligible window W2 permits Source B to resurface the rotated candidate 722
        testClock.setMillis(w2 * windowMs + 15_000L)
        val recsBNextWindow = repo.getSimilarAnime(detailB)
        assertEquals(listOf(722), recsBNextWindow.filter { it.animeId in setOf(721, 722) }.map { it.animeId })
        assertEquals(listOf(721, 722), prefs.getDroppedResurfaceHistory().lastDroppedSurfacedIds)
        assertEquals(w2, prefs.getDroppedResurfaceHistory().lastDroppedWindow)
    }

    @Test
    fun droppedResurfaceHistory_preservedAcrossBackupMergeAndReplaceRestore(): Unit = runBlocking {
        val db = createInMemoryDb()
        val windowMs = RecommendationEngine.DROPPED_RESURFACE_WINDOW_MS
        val activeWindow = (1L..100L).first { w ->
            RecommendationEngine(db.animeDao()).shouldAllowDroppedResurface(740, w)
        }
        val testClock = MutableTestClock(activeWindow * windowMs + 20_000L)
        val (repo, prefs) = createRepository(
            db = db,
            prefsFile = tempFolder.newFile("backup_preserve_dropped_history.preferences_pb"),
            clock = testClock
        )

        val entries = listOf(
            animeEntity(740, "Backup Source Alpha", score = 8.9, popularity = 1),
            animeEntity(741, "Local Watched Title", score = 9.0, popularity = 2),
            animeEntity(742, "Local Dropped Candidate", score = 9.2, popularity = 3),
            animeEntity(743, "Merge Watching Title", score = 8.6, popularity = 4),
            animeEntity(744, "Merge OnHold Title", score = 8.5, popularity = 5),
            animeEntity(745, "Replace Planned Title", score = 8.4, popularity = 6)
        ) + (746..756).map { id ->
            animeEntity(id, "Catalog Neighbor $id", score = 8.3 - (id - 746) * 0.04, popularity = id)
        }
        db.animeDao().insertBatch(entries)

        prefs.saveOnboardingPreferences(genres = setOf("Sci-Fi"), themes = setOf("Space"))
        repo.setWatchStatus(741, WatchStatus.WATCHED)
        repo.setWatchStatus(742, WatchStatus.DROPPED)

        val detail740 = repo.observeAnimeDetail(740).first()!!
        val initialRecs = repo.getSimilarAnime(detail740)
        assertEquals(listOf(742), initialRecs.filter { it.animeId == 742 }.map { it.animeId })

        val expectedHistory = prefs.getDroppedResurfaceHistory()
        assertEquals(listOf(742), expectedHistory.lastDroppedSurfacedIds)
        assertEquals(activeWindow, expectedHistory.lastDroppedWindow)

        // MERGE restore must merge watchlist & preferences while leaving Dropped history untouched
        val (mergeJson, _) = BackupCodec.encode(
            applicationId = BuildConfig.APPLICATION_ID,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            exportedAtEpochMs = testClock.millis(),
            entries = listOf(
                WatchlistEntryEntity(743, WatchStatus.WATCHING.name, false, null, 2_000L),
                WatchlistEntryEntity(744, WatchStatus.ON_HOLD.name, true, 9, 2_000L)
            ),
            preferences = UserPreferences(
                onboardingCompleted = true,
                preferredGenres = listOf("Drama"),
                preferredThemes = listOf("Psychological"),
                includeExplicitContent = false
            )
        )
        val mergeInspect = repo.backupCoordinator.inspectBackup(mergeJson.toByteArray()).getOrThrow()
        repo.backupCoordinator.restore(mergeInspect, RestoreMode.MERGE)

        val afterMergeWatchlist = repo.observeWatchlistItems().first().associateBy { it.anime.animeId }
        assertEquals(WatchStatus.WATCHED, afterMergeWatchlist[741]?.status)
        assertEquals(WatchStatus.DROPPED, afterMergeWatchlist[742]?.status)
        assertEquals(WatchStatus.WATCHING, afterMergeWatchlist[743]?.status)
        assertEquals(WatchStatus.ON_HOLD, afterMergeWatchlist[744]?.status)
        assertEquals(true, afterMergeWatchlist[744]?.isFavourite)
        assertEquals(9, afterMergeWatchlist[744]?.userRating)

        val afterMergePrefs = prefs.getSnapshot()
        assertEquals(listOf("Drama", "Sci-Fi"), afterMergePrefs.preferredGenres)
        assertEquals(listOf("Psychological", "Space"), afterMergePrefs.preferredThemes)
        assertEquals(expectedHistory, prefs.getDroppedResurfaceHistory())

        // REPLACE restore must replace watchlist & preferences while still leaving Dropped history untouched
        val (replaceJson, _) = BackupCodec.encode(
            applicationId = BuildConfig.APPLICATION_ID,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            exportedAtEpochMs = testClock.millis() + 1_000L,
            entries = listOf(
                WatchlistEntryEntity(745, WatchStatus.PLANNED.name, true, 8, 5_000L)
            ),
            preferences = UserPreferences(
                onboardingCompleted = true,
                preferredGenres = listOf("Mystery"),
                preferredThemes = listOf("Detective"),
                includeExplicitContent = true
            )
        )
        val replaceInspect = repo.backupCoordinator.inspectBackup(replaceJson.toByteArray()).getOrThrow()
        repo.backupCoordinator.restore(replaceInspect, RestoreMode.REPLACE)

        val afterReplaceWatchlist = repo.observeWatchlistItems().first().associateBy { it.anime.animeId }
        assertEquals(setOf(745), afterReplaceWatchlist.keys)
        assertEquals(WatchStatus.PLANNED, afterReplaceWatchlist[745]?.status)
        assertEquals(true, afterReplaceWatchlist[745]?.isFavourite)
        assertEquals(8, afterReplaceWatchlist[745]?.userRating)

        val afterReplacePrefs = prefs.getSnapshot()
        assertEquals(listOf("Mystery"), afterReplacePrefs.preferredGenres)
        assertEquals(listOf("Detective"), afterReplacePrefs.preferredThemes)
        assertEquals(true, afterReplacePrefs.includeExplicitContent)
        assertEquals(expectedHistory, prefs.getDroppedResurfaceHistory())
    }
}
