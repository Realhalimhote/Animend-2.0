package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.data.backup.BackupCodec
import com.example.data.backup.BackupRestoreCoordinator
import com.example.data.backup.BackupValidationResult
import com.example.data.backup.RestoreMode
import com.example.data.backup.WatchlistTransactionStore
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeRelationEntity
import com.example.data.local.entity.AnimeRelationType
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.data.repository.ImportStatus
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogSchemaMigrationAndBaselineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val openDatabases = mutableListOf<AniMendDatabase>()
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
    }

    private fun openMigratedDb(file: File): AniMendDatabase {
        return Room.databaseBuilder(context, AniMendDatabase::class.java, file.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDatabases += it }
    }

    private fun createPrefsManager(name: String): UserPreferencesManager {
        val file = tempFolder.newFile("$name.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
        return UserPreferencesManager(dataStore)
    }

    private fun createSyntheticCsvStream(recordCount: Int, startId: Int = 1): InputStream {
        val sb = StringBuilder(recordCount * 160)
        sb.append(
            "anime_id,title,english_title,japanese_title,synopsis,type,source,episodes,status,duration,rating,year,season,score,scored_by,members,favorites,rank,popularity,genres,themes,demographics,studios\n"
        )
        for (i in 0 until recordCount) {
            val id = startId + i
            sb.append(
                "$id,Synthetic Anime $id,Synthetic English $id,合成アニメ$id,Synopsis for $id,TV,Manga,12,Finished Airing,24 min,PG-13,2021,Spring,8.1,50000,100000,2500,$id,$id,Action,School,Shounen,StudioA\n"
            )
        }
        return ByteArrayInputStream(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun seedExactV2Database(dbFile: File, rowsToInsert: Int = 2) {
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2 ->
            v2.execSQL(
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
                    `searchNormalized` TEXT NOT NULL,
                    PRIMARY KEY(`animeId`)
                )
                """.trimIndent()
            )
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_title` ON `anime` (`title`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_englishTitle` ON `anime` (`englishTitle`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_japaneseTitle` ON `anime` (`japaneseTitle`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_score` ON `anime` (`score`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_popularity` ON `anime` (`popularity`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_rank` ON `anime` (`rank`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_year` ON `anime` (`year`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_type` ON `anime` (`type`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_members` ON `anime` (`members`)")

            v2.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS `anime_fts` USING FTS4(`title` TEXT NOT NULL, `englishTitle` TEXT, `japaneseTitle` TEXT, `searchNormalized` TEXT NOT NULL, content=`anime`)"
            )
            v2.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_BEFORE_UPDATE` BEFORE UPDATE ON `anime` BEGIN DELETE FROM `anime_fts` WHERE `docid`=OLD.`rowid`; END"
            )
            v2.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_BEFORE_DELETE` BEFORE DELETE ON `anime` BEGIN DELETE FROM `anime_fts` WHERE `docid`=OLD.`rowid`; END"
            )
            v2.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_AFTER_UPDATE` AFTER UPDATE ON `anime` BEGIN INSERT INTO `anime_fts`(`docid`, `title`, `englishTitle`, `japaneseTitle`, `searchNormalized`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`englishTitle`, NEW.`japaneseTitle`, NEW.`searchNormalized`); END"
            )
            v2.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_AFTER_INSERT` AFTER INSERT ON `anime` BEGIN INSERT INTO `anime_fts`(`docid`, `title`, `englishTitle`, `japaneseTitle`, `searchNormalized`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`englishTitle`, NEW.`japaneseTitle`, NEW.`searchNormalized`); END"
            )

            v2.execSQL(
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
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_status` ON `watchlist_entries` (`status`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_isFavourite` ON `watchlist_entries` (`isFavourite`)")
            v2.execSQL("CREATE INDEX IF NOT EXISTS `index_watchlist_entries_updatedAt` ON `watchlist_entries` (`updatedAt`)")

            v2.beginTransaction()
            try {
                val insertStmt = v2.compileStatement(
                    """
                    INSERT INTO anime VALUES (?, ?, ?, ?, ?, 'TV', 'Manga', 24, 'Finished Airing', '24 min', 'PG-13', 2018, 'Spring', 8.5, 10000, 20000, 500, ?, ?, 'Action', 'School', 'Shounen', 'Bones', '|Action|', '|School|', '|Shounen|', '|Bones|', ?, ?)
                    """.trimIndent()
                )
                for (id in 1..rowsToInsert) {
                    insertStmt.clearBindings()
                    insertStmt.bindLong(1, id.toLong())
                    val title = if (id == 1) "Cowboy Bebop" else if (id == 2) "Fullmetal Alchemist: Brotherhood" else "Catalog Entry $id"
                    val eng = if (id == 1) "Cowboy Bebop" else if (id == 2) "Fullmetal Alchemist Brotherhood" else "English $id"
                    val norm = "${title.lowercase()} ${eng.lowercase()}"
                    insertStmt.bindString(2, title)
                    insertStmt.bindString(3, eng)
                    insertStmt.bindString(4, "JP $id")
                    insertStmt.bindString(5, "Synopsis $id")
                    insertStmt.bindLong(6, id.toLong())
                    insertStmt.bindLong(7, id.toLong())
                    if (id == 1) {
                        insertStmt.bindString(8, "https://cdn.example.com/cowboy_bebop.jpg")
                    } else if (id % 5 == 0) {
                        insertStmt.bindString(8, "https://cdn.example.com/poster_$id.jpg")
                    } else {
                        insertStmt.bindNull(8)
                    }
                    insertStmt.bindString(9, norm)
                    insertStmt.executeInsert()
                }
                v2.setTransactionSuccessful()
            } finally {
                v2.endTransaction()
            }
            v2.version = 2
        }
    }

    @Test
    fun migration2To3_preservesCatalogCoversAllWatchStatusesFts4AndInitializesSyncTables() = runBlocking {
        val dbFile = tempFolder.newFile("animend_v2_to_v3.db")
        seedExactV2Database(dbFile, rowsToInsert = 10)

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2 ->
            v2.execSQL("INSERT INTO watchlist_entries VALUES (1, 'WATCHED', 1, 10, 1764880001000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (2, 'WATCHING', 0, 9, 1764880002000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (3, 'PLANNED', 1, NULL, 1764880003000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (4, 'ON_HOLD', 0, 7, 1764880004000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (5, 'DROPPED', 0, 4, 1764880005000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (6, 'NONE', 1, NULL, 1764880006000)")
        }

        val migratedDb = openMigratedDb(dbFile)
        val animeDao = migratedDb.animeDao()
        val watchlistDao = migratedDb.watchlistDao()
        val syncDao = migratedDb.catalogSyncDao()

        assertEquals(10, animeDao.getAnimeCount())
        val bebop = animeDao.getAnimeById(1)
        assertNotNull(bebop)
        assertEquals("https://cdn.example.com/cowboy_bebop.jpg", bebop?.coverUrl)
        assertNull(bebop?.franchiseId)
        assertNull(bebop?.installmentOrder)
        assertTrue(bebop?.isActive == true)
        assertNull(bebop?.supersededByAnimeId)
        assertNull(bebop?.metadataSource)
        assertNull(bebop?.metadataUpdatedAt)

        val fma = animeDao.getAnimeById(2)
        assertNotNull(fma)
        assertNull(fma?.coverUrl)
        assertTrue(fma?.isActive == true)

        // All 6 WatchStatus values, favourites, ratings, and timestamps survive intact.
        val entriesById = watchlistDao.getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(6, entriesById.size)
        assertEquals(WatchStatus.WATCHED.name, entriesById[1]?.status)
        assertEquals(true, entriesById[1]?.isFavourite)
        assertEquals(10, entriesById[1]?.userRating)
        assertEquals(1764880001000L, entriesById[1]?.updatedAt)
        assertEquals(WatchStatus.WATCHING.name, entriesById[2]?.status)
        assertEquals(9, entriesById[2]?.userRating)
        assertEquals(WatchStatus.PLANNED.name, entriesById[3]?.status)
        assertTrue(entriesById[3]?.isFavourite == true)
        assertNull(entriesById[3]?.userRating)
        assertEquals(WatchStatus.ON_HOLD.name, entriesById[4]?.status)
        assertEquals(WatchStatus.DROPPED.name, entriesById[5]?.status)
        assertEquals(WatchStatus.NONE.name, entriesById[6]?.status)
        assertTrue(entriesById[6]?.isFavourite == true)

        // FTS4 search works immediately after v2->v3 and triggers keep working on post-migration updates.
        val beforeUpdateMatches = migratedDb.openHelper.readableDatabase.query(
            "SELECT docid FROM anime_fts WHERE anime_fts MATCH 'cowboy*'"
        ).use { it.count }
        assertEquals(1, beforeUpdateMatches)

        animeDao.insertBatch(
            listOf(
                fma!!.copy(
                    title = "Fullmetal Alchemist Updated",
                    searchNormalized = "fullmetal alchemist updated brotherhood",
                    franchiseId = "fma_main"
                )
            )
        )
        val afterUpdateMatches = migratedDb.openHelper.readableDatabase.query(
            "SELECT docid FROM anime_fts WHERE anime_fts MATCH 'updated*'"
        ).use { it.count }
        assertEquals(1, afterUpdateMatches)

        // Sync state starts uninitialized after MIGRATION_2_3 (never falsely pre-marked as version 1).
        val syncState = syncDao.getSyncState()
        assertNotNull(syncState)
        assertEquals(CatalogSyncStateEntity.SINGLETON_ID, syncState?.id)
        assertEquals(0, syncState?.baseCatalogVersion)
        assertEquals(0, syncState?.currentCatalogVersion)
        assertFalse(syncState?.baselineInitialized ?: true)
        assertNull(syncState?.lastPatchId)
        assertNull(syncState?.baselineInitializedAtMs)

        // Relation and applied-package tables are operational without cascade deletion.
        syncDao.upsertRelations(
            listOf(
                AnimeRelationEntity(
                    sourceAnimeId = 1,
                    targetAnimeId = 5,
                    relationType = AnimeRelationType.SIDE_STORY.name,
                    franchiseId = "bebop",
                    relationOrder = 2,
                    metadataSource = "test_ledger",
                    metadataUpdatedAt = 100L
                )
            )
        )
        assertEquals(1, syncDao.getRelationsForAnime(1).size)

        val pkg = AppliedCatalogPackageEntity(
            packageId = "r1_remediation",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            payloadSha256 = "abc123",
            appliedAtMs = 200L
        )
        syncDao.insertAppliedPackage(pkg)
        assertEquals(pkg, syncDao.getAppliedPackage("r1_remediation", 1))
        assertEquals(1, syncDao.getAppliedPackages().size)
    }

    @Test
    fun existingVerifiedCompleteV2Baseline_promotesToV3WithoutReimportingCsv() = runBlocking {
        val dbFile = tempFolder.newFile("verified_v2_upgrade.db")
        seedExactV2Database(dbFile, rowsToInsert = 28_010)
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2 ->
            v2.execSQL("INSERT INTO watchlist_entries VALUES (1, 'WATCHED', 1, 10, 1764880000000)")
        }

        val db = openMigratedDb(dbFile)
        val preSyncState = db.catalogSyncDao().getSyncState()
        assertEquals(0, preSyncState?.currentCatalogVersion)
        assertFalse(preSyncState?.baselineInitialized ?: true)

        val prefs = createPrefsManager("verified_v2_prefs").apply {
            setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        }
        val fixedClock = Clock.fixed(Instant.ofEpochMilli(1_770_000_000_000L), ZoneOffset.UTC)
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock,
            catalogAssetStreamProvider = {
                throw AssertionError("CSV import must NOT run for an already-verified complete v2->v3 baseline")
            }
        )

        repo.ensureCatalogImported()

        assertEquals(ImportStatus.Ready, repo.importStatus.value)
        assertTrue(repo.isBaselineVerifiedComplete())
        val promotedState = repo.getCatalogSyncState()
        assertEquals(1, promotedState.baseCatalogVersion)
        assertEquals(1, promotedState.currentCatalogVersion)
        assertTrue(promotedState.baselineInitialized)
        assertEquals(1_770_000_000_000L, promotedState.baselineInitializedAtMs)
        assertEquals("https://cdn.example.com/cowboy_bebop.jpg", db.animeDao().getAnimeById(1)?.coverUrl)
        assertEquals(1, db.watchlistDao().getAllEntriesSnapshot().size)
    }

    @Test
    fun existingIncompleteV2Baseline_remainsIneligibleEvenIfDataStoreImportVersionWasSet() = runBlocking {
        val dbFile = tempFolder.newFile("incomplete_v2.db")
        seedExactV2Database(dbFile, rowsToInsert = 150)
        val db = openMigratedDb(dbFile)

        // Even if stale DataStore marker claims version 1, < 28,000 rows must NOT promote baseline.
        val prefs = createPrefsManager("incomplete_v2_prefs").apply {
            setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        }
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            catalogAssetStreamProvider = { throw IOException("Asset unavailable during check") }
        )

        assertFalse(repo.isBaselineVerifiedComplete())
        repo.ensureCatalogImported()

        assertTrue(repo.importStatus.value is ImportStatus.Error)
        assertFalse(repo.isBaselineVerifiedComplete())
        val syncState = repo.getCatalogSyncState()
        assertFalse(syncState.baselineInitialized)
        assertEquals(0, syncState.baseCatalogVersion)
        assertEquals(0, syncState.currentCatalogVersion)
        assertEquals("https://cdn.example.com/cowboy_bebop.jpg", db.animeDao().getAnimeById(1)?.coverUrl)
    }

    @Test
    fun freshInstall_startsUninitialized_fullImportInitializes_andReopenDoesNotResetOrAdvance() = runBlocking {
        val dbFile = tempFolder.newFile("fresh_install_v3.db")
        dbFile.delete()

        var currentNow = 1_770_001_000_000L
        val mutableClock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(currentNow)
        }

        val db1 = openMigratedDb(dbFile)
        // Force SQLite database creation before import so onCreate callback has executed.
        db1.openHelper.writableDatabase
        val initialSyncState = db1.catalogSyncDao().getSyncState()
        assertNotNull(initialSyncState)
        assertEquals(0, initialSyncState?.baseCatalogVersion)
        assertEquals(0, initialSyncState?.currentCatalogVersion)
        assertFalse(initialSyncState?.baselineInitialized ?: true)
        assertNull(initialSyncState?.baselineInitializedAtMs)

        val prefsFile = tempFolder.newFile("fresh_install_prefs.preferences_pb")
        val prefsScope1 = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs1 = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = prefsScope1, produceFile = { prefsFile })
        )
        val repo1 = AnimeRepository(
            context = context,
            database = db1,
            preferencesManager = prefs1,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = mutableClock,
            catalogAssetStreamProvider = { createSyntheticCsvStream(28_050) }
        )

        assertFalse(repo1.isBaselineVerifiedComplete())
        repo1.ensureCatalogImported()

        assertEquals(ImportStatus.Ready, repo1.importStatus.value)
        assertTrue(repo1.isBaselineVerifiedComplete())
        val afterImportState = repo1.getCatalogSyncState()
        assertEquals(1, afterImportState.baseCatalogVersion)
        assertEquals(1, afterImportState.currentCatalogVersion)
        assertTrue(afterImportState.baselineInitialized)
        assertEquals(1_770_001_000_000L, afterImportState.baselineInitializedAtMs)
        assertEquals(28_050, db1.animeDao().getAnimeCount())
        db1.close()
        prefsScope1.cancel()
        prefsScope1.coroutineContext[Job]?.join()

        // Reopen database later with a newer timestamp and confirm baseline state is preserved verbatim.
        currentNow = 1_770_009_999_000L
        val db2 = openMigratedDb(dbFile)
        val prefsScope2 = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs2 = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = prefsScope2, produceFile = { prefsFile })
        )
        val repo2 = AnimeRepository(
            context = context,
            database = db2,
            preferencesManager = prefs2,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = mutableClock,
            catalogAssetStreamProvider = {
                throw AssertionError("Reopening an initialized DB must not trigger re-import")
            }
        )

        repo2.ensureCatalogImported()
        assertEquals(ImportStatus.Ready, repo2.importStatus.value)
        val reopenedState = repo2.getCatalogSyncState()
        assertEquals(afterImportState, reopenedState)
    }

    @Test
    fun interruptedImport_cannotMarkBaselineComplete_andPreservesPreexistingCovers() = runBlocking {
        val dbFile = tempFolder.newFile("interrupted_import.db")
        dbFile.delete()
        val db = openMigratedDb(dbFile)
        val cachedUrl = "https://cdn.example.com/cached_before_interrupt.jpg"
        db.animeDao().insertBatch(
            listOf(
                AnimeEntity(
                    animeId = 1,
                    title = "Cached Title",
                    englishTitle = null,
                    japaneseTitle = null,
                    synopsis = null,
                    type = "TV",
                    source = null,
                    episodes = 12,
                    status = null,
                    duration = null,
                    rating = "PG-13",
                    year = 2020,
                    season = null,
                    score = 8.0,
                    scoredBy = 1000,
                    members = 2000,
                    favorites = 100,
                    rank = 100,
                    popularity = 100,
                    genresCsv = "Action",
                    themesCsv = "",
                    demographicsCsv = "",
                    studiosCsv = "",
                    genresToken = "|Action|",
                    themesToken = "",
                    demographicsToken = "",
                    studiosToken = "",
                    coverUrl = cachedUrl,
                    searchNormalized = "cached title"
                )
            )
        )

        val prefs = createPrefsManager("interrupted_prefs")
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            // Truncated stream with far fewer than 28,000 records simulates interrupted asset read
            catalogAssetStreamProvider = { createSyntheticCsvStream(1_200) }
        )

        repo.ensureCatalogImported()

        assertTrue(repo.importStatus.value is ImportStatus.Error)
        assertFalse(repo.isBaselineVerifiedComplete())
        assertEquals(0, prefs.preferencesFlow.first().importCompletedVersion)
        val syncState = repo.getCatalogSyncState()
        assertFalse(syncState.baselineInitialized)
        assertEquals(0, syncState.baseCatalogVersion)
        assertEquals(0, syncState.currentCatalogVersion)
        assertEquals(cachedUrl, db.animeDao().getAnimeById(1)?.coverUrl)
    }

    @Test
    fun processDeathBetweenDataStoreAndRoomUpdates_neverCreatesFalseBaselineAndRecoversCleanly() = runBlocking {
        val dbFile = tempFolder.newFile("crash_window.db")
        dbFile.delete()
        val prefsFile = tempFolder.newFile("crash_window_prefs.preferences_pb")

        val db1 = openMigratedDb(dbFile)
        val prefsScope1 = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs1 = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = prefsScope1, produceFile = { prefsFile })
        )
        val fixedClock = Clock.fixed(Instant.ofEpochMilli(1_770_050_000_000L), ZoneOffset.UTC)

        // Simulate process death immediately after DataStore IMPORT_VERSION is persisted,
        // before Room catalog_sync_state marks baselineInitialized=true.
        val crashingRepo = AnimeRepository(
            context = context,
            database = db1,
            preferencesManager = prefs1,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock,
            catalogAssetStreamProvider = { createSyntheticCsvStream(28_020) },
            onAfterDataStoreImportMarkerBeforeRoomBaseline = {
                throw IllegalStateException("Simulated process death between DataStore and Room")
            }
        )

        crashingRepo.ensureCatalogImported()

        // Immediately after crash: DataStore is 1, Room baselineInitialized is still false -> NOT verified complete.
        assertTrue(crashingRepo.importStatus.value is ImportStatus.Error)
        assertEquals(1, prefs1.preferencesFlow.first().importCompletedVersion)
        assertFalse(crashingRepo.getCatalogSyncState().baselineInitialized)
        assertFalse(crashingRepo.isBaselineVerifiedComplete())
        db1.close()
        prefsScope1.cancel()
        prefsScope1.coroutineContext[Job]?.join()

        // Restart recovery sees DataStore=1 + verified 28,020 rows and promotes Room without CSV re-import.
        val db2 = openMigratedDb(dbFile)
        val prefsScope2 = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val prefs2 = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = prefsScope2, produceFile = { prefsFile })
        )
        val recoveredRepo = AnimeRepository(
            context = context,
            database = db2,
            preferencesManager = prefs2,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock,
            catalogAssetStreamProvider = {
                throw AssertionError("Recovery after full commit should promote without re-parsing CSV")
            }
        )

        recoveredRepo.ensureCatalogImported()
        assertEquals(ImportStatus.Ready, recoveredRepo.importStatus.value)
        assertTrue(recoveredRepo.isBaselineVerifiedComplete())
        assertTrue(recoveredRepo.getCatalogSyncState().baselineInitialized)
        assertEquals(1, recoveredRepo.getCatalogSyncState().currentCatalogVersion)

        // Also test the inverse split state: if Room were somehow baselineInitialized=true while DataStore=0,
        // isBaselineVerifiedComplete() is false and ensureCatalogImported() demotes Room back to uninitialized.
        prefs2.setImportCompleted(0)
        assertFalse(recoveredRepo.isBaselineVerifiedComplete())
        val failingRecoveryRepo = AnimeRepository(
            context = context,
            database = db2,
            preferencesManager = prefs2,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock,
            catalogAssetStreamProvider = { throw IOException("Simulated failure") }
        )
        failingRecoveryRepo.ensureCatalogImported()
        assertFalse(failingRecoveryRepo.getCatalogSyncState().baselineInitialized)
        assertFalse(failingRecoveryRepo.isBaselineVerifiedComplete())
    }

    @Test
    fun backupV1ExportAndRestore_remainCompatibleAfterV3Migration() = runBlocking {
        val dbFile = tempFolder.newFile("backup_v3_compat.db")
        seedExactV2Database(dbFile, rowsToInsert = 5)
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v2 ->
            v2.execSQL("INSERT INTO watchlist_entries VALUES (1, 'WATCHED', 1, 10, 1764880001000)")
            v2.execSQL("INSERT INTO watchlist_entries VALUES (2, 'ON_HOLD', 0, 7, 1764880002000)")
        }

        val db = openMigratedDb(dbFile)
        val prefs = createPrefsManager("backup_v3_prefs").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Action"), setOf("Space"))
            setIncludeExplicitContent(false)
        }
        val coordinator = BackupRestoreCoordinator(
            watchlistStore = object : WatchlistTransactionStore {
                override suspend fun getExistingCatalogIds(ids: List<Int>): Set<Int> =
                    db.animeDao().getExistingAnimeIds(ids).toSet()
                override suspend fun getAllEntriesSnapshot(): List<WatchlistEntryEntity> =
                    db.watchlistDao().getAllEntriesSnapshot()
                override suspend fun runInTransaction(block: suspend () -> Unit) {
                    db.withTransaction { block() }
                }
                override suspend fun deleteAllEntries() = db.watchlistDao().deleteAllEntries()
                override suspend fun upsertEntries(entries: List<WatchlistEntryEntity>) =
                    db.watchlistDao().upsertEntries(entries)
            },
            preferencesStore = prefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )

        val (json, exportResult) = coordinator.exportJson(nowEpochMs = 1_770_000_000_000L)
        assertEquals(2, exportResult.exportedEntriesCount)

        val parsed = BackupCodec.decodeAndValidate(
            rawBytes = json.toByteArray(Charsets.UTF_8),
            expectedApplicationId = "com.drxgon.animend"
        ) as BackupValidationResult.Valid
        assertEquals(BackupCodec.CURRENT_SCHEMA_VERSION, parsed.envelope.schemaVersion)
        assertEquals(2, parsed.normalizedEntries.size)

        // Mutate watchlist locally, then Replace restore and confirm exact restoration + preserved coverUrl.
        db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(3, WatchStatus.DROPPED.name, isFavourite = false, userRating = 3, updatedAt = 1_765_000_000_000L)
        )
        val inspected = coordinator.inspectBackup(json.toByteArray(Charsets.UTF_8)).getOrThrow()
        val restoreResult = coordinator.restore(inspected, RestoreMode.REPLACE)
        assertEquals(2, restoreResult.restoredEntriesCount)
        val restored = db.watchlistDao().getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(setOf(1, 2), restored.keys)
        assertEquals("https://cdn.example.com/cowboy_bebop.jpg", db.animeDao().getAnimeById(1)?.coverUrl)
    }

    @Test
    fun coverPreservationUpsert_minSdk24PathPreservesNullIncomingAndUpdatesNonNullIncoming() = runBlocking {
        val dbFile = tempFolder.newFile("cover_preservation.db")
        dbFile.delete()
        val db = openMigratedDb(dbFile)
        val prefs = createPrefsManager("cover_preserve_prefs")
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false)
        )

        val existing = AnimeEntity(
            animeId = 16498,
            title = "Shingeki no Kyojin",
            englishTitle = "Attack on Titan",
            japaneseTitle = "進撃の巨人",
            synopsis = "Titans",
            type = "TV",
            source = "Manga",
            episodes = 25,
            status = "Finished Airing",
            duration = "24 min",
            rating = "R",
            year = 2013,
            season = "Spring",
            score = 8.55,
            scoredBy = 2_000_000,
            members = 4_000_000,
            favorites = 170_000,
            rank = 110,
            popularity = 1,
            genresCsv = "Action|Drama",
            themesCsv = "Gore",
            demographicsCsv = "Shounen",
            studiosCsv = "Wit Studio",
            genresToken = "|Action|Drama|",
            themesToken = "|Gore|",
            demographicsToken = "|Shounen|",
            studiosToken = "|Wit Studio|",
            coverUrl = "https://cdn.myanimelist.net/cached_aot.jpg"
        )
        repo.upsertCatalogRecords(listOf(existing))

        // Incoming metadata patch with coverUrl = null MUST preserve existing cached coverUrl
        repo.upsertCatalogRecords(
            listOf(
                existing.copy(
                    coverUrl = null,
                    franchiseId = "aot_main",
                    installmentOrder = 1,
                    metadataSource = "manual_verified",
                    metadataUpdatedAt = 1_770_000_123_000L
                )
            )
        )
        val afterNullUpdate = db.animeDao().getAnimeById(16498)
        assertNotNull(afterNullUpdate)
        assertEquals("https://cdn.myanimelist.net/cached_aot.jpg", afterNullUpdate?.coverUrl)
        assertEquals("aot_main", afterNullUpdate?.franchiseId)
        assertEquals(1, afterNullUpdate?.installmentOrder)
        assertEquals("manual_verified", afterNullUpdate?.metadataSource)

        // Incoming update with non-null coverUrl MUST populate/update coverUrl
        repo.upsertCatalogRecords(
            listOf(
                existing.copy(
                    coverUrl = "https://cdn.myanimelist.net/new_aot.jpg",
                    franchiseId = "aot_main",
                    installmentOrder = 1,
                    metadataSource = "manual_verified",
                    metadataUpdatedAt = 1_770_000_456_000L
                )
            )
        )
        val afterNonNullUpdate = db.animeDao().getAnimeById(16498)
        assertEquals("https://cdn.myanimelist.net/new_aot.jpg", afterNonNullUpdate?.coverUrl)
    }
}
