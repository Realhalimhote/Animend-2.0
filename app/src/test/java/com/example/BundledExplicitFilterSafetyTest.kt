package com.example

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.csv.AnimeCsvParser
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.FilterCriteria
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Safety verification that adult titles tagged by `tools/collate_catalogue.py` with
 * `rating = "Rx - Hentai"` and `"Hentai"` / `"Erotica"` in `genres` are parsed via
 * [AnimeCsvParser] and hidden across Home, Discover, genre lists, search, and
 * recommendations when `includeExplicit` is off (the fresh-install default).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BundledExplicitFilterSafetyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val openDatabases = mutableListOf<AniMendDatabase>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        openDatabases.forEach { it.close() }
        openDatabases.clear()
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
            connectivityMonitor = MutableConnectivityMonitor(false)
        )
        return repo to prefs
    }

    @Test
    fun freshInstall_includeExplicitDefaultsToOff() = runBlocking {
        val db = createInMemoryDb()
        val prefsFile = tempFolder.newFile("fresh_explicit_default.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)

        val snapshot = prefs.getSnapshot()
        assertNull(snapshot.includeExplicitContent)
        assertFalse(repo.getCurrentIncludeExplicitContent())
    }

    @Test
    fun bundledAndCollatedRxHentaiRows_hiddenAcrossAllSurfacesWhenIncludeExplicitOff() = runBlocking {
        // 1. Parse the real bundled CSV through AnimeCsvParser.
        val bundledRows = ArrayList<AnimeEntity>()
        context.assets.open("anime_full_dataset.csv").use { input ->
            AnimeCsvParser.parseStream(input, batchSize = 2000) { batch, _ ->
                bundledRows.addAll(batch)
            }
        }
        assertTrue("Bundled catalogue must contain parsed records", bundledRows.isNotEmpty())
        val bundledRxRows = bundledRows.filter { it.rating.equals("Rx - Hentai", ignoreCase = true) }

        // 2. Also parse representative collator-tagged Rx - Hentai CSV rows through AnimeCsvParser
        //    so this check remains non-vacuous both before and after re-bundling a new collation.
        val syntheticCollatorCsv = buildString {
            appendLine(
                "\"anime_id\",\"title\",\"english_title\",\"japanese_title\",\"synopsis\",\"type\"," +
                    "\"source\",\"episodes\",\"status\",\"duration\",\"rating\",\"year\",\"season\"," +
                    "\"score\",\"scored_by\",\"members\",\"favorites\",\"rank\",\"popularity\"," +
                    "\"genres\",\"explicit_genres\",\"themes\",\"demographics\",\"studios\""
            )
            appendLine(
                "\"9900001\",\"Midnight Action Hentai Probe\",\"Midnight Action Hentai Probe\",\"\",\"A 2024 action OVA.\",\"OVA\"," +
                    "\"\",\"2\",\"Finished Airing\",\"30 min\",\"Rx - Hentai\",\"2024\",\"\"," +
                    "\"\",\"\",\"\",\"\",\"\",\"1\",\"[\"\"Action\"\", \"\"Hentai\"\"]\",\"[]\",\"[]\",\"[]\",\"[]\""
            )
            appendLine(
                "\"9900002\",\"Velvet Drama Erotica Probe\",\"Velvet Drama Erotica Probe\",\"\",\"A 2025 drama TV anime.\",\"TV\"," +
                    "\"\",\"12\",\"Finished Airing\",\"24 min per ep\",\"Rx - Hentai\",\"2025\",\"spring\"," +
                    "\"\",\"\",\"\",\"\",\"\",\"2\",\"[\"\"Drama\"\", \"\"Erotica\"\"]\",\"[]\",\"[]\",\"[]\",\"[]\""
            )
            appendLine(
                "\"9900003\",\"Clean Action Seed Probe\",\"Clean Action Seed Probe\",\"\",\"A 2025 action drama TV anime.\",\"TV\"," +
                    "\"\",\"12\",\"Finished Airing\",\"24 min per ep\",\"\",\"2025\",\"spring\"," +
                    "\"\",\"\",\"\",\"\",\"\",\"3\",\"[\"\"Action\"\", \"\"Drama\"\"]\",\"[]\",\"[]\",\"[]\",\"[]\""
            )
        }
        val parsedProbeRows = ArrayList<AnimeEntity>()
        ByteArrayInputStream(syntheticCollatorCsv.toByteArray(Charsets.UTF_8)).use { stream ->
            AnimeCsvParser.parseStream(stream, batchSize = 50) { batch, _ ->
                parsedProbeRows.addAll(batch)
            }
        }
        assertEquals(3, parsedProbeRows.size)
        val probeRxRows = parsedProbeRows.filter { it.rating.equals("Rx - Hentai", ignoreCase = true) }
        assertEquals(2, probeRxRows.size)

        val allRxRows = (bundledRxRows + probeRxRows).distinctBy { it.animeId }
        val rxIds = allRxRows.map { it.animeId }.toSet()
        assertTrue("Expected at least the parsed Rx - Hentai probe rows", rxIds.isNotEmpty())

        val combinedCatalog = (bundledRows + parsedProbeRows).distinctBy { it.animeId }
        val db = createInMemoryDb()
        combinedCatalog.chunked(2000).forEach { chunk ->
            db.animeDao().insertBatch(chunk)
        }

        // Seed a clean positive watchlist entry so personalized & similar recommendations run.
        val cleanSeed = combinedCatalog.first { it.animeId !in rxIds && "Action" in it.genresCsv }
        db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(
                animeId = cleanSeed.animeId,
                status = WatchStatus.WATCHED.name,
                isFavourite = true,
                userRating = 10,
                updatedAt = 1_764_880_000_000L
            )
        )

        val prefsFile = tempFolder.newFile("bundled_explicit_safety.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action", "Drama"), emptySet())

        // Fresh install leaves includeExplicit off (`null`, treated as false).
        assertFalse(repo.getCurrentIncludeExplicitContent())

        val allSize = combinedCatalog.size + 10
        // Home rails must hide every Rx - Hentai row.
        assertTrue(repo.observePopularAnime(allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeTopRatedAnime(allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeRecentAnime(allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeContinueExploring(allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeByGenre("Action", allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeByGenre("Hentai", allSize, includeExplicit = false).first().none { it.animeId in rxIds })
        assertTrue(repo.observeByGenre("Erotica", allSize, includeExplicit = false).first().none { it.animeId in rxIds })

        // Discover browse & genre filters must hide every Rx - Hentai row.
        val discoverResults = repo.discoverAnimePaged(
            FilterCriteria(includeExplicitContent = false),
            page = 0,
            pageSize = allSize
        )
        assertTrue(discoverResults.none { it.animeId in rxIds })
        val discoverAction = repo.discoverAnimePaged(
            FilterCriteria(genres = setOf("Action"), includeExplicitContent = false),
            page = 0,
            pageSize = allSize
        )
        assertTrue(discoverAction.none { it.animeId in rxIds })

        // Genre facets list must hide Hentai and Erotica.
        val hiddenFacets = repo.getCatalogFacets(includeExplicit = false)
        assertFalse("Hentai" in hiddenFacets.genres)
        assertFalse("Erotica" in hiddenFacets.genres)

        // Search must hide every Rx - Hentai title when queried directly.
        for (rxRow in allRxRows) {
            val searchHits = repo.discoverAnimePaged(
                FilterCriteria(query = rxRow.title, includeExplicitContent = false),
                page = 0,
                pageSize = 40
            )
            assertFalse(
                "Explicit title ${rxRow.title} (${rxRow.animeId}) leaked into search when includeExplicit=false",
                searchHits.any { it.animeId == rxRow.animeId }
            )
        }

        // Personalized & Similar recommendations must exclude every Rx - Hentai title.
        val freshPrefsSnapshot = prefs.getSnapshot()
        val watchlist = repo.observeWatchlistItems().first()
        val personalizedOff = repo.getPersonalizedHomeAnime(freshPrefsSnapshot, watchlist)
        assertTrue(personalizedOff.none { it.animeId in rxIds })

        val seedDetail = repo.observeAnimeDetail(cleanSeed.animeId).first()!!
        val similarOff = repo.getSimilarAnime(seedDetail, includeExplicit = false)
        assertTrue(similarOff.none { it.animeId in rxIds })

        // Sanity check: toggling includeExplicit ON surfaces Rx - Hentai rows properly.
        val shownFacets = repo.getCatalogFacets(includeExplicit = true)
        assertTrue("Hentai" in shownFacets.genres)
        assertTrue("Erotica" in shownFacets.genres)
        val probeSearchOn = repo.discoverAnimePaged(
            FilterCriteria(query = "Midnight Action Hentai Probe", includeExplicitContent = true),
            page = 0,
            pageSize = 40
        )
        assertTrue(probeSearchOn.any { it.animeId == 9900001 })
        assertTrue(repo.observeByGenre("Hentai", 40, includeExplicit = true).first().any { it.animeId in rxIds })
    }
}
