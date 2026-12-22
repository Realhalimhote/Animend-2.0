// Verifies the app works with a catalogue that has no score, rank or rating.
package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AniMendDatabase
import com.example.data.local.dao.AnimeCandidateTuple
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.local.query.DiscoverQueryBuilder
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.AnimeDetail
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import com.example.domain.model.WatchStatus
import com.example.domain.recommendation.RecommendationEngine
import com.example.ui.screens.AnimeDetailsScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.DetailsUiState
import com.example.ui.viewmodel.DiscoverUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScorelessCatalogueBehaviorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private val openDbs = mutableListOf<AniMendDatabase>()

    private val fixedClock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createEnv(): Pair<AnimeRepository, AniMendDatabase> {
        val db = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }
        val prefsFile = tempFolder.newFile("scoreless_prefs_${System.nanoTime()}.preferences_pb")
        val prefs = UserPreferencesManager(PreferenceDataStoreFactory.create(produceFile = { prefsFile }))
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock
        )
        return repo to db
    }

    private fun scorelessEntity(
        id: Int,
        title: String,
        year: Int? = 2024,
        popularity: Int? = id,
        genres: List<String> = emptyList(),
        themes: List<String> = emptyList(),
        studios: List<String> = emptyList(),
        type: String = "TV",
        rating: String? = null,
        synopsis: String? = "A 2024 TV anime, 12 episodes."
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = synopsis,
        type = type,
        source = null,
        episodes = 12,
        status = "Finished Airing",
        duration = "24 min",
        rating = rating,
        year = year,
        season = null,
        score = null,
        scoredBy = null,
        members = null,
        favorites = null,
        rank = null,
        popularity = popularity,
        genresCsv = genres.joinToString("|"),
        themesCsv = themes.joinToString("|"),
        demographicsCsv = "",
        studiosCsv = studios.joinToString("|"),
        genresToken = if (genres.isEmpty()) "" else genres.joinToString("|", "|", "|"),
        themesToken = if (themes.isEmpty()) "" else themes.joinToString("|", "|", "|"),
        demographicsToken = "",
        studiosToken = if (studios.isEmpty()) "" else studios.joinToString("|", "|", "|"),
        coverUrl = null,
        searchNormalized = title.lowercase()
    )

    @Test
    fun homeRails_workWithoutScoresAndIncludeGenrelessTitlesAndFilterExplicit() = runBlocking {
        val (repo, db) = createEnv()
        db.animeDao().insertBatch(
            listOf(
                scorelessEntity(1000001, "Genreless Lead", year = 2025, popularity = 1, genres = emptyList()),
                scorelessEntity(1000002, "Action Classic", year = 2024, popularity = 2, genres = listOf("Action")),
                scorelessEntity(1000003, "Drama Feature", year = 2023, popularity = 3, genres = listOf("Drama")),
                scorelessEntity(1000004, "Mid Tier Gem", year = 2022, popularity = 200, genres = listOf("Action", "Sci-Fi")),
                scorelessEntity(1000005, "Explicit OVA", year = 2026, popularity = 1, genres = listOf("Action", "Hentai")),
                scorelessEntity(1000006, "No Year Entry", year = null, popularity = 5, genres = emptyList())
            )
        )

        val popular = repo.observePopularAnime(10, includeExplicit = false).first()
        assertTrue(popular.isNotEmpty())
        assertTrue("Genreless title must appear in Popular", popular.any { it.animeId == 1000001 })
        assertTrue("Popular must sort lower popularity first", popular.first().animeId == 1000001)
        assertFalse("Explicit entry must stay hidden", popular.any { it.animeId == 1000005 })

        val topPopular = repo.observeTopRatedAnime(10, includeExplicit = false).first()
        assertTrue(topPopular.isNotEmpty())
        assertEquals(1000001, topPopular.first().animeId)
        assertFalse(topPopular.any { it.animeId == 1000005 })

        val recent = repo.observeRecentAnime(10, includeExplicit = false).first()
        assertTrue(recent.isNotEmpty())
        assertEquals("Newest non-explicit genreless title must lead Recent", 1000001, recent.first().animeId)
        assertFalse(recent.any { it.animeId == 1000005 })
        assertFalse("Undated entries are excluded from Recent Releases", recent.any { it.animeId == 1000006 })

        val action = repo.observeByGenre("Action", 10, includeExplicit = false).first()
        assertEquals(listOf(1000002, 1000004), action.map { it.animeId })
        assertFalse(action.any { it.animeId == 1000005 })

        val explore = repo.observeContinueExploring(10, includeExplicit = false).first()
        assertTrue(explore.isNotEmpty())
        assertEquals("Mid-tier popularity 150..2500 should sort first", 1000004, explore.first().animeId)
        assertFalse(explore.any { it.animeId == 1000005 })

        // With explicit enabled, explicit item becomes visible
        assertTrue(repo.observePopularAnime(10, includeExplicit = true).first().any { it.animeId == 1000005 })
        assertTrue(repo.observeByGenre("Action", 10, includeExplicit = true).first().any { it.animeId == 1000005 })
    }

    @Test
    fun personalizedRecommendations_matchStudioPopularityAndUserRatingsWithoutScores() = runBlocking {
        val (repo, db) = createEnv()
        db.animeDao().insertBatch(
            listOf(
                scorelessEntity(1000010, "Loved Seed", popularity = 1, genres = listOf("Sci-Fi"), studios = listOf("Studio Alpha")),
                scorelessEntity(1000011, "Okay Seed", popularity = 2, genres = listOf("Comedy"), studios = listOf("Studio Beta")),
                scorelessEntity(1000012, "Alpha Sci-Fi Match", popularity = 10, genres = listOf("Sci-Fi"), studios = listOf("Studio Alpha")),
                scorelessEntity(1000013, "Alpha Studio Only", popularity = 5, genres = emptyList(), studios = listOf("Studio Alpha")),
                scorelessEntity(1000014, "Beta Comedy Match", popularity = 3, genres = listOf("Comedy"), studios = listOf("Studio Beta")),
                scorelessEntity(1000015, "Explicit Sci-Fi", popularity = 1, genres = listOf("Sci-Fi", "Erotica"), studios = listOf("Studio Alpha"))
            )
        )
        db.watchlistDao().upsertEntry(WatchlistEntryEntity(1000010, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 1000L))
        db.watchlistDao().upsertEntry(WatchlistEntryEntity(1000011, WatchStatus.WATCHED.name, isFavourite = false, userRating = 7, updatedAt = 1001L))

        val watchlist = repo.observeWatchlistItems().first()
        val prefs = repo.userPreferences.first()
        val recs = repo.getPersonalizedHomeAnime(prefs, watchlist)

        assertTrue("Recommendations must not be empty without scores", recs.isNotEmpty())
        assertFalse(recs.any { it.animeId == 1000010 || it.animeId == 1000011 })
        assertFalse("Explicit item must remain excluded", recs.any { it.animeId == 1000015 })
        assertEquals("Higher-rated Sci-Fi + Studio Alpha seed must outrank lower-rated Comedy seed", 1000012, recs.first().animeId)
        assertTrue("Studio-only match should still be surfaced", recs.any { it.animeId == 1000013 })
    }

    @Test
    fun similarAnime_ignoresGeneratedOneLineSynopses() {
        val engine = RecommendationEngine(UnusedAnimeDaoStub)

        assertTrue(engine.isGeneratedSynopsis("A 1998 sci-fi TV anime from Studio A, 26 episodes."))
        assertTrue(engine.isGeneratedSynopsis("An anime film."))
        assertTrue(engine.isGeneratedSynopsis("A 2016 anime film from CoMix Wave Films, 1 hr 46 min."))
        assertTrue(engine.isGeneratedSynopsis("A 2012 TV anime from Silver Link., 12 episodes."))
        assertFalse(engine.isGeneratedSynopsis("Two teenagers exchange bodies across rural towns and cities."))
        assertFalse(engine.isGeneratedSynopsis("A TV anime series that follows a brave warrior on a quest."))

        assertTrue(engine.extractKeywords("A 2024 TV anime from Studio A, 12 episodes.").isEmpty())

        val source = AnimeDetail(
            animeId = 1000020,
            title = "Boilerplate Source",
            englishTitle = null,
            japaneseTitle = null,
            synopsis = "A 2024 action TV anime from Studio Test, 12 episodes.",
            type = "TV",
            source = null,
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = null,
            year = 2024,
            season = null,
            score = null,
            scoredBy = null,
            members = null,
            favorites = null,
            rank = null,
            popularity = 10,
            genres = listOf("Action"),
            themes = emptyList(),
            demographics = emptyList(),
            studios = listOf("Studio Test"),
            coverUrl = null
        )

        val candidates = listOf(
            AnimeCandidateTuple(
                animeId = 1000021,
                title = "Same Boilerplate No Genre",
                englishTitle = null,
                japaneseTitle = null,
                synopsis = "A 2024 action TV anime from Studio Test, 12 episodes.",
                type = "TV",
                year = 2024,
                score = null,
                rank = null,
                popularity = 15,
                genresCsv = "",
                themesCsv = "",
                demographicsCsv = "",
                studiosCsv = "",
                coverUrl = null
            )
        )

        val recs = engine.scoreAndDiversifyCandidates(source, candidates, limit = 5)
        assertEquals(1, recs.size)
        assertFalse(
            "Generated synopsis must never produce a 'Similar storyline' match reason",
            recs.first().matchReason?.contains("storyline", ignoreCase = true) == true
        )
    }

    @Test
    fun discoverSorting_fallsBackToPopularityWhenScoreAndRankAreNull() = runBlocking {
        val (repo, db) = createEnv()
        db.animeDao().insertBatch(
            listOf(
                scorelessEntity(1000030, "Orbit Less Popular", popularity = 50, genres = listOf("Sci-Fi")),
                scorelessEntity(1000031, "Orbit Most Popular", popularity = 2, genres = listOf("Sci-Fi")),
                scorelessEntity(1000032, "Orbit Middle Popular", popularity = 20, genres = listOf("Sci-Fi"))
            )
        )

        val byPopularity = repo.discoverAnimePaged(FilterCriteria(sortBy = SortOption.POPULARITY), page = 0)
        val byRating = repo.discoverAnimePaged(FilterCriteria(sortBy = SortOption.RATING), page = 0)
        val byRanking = repo.discoverAnimePaged(FilterCriteria(sortBy = SortOption.RANKING), page = 0)
        val expectedIds = listOf(1000031, 1000032, 1000030)

        assertEquals(expectedIds, byPopularity.map { it.animeId })
        assertEquals(expectedIds, byRating.map { it.animeId })
        assertEquals(expectedIds, byRanking.map { it.animeId })

        val searchByRating = repo.discoverAnimePaged(FilterCriteria(query = "Orbit", sortBy = SortOption.RATING), page = 0)
        assertEquals(expectedIds, searchByRating.map { it.animeId })

        val builtRating = DiscoverQueryBuilder.buildDiscoverQuery(FilterCriteria(sortBy = SortOption.RATING), page = 0, pageSize = 40)
        assertTrue(builtRating.sql.contains("popularity"))
    }

    @Test
    fun animeDetailsScreen_hidesScoreRankAndScoredByWhenEmpty() {
        val scorelessDetail = AnimeDetail(
            animeId = 1000040,
            title = "Wikidata Only Show",
            englishTitle = "Wikidata Only Show",
            japaneseTitle = null,
            synopsis = "A 2024 TV anime, 12 episodes.",
            type = "TV",
            source = null,
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = null,
            year = 2024,
            season = null,
            score = null,
            scoredBy = null,
            members = null,
            favorites = null,
            rank = null,
            popularity = 7,
            genres = emptyList(),
            themes = emptyList(),
            demographics = emptyList(),
            studios = emptyList(),
            coverUrl = null
        )

        composeRule.setContent {
            AniMendTheme {
                AnimeDetailsScreen(
                    uiState = DetailsUiState(anime = scorelessDetail, isLoading = false, isLoadingSimilar = false),
                    onBack = {},
                    onSetWatchStatus = {},
                    onToggleFavourite = {},
                    onSetUserRating = {},
                    onAnimeClick = {}
                )
            }
        }

        composeRule.onNodeWithText("POPULARITY").assertIsDisplayed()
        composeRule.onNodeWithText("#7").assertIsDisplayed()
        composeRule.onAllNodesWithText("EPISODES").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("SCORE").assertDoesNotExist()
        composeRule.onNodeWithText("RANK").assertDoesNotExist()
        composeRule.onNodeWithText("Scored By").assertDoesNotExist()
    }

    @Test
    fun explicitContentFilter_excludesRxAndHentaiFromAllHomeRowsAndRecommendations() = runBlocking {
        val (repo, db) = createEnv()
        val rxId = 1000051
        val hentaiGenreId = 1000052
        val explicitIds = setOf(rxId, hentaiGenreId)
        val safeId = 1000053

        db.animeDao().insertBatch(
            listOf(
                scorelessEntity(rxId, "Rx Rated Title", year = 2025, popularity = 1, genres = listOf("Action"), rating = "Rx - Hentai"),
                scorelessEntity(hentaiGenreId, "Hentai Genre Title", year = 2025, popularity = 2, genres = listOf("Action", "Hentai"), rating = null),
                scorelessEntity(safeId, "Safe Action Title", year = 2024, popularity = 3, genres = listOf("Action"), rating = null)
            )
        )

        val basePrefs = repo.userPreferences.first().copy(preferredGenres = listOf("Action"))

        // includeExplicit = false: neither explicit title may appear anywhere on Home or Recommended For You
        val popularNo = repo.observePopularAnime(10, includeExplicit = false).first()
        val recentNo = repo.observeRecentAnime(10, includeExplicit = false).first()
        val mostPopularNo = repo.observeTopRatedAnime(10, includeExplicit = false).first()
        val genreNo = repo.observeByGenre("Action", 10, includeExplicit = false).first()
        val continueNo = repo.observeContinueExploring(10, includeExplicit = false).first()
        val recommendedNo = repo.getPersonalizedHomeAnime(
            basePrefs.copy(includeExplicitContent = false),
            emptyList()
        )

        assertTrue(popularNo.none { it.animeId in explicitIds } && popularNo.any { it.animeId == safeId })
        assertTrue(recentNo.none { it.animeId in explicitIds } && recentNo.any { it.animeId == safeId })
        assertTrue(mostPopularNo.none { it.animeId in explicitIds } && mostPopularNo.any { it.animeId == safeId })
        assertTrue(genreNo.none { it.animeId in explicitIds } && genreNo.any { it.animeId == safeId })
        assertTrue(continueNo.none { it.animeId in explicitIds } && continueNo.any { it.animeId == safeId })
        assertTrue(recommendedNo.none { it.animeId in explicitIds } && recommendedNo.any { it.animeId == safeId })

        // includeExplicit = true: both explicit titles may appear
        val popularYes = repo.observePopularAnime(10, includeExplicit = true).first()
        val recentYes = repo.observeRecentAnime(10, includeExplicit = true).first()
        val mostPopularYes = repo.observeTopRatedAnime(10, includeExplicit = true).first()
        val genreYes = repo.observeByGenre("Action", 10, includeExplicit = true).first()
        val continueYes = repo.observeContinueExploring(10, includeExplicit = true).first()
        val recommendedYes = repo.getPersonalizedHomeAnime(
            basePrefs.copy(includeExplicitContent = true),
            emptyList()
        )

        assertTrue(popularYes.any { it.animeId == rxId } && popularYes.any { it.animeId == hentaiGenreId })
        assertTrue(recentYes.any { it.animeId == rxId } && recentYes.any { it.animeId == hentaiGenreId })
        assertTrue(mostPopularYes.any { it.animeId == rxId } && mostPopularYes.any { it.animeId == hentaiGenreId })
        assertTrue(genreYes.any { it.animeId == rxId } && genreYes.any { it.animeId == hentaiGenreId })
        assertTrue(continueYes.any { it.animeId == rxId } && continueYes.any { it.animeId == hentaiGenreId })
        assertTrue(recommendedYes.any { it.animeId == rxId } && recommendedYes.any { it.animeId == hentaiGenreId })
    }

    @Test
    fun discover_hidesScoreAndRankSortChips_whenCatalogueIsScoreless() = runBlocking {
        val (repo, db) = createEnv()
        db.animeDao().insertBatch(
            listOf(
                scorelessEntity(1000061, "Signal Drift", year = 2024, popularity = 1, genres = listOf("Sci-Fi")),
                scorelessEntity(1000062, "Harbor Lines", year = 2023, popularity = 2, genres = listOf("Drama"))
            )
        )

        val facets = repo.getCatalogFacets(includeExplicit = false)
        assertFalse(facets.hasScores)
        assertFalse(facets.hasRanks)
        assertEquals(listOf(SortOption.POPULARITY), facets.availableSortOptions)

        composeRule.setContent {
            AniMendTheme {
                DiscoverScreen(
                    uiState = DiscoverUiState(facets = facets, isLoading = false),
                    onQueryChange = {},
                    onToggleGenre = {},
                    onToggleTheme = {},
                    onToggleDemographic = {},
                    onSelectStudio = {},
                    onSelectType = {},
                    onSelectYear = {},
                    onSelectSort = {},
                    onClearFilters = {},
                    onResetEverything = {},
                    onLoadNextPage = {},
                    onAnimeClick = {}
                )
            }
        }

        composeRule.onNodeWithTag("discover_sort_popularity").assertIsDisplayed()
        composeRule.onNodeWithTag("discover_sort_rating").assertDoesNotExist()
        composeRule.onNodeWithTag("discover_sort_ranking").assertDoesNotExist()
    }

    @Test
    fun detailsScreen_replacesGeneratedSynopsisWithCompactFactsSummary() {
        val generatedLine = "A 2024 sci-fi TV anime from Studio Beta, 12 episodes."
        val detail = AnimeDetail(
            animeId = 1000063,
            title = "Orbital Lantern",
            englishTitle = null,
            japaneseTitle = null,
            synopsis = generatedLine,
            type = "TV",
            source = null,
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = null,
            year = 2024,
            season = "Spring",
            score = null,
            scoredBy = null,
            members = null,
            favorites = null,
            rank = null,
            popularity = 9,
            genres = listOf("Sci-Fi"),
            themes = emptyList(),
            demographics = emptyList(),
            studios = listOf("Studio Beta"),
            coverUrl = null
        )

        composeRule.setContent {
            AniMendTheme {
                AnimeDetailsScreen(
                    uiState = DetailsUiState(anime = detail, isLoading = false, isLoadingSimilar = false),
                    onBack = {},
                    onSetWatchStatus = {},
                    onToggleFavourite = {},
                    onSetUserRating = {},
                    onAnimeClick = {}
                )
            }
        }

        composeRule.onNodeWithTag("details_facts_summary").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("At a Glance").assertIsDisplayed()
        composeRule.onNodeWithText("Synopsis").assertDoesNotExist()
        composeRule.onNodeWithText(generatedLine).assertDoesNotExist()
        composeRule.onNode(
            hasText("12 eps") and hasAnyAncestor(hasTestTag("details_facts_summary"))
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNode(
            hasText("Studio Beta") and hasAnyAncestor(hasTestTag("details_facts_summary"))
        ).performScrollTo().assertIsDisplayed()
    }
}
