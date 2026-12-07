package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.csv.AnimeCsvParser
import com.example.data.local.AniMendDatabase
import com.example.data.local.dao.AnimeCandidateTuple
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
import com.example.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
class RecommendationAndMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun migration1To2_preservesWatchlistCoverUrlsAndPopulatesFts4() = runBlocking {
        val dbFile = tempFolder.newFile("animend_v1.db")

        // Create an exact v1 schema SQLite database with user watchlist data and cached coverUrl.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1 ->
            v1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `anime` (
                    `animeId` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `englishTitle` TEXT,
                    `japaneseTitle` TEXT,
                    `synopsis` TEXT,
                    `type` TEXT,
                    `source` TEXT,
                    `episodes` INTEGER,
                    `status` TEXT,
                    `duration` TEXT,
                    `rating` TEXT,
                    `year` INTEGER,
                    `season` TEXT,
                    `score` REAL,
                    `scoredBy` INTEGER,
                    `members` INTEGER,
                    `favorites` INTEGER,
                    `rank` INTEGER,
                    `popularity` INTEGER,
                    `genresCsv` TEXT NOT NULL,
                    `themesCsv` TEXT NOT NULL,
                    `demographicsCsv` TEXT NOT NULL,
                    `studiosCsv` TEXT NOT NULL,
                    `genresToken` TEXT NOT NULL,
                    `themesToken` TEXT NOT NULL,
                    `demographicsToken` TEXT NOT NULL,
                    `studiosToken` TEXT NOT NULL,
                    `coverUrl` TEXT,
                    PRIMARY KEY(`animeId`)
                )
                """.trimIndent()
            )
            v1.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `watchlist_entries` (
                    `animeId` INTEGER NOT NULL,
                    `status` TEXT NOT NULL,
                    `isFavourite` INTEGER NOT NULL,
                    `userRating` INTEGER,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`animeId`)
                )
                """.trimIndent()
            )
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_title` ON `anime` (`title`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_englishTitle` ON `anime` (`englishTitle`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_japaneseTitle` ON `anime` (`japaneseTitle`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_score` ON `anime` (`score`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_popularity` ON `anime` (`popularity`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_rank` ON `anime` (`rank`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_year` ON `anime` (`year`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_type` ON `anime` (`type`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_members` ON `anime` (`members`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_status` ON `watchlist_entries` (`status`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_isFavourite` ON `watchlist_entries` (`isFavourite`)")
            v1.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_updatedAt` ON `watchlist_entries` (`updatedAt`)")
            v1.execSQL("INSERT INTO anime VALUES (16498, 'Shingeki no Kyojin', 'Attack on Titan', '進撃の巨人', 'Humanity fights Titans.', 'TV', 'Manga', 25, 'Finished Airing', '24 min', 'R', 2013, 'Spring', 8.56, 2000000, 4000000, 170000, 110, 1, 'Action|Drama', 'Gore|Survival', 'Shounen', 'Wit Studio', '|Action|Drama|', '|Gore|Survival|', '|Shounen|', '|Wit Studio|', 'https://cdn.myanimelist.net/images/anime/10/47347l.jpg')")
            v1.execSQL("INSERT INTO anime VALUES (11061, 'Hunter × Hunter (2011)', 'Hunter x Hunter', 'ハンター×ハンター', 'Gon seeks his father.', 'TV', 'Manga', 148, 'Finished Airing', '23 min', 'PG-13', 2011, 'Fall', 9.03, 1800000, 3000000, 200000, 8, 9, 'Action|Adventure|Fantasy', '', 'Shounen', 'Madhouse', '|Action|Adventure|Fantasy|', '', '|Shounen|', '|Madhouse|', NULL)")
            v1.execSQL("INSERT INTO watchlist_entries VALUES (16498, 'WATCHED', 1, 10, 1764880000000)")
            v1.version = 1
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val migratedDb = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val aot = migratedDb.animeDao().getAnimeById(16498)
            assertNotNull(aot)
            assertEquals("https://cdn.myanimelist.net/images/anime/10/47347l.jpg", aot?.coverUrl)

            val watchlist = migratedDb.watchlistDao().getAllEntriesSnapshot()
            assertEquals(1, watchlist.size)
            assertEquals(16498, watchlist.first().animeId)
            assertEquals(WatchStatus.WATCHED.name, watchlist.first().status)
            assertTrue(watchlist.first().isFavourite)
            assertEquals(10, watchlist.first().userRating)

            // Assert searchNormalized backfilled and FTS4 populated + queryable
            val hxh = migratedDb.animeDao().getAnimeById(11061)
            assertNotNull(hxh)
            assertTrue(hxh!!.searchNormalized.contains("hunter x hunter"))

            val ftsRows = migratedDb.openHelper.readableDatabase.query(
                "SELECT docid FROM anime_fts WHERE anime_fts MATCH 'attack* titan*'"
            ).use { c -> c.count }
            assertEquals(1, ftsRows)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun franchiseNormalization_groupsSequelsAndVariantsWithoutFalseCollisions() {
        val engine = RecommendationEngine(UnusedAnimeDaoStub)

        // Gintama entries with apostrophes/degrees/dots/arcs collapse cleanly
        val gintamaKeys = listOf(
            "Gintama",
            "Gintama'",
            "Gintama': Enchousen",
            "Gintama°",
            "Gintama.",
            "Gintama. Porori-hen",
            "Gintama. Shirogane no Tamashii-hen - Kouhan-sen"
        ).map { engine.extractFranchiseKeys(it, null) }
        for (i in 1 until gintamaKeys.size) {
            assertTrue("Expected Gintama variants to share franchise", engine.sharesFranchise(gintamaKeys[0], gintamaKeys[i]))
        }

        // One Piece & One Piece Fan Letter share franchise
        val onePiece = engine.extractFranchiseKeys("One Piece", "One Piece")
        val fanLetter = engine.extractFranchiseKeys("One Piece Fan Letter", "One Piece Fan Letter")
        assertTrue(engine.sharesFranchise(onePiece, fanLetter))

        // Violet Evergarden + Gaiden + Movie share franchise
        val veMain = engine.extractFranchiseKeys("Violet Evergarden", "Violet Evergarden")
        val veGaiden = engine.extractFranchiseKeys("Violet Evergarden Gaiden: Eien to Jidou Shuki Ningyou", "Violet Evergarden: Eternity and the Auto Memory Doll")
        val veMovie = engine.extractFranchiseKeys("Violet Evergarden Movie", "Violet Evergarden: The Movie")
        assertTrue(engine.sharesFranchise(veMain, veGaiden))
        assertTrue(engine.sharesFranchise(veMain, veMovie))

        // Unrelated single-word prefix titles must NEVER collide
        assertFalse(
            engine.sharesFranchise(
                engine.extractFranchiseKeys("Dragon Ball Z"),
                engine.extractFranchiseKeys("Dragon Crisis!")
            )
        )
        assertFalse(
            engine.sharesFranchise(
                engine.extractFranchiseKeys("Blue Lock"),
                engine.extractFranchiseKeys("Blue Period")
            )
        )
        assertFalse(
            engine.sharesFranchise(
                engine.extractFranchiseKeys("Dr. Stone"),
                engine.extractFranchiseKeys("Dr. Slump")
            )
        )
        assertFalse(
            engine.sharesFranchise(
                engine.extractFranchiseKeys("Re:Zero kara Hajimeru Isekai Seikatsu"),
                engine.extractFranchiseKeys("Re:CREATORS")
            )
        )
    }

    @Test
    fun realCatalogRecommendations_enforceDiversityDynamicWeightsAndMatchReasons() = runBlocking {
        val csvFile = listOf(
            File("src/main/assets/anime_full_dataset.csv"),
            File("app/src/main/assets/anime_full_dataset.csv")
        ).firstOrNull { it.exists() }
        assertNotNull(csvFile)

        // Load real catalog into Room in-memory to exercise real SQLite candidate queries & scoring!
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            csvFile!!.inputStream().use { stream ->
                AnimeCsvParser.parseStream(stream, batchSize = 4000) { batch, _ ->
                    runBlocking { db.animeDao().insertBatchRaw(batch) }
                }
            }
            val dao = db.animeDao()
            val engine = RecommendationEngine(dao)

            suspend fun loadDetail(id: Int): AnimeDetail {
                val e = dao.getAnimeById(id)!!
                return AnimeDetail(
                    animeId = e.animeId,
                    title = e.title,
                    englishTitle = e.englishTitle,
                    japaneseTitle = e.japaneseTitle,
                    synopsis = e.synopsis,
                    type = e.type,
                    source = e.source,
                    episodes = e.episodes,
                    status = e.status,
                    duration = e.duration,
                    rating = e.rating,
                    year = e.year,
                    season = e.season,
                    score = e.score,
                    scoredBy = e.scoredBy,
                    members = e.members,
                    favorites = e.favorites,
                    rank = e.rank,
                    popularity = e.popularity,
                    genres = e.genresCsv.split("|").filter { it.isNotBlank() },
                    themes = e.themesCsv.split("|").filter { it.isNotBlank() },
                    demographics = e.demographicsCsv.split("|").filter { it.isNotBlank() },
                    studios = e.studiosCsv.split("|").filter { it.isNotBlank() },
                    coverUrl = e.coverUrl
                )
            }

            // 1. Gintama (918): must cap own franchise to <= 1 in primary 14 slots
            val gintama = loadDetail(918)
            val gintamaRecs = engine.getSimilarAnime(gintama, limit = 14)
            assertEquals(14, gintamaRecs.size)
            val gintamaSelfCount = gintamaRecs.count { it.title.contains("Gintama", ignoreCase = true) }
            assertTrue("Expected <= 1 Gintama in top 14, was $gintamaSelfCount", gintamaSelfCount <= 1)
            assertTrue(gintamaRecs.all { !it.matchReason.isNullOrBlank() })

            // 2. Attack on Titan (16498): controlled diversity (<= 1 AoT entry)
            val aot = loadDetail(16498)
            val aotRecs = engine.getSimilarAnime(aot, limit = 14)
            assertEquals(14, aotRecs.size)
            val aotSelfCount = aotRecs.count {
                it.title.contains("Shingeki no Kyojin", ignoreCase = true) ||
                    it.englishTitle?.contains("Attack on Titan", ignoreCase = true) == true
            }
            assertTrue("Expected <= 1 AoT in top 14, was $aotSelfCount", aotSelfCount <= 1)

            // 3. One Piece (21): One Piece Fan Letter / specials grouped under One Piece franchise (<= 1 combined)
            val onePiece = loadDetail(21)
            val opRecs = engine.getSimilarAnime(onePiece, limit = 14)
            assertEquals(14, opRecs.size)
            val opSelfCount = opRecs.count { it.title.contains("One Piece", ignoreCase = true) }
            assertTrue("Expected <= 1 One Piece entry in top 14, was $opSelfCount", opSelfCount <= 1)

            // 4. Kimi no Na wa. (32281): empty themes & demographics, "Award Winning" excluded from genre similarity
            val yourName = loadDetail(32281)
            val ynRecs = engine.getSimilarAnime(yourName, limit = 14)
            assertEquals(14, ynRecs.size)
            assertTrue(ynRecs.any { rec -> rec.genres.any { it == "Drama" || it == "Supernatural" } })
            assertTrue(ynRecs.all { !it.matchReason.isNullOrBlank() })
            assertFalse(ynRecs.any { it.matchReason?.contains("Award Winning", ignoreCase = true) == true })
        } finally {
            db.close()
        }
    }

    @Test
    fun artworkCoverUpdates_doNotInvalidateRecommendationCacheOrRecomputeHome() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val viewModelStore = ViewModelStore()
        try {
            val prefsFile = tempFolder.newFile("hygiene_prefs.preferences_pb")
            val prefs = UserPreferencesManager(PreferenceDataStoreFactory.create(produceFile = { prefsFile }))
            prefs.saveOnboardingPreferences(setOf("Action"), setOf("Space"))

            val jikanCalls = AtomicInteger(0)
            val jikan = object : JikanApiService {
                override suspend fun getAnimeById(id: Int): JikanAnimeResponse {
                    jikanCalls.incrementAndGet()
                    return JikanAnimeResponse(
                        JikanAnimeData(
                            malId = id,
                            images = JikanImages(
                                jpg = JikanImageUrls(
                                    imageUrl = "https://cdn.myanimelist.net/images/anime/$id.jpg",
                                    smallImageUrl = null,
                                    largeImageUrl = "https://cdn.myanimelist.net/images/anime/${id}l.jpg"
                                ),
                                webp = null
                            )
                        )
                    )
                }
            }

            val repo = AnimeRepository(
                context = context,
                database = db,
                preferencesManager = prefs,
                jikanApiService = jikan,
                connectivityMonitor = MutableConnectivityMonitor(true)
            )

            db.animeDao().insertBatch(
                listOf(
                    AnimeEntity(
                        animeId = 1, title = "Cowboy Bebop", englishTitle = "Cowboy Bebop", japaneseTitle = null,
                        synopsis = "Space bounty hunters.", type = "TV", source = "Original", episodes = 26,
                        status = "Finished Airing", duration = "24 min", rating = "R", year = 1998, season = "Spring",
                        score = 8.75, scoredBy = 1000000, members = 2000000, favorites = 80000, rank = 47, popularity = 42,
                        genresCsv = "Action|Sci-Fi", themesCsv = "Space", demographicsCsv = "", studiosCsv = "Sunrise",
                        genresToken = "|Action|Sci-Fi|", themesToken = "|Space|", demographicsToken = "", studiosToken = "|Sunrise|",
                        coverUrl = null
                    ),
                    AnimeEntity(
                        animeId = 400, title = "Outlaw Star", englishTitle = "Outlaw Star", japaneseTitle = null,
                        synopsis = "Space outlaw hunters.", type = "TV", source = "Manga", episodes = 26,
                        status = "Finished Airing", duration = "24 min", rating = "PG-13", year = 1998, season = "Winter",
                        score = 7.84, scoredBy = 100000, members = 250000, favorites = 3000, rank = 850, popularity = 500,
                        genresCsv = "Action|Sci-Fi", themesCsv = "Space", demographicsCsv = "", studiosCsv = "Sunrise",
                        genresToken = "|Action|Sci-Fi|", themesToken = "|Space|", demographicsToken = "", studiosToken = "|Sunrise|",
                        coverUrl = null
                    )
                )
            )
            db.watchlistDao().upsertEntry(WatchlistEntryEntity(1, WatchStatus.WATCHED.name, true, 10, 1000L))

            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = HomeViewModel(repo) as VM
            }
            val homeVm = ViewModelProvider(viewModelStore, factory)["home", HomeViewModel::class.java]
            val initialState = awaitState(homeVm.uiState) {
                it.hasTasteSignals && it.featured?.animeId == 400
            }
            assertEquals(400, initialState.featured?.animeId)
            assertTrue(initialState.recommended.isEmpty())

            // Populate Similar cache for anime 1
            val detail1 = repo.observeAnimeDetail(1).first()!!
            val beforeSimilar = repo.getSimilarAnime(detail1)
            assertEquals(400, beforeSimilar.first().animeId)

            // Fetching covers for both watchlist seed (1) and recommended candidate (400)
            repo.fetchCoverIfMissing(1, highPriority = true)
            repo.fetchCoverIfMissing(400, highPriority = true)

            assertEquals(2, jikanCalls.get())

            // Similar cache still returns same entry WITH fresh cover overlaid!
            val afterSimilar = repo.getSimilarAnime(detail1)
            assertEquals(
                "https://cdn.myanimelist.net/images/anime/400l.jpg",
                afterSimilar.first().coverUrl
            )
            val updatedHome = awaitState(homeVm.uiState) {
                it.featured?.coverUrl == "https://cdn.myanimelist.net/images/anime/400l.jpg"
            }
            assertEquals(400, updatedHome.featured?.animeId)
            assertTrue(updatedHome.recommended.isEmpty())
            assertEquals(
                "https://cdn.myanimelist.net/images/anime/400l.jpg",
                updatedHome.featured?.coverUrl
            )
        } finally {
            viewModelStore.clear()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            db.close()
        }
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

    @Test
    fun dynamicSimilarityWeights_doNotCollapseWhenThemesAndDemographicsMissing() {
        val engine = RecommendationEngine(UnusedAnimeDaoStub)
        val noThemeSource = AnimeDetail(
            animeId = 100,
            title = "Test Drama Film",
            englishTitle = null,
            japaneseTitle = null,
            synopsis = "Two teenagers exchange bodies across rural towns and cities.",
            type = "Movie",
            source = "Original",
            episodes = 1,
            status = "Finished Airing",
            duration = "1 hr 46 min",
            rating = "PG-13",
            year = 2016,
            season = null,
            score = 8.83,
            scoredBy = 1900000,
            members = 2700000,
            favorites = 90000,
            rank = 28,
            popularity = 11,
            genres = listOf("Award Winning", "Drama", "Supernatural"),
            themes = emptyList(),
            demographics = emptyList(),
            studios = listOf("CoMix Wave Films"),
            coverUrl = null
        )

        val candidates = listOf(
            // Matches only Award Winning (must NOT score high on genres because Award Winning is excluded)
            AnimeCandidateTuple(
                animeId = 201, title = "Pure Award Winner", englishTitle = null, japaneseTitle = null,
                synopsis = "Unrelated comedy sketch show about penguins.", type = "TV", year = 2020,
                score = 8.95, rank = 15, popularity = 50,
                genresCsv = "Award Winning|Comedy", themesCsv = "", demographicsCsv = "", studiosCsv = "Other", coverUrl = null
            ),
            // Matches Drama + Supernatural + Movie + Studio + Synopsis
            AnimeCandidateTuple(
                animeId = 202, title = "Weathering With You", englishTitle = "Weathering With You", japaneseTitle = null,
                synopsis = "Teenagers navigate supernatural skies across rural towns and Tokyo.", type = "Movie", year = 2019,
                score = 8.27, rank = 290, popularity = 40,
                genresCsv = "Award Winning|Drama|Supernatural", themesCsv = "", demographicsCsv = "", studiosCsv = "CoMix Wave Films", coverUrl = null
            )
        )

        val recs = engine.scoreAndDiversifyCandidates(noThemeSource, candidates, limit = 5)
        assertEquals(202, recs.first().animeId)
        assertFalse(recs.first().matchReason.isNullOrBlank())
    }
}
