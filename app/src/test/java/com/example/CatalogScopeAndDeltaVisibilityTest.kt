package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.RestoreMode
import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.FieldPatch
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.FilterCriteria
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
class CatalogScopeAndDeltaVisibilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private suspend fun createInitializedEnv(
        clock: Clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC),
        extraRows: List<AnimeEntity> = emptyList()
    ): TestEnv {
        val dbFile = tempFolder.newFile("visibility_env_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("visibility_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_005)
        rows.addAll(extraRows)
        val existingIds = rows.mapTo(HashSet()) { it.animeId }
        var fillerId = 50_000
        while (rows.size < 28_005) {
            if (fillerId !in existingIds) {
                rows.add(
                    sampleEntity(
                        id = fillerId,
                        title = "Archive Series $fillerId",
                        genres = listOf("Drama"),
                        themes = listOf("School"),
                        demographics = listOf("Shounen"),
                        studios = listOf("Archive Studio"),
                        type = "TV",
                        year = 2020,
                        score = 6.1,
                        scoredBy = 1_000,
                        rank = 5_000,
                        popularity = 5_000 + fillerId
                    )
                )
            }
            fillerId++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = clock.millis()
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action"), setOf("Mecha"))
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

        val repository = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = dummyJikan,
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = clock
        )
        return TestEnv(db, prefs, repository)
    }

    private data class TestEnv(
        val db: AniMendDatabase,
        val prefs: UserPreferencesManager,
        val repository: AnimeRepository
    )

    private fun sampleEntity(
        id: Int,
        title: String,
        englishTitle: String? = title,
        japaneseTitle: String? = null,
        genres: List<String> = listOf("Action"),
        themes: List<String> = listOf("Mecha"),
        demographics: List<String> = listOf("Shounen"),
        studios: List<String> = listOf("Sunrise"),
        type: String = "TV",
        year: Int = 2022,
        score: Double = 8.0,
        scoredBy: Int = 20_000,
        rank: Int = 300,
        popularity: Int = 50,
        coverUrl: String? = "https://cdn.example.com/cover_$id.jpg"
    ): AnimeEntity {
        val searchText = listOfNotNull(title, englishTitle, japaneseTitle)
            .joinToString(" ")
            .lowercase()
        return AnimeEntity(
            animeId = id,
            title = title,
            englishTitle = englishTitle,
            japaneseTitle = japaneseTitle,
            synopsis = "Synopsis for $title with mecha action.",
            type = type,
            source = "Original",
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = "PG-13",
            year = year,
            season = "Spring",
            score = score,
            scoredBy = scoredBy,
            members = 120_000,
            favorites = 4_000,
            rank = rank,
            popularity = popularity,
            genresCsv = genres.joinToString("|"),
            themesCsv = themes.joinToString("|"),
            demographicsCsv = demographics.joinToString("|"),
            studiosCsv = studios.joinToString("|"),
            genresToken = if (genres.isEmpty()) "" else genres.joinToString("|", "|", "|"),
            themesToken = if (themes.isEmpty()) "" else themes.joinToString("|", "|", "|"),
            demographicsToken = if (demographics.isEmpty()) "" else demographics.joinToString("|", "|", "|"),
            studiosToken = if (studios.isEmpty()) "" else studios.joinToString("|", "|", "|"),
            coverUrl = coverUrl,
            searchNormalized = searchText
        )
    }

    @Test
    fun deactivatedEntry_isExcludedFromHomeDiscoverFacetsAndRecommendations_whileActivePeersRemain() = runBlocking {
        val seedAnime = sampleEntity(
            id = 100,
            title = "Orbit Frame Seed",
            genres = listOf("Action", "Sci-Fi"),
            themes = listOf("Mecha"),
            studios = listOf("Sunrise"),
            year = 2022,
            score = 8.5,
            scoredBy = 40_000,
            rank = 180,
            popularity = 10
        )
        val activePeer = sampleEntity(
            id = 101,
            title = "Phantom Knight Active",
            japaneseTitle = "プロモ機動戦士",
            genres = listOf("Action", "Sci-Fi"),
            themes = listOf("Mecha"),
            studios = listOf("Sunrise"),
            year = 2022,
            score = 8.4,
            scoredBy = 35_000,
            rank = 220,
            popularity = 15
        )
        val deactivatedCandidate = sampleEntity(
            id = 4001,
            title = "Phantom Promo Clip",
            englishTitle = "Phantom Promo Clip",
            japaneseTitle = "プロモ特別映像",
            genres = listOf("Action", "UniquePromoGenre"),
            themes = listOf("Mecha", "UniquePromoTheme"),
            demographics = listOf("UniquePromoDemo"),
            studios = listOf("Sunrise", "UniquePromoStudio"),
            type = "Music",
            year = 2025,
            score = 9.9,
            scoredBy = 90_000,
            rank = 160,
            popularity = 1
        )

        val env = createInitializedEnv(extraRows = listOf(seedAnime, activePeer, deactivatedCandidate))
        env.db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(
                animeId = 100,
                status = WatchStatus.WATCHED.name,
                isFavourite = true,
                userRating = 10,
                updatedAt = 1_770_000_000_000L
            )
        )

        // Precondition: before deactivation, 4001 is visible across Home, Discover, Facets, and Recommendations.
        assertTrue(env.repository.observePopularAnime(20).first().any { it.animeId == 4001 })
        assertTrue(env.repository.observeTopRatedAnime(20).first().any { it.animeId == 4001 })
        assertTrue(env.repository.observeRecentAnime(20).first().any { it.animeId == 4001 })
        assertTrue(env.repository.observeByGenre("Action", 20).first().any { it.animeId == 4001 })
        assertTrue(env.repository.observeContinueExploring(20).first().any { it.animeId == 4001 })

        assertTrue(env.repository.discoverAnimePaged(FilterCriteria(), 0, 40).any { it.animeId == 4001 })
        assertTrue(
            env.repository.discoverAnimePaged(FilterCriteria(query = "Phantom Promo"), 0, 40)
                .any { it.animeId == 4001 }
        )
        assertTrue(
            env.repository.discoverAnimePaged(FilterCriteria(query = "プロモ"), 0, 40)
                .any { it.animeId == 4001 }
        )

        val preFacets = env.repository.getCatalogFacets(includeExplicit = false)
        assertTrue("UniquePromoGenre" in preFacets.genres)
        assertTrue("UniquePromoTheme" in preFacets.themes)
        assertTrue("UniquePromoDemo" in preFacets.demographics)
        assertTrue("UniquePromoStudio" in preFacets.studios)
        assertTrue("Music" in preFacets.types)
        assertTrue(2025 in preFacets.years)

        val prePersonalized = env.repository.getPersonalizedHomeAnime(
            env.prefs.getSnapshot(),
            env.repository.observeWatchlistItems().first()
        )
        assertTrue(prePersonalized.any { it.animeId == 4001 })

        val seedDetail = env.repository.observeAnimeDetail(100).first()!!
        val preSimilar = env.repository.getSimilarAnime(seedDetail, includeExplicit = false)
        assertTrue(preSimilar.any { it.animeId == 4001 })

        // Apply deactivation via animend-catalog-delta v1.
        val deltaJson = CatalogDeltaCodec.encode(
            packageId = "deactivate_4001_v1",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = BuildConfig.VERSION_CODE,
            operations = CatalogDeltaOperations(
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 4001,
                        supersededByAnimeId = FieldPatch.Set(101),
                        metadataSource = FieldPatch.Set("scope_cleanup_v1"),
                        metadataUpdatedAt = FieldPatch.Set(env.repository.currentTimeMillis())
                    )
                )
            )
        )
        val applyResult = env.repository.applyCatalogDeltaJson(deltaJson)
        assertTrue("Expected Applied result but got $applyResult", applyResult is DeltaApplyResult.Applied)

        // Home rails exclude 4001 while active peers remain visible.
        val popular = env.repository.observePopularAnime(20).first()
        val topRated = env.repository.observeTopRatedAnime(20).first()
        val recent = env.repository.observeRecentAnime(20).first()
        val byGenre = env.repository.observeByGenre("Action", 20).first()
        val continueExploring = env.repository.observeContinueExploring(20).first()

        assertFalse(popular.any { it.animeId == 4001 })
        assertFalse(topRated.any { it.animeId == 4001 })
        assertFalse(recent.any { it.animeId == 4001 })
        assertFalse(byGenre.any { it.animeId == 4001 })
        assertFalse(continueExploring.any { it.animeId == 4001 })
        assertTrue(popular.any { it.animeId == 101 })
        assertTrue(topRated.any { it.animeId == 101 })
        assertTrue(recent.any { it.animeId == 101 })
        assertTrue(byGenre.any { it.animeId == 101 })
        assertTrue(continueExploring.any { it.animeId == 101 })

        // Discover browse, FTS4 search, and CJK/LIKE fallback exclude 4001 while active peer remains.
        val browseResults = env.repository.discoverAnimePaged(FilterCriteria(), 0, 40)
        assertFalse(browseResults.any { it.animeId == 4001 })
        assertTrue(browseResults.any { it.animeId == 101 })

        val ftsResults = env.repository.discoverAnimePaged(FilterCriteria(query = "Phantom"), 0, 40)
        assertFalse(ftsResults.any { it.animeId == 4001 })
        assertTrue(ftsResults.any { it.animeId == 101 })

        val likeFallbackResults = env.repository.discoverAnimePaged(FilterCriteria(query = "プロモ"), 0, 40)
        assertFalse(likeFallbackResults.any { it.animeId == 4001 })
        assertTrue(likeFallbackResults.any { it.animeId == 101 })

        // Facets exclude metadata belonging solely to the deactivated row.
        val postFacets = env.repository.getCatalogFacets(includeExplicit = false)
        assertFalse("UniquePromoGenre" in postFacets.genres)
        assertFalse("UniquePromoTheme" in postFacets.themes)
        assertFalse("UniquePromoDemo" in postFacets.demographics)
        assertFalse("UniquePromoStudio" in postFacets.studios)
        assertFalse("Music" in postFacets.types)
        assertFalse(2025 in postFacets.years)
        assertTrue("Action" in postFacets.genres)
        assertTrue(2022 in postFacets.years)

        // Personalized Home and Similar Anime exclude 4001 while keeping active peer 101.
        val postPersonalized = env.repository.getPersonalizedHomeAnime(
            env.prefs.getSnapshot(),
            env.repository.observeWatchlistItems().first()
        )
        assertFalse(postPersonalized.any { it.animeId == 4001 })
        assertTrue(postPersonalized.any { it.animeId == 101 })

        val postSimilar = env.repository.getSimilarAnime(seedDetail, includeExplicit = false)
        assertFalse(postSimilar.any { it.animeId == 4001 })
        assertTrue(postSimilar.any { it.animeId == 101 })
    }

    @Test
    fun deactivatedEntry_remainsAccessibleInWatchlist_andSurvivesBackupInspectAndRestore() = runBlocking {
        val archivedEntry = sampleEntity(
            id = 4001,
            title = "Archived Library Entry",
            type = "Music",
            year = 2021,
            popularity = 2
        )
        val env = createInitializedEnv(extraRows = listOf(archivedEntry))

        env.repository.setWatchStatus(4001, WatchStatus.WATCHED)
        env.repository.toggleFavourite(4001)
        env.repository.setUserRating(4001, 9)

        val deltaJson = CatalogDeltaCodec.encode(
            packageId = "deactivate_watchlisted_4001_v1",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = BuildConfig.VERSION_CODE,
            operations = CatalogDeltaOperations(
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 4001,
                        metadataSource = FieldPatch.Set("scope_cleanup_v1"),
                        metadataUpdatedAt = FieldPatch.Set(env.repository.currentTimeMillis())
                    )
                )
            )
        )
        val applyResult = env.repository.applyCatalogDeltaJson(deltaJson)
        assertTrue(applyResult is DeltaApplyResult.Applied)

        // Watchlist and detail remain accessible for the deactivated record.
        val watchlistAfterDeactivation = env.repository.observeWatchlistItems().first()
        val item = watchlistAfterDeactivation.firstOrNull { it.anime.animeId == 4001 }
        assertNotNull("Deactivated anime in watchlist must stay visible", item)
        assertEquals(WatchStatus.WATCHED, item!!.status)
        assertTrue(item.isFavourite)
        assertEquals(9, item.userRating)

        val detailAfterDeactivation = env.repository.observeAnimeDetail(4001).first()
        assertNotNull(detailAfterDeactivation)
        assertEquals(WatchStatus.WATCHED, detailAfterDeactivation!!.watchStatus)
        assertEquals(9, detailAfterDeactivation.userRating)

        // Backup export -> clear local watchlist -> inspectBackup -> restore preserves deactivated item.
        val (backupJson, exportResult) = env.repository.backupCoordinator.exportJson(
            nowEpochMs = env.repository.currentTimeMillis()
        )
        assertEquals(1, exportResult.exportedEntriesCount)

        env.db.watchlistDao().deleteAllEntries()
        assertTrue(env.repository.observeWatchlistItems().first().isEmpty())

        val inspectResult = env.repository.backupCoordinator.inspectBackup(backupJson.toByteArray(Charsets.UTF_8))
        assertTrue("inspectBackup should succeed: ${inspectResult.exceptionOrNull()}", inspectResult.isSuccess)
        val summary = inspectResult.getOrThrow()
        assertEquals(listOf(4001), summary.validEntries.map { it.animeId })
        assertTrue(summary.skippedUnknownAnimeIds.isEmpty())

        val restoreResult = env.repository.backupCoordinator.restore(summary, RestoreMode.REPLACE)
        assertEquals(1, restoreResult.restoredEntriesCount)

        val restoredWatchlist = env.repository.observeWatchlistItems().first()
        assertEquals(1, restoredWatchlist.size)
        assertEquals(4001, restoredWatchlist.first().anime.animeId)
        assertEquals(WatchStatus.WATCHED, restoredWatchlist.first().status)
        assertTrue(restoredWatchlist.first().isFavourite)
        assertEquals(9, restoredWatchlist.first().userRating)
    }

    @Test
    fun dynamicYearBounds_useInjectedClock_so2027ClockAdmits2027And2028Anime() = runBlocking {
        val clock2027 = Clock.fixed(Instant.parse("2027-06-15T12:00:00Z"), ZoneOffset.UTC)
        val env2027 = createInitializedEnv(clock = clock2027)

        val futureDeltaJson = CatalogDeltaCodec.encode(
            packageId = "future_years_2027_2028_v1",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = BuildConfig.VERSION_CODE,
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 902027,
                        title = "Horizon 2027",
                        type = "TV",
                        year = 2027,
                        score = 8.4,
                        scoredBy = 12_000,
                        popularity = 2,
                        genres = listOf("Sci-Fi")
                    ),
                    AnimeInsertRecord(
                        animeId = 902028,
                        title = "Horizon 2028",
                        type = "TV",
                        year = 2028,
                        score = 8.6,
                        scoredBy = 15_000,
                        popularity = 1,
                        genres = listOf("Sci-Fi")
                    ),
                    AnimeInsertRecord(
                        animeId = 902029,
                        title = "Horizon 2029",
                        type = "TV",
                        year = 2029,
                        score = 8.5,
                        scoredBy = 10_000,
                        popularity = 3,
                        genres = listOf("Sci-Fi")
                    )
                )
            )
        )
        val apply2027 = env2027.repository.applyCatalogDeltaJson(futureDeltaJson)
        assertTrue(apply2027 is DeltaApplyResult.Applied)

        val recentIds2027 = env2027.repository.observeRecentAnime(limit = 20).first().map { it.animeId }
        assertTrue("2027 anime must appear under 2027 clock", 902027 in recentIds2027)
        assertTrue("2028 (clockYear + 1) anime must appear under 2027 clock", 902028 in recentIds2027)
        assertFalse("2029 (clockYear + 2) must stay excluded under 2027 clock", 902029 in recentIds2027)

        val facetYears2027 = env2027.repository.getCatalogFacets(includeExplicit = false).years
        assertTrue(2027 in facetYears2027)
        assertTrue(2028 in facetYears2027)
        assertFalse(2029 in facetYears2027)

        // Contrast with a 2026 clock on the same data: 2027 is admitted, 2028 is excluded.
        val clock2026 = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)
        val env2026 = createInitializedEnv(clock = clock2026)
        val apply2026 = env2026.repository.applyCatalogDeltaJson(futureDeltaJson)
        assertTrue(apply2026 is DeltaApplyResult.Applied)

        val recentIds2026 = env2026.repository.observeRecentAnime(limit = 20).first().map { it.animeId }
        assertTrue(902027 in recentIds2026)
        assertFalse(902028 in recentIds2026)

        val facetYears2026 = env2026.repository.getCatalogFacets(includeExplicit = false).years
        assertTrue(2027 in facetYears2026)
        assertFalse(2028 in facetYears2026)
    }
}
