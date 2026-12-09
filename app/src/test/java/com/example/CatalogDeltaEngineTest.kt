package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.AnimePatchRecord
import com.example.data.catalog.AnimeRelationUpsertRecord
import com.example.data.catalog.CatalogDeltaApplier
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.DeltaRejectionReason
import com.example.data.catalog.FieldPatch
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeRelationType
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogDeltaEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private suspend fun createInitializedEnv(
        seedExtraCount: Int = 28_000,
        appVersionCode: Int = BuildConfig.VERSION_CODE,
        nowMs: Long = 1_770_100_000_000L,
        onBeforeCommitInTransaction: (suspend () -> Unit)? = null
    ): TestEnv {
        val dbFile = tempFolder.newFile("delta_env_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("delta_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        // Seed realistic baseline entities + remaining filler rows up to >= 28,000
        val seedRows = mutableListOf(
            sampleEntity(
                id = 1,
                title = "Cowboy Bebop",
                english = "Cowboy Bebop",
                genres = listOf("Action", "Sci-Fi"),
                year = 1998,
                score = 8.75,
                coverUrl = "https://cdn.myanimelist.net/images/anime/4/1l.jpg"
            ),
            sampleEntity(
                id = 11757,
                title = "Sword Art Online",
                english = "Sword Art Online",
                genres = listOf("Action", "Adventure", "Fantasy"),
                year = 2012,
                score = 7.21,
                coverUrl = "https://cdn.myanimelist.net/images/anime/11/39717l.jpg"
            ),
            sampleEntity(
                id = 21881,
                title = "Sword Art Online II",
                english = "Sword Art Online II",
                genres = listOf("Action", "Adventure", "Fantasy"),
                year = 2014,
                score = 6.72,
                coverUrl = null
            ),
            sampleEntity(
                id = 4001,
                title = "Promotional Music Placeholder",
                english = "Promo Clip",
                genres = listOf("Music"),
                year = 2020,
                score = 5.4,
                coverUrl = "https://cdn.myanimelist.net/cached_promo.jpg"
            )
        )
        val existingIds = seedRows.map { it.animeId }.toSet()
        var candidateId = 50_000
        while (seedRows.size < seedExtraCount) {
            if (candidateId !in existingIds) {
                seedRows.add(sampleEntity(id = candidateId, title = "Seed Title $candidateId"))
            }
            candidateId++
        }
        seedRows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action", "Sci-Fi"), setOf("Space"))
        prefs.setIncludeExplicitContent(false)
        prefs.recordDroppedResurface(animeId = 4001, window = 42L)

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

        val fixedClock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
        val repository = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = JikanApiService.create(),
            connectivityMonitor = MutableConnectivityMonitor(false),
            clock = fixedClock
        )
        val applier = CatalogDeltaApplier(
            database = db,
            preferencesManager = prefs,
            appVersionCode = appVersionCode,
            clock = fixedClock,
            onBeforeCommitInTransaction = onBeforeCommitInTransaction,
            onCatalogMutated = { repository.invalidateCatalogDerivedCaches() }
        )
        return TestEnv(db, prefs, repository, applier)
    }

    private data class TestEnv(
        val db: AniMendDatabase,
        val prefs: UserPreferencesManager,
        val repository: AnimeRepository,
        val applier: CatalogDeltaApplier
    )

    private fun sampleEntity(
        id: Int,
        title: String,
        english: String? = "English $id",
        genres: List<String> = listOf("Action"),
        year: Int? = 2021,
        score: Double? = 7.8,
        coverUrl: String? = null
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = english,
        japaneseTitle = "日本語 $id",
        synopsis = "Synopsis for $title",
        type = "TV",
        source = "Original",
        episodes = 24,
        status = "Finished Airing",
        duration = "24 min",
        rating = "PG-13",
        year = year,
        season = "Spring",
        score = score,
        scoredBy = 10_000,
        members = 50_000,
        favorites = 1_000,
        rank = 500,
        popularity = 500,
        genresCsv = genres.joinToString("|"),
        themesCsv = "Space",
        demographicsCsv = "Shounen",
        studiosCsv = "Sunrise",
        genresToken = "|${genres.joinToString("|")}|",
        themesToken = "|Space|",
        demographicsToken = "|Shounen|",
        studiosToken = "|Sunrise|",
        coverUrl = coverUrl,
        searchNormalized = "${title.lowercase()} ${(english ?: "").lowercase()}".trim()
    )

    @Test
    fun validInsertsSparsePatchesCoalescingNullHandlingCoverPreservationDeactivationAndRelations() = runBlocking {
        val env = createInitializedEnv()
        val packageFile = tempFolder.newFile("delta_r1_v1.json")

        val json = CatalogDeltaCodec.encode(
            packageId = "r1_test_delta",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            releaseNotes = "Phase 2 validation test delta",
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 900_001,
                        title = "Brand New Anime Entry",
                        englishTitle = "Brand New Anime",
                        type = "TV",
                        year = 2025,
                        score = 8.45,
                        genres = listOf("Adventure", "Fantasy"),
                        studios = listOf("A-1 Pictures"),
                        coverUrl = "https://cdn.myanimelist.net/new_900001.jpg",
                        franchiseId = "new_franchise",
                        installmentOrder = 1,
                        metadataSource = "verified_ledger_v1",
                        metadataUpdatedAt = 1_770_100_000_000L
                    )
                ),
                patches = listOf(
                    // Multiple patches targeting animeId=11757 to verify coalescing & omitted-field preservation
                    AnimePatchRecord(
                        animeId = 11757,
                        franchiseId = FieldPatch.Set("sword_art_online"),
                        installmentOrder = FieldPatch.Set(1),
                        // Explicit null on coverUrl MUST preserve existing cached cover
                        coverUrl = FieldPatch.Set(null)
                    ),
                    AnimePatchRecord(
                        animeId = 11757,
                        // Explicit null on nullable synopsis clears it to null; score updated
                        synopsis = FieldPatch.Set(null),
                        score = FieldPatch.Set(7.35),
                        metadataSource = FieldPatch.Set("verified_ledger_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_770_100_000_000L)
                    ),
                    // Non-null coverUrl on animeId=21881 populates missing artwork
                    AnimePatchRecord(
                        animeId = 21881,
                        coverUrl = FieldPatch.Set("https://cdn.myanimelist.net/populated_21881.jpg"),
                        franchiseId = FieldPatch.Set("sword_art_online"),
                        installmentOrder = FieldPatch.Set(2)
                    )
                ),
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 4001,
                        supersededByAnimeId = FieldPatch.Set(1),
                        metadataSource = FieldPatch.Set("scope_cleanup_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_770_100_000_000L)
                    )
                ),
                relations = listOf(
                    AnimeRelationUpsertRecord(
                        sourceAnimeId = 11757,
                        targetAnimeId = 21881,
                        relationType = AnimeRelationType.SEQUEL,
                        franchiseId = "sword_art_online",
                        relationOrder = 1,
                        metadataSource = "verified_ledger_v1",
                        metadataUpdatedAt = 1_770_100_000_000L
                    )
                )
            )
        )
        packageFile.writeText(json)

        val result = env.repository.applyCatalogDelta(packageFile)
        assertTrue(result is DeltaApplyResult.Applied)
        val applied = result as DeltaApplyResult.Applied
        assertEquals(1, applied.insertedCount)
        // Coalescing merges 2 patches for 11757 into 1 update, plus 21881 update + 4001 deactivation = 3 updated rows
        assertEquals(3, applied.updatedCount)
        assertEquals(1, applied.deactivatedCount)
        assertEquals(1, applied.relationsUpsertedCount)
        assertEquals(2, applied.newCatalogVersion)

        // Inserted row & FTS4 indexing
        val inserted = env.db.animeDao().getAnimeById(900_001)
        assertNotNull(inserted)
        assertEquals("Brand New Anime Entry", inserted?.title)
        assertEquals("Adventure|Fantasy", inserted?.genresCsv)
        assertEquals("|Adventure|Fantasy|", inserted?.genresToken)
        val ftsCount = env.db.openHelper.readableDatabase.query(
            "SELECT docid FROM anime_fts WHERE anime_fts MATCH 'brand* new*'"
        ).use { it.count }
        assertEquals(1, ftsCount)

        // Sparse patch on 11757: omitted fields preserved, explicit null cleared synopsis, explicit null kept cached cover
        val sao1 = env.db.animeDao().getAnimeById(11757)!!
        assertEquals("Sword Art Online", sao1.title)
        assertEquals("Action|Adventure|Fantasy", sao1.genresCsv)
        assertEquals(2012, sao1.year)
        assertEquals("sword_art_online", sao1.franchiseId)
        assertEquals(1, sao1.installmentOrder)
        assertEquals(7.35, sao1.score!!, 0.001)
        assertNull(sao1.synopsis)
        assertEquals("https://cdn.myanimelist.net/images/anime/11/39717l.jpg", sao1.coverUrl)

        // Non-null incoming coverUrl populated on 21881
        val sao2 = env.db.animeDao().getAnimeById(21881)!!
        assertEquals("https://cdn.myanimelist.net/populated_21881.jpg", sao2.coverUrl)
        assertEquals("sword_art_online", sao2.franchiseId)
        assertEquals(2, sao2.installmentOrder)

        // Deactivation kept cached coverUrl intact & set isActive=false + supersededByAnimeId
        val promo = env.db.animeDao().getAnimeById(4001)!!
        assertFalse(promo.isActive)
        assertEquals(1, promo.supersededByAnimeId)
        assertEquals("https://cdn.myanimelist.net/cached_promo.jpg", promo.coverUrl)

        // Relation UPSERT and subsequent UPSERT update on composite PK
        val rels = env.repository.getAnimeRelations(11757)
        assertEquals(1, rels.size)
        assertEquals(21881, rels.first().targetAnimeId)
        assertEquals(AnimeRelationType.SEQUEL.name, rels.first().relationType)

        // Sync state & receipt recorded atomically
        val syncState = env.repository.getCatalogSyncState()
        assertEquals(1, syncState.baseCatalogVersion)
        assertEquals(2, syncState.currentCatalogVersion)
        assertEquals("r1_test_delta", syncState.lastPatchId)
        val receipts = env.repository.getAppliedCatalogPackages()
        assertEquals(1, receipts.size)
        assertEquals("r1_test_delta", receipts.first().packageId)
        assertEquals(1, receipts.first().packageVersion)

        // Sequential v2 -> v3 delta: UPSERT relation update on existing PK & UPSERT existing insert with null coverUrl
        val v2To3Json = CatalogDeltaCodec.encode(
            packageId = "r2_test_delta",
            packageVersion = 1,
            requiredBaseCatalogVersion = 2,
            targetCatalogVersion = 3,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 1,
                        title = "Cowboy Bebop Remastered Title",
                        englishTitle = "Cowboy Bebop",
                        genres = listOf("Action", "Sci-Fi"),
                        coverUrl = null,
                        franchiseId = "cowboy_bebop"
                    )
                ),
                relations = listOf(
                    AnimeRelationUpsertRecord(
                        sourceAnimeId = 11757,
                        targetAnimeId = 21881,
                        relationType = AnimeRelationType.SEQUEL,
                        franchiseId = "sword_art_online_updated",
                        relationOrder = 2,
                        metadataSource = "verified_ledger_v2",
                        metadataUpdatedAt = 1_770_100_050_000L
                    )
                )
            )
        )
        val v3Result = env.repository.applyCatalogDeltaJson(v2To3Json)
        assertTrue(v3Result is DeltaApplyResult.Applied)
        val bebopAfter = env.db.animeDao().getAnimeById(1)!!
        assertEquals("Cowboy Bebop Remastered Title", bebopAfter.title)
        assertEquals("https://cdn.myanimelist.net/images/anime/4/1l.jpg", bebopAfter.coverUrl)
        val updatedRel = env.repository.getAnimeRelations(11757).single()
        assertEquals("sword_art_online_updated", updatedRel.franchiseId)
        assertEquals(2, updatedRel.relationOrder)
        assertEquals(3, env.repository.getCatalogSyncState().currentCatalogVersion)
        assertEquals(2, env.repository.getAppliedCatalogPackages().size)
    }

    @Test
    fun validationRejectsBadChecksumUnknownFieldsInvalidRelationTypesInvalidIdsAndNullNonNullFields() = runBlocking {
        val env = createInitializedEnv()

        // 1. Tampered payload / bad checksum
        val validOps = CatalogDeltaOperations(
            patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("cowboy_bebop")))
        )
        val badChecksumJson = CatalogDeltaCodec.encode(
            packageId = "bad_sha",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = validOps,
            overridePayloadSha256 = "0".repeat(64)
        )
        val badShaResult = env.applier.applyFromJsonString(badChecksumJson)
        assertTrue(badShaResult is DeltaApplyResult.Rejected)
        assertEquals(DeltaRejectionReason.INVALID_CHECKSUM, (badShaResult as DeltaApplyResult.Rejected).reason)

        // 2. Unknown patch field
        val unknownFieldJson = """
            {
              "manifest": {
                "format": "animend-catalog-delta",
                "formatVersion": 1,
                "packageId": "unknown_field",
                "packageVersion": 1,
                "requiredBaseCatalogVersion": 1,
                "targetCatalogVersion": 2,
                "minCompatibleAppVersionCode": 3,
                "payloadSha256": "${"a".repeat(64)}",
                "counts": {"inserts": 0, "patches": 1, "deactivations": 0, "relations": 0},
                "releaseNotes": ""
              },
              "operations": {
                "patches": [{"animeId": 1, "nonExistentColumn": "x"}]
              }
            }
        """.trimIndent()
        val unknownFieldRes = env.applier.applyFromJsonString(unknownFieldJson)
        assertEquals(DeltaRejectionReason.UNKNOWN_FIELD, (unknownFieldRes as DeltaApplyResult.Rejected).reason)

        // 3. Invalid relation type (must NOT silently map to OTHER)
        val invalidRelationJson = """
            {
              "manifest": {
                "format": "animend-catalog-delta",
                "formatVersion": 1,
                "packageId": "bad_rel",
                "packageVersion": 1,
                "requiredBaseCatalogVersion": 1,
                "targetCatalogVersion": 2,
                "minCompatibleAppVersionCode": 3,
                "payloadSha256": "${"b".repeat(64)}",
                "counts": {"inserts": 0, "patches": 0, "deactivations": 0, "relations": 1},
                "releaseNotes": ""
              },
              "operations": {
                "relations": [{
                  "sourceAnimeId": 1,
                  "targetAnimeId": 11757,
                  "relationType": "FAN_MADE_CROSSOVER",
                  "metadataSource": "test",
                  "metadataUpdatedAt": 100
                }]
              }
            }
        """.trimIndent()
        val badRelRes = env.applier.applyFromJsonString(invalidRelationJson)
        assertEquals(DeltaRejectionReason.INVALID_RELATION_TYPE, (badRelRes as DeltaApplyResult.Rejected).reason)

        // 4. Invalid IDs (<= 0 or self-referential relation)
        val badIdJson = """
            {
              "manifest": {
                "format": "animend-catalog-delta",
                "formatVersion": 1,
                "packageId": "bad_id",
                "packageVersion": 1,
                "requiredBaseCatalogVersion": 1,
                "targetCatalogVersion": 2,
                "minCompatibleAppVersionCode": 3,
                "payloadSha256": "${"c".repeat(64)}",
                "counts": {"inserts": 0, "patches": 1, "deactivations": 0, "relations": 0},
                "releaseNotes": ""
              },
              "operations": {
                "patches": [{"animeId": -5, "franchiseId": "x"}]
              }
            }
        """.trimIndent()
        assertEquals(DeltaRejectionReason.INVALID_ID, (env.applier.applyFromJsonString(badIdJson) as DeltaApplyResult.Rejected).reason)

        // 5. Explicit null on non-nullable column (`title`, `genres`) rejected
        val nullTitleJson = """
            {
              "manifest": {
                "format": "animend-catalog-delta",
                "formatVersion": 1,
                "packageId": "null_title",
                "packageVersion": 1,
                "requiredBaseCatalogVersion": 1,
                "targetCatalogVersion": 2,
                "minCompatibleAppVersionCode": 3,
                "payloadSha256": "${"d".repeat(64)}",
                "counts": {"inserts": 0, "patches": 1, "deactivations": 0, "relations": 0},
                "releaseNotes": ""
              },
              "operations": {
                "patches": [{"animeId": 1, "title": null}]
              }
            }
        """.trimIndent()
        assertEquals(DeltaRejectionReason.INVALID_OPERATION, (env.applier.applyFromJsonString(nullTitleJson) as DeltaApplyResult.Rejected).reason)

        // Verify zero side effects across all rejections
        assertEquals(1, env.repository.getCatalogSyncState().currentCatalogVersion)
        assertTrue(env.repository.getAppliedCatalogPackages().isEmpty())
        assertNull(env.db.animeDao().getAnimeById(1)?.franchiseId)
    }

    @Test
    fun versioningIdempotencyAndConflictChecks_enforceSequenceAndReceiptsStrictly() = runBlocking {
        val env = createInitializedEnv()

        // Future base version (out of sequence: requires base 2 while DB at 1)
        val outOfSeqJson = CatalogDeltaCodec.encode(
            packageId = "pkg_future",
            packageVersion = 1,
            requiredBaseCatalogVersion = 2,
            targetCatalogVersion = 3,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("cowboy_bebop")))
            )
        )
        assertEquals(
            DeltaRejectionReason.WRONG_BASE_VERSION,
            (env.applier.applyFromJsonString(outOfSeqJson) as DeltaApplyResult.Rejected).reason
        )

        // Incompatible app versionCode
        val highAppMinJson = CatalogDeltaCodec.encode(
            packageId = "pkg_high_app",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = BuildConfig.VERSION_CODE + 10,
            operations = CatalogDeltaOperations(
                patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("cowboy_bebop")))
            )
        )
        assertEquals(
            DeltaRejectionReason.INCOMPATIBLE_APP_VERSION,
            (env.applier.applyFromJsonString(highAppMinJson) as DeltaApplyResult.Rejected).reason
        )

        // Apply valid v1 -> v2 package
        val v1To2Ops = CatalogDeltaOperations(
            patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("cowboy_bebop")))
        )
        val v1To2Json = CatalogDeltaCodec.encode(
            packageId = "pkg_r1",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = v1To2Ops
        )
        assertTrue(env.applier.applyFromJsonString(v1To2Json) is DeltaApplyResult.Applied)
        assertEquals(2, env.repository.getCatalogSyncState().currentCatalogVersion)

        // Duplicate application of exact same (packageId, packageVersion, checksum) -> AlreadyApplied idempotent no-op
        val dupResult = env.applier.applyFromJsonString(v1To2Json)
        assertTrue(dupResult is DeltaApplyResult.AlreadyApplied)
        assertEquals(2, (dupResult as DeltaApplyResult.AlreadyApplied).currentCatalogVersion)
        assertEquals(1, env.repository.getAppliedCatalogPackages().size)

        // Same (packageId, packageVersion) with DIFFERENT checksum -> REJECTED conflict
        val conflictingSameIdJson = CatalogDeltaCodec.encode(
            packageId = "pkg_r1",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("altered_franchise")))
            )
        )
        assertEquals(
            DeltaRejectionReason.CONFLICTING_PACKAGE_RECEIPT,
            (env.applier.applyFromJsonString(conflictingSameIdJson) as DeltaApplyResult.Rejected).reason
        )

        // Different unapplied package targeting catalogVersion <= currentCatalogVersion (2 <= 2)
        // MUST be rejected as STALE_PACKAGE, never inferred as already-applied!
        val staleOtherPkgJson = CatalogDeltaCodec.encode(
            packageId = "pkg_different_unapplied",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                patches = listOf(AnimePatchRecord(animeId = 11757, franchiseId = FieldPatch.Set("sao")))
            )
        )
        assertEquals(
            DeltaRejectionReason.STALE_PACKAGE,
            (env.applier.applyFromJsonString(staleOtherPkgJson) as DeltaApplyResult.Rejected).reason
        )
        assertNull(env.db.animeDao().getAnimeById(11757)?.franchiseId)
    }

    @Test
    fun transactionRollbackOnFailure_leavesCatalogRelationsSyncStateReceiptsAndWatchlistUnchanged() = runBlocking {
        val env = createInitializedEnv(
            onBeforeCommitInTransaction = {
                throw IllegalStateException("Simulated SQLite write failure right before commit")
            }
        )
        env.db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(1, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 999_000L)
        )

        val deltaJson = CatalogDeltaCodec.encode(
            packageId = "failing_delta",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                inserts = listOf(AnimeInsertRecord(animeId = 900_002, title = "Should Roll Back")),
                patches = listOf(AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("should_not_persist"))),
                deactivations = listOf(AnimeDeactivationRecord(animeId = 4001)),
                relations = listOf(
                    AnimeRelationUpsertRecord(
                        sourceAnimeId = 1,
                        targetAnimeId = 11757,
                        relationType = AnimeRelationType.OTHER,
                        metadataSource = "test",
                        metadataUpdatedAt = 100L
                    )
                )
            )
        )

        val thrown = runCatching { env.applier.applyFromJsonString(deltaJson) }.exceptionOrNull()
        assertNotNull(thrown)

        // Entire SQLite transaction must have rolled back cleanly
        assertNull(env.db.animeDao().getAnimeById(900_002))
        assertNull(env.db.animeDao().getAnimeById(1)?.franchiseId)
        assertTrue(env.db.animeDao().getAnimeById(4001)!!.isActive)
        assertTrue(env.repository.getAnimeRelations(1).isEmpty())
        assertEquals(1, env.repository.getCatalogSyncState().currentCatalogVersion)
        assertNull(env.repository.getCatalogSyncState().lastPatchId)
        assertTrue(env.repository.getAppliedCatalogPackages().isEmpty())
        assertEquals(1, env.db.watchlistDao().getAllEntriesSnapshot().size)
    }

    @Test
    fun deltaApplication_preservesAllSixWatchStatusesRatingsFavouritesAndDataStorePreferences() = runBlocking {
        val env = createInitializedEnv()
        val watchlistEntries = listOf(
            WatchlistEntryEntity(1, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 100L),
            WatchlistEntryEntity(11757, WatchStatus.WATCHING.name, isFavourite = false, userRating = 8, updatedAt = 200L),
            WatchlistEntryEntity(21881, WatchStatus.PLANNED.name, isFavourite = true, userRating = null, updatedAt = 300L),
            WatchlistEntryEntity(4001, WatchStatus.ON_HOLD.name, isFavourite = false, userRating = 6, updatedAt = 400L),
            WatchlistEntryEntity(50_000, WatchStatus.DROPPED.name, isFavourite = false, userRating = 3, updatedAt = 500L),
            WatchlistEntryEntity(50_001, WatchStatus.NONE.name, isFavourite = true, userRating = null, updatedAt = 600L)
        )
        env.db.watchlistDao().upsertEntries(watchlistEntries)

        val deltaJson = CatalogDeltaCodec.encode(
            packageId = "preserve_user_data",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                patches = listOf(
                    AnimePatchRecord(animeId = 1, franchiseId = FieldPatch.Set("cowboy_bebop"), coverUrl = FieldPatch.Set(null)),
                    AnimePatchRecord(animeId = 11757, franchiseId = FieldPatch.Set("sao")),
                    AnimePatchRecord(animeId = 50_000, title = FieldPatch.Set("Updated Dropped Title")),
                    AnimePatchRecord(animeId = 50_001, year = FieldPatch.Set(2022))
                ),
                deactivations = listOf(AnimeDeactivationRecord(animeId = 4001, supersededByAnimeId = FieldPatch.Set(1)))
            )
        )

        val result = env.repository.applyCatalogDeltaJson(deltaJson)
        assertTrue(result is DeltaApplyResult.Applied)

        val afterEntries = env.db.watchlistDao().getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(6, afterEntries.size)
        watchlistEntries.forEach { expected ->
            assertEquals(expected, afterEntries[expected.animeId])
        }

        val afterPrefs = env.prefs.getSnapshot()
        assertEquals(AnimeRepository.CURRENT_IMPORT_VERSION, afterPrefs.importCompletedVersion)
        assertEquals(listOf("Action", "Sci-Fi"), afterPrefs.preferredGenres)
        assertEquals(listOf("Space"), afterPrefs.preferredThemes)
        assertEquals(false, afterPrefs.includeExplicitContent)
        val afterHistory = env.prefs.getDroppedResurfaceHistory()
        assertEquals(listOf(4001), afterHistory.lastDroppedSurfacedIds)
        assertEquals(42L, afterHistory.lastDroppedWindow)
    }

    @Test
    fun boundedMultiChunkDelta_handlesMoreThan500OperationsWithinMemoryBoundsAndRejectsUninitializedBaseline() = runBlocking {
        // Test rejection when baselineInitialized == false
        val uninitDbFile = tempFolder.newFile("uninit_delta.db").apply { delete() }
        val uninitDb = Room.databaseBuilder(context, AniMendDatabase::class.java, uninitDbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }
        val uninitPrefsFile = tempFolder.newFile("uninit_delta.preferences_pb")
        val uninitScope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val uninitPrefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = uninitScope, produceFile = { uninitPrefsFile })
        )
        val uninitApplier = CatalogDeltaApplier(
            database = uninitDb,
            preferencesManager = uninitPrefs,
            appVersionCode = 3
        )
        val smallJson = CatalogDeltaCodec.encode(
            packageId = "too_early",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            operations = CatalogDeltaOperations(
                inserts = listOf(AnimeInsertRecord(animeId = 1, title = "Early Insert"))
            )
        )
        assertEquals(
            DeltaRejectionReason.BASELINE_NOT_INITIALIZED,
            (uninitApplier.applyFromJsonString(smallJson) as DeltaApplyResult.Rejected).reason
        )

        // Test > 550 operations spilling across multiple 500-item bounded flushes atomically
        val env = createInitializedEnv()
        val patches = (0 until 560).map { offset ->
            AnimePatchRecord(
                animeId = 50_000 + offset,
                franchiseId = FieldPatch.Set("batch_franchise_${offset / 10}"),
                installmentOrder = FieldPatch.Set((offset % 10) + 1)
            )
        }
        val bigFile = tempFolder.newFile("multi_chunk_delta.json")
        bigFile.writeText(
            CatalogDeltaCodec.encode(
                packageId = "multi_chunk_560",
                packageVersion = 1,
                requiredBaseCatalogVersion = 1,
                targetCatalogVersion = 2,
                minCompatibleAppVersionCode = 3,
                operations = CatalogDeltaOperations(patches = patches)
            )
        )

        val result = env.repository.applyCatalogDelta(bigFile)
        assertTrue(result is DeltaApplyResult.Applied)
        assertEquals(560, (result as DeltaApplyResult.Applied).updatedCount)
        assertEquals("batch_franchise_55", env.db.animeDao().getAnimeById(50_559)?.franchiseId)
        assertEquals(10, env.db.animeDao().getAnimeById(50_559)?.installmentOrder)
    }
}
