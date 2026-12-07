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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

    private fun createRepository(
        db: AniMendDatabase,
        prefsFile: File,
        jikan: JikanApiService = dummyJikan
    ): Pair<AnimeRepository, UserPreferencesManager> {
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        )
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = jikan,
            connectivityMonitor = MutableConnectivityMonitor(true)
        )
        return repo to prefs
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
            collectorJob.cancel()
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
}
