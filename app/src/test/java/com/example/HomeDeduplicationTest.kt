package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeSummary
import com.example.domain.model.WatchStatus
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.HomeUiState
import com.example.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeDeduplicationTest {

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

    private inline fun <reified T : ViewModel> createManagedViewModel(
        key: String,
        crossinline creator: () -> T
    ): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    private fun createInMemoryDb(): AniMendDatabase {
        return Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { openDatabases.add(it) }
    }

    private fun createRepository(
        db: AniMendDatabase,
        prefsFile: File
    ): Pair<AnimeRepository, UserPreferencesManager> {
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        )
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = dummyJikan,
            connectivityMonitor = MutableConnectivityMonitor(false)
        )
        return repo to prefs
    }

    private suspend fun <T> awaitUiState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 10_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = CoroutineScope(Dispatchers.Default).launch {
            stateFlow.collect { }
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
            val finalVal = stateFlow.value
            if (predicate(finalVal)) return finalVal
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for StateFlow; last value = $finalVal")
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun personalizedRecommendations_excludesFeaturedFromRecommendedAndPreservesOrder() = runBlocking {
        val db = createInMemoryDb()
        // Global top-rated item (id=900, Comedy) differs from user's personalized Fantasy/Drama matches (ids 226, 227, 228, 229)
        db.animeDao().insertBatch(
            listOf(
                animeEntity(900, "Global Top Comedy", genres = listOf("Comedy"), themes = emptyList(), score = 9.4, scoredBy = 50000, popularity = 1),
                animeEntity(226, "Elfen Lied", genres = listOf("Action", "Drama", "Horror"), themes = listOf("Psychological"), score = 8.9, scoredBy = 40000, popularity = 10),
                animeEntity(227, "Psycho Match Alpha", genres = listOf("Drama", "Horror"), themes = listOf("Psychological"), score = 8.5, scoredBy = 30000, popularity = 20),
                animeEntity(228, "Action Match Beta", genres = listOf("Action", "Drama"), themes = emptyList(), score = 8.2, scoredBy = 25000, popularity = 30),
                animeEntity(229, "Thriller Match Gamma", genres = listOf("Horror"), themes = listOf("Psychological"), score = 7.9, scoredBy = 20000, popularity = 40)
            )
        )
        val prefsFile = tempFolder.newFile("personalized_dedup.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(1)
        prefs.saveOnboardingPreferences(setOf("Action", "Drama", "Horror"), setOf("Psychological"))
        prefs.setIncludeExplicitContent(false)

        val rawExpected = repo.getPersonalizedHomeAnime(prefs.getSnapshot(), emptyList())
        assertTrue(rawExpected.size >= 4)
        assertEquals(226, rawExpected.first().animeId)

        val homeVm = createManagedViewModel("personalized") { HomeViewModel(repo) }
        val uiState = awaitUiState(homeVm.uiState) {
            it.featured?.animeId == rawExpected.first().animeId && it.recommended.isNotEmpty()
        }

        // Featured comes from first personalized recommendation (Elfen Lied), not Global Top Comedy
        assertNotNull(uiState.featured)
        assertEquals(rawExpected.first().animeId, uiState.featured?.animeId)
        assertTrue(uiState.hasTasteSignals)

        // Featured ID must not appear in Recommended For You
        assertFalse(uiState.recommended.any { it.animeId == uiState.featured?.animeId })

        // Remaining recommendations retain exact original ranking and relative order
        assertEquals(rawExpected.drop(1).map { it.animeId }, uiState.recommended.map { it.animeId })
    }

    @Test
    fun coldStartFallback_usesTopRatedWithoutDuplicatingFeaturedAndPreservesOrder() = runBlocking {
        val db = createInMemoryDb()
        val topRatedCatalog = (1..15).map { idx ->
            animeEntity(
                id = 1000 + idx,
                title = "Top Rated Series $idx",
                genres = listOf("Adventure"),
                themes = emptyList(),
                score = 9.5 - (idx * 0.1),
                scoredBy = 10_000,
                popularity = idx
            )
        }
        db.animeDao().insertBatch(topRatedCatalog)

        val prefsFile = tempFolder.newFile("cold_start.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(1)
        prefs.saveOnboardingPreferences(emptySet(), emptySet())
        prefs.setIncludeExplicitContent(false)

        val homeVm = createManagedViewModel("cold_start") { HomeViewModel(repo) }
        val uiState = awaitUiState(homeVm.uiState) {
            it.featured != null && it.topRated.size == 15
        }

        assertFalse(uiState.hasTasteSignals)
        assertEquals(1001, uiState.featured?.animeId)
        assertFalse(uiState.recommended.any { it.animeId == 1001 })
        assertEquals((1002..1013).toList(), uiState.recommended.map { it.animeId })
        assertEquals(12, uiState.recommended.size)
        // Top Rated rail itself stays intact for browsing
        assertEquals(15, uiState.topRated.size)
    }

    @Test
    fun singleItemRecommendationAndSingleItemColdStart_leaveRecommendedEmptyWithoutDuplicates() = runBlocking {
        // 1. Single personalized recommendation (even when an unmatching topRated exists)
        val db1 = createInMemoryDb()
        db1.animeDao().insertBatch(
            listOf(
                animeEntity(10, "Watched Seed", genres = listOf("Drama"), themes = emptyList(), score = 8.0, scoredBy = 10000, popularity = 5),
                animeEntity(20, "Solo Match", genres = listOf("Drama"), themes = emptyList(), score = 8.4, scoredBy = 10000, popularity = 10),
                animeEntity(30, "Unrelated Top Comedy", genres = listOf("Comedy"), themes = emptyList(), score = 9.2, scoredBy = 10000, popularity = 1)
            )
        )
        db1.watchlistDao().upsertEntry(WatchlistEntryEntity(10, WatchStatus.WATCHED.name, true, 9, 1000L))
        val (repo1, prefs1) = createRepository(db1, tempFolder.newFile("single_pers.preferences_pb"))
        prefs1.setImportCompleted(1)
        prefs1.saveOnboardingPreferences(setOf("Drama"), emptySet())
        prefs1.setIncludeExplicitContent(false)

        val homeVm1 = createManagedViewModel("single_pers") { HomeViewModel(repo1) }
        val state1 = awaitUiState(homeVm1.uiState) { it.featured?.animeId == 20 && it.topRated.size == 3 }
        assertEquals(20, state1.featured?.animeId)
        assertTrue("Single personalized rec must leave recommended empty", state1.recommended.isEmpty())

        // 2. Single cold-start item (empty recommendations + 1 topRated entry)
        val db2 = createInMemoryDb()
        db2.animeDao().insertBatch(
            listOf(
                animeEntity(50, "Sole Catalog Entry", genres = listOf("Action"), themes = emptyList(), score = 8.1, scoredBy = 8000, popularity = 1)
            )
        )
        val (repo2, prefs2) = createRepository(db2, tempFolder.newFile("single_cold.preferences_pb"))
        prefs2.setImportCompleted(1)
        prefs2.saveOnboardingPreferences(emptySet(), emptySet())
        prefs2.setIncludeExplicitContent(false)

        val homeVm2 = createManagedViewModel("single_cold") { HomeViewModel(repo2) }
        val state2 = awaitUiState(homeVm2.uiState) { it.featured != null && it.topRated.size == 1 }
        assertEquals(50, state2.featured?.animeId)
        assertTrue("Single cold-start entry must leave recommended empty", state2.recommended.isEmpty())
        assertEquals(1, state2.popular.size)
    }

    @Test
    fun emptyCatalog_handlesEmptyFeaturedAndEmptyRecommendedSafely() = runBlocking {
        val db = createInMemoryDb()
        val (repo, prefs) = createRepository(db, tempFolder.newFile("empty_catalog.preferences_pb"))
        prefs.setImportCompleted(1)
        prefs.saveOnboardingPreferences(emptySet(), emptySet())
        prefs.setIncludeExplicitContent(false)

        val homeVm = createManagedViewModel("empty_cat") { HomeViewModel(repo) }
        val state = awaitUiState(homeVm.uiState) {
            it.featured == null && it.recommended.isEmpty() && it.popular.isEmpty()
        }
        assertNull(state.featured)
        assertTrue(state.recommended.isEmpty())
    }

    @Test
    fun composeHomeScreen_rendersSingleFeaturedWithoutRecommendedRail_andHandlesEmptyAndSparseStates() {
        val solo = AnimeSummary(
            animeId = 226,
            title = "Elfen Lied",
            englishTitle = "Elfen Lied",
            japaneseTitle = "エルフェンリート",
            type = "TV",
            year = 2004,
            score = 7.47,
            rank = 2000,
            popularity = 70,
            genres = listOf("Action", "Drama", "Horror"),
            themes = listOf("Psychological"),
            studios = listOf("Arms"),
            coverUrl = null
        )

        var currentUiState by mutableStateOf(
            HomeUiState(
                featured = solo,
                recommended = emptyList(),
                popular = listOf(solo),
                topRated = listOf(solo),
                hasTasteSignals = true
            )
        )

        composeRule.setContent {
            AniMendTheme {
                HomeScreen(
                    uiState = currentUiState,
                    onAnimeClick = {},
                    onSearchClick = {},
                    onSelectGenre = {},
                    onExploreDiscover = { _, _ -> },
                    onRequestCover = {}
                )
            }
        }

        // Featured section renders solo anime; Recommended For You section is omitted so zero duplicates appear
        composeRule.onNodeWithTag("home_featured_section").assertIsDisplayed()
        composeRule.onNodeWithTag("home_featured_button").assertIsDisplayed()
        composeRule.onAllNodes(
            hasText("Elfen Lied") and hasAnyAncestor(hasTestTag("home_featured_section"))
        ).onFirst().assertIsDisplayed()
        composeRule.onNodeWithTag("home_recommended_section").assertDoesNotExist()
        // Other rails remain intact so sparse Home does not collapse
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Widely Popular"))
        composeRule.onNodeWithText("Widely Popular").assertIsDisplayed()

        // Empty state also renders safely without crashing or showing Recommended For You
        composeRule.runOnUiThread {
            currentUiState = HomeUiState()
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("home_featured_section").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("home_recommended_section").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("home_search_entry").assertIsDisplayed()
    }

    private fun animeEntity(
        id: Int,
        title: String,
        genres: List<String>,
        themes: List<String>,
        score: Double,
        scoredBy: Int,
        popularity: Int
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Synopsis for $title.",
        type = "TV",
        source = "Manga",
        episodes = 13,
        status = "Finished Airing",
        duration = "24 min",
        rating = "R - 17+",
        year = 2021,
        season = "Spring",
        score = score,
        scoredBy = scoredBy,
        members = 200000,
        favorites = 5000,
        rank = popularity,
        popularity = popularity,
        genresCsv = genres.joinToString("|"),
        themesCsv = themes.joinToString("|"),
        demographicsCsv = "",
        studiosCsv = "Test Studio",
        genresToken = if (genres.isEmpty()) "" else genres.joinToString("|", "|", "|"),
        themesToken = if (themes.isEmpty()) "" else themes.joinToString("|", "|", "|"),
        demographicsToken = "",
        studiosToken = "|Test Studio|",
        coverUrl = null
    )
}
