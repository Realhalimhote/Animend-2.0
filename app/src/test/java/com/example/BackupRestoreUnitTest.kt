package com.example

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.data.backup.BackupCodec
import com.example.data.backup.BackupPreferences
import com.example.data.backup.BackupRestoreCoordinator
import com.example.data.backup.BackupValidationResult
import com.example.data.backup.BackupWatchlistEntry
import com.example.data.backup.RestoreFailedException
import com.example.data.backup.RestoreMode
import com.example.data.backup.UserPreferencesStore
import com.example.data.backup.WatchlistTransactionStore
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class BackupRestoreUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryTransactionalWatchlistStore(
        initialCatalogIds: Set<Int> = setOf(1, 5, 400, 11887, 57666),
        initialEntries: List<WatchlistEntryEntity> = emptyList(),
        var failTransactionAtCommit: Boolean = false
    ) : WatchlistTransactionStore {
        val catalogIds: Set<Int> = initialCatalogIds
        private val entries = LinkedHashMap<Int, WatchlistEntryEntity>().apply {
            initialEntries.forEach { put(it.animeId, it) }
        }

        override suspend fun getExistingCatalogIds(ids: List<Int>): Set<Int> =
            ids.filterTo(HashSet()) { it in catalogIds }

        override suspend fun getAllEntriesSnapshot(): List<WatchlistEntryEntity> =
            entries.values.sortedBy { it.animeId }

        override suspend fun runInTransaction(block: suspend () -> Unit) {
            val workingCopy = LinkedHashMap(entries)
            try {
                block()
                if (failTransactionAtCommit) {
                    throw IOException("Simulated SQLite transaction commit failure")
                }
            } catch (e: Throwable) {
                entries.clear()
                entries.putAll(workingCopy)
                throw e
            }
        }

        override suspend fun deleteAllEntries() {
            entries.clear()
        }

        override suspend fun upsertEntries(entries: List<WatchlistEntryEntity>) {
            entries.forEach { this.entries[it.animeId] = it }
        }
    }

    private fun createTestPreferencesManager(name: String): UserPreferencesManager {
        val file = tempFolder.newFile("$name.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
        return UserPreferencesManager(dataStore)
    }

    @Test
    fun exportAndReplaceRestore_roundTripsUserDataWhilePreservingCatalogAndImportVersion() = runTest {
        val sourceStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                WatchlistEntryEntity(1, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 1000L),
                WatchlistEntryEntity(11887, WatchStatus.WATCHING.name, isFavourite = false, userRating = 8, updatedAt = 2000L),
                WatchlistEntryEntity(5, WatchStatus.NONE.name, isFavourite = true, userRating = null, updatedAt = 3000L)
            )
        )
        val sourcePrefs = createTestPreferencesManager("source_prefs").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Action", "Sci-Fi"), setOf("Space", "Adult Cast"))
        }

        val sourceCoordinator = BackupRestoreCoordinator(
            watchlistStore = sourceStore,
            preferencesStore = sourcePrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val (json, exportResult) = sourceCoordinator.exportJson(nowEpochMs = 1_764_880_000_000L)
        assertEquals(3, exportResult.exportedEntriesCount)
        assertEquals(2, exportResult.favouritesCount)
        assertEquals(2, exportResult.ratedCount)
        assertEquals(2, exportResult.genresCount)
        assertEquals(2, exportResult.themesCount)

        // Restore into a target store that already has its own catalog import state and stale watchlist item
        val targetStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                WatchlistEntryEntity(400, WatchStatus.PLANNED.name, isFavourite = false, userRating = null, updatedAt = 500L)
            )
        )
        val targetPrefs = createTestPreferencesManager("target_prefs").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Comedy"), setOf("School"))
        }

        val targetCoordinator = BackupRestoreCoordinator(
            watchlistStore = targetStore,
            preferencesStore = targetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val inspected = targetCoordinator.inspectBackup(json.toByteArray(Charsets.UTF_8)).getOrThrow()
        assertEquals(3, inspected.validEntries.size)
        assertTrue(inspected.skippedUnknownAnimeIds.isEmpty())

        val restoreResult = targetCoordinator.restore(inspected, RestoreMode.REPLACE)
        assertEquals(3, restoreResult.restoredEntriesCount)
        assertEquals(0, restoreResult.skippedUnknownIdsCount)

        val restoredEntries = targetStore.getAllEntriesSnapshot()
        assertEquals(3, restoredEntries.size)
        assertFalse(restoredEntries.any { it.animeId == 400 })
        assertEquals(WatchStatus.WATCHED.name, restoredEntries.first { it.animeId == 1 }.status)
        assertEquals(10, restoredEntries.first { it.animeId == 1 }.userRating)
        assertTrue(restoredEntries.first { it.animeId == 5 }.isFavourite)

        val finalPrefs = targetPrefs.getSnapshot()
        assertEquals(1, finalPrefs.importCompletedVersion)
        assertTrue(finalPrefs.onboardingCompleted)
        assertEquals(listOf("Action", "Sci-Fi"), finalPrefs.preferredGenres)
        assertEquals(listOf("Adult Cast", "Space"), finalPrefs.preferredThemes)
        assertEquals(setOf(1, 5, 400, 11887, 57666), targetStore.catalogIds)
    }

    @Test
    fun mergeMode_appliesDeterministicTimestampAndTieBreakRulesForLibraryAndPreferences() = runTest {
        val targetStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                // Older local entry (backup timestamp 300 > local 100 -> backup wins)
                WatchlistEntryEntity(1, WatchStatus.WATCHING.name, isFavourite = false, userRating = 7, updatedAt = 100L),
                // Local-only entry -> preserved
                WatchlistEntryEntity(5, WatchStatus.PLANNED.name, isFavourite = false, userRating = null, updatedAt = 150L),
                // Equal timestamp tie (200 == 200 -> merges status/fav/rating)
                WatchlistEntryEntity(400, WatchStatus.NONE.name, isFavourite = true, userRating = null, updatedAt = 200L),
                // Newer local entry (local 500 > backup 250 -> local wins)
                WatchlistEntryEntity(57666, WatchStatus.WATCHED.name, isFavourite = true, userRating = 9, updatedAt = 500L)
            )
        )
        val targetPrefs = createTestPreferencesManager("merge_prefs").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Action"), setOf("Space"))
        }

        val incomingEntries = listOf(
            WatchlistEntryEntity(1, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 300L),
            WatchlistEntryEntity(400, WatchStatus.WATCHED.name, isFavourite = false, userRating = 8, updatedAt = 200L),
            WatchlistEntryEntity(57666, WatchStatus.PLANNED.name, isFavourite = false, userRating = 5, updatedAt = 250L),
            WatchlistEntryEntity(11887, WatchStatus.WATCHING.name, isFavourite = true, userRating = 8, updatedAt = 400L)
        )
        val (json, _) = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = incomingEntries,
            preferences = UserPreferences(
                importCompletedVersion = 99, // Must never leak into target importCompletedVersion
                onboardingCompleted = true,
                preferredGenres = listOf("Sci-Fi"),
                preferredThemes = listOf("Mecha")
            )
        )

        val coordinator = BackupRestoreCoordinator(
            watchlistStore = targetStore,
            preferencesStore = targetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val inspected = coordinator.inspectBackup(json.toByteArray(Charsets.UTF_8)).getOrThrow()
        coordinator.restore(inspected, RestoreMode.MERGE)

        val merged = targetStore.getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(5, merged.size)

        // ID 1: backup won (300 > 100)
        assertEquals(WatchStatus.WATCHED.name, merged[1]?.status)
        assertEquals(10, merged[1]?.userRating)
        assertTrue(merged[1]?.isFavourite == true)

        // ID 5: local-only preserved
        assertEquals(WatchStatus.PLANNED.name, merged[5]?.status)

        // ID 400: equal timestamp tie -> status NONE replaced by WATCHED, fav kept true, rating 8 applied
        assertEquals(WatchStatus.WATCHED.name, merged[400]?.status)
        assertTrue(merged[400]?.isFavourite == true)
        assertEquals(8, merged[400]?.userRating)

        // ID 57666: local won (500 > 250)
        assertEquals(WatchStatus.WATCHED.name, merged[57666]?.status)
        assertEquals(9, merged[57666]?.userRating)

        // ID 11887: backup-only inserted
        assertEquals(WatchStatus.WATCHING.name, merged[11887]?.status)

        // Preferences merged as sorted union; importCompletedVersion stays 1
        val finalPrefs = targetPrefs.getSnapshot()
        assertEquals(1, finalPrefs.importCompletedVersion)
        assertEquals(listOf("Action", "Sci-Fi"), finalPrefs.preferredGenres)
        assertEquals(listOf("Mecha", "Space"), finalPrefs.preferredThemes)
    }

    @Test
    fun validation_rejectsUnsupportedFutureSchemaTamperedChecksumAndInvalidFields() {
        val validJson = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = listOf(
                WatchlistEntryEntity(1, WatchStatus.WATCHED.name, true, 9, 100L)
            ),
            preferences = UserPreferences(onboardingCompleted = true, preferredGenres = listOf("Action"))
        ).first

        // 1. Empty / corrupt JSON
        assertTrue(
            BackupCodec.decodeAndValidate(ByteArray(0), "com.drxgon.animend")
                is BackupValidationResult.Invalid
        )
        assertTrue(
            BackupCodec.decodeAndValidate("{corrupt".toByteArray(), "com.drxgon.animend")
                is BackupValidationResult.Invalid
        )

        // 2. Unsupported future schemaVersion
        val futureSchemaJson = validJson.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99")
        val futureResult = BackupCodec.decodeAndValidate(
            futureSchemaJson.toByteArray(Charsets.UTF_8),
            "com.drxgon.animend"
        )
        assertTrue(futureResult is BackupValidationResult.Invalid)
        assertTrue((futureResult as BackupValidationResult.Invalid).reason.contains("v99"))

        // 3. Tampered payload (checksum mismatch)
        val tamperedJson = validJson.replace("\"userRating\": 9", "\"userRating\": 10")
        val tamperedResult = BackupCodec.decodeAndValidate(
            tamperedJson.toByteArray(Charsets.UTF_8),
            "com.drxgon.animend"
        )
        assertTrue(tamperedResult is BackupValidationResult.Invalid)
        assertTrue((tamperedResult as BackupValidationResult.Invalid).reason.contains("SHA-256"))

        // 4. Wrong applicationId
        val wrongAppResult = BackupCodec.decodeAndValidate(
            validJson.toByteArray(Charsets.UTF_8),
            "com.other.app"
        )
        assertTrue(wrongAppResult is BackupValidationResult.Invalid)

        // 5. Out-of-range rating even with matching checksum
        val badEntries = listOf(
            BackupWatchlistEntry(1, WatchStatus.WATCHED.name, false, 15, 100L)
        )
        val badPrefs = BackupPreferences(emptyList(), emptyList(), true)
        val badChecksum = BackupCodec.computePayloadChecksum(
            format = BackupCodec.BACKUP_FORMAT,
            schemaVersion = 1,
            applicationId = "com.drxgon.animend",
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = badEntries,
            preferences = badPrefs
        )
        val badRatingJson = """
            {
              "format": "animend-backup",
              "schemaVersion": 1,
              "applicationId": "com.drxgon.animend",
              "appVersionName": "2.1",
              "appVersionCode": 2,
              "exportedAtEpochMs": 1764880000000,
              "checksumSha256": "$badChecksum",
              "watchlistEntries": [
                {"animeId": 1, "status": "WATCHED", "isFavourite": false, "userRating": 15, "updatedAt": 100}
              ],
              "preferences": {"preferredGenres": [], "preferredThemes": [], "onboardingCompleted": true}
            }
        """.trimIndent()
        val badRatingResult = BackupCodec.decodeAndValidate(
            badRatingJson.toByteArray(Charsets.UTF_8),
            "com.drxgon.animend"
        )
        assertTrue(badRatingResult is BackupValidationResult.Invalid)
    }

    @Test
    fun twoStageRestore_rollsBackRoomCommitWhenDataStoreWriteFails() = runTest {
        val originalEntries = listOf(
            WatchlistEntryEntity(1, WatchStatus.WATCHING.name, isFavourite = false, userRating = 7, updatedAt = 100L),
            WatchlistEntryEntity(5, WatchStatus.PLANNED.name, isFavourite = true, userRating = null, updatedAt = 200L)
        )
        val watchlistStore = InMemoryTransactionalWatchlistStore(initialEntries = originalEntries)

        val failingPreferencesStore = object : UserPreferencesStore {
            override suspend fun getSnapshot(): UserPreferences = UserPreferences(
                importCompletedVersion = 1,
                onboardingCompleted = true,
                preferredGenres = listOf("Drama")
            )

            override suspend fun applyReplace(
                genres: Set<String>,
                themes: Set<String>,
                onboardingCompleted: Boolean,
                includeExplicitContent: Boolean?
            ) {
                throw IOException("Simulated DataStore I/O failure after Room commit")
            }

            override suspend fun applyMerge(
                genres: Set<String>,
                themes: Set<String>,
                onboardingCompleted: Boolean,
                includeExplicitContent: Boolean?
            ) {
                throw IOException("Simulated DataStore I/O failure after Room commit")
            }
        }

        val (incomingJson, _) = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = listOf(
                WatchlistEntryEntity(400, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 999L)
            ),
            preferences = UserPreferences(onboardingCompleted = true, preferredGenres = listOf("Sci-Fi"))
        )

        val coordinator = BackupRestoreCoordinator(
            watchlistStore = watchlistStore,
            preferencesStore = failingPreferencesStore,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val inspected = coordinator.inspectBackup(incomingJson.toByteArray(Charsets.UTF_8)).getOrThrow()

        var caught: RestoreFailedException? = null
        try {
            coordinator.restore(inspected, RestoreMode.REPLACE)
        } catch (e: RestoreFailedException) {
            caught = e
        }

        assertTrue("Expected RestoreFailedException", caught != null)
        assertTrue("Expected Room rollback flag to be true", caught!!.roomRolledBack)
        assertEquals(originalEntries, watchlistStore.getAllEntriesSnapshot())
    }

    @Test
    fun inspectBackup_skipsUnknownIdsAndRejectsIfZeroCatalogMatches() = runTest {
        val store = InMemoryTransactionalWatchlistStore(initialCatalogIds = setOf(1))
        val prefs = createTestPreferencesManager("catalog_check_prefs")
        val coordinator = BackupRestoreCoordinator(
            watchlistStore = store,
            preferencesStore = prefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val partialJson = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = listOf(
                WatchlistEntryEntity(1, WatchStatus.WATCHED.name, true, 9, 100L),
                WatchlistEntryEntity(999999, WatchStatus.PLANNED.name, false, null, 200L)
            ),
            preferences = UserPreferences(onboardingCompleted = true)
        ).first

        val partialResult = coordinator.inspectBackup(partialJson.toByteArray(Charsets.UTF_8)).getOrThrow()
        assertEquals(listOf(1), partialResult.validEntries.map { it.animeId })
        assertEquals(listOf(999999), partialResult.skippedUnknownAnimeIds)

        val allUnknownJson = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = listOf(
                WatchlistEntryEntity(999999, WatchStatus.PLANNED.name, false, null, 200L)
            ),
            preferences = UserPreferences(onboardingCompleted = true)
        ).first

        val allUnknownResult = coordinator.inspectBackup(allUnknownJson.toByteArray(Charsets.UTF_8))
        assertTrue(allUnknownResult.isFailure)
    }

    @Test
    fun roomTransactionFailure_leavesPreferencesAndCatalogUntouched() = runTest {
        val originalEntries = listOf(
            WatchlistEntryEntity(1, WatchStatus.WATCHING.name, isFavourite = false, userRating = 7, updatedAt = 100L)
        )
        val failingRoomStore = InMemoryTransactionalWatchlistStore(
            initialEntries = originalEntries,
            failTransactionAtCommit = true
        )
        val targetPrefs = createTestPreferencesManager("room_fail_prefs").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Drama"), setOf("Psychological"))
        }

        val (incomingJson, _) = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2,
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = listOf(
                WatchlistEntryEntity(400, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 999L)
            ),
            preferences = UserPreferences(
                importCompletedVersion = 1,
                onboardingCompleted = true,
                preferredGenres = listOf("Sci-Fi"),
                preferredThemes = listOf("Space")
            )
        )

        val coordinator = BackupRestoreCoordinator(
            watchlistStore = failingRoomStore,
            preferencesStore = targetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1",
            appVersionCode = 2
        )

        val inspected = coordinator.inspectBackup(incomingJson.toByteArray(Charsets.UTF_8)).getOrThrow()

        var failed = false
        try {
            coordinator.restore(inspected, RestoreMode.REPLACE)
        } catch (_: IOException) {
            failed = true
        }

        assertTrue("Expected IOException from simulated SQLite transaction failure", failed)
        assertEquals(originalEntries, failingRoomStore.getAllEntriesSnapshot())
        val prefsAfter = targetPrefs.getSnapshot()
        assertEquals(1, prefsAfter.importCompletedVersion)
        assertEquals(listOf("Drama"), prefsAfter.preferredGenres)
        assertEquals(listOf("Psychological"), prefsAfter.preferredThemes)
    }

    @Test
    fun explicitPreference_roundTripsAndPreservesLegacyV1BackupCompatibility() = runTest {
        // 1. Replace mode preserves explicit preference when present in backup
        val sourceStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                WatchlistEntryEntity(1, WatchStatus.WATCHED.name, true, 10, 1000L)
            )
        )
        val sourcePrefs = createTestPreferencesManager("explicit_source").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Action"), setOf("Space"))
            setIncludeExplicitContent(true)
        }
        val sourceCoordinator = BackupRestoreCoordinator(
            watchlistStore = sourceStore,
            preferencesStore = sourcePrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )
        val (exportedTrueJson, _) = sourceCoordinator.exportJson(nowEpochMs = 1_764_880_000_000L)
        assertTrue(exportedTrueJson.contains("\"includeExplicitContent\": true"))

        val unansweredTargetPrefs = createTestPreferencesManager("explicit_unanswered").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Drama"), emptySet())
        }
        assertEquals(null, unansweredTargetPrefs.getSnapshot().includeExplicitContent)
        val targetCoordinator = BackupRestoreCoordinator(
            watchlistStore = InMemoryTransactionalWatchlistStore(),
            preferencesStore = unansweredTargetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )
        val inspectedTrue = targetCoordinator.inspectBackup(exportedTrueJson.toByteArray(Charsets.UTF_8)).getOrThrow()
        // Restoring a backup with includeExplicitContent = true must NEVER silently enable it
        // on an unanswered device (keeps null so the age-gate disclaimer is still shown).
        targetCoordinator.restore(inspectedTrue, RestoreMode.MERGE)
        assertEquals(null, unansweredTargetPrefs.getSnapshot().includeExplicitContent)
        targetCoordinator.restore(inspectedTrue, RestoreMode.REPLACE)
        assertEquals(null, unansweredTargetPrefs.getSnapshot().includeExplicitContent)

        // 2. Restoring keeps an existing device choice of false even if backup specifies true
        val optedOutTargetPrefs = createTestPreferencesManager("explicit_opted_out").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Drama"), emptySet())
            setIncludeExplicitContent(false)
        }
        val optedOutCoordinator = BackupRestoreCoordinator(
            watchlistStore = InMemoryTransactionalWatchlistStore(),
            preferencesStore = optedOutTargetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )
        optedOutCoordinator.restore(inspectedTrue, RestoreMode.MERGE)
        assertEquals(false, optedOutTargetPrefs.getSnapshot().includeExplicitContent)
        optedOutCoordinator.restore(inspectedTrue, RestoreMode.REPLACE)
        assertEquals(false, optedOutTargetPrefs.getSnapshot().includeExplicitContent)

        // 3. Restoring keeps an existing device choice of true even if backup specifies false
        val optedInTargetPrefs = createTestPreferencesManager("explicit_opted_in").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Drama"), emptySet())
            setIncludeExplicitContent(true)
        }
        val optedInCoordinator = BackupRestoreCoordinator(
            watchlistStore = InMemoryTransactionalWatchlistStore(),
            preferencesStore = optedInTargetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )
        val falseBackupJson = BackupCodec.encode(
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3,
            exportedAtEpochMs = 1_764_880_000_100L,
            entries = listOf(WatchlistEntryEntity(1, WatchStatus.WATCHED.name, true, 10, 1000L)),
            preferences = UserPreferences(onboardingCompleted = true, includeExplicitContent = false)
        ).first
        val inspectedFalse = optedInCoordinator.inspectBackup(falseBackupJson.toByteArray(Charsets.UTF_8)).getOrThrow()
        optedInCoordinator.restore(inspectedFalse, RestoreMode.MERGE)
        assertEquals(true, optedInTargetPrefs.getSnapshot().includeExplicitContent)
        optedInCoordinator.restore(inspectedFalse, RestoreMode.REPLACE)
        assertEquals(true, optedInTargetPrefs.getSnapshot().includeExplicitContent)

        // 3. Legacy v1 JSON without "includeExplicitContent" property passes SHA-256 validation
        val legacyEntries = listOf(BackupWatchlistEntry(1, WatchStatus.WATCHED.name, true, 9, 500L))
        val legacyPrefs = BackupPreferences(listOf("Action"), listOf("Space"), true, includeExplicitContent = null)
        val legacyChecksum = BackupCodec.computePayloadChecksum(
            format = BackupCodec.BACKUP_FORMAT,
            schemaVersion = 1,
            applicationId = "com.drxgon.animend",
            exportedAtEpochMs = 1_764_880_000_000L,
            entries = legacyEntries,
            preferences = legacyPrefs
        )
        val legacyJson = """
            {
              "format": "animend-backup",
              "schemaVersion": 1,
              "applicationId": "com.drxgon.animend",
              "appVersionName": "2.1.1",
              "appVersionCode": 3,
              "exportedAtEpochMs": 1764880000000,
              "checksumSha256": "$legacyChecksum",
              "watchlistEntries": [
                {"animeId": 1, "status": "WATCHED", "isFavourite": true, "userRating": 9, "updatedAt": 500}
              ],
              "preferences": {"preferredGenres": ["Action"], "preferredThemes": ["Space"], "onboardingCompleted": true}
            }
        """.trimIndent()
        val legacyValidation = BackupCodec.decodeAndValidate(
            legacyJson.toByteArray(Charsets.UTF_8),
            "com.drxgon.animend"
        )
        assertTrue(legacyValidation is BackupValidationResult.Valid)
        val validLegacy = legacyValidation as BackupValidationResult.Valid
        assertEquals(null, validLegacy.normalizedPreferences.includeExplicitContent)
    }

    @Test
    fun onHoldAndDroppedStatuses_roundTripMergeAndKeepLegacyCompatibility() = runTest {
        val sourceStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                WatchlistEntryEntity(1, WatchStatus.ON_HOLD.name, isFavourite = true, userRating = 8, updatedAt = 1000L),
                WatchlistEntryEntity(5, WatchStatus.DROPPED.name, isFavourite = false, userRating = 4, updatedAt = 2000L),
                WatchlistEntryEntity(400, WatchStatus.PLANNED.name, isFavourite = false, userRating = null, updatedAt = 3000L),
                WatchlistEntryEntity(11887, WatchStatus.WATCHING.name, isFavourite = false, userRating = 9, updatedAt = 4000L),
                WatchlistEntryEntity(57666, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 5000L)
            )
        )
        val sourcePrefs = createTestPreferencesManager("status_source").apply {
            setImportCompleted(1)
            saveOnboardingPreferences(setOf("Action"), setOf("Space"))
            setIncludeExplicitContent(false)
        }
        val sourceCoordinator = BackupRestoreCoordinator(
            watchlistStore = sourceStore,
            preferencesStore = sourcePrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )

        val (json, exportResult) = sourceCoordinator.exportJson(nowEpochMs = 1_764_880_000_000L)
        assertEquals(5, exportResult.exportedEntriesCount)
        assertTrue(json.contains("\"status\": \"ON_HOLD\""))
        assertTrue(json.contains("\"status\": \"DROPPED\""))

        val targetStore = InMemoryTransactionalWatchlistStore(
            initialEntries = listOf(
                WatchlistEntryEntity(1, WatchStatus.WATCHING.name, isFavourite = false, userRating = null, updatedAt = 500L),
                WatchlistEntryEntity(5, WatchStatus.PLANNED.name, isFavourite = false, userRating = null, updatedAt = 3500L)
            )
        )
        val targetPrefs = createTestPreferencesManager("status_target").apply {
            setImportCompleted(1)
        }
        val targetCoordinator = BackupRestoreCoordinator(
            watchlistStore = targetStore,
            preferencesStore = targetPrefs,
            applicationId = "com.drxgon.animend",
            appVersionName = "2.1.1",
            appVersionCode = 3
        )

        val inspected = targetCoordinator.inspectBackup(json.toByteArray(Charsets.UTF_8)).getOrThrow()
        assertEquals(5, inspected.validEntries.size)

        // Merge preserves newer local status for 5 (3500 > 2000), updates older local 1 to ON_HOLD (1000 > 500)
        targetCoordinator.restore(inspected, RestoreMode.MERGE)
        val merged = targetStore.getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(WatchStatus.ON_HOLD.name, merged[1]?.status)
        assertEquals(WatchStatus.PLANNED.name, merged[5]?.status)
        assertEquals(WatchStatus.WATCHING.name, merged[11887]?.status)
        assertEquals(WatchStatus.WATCHED.name, merged[57666]?.status)

        // Replace restores all 5 exact statuses including DROPPED
        targetCoordinator.restore(inspected, RestoreMode.REPLACE)
        val replaced = targetStore.getAllEntriesSnapshot().associateBy { it.animeId }
        assertEquals(WatchStatus.ON_HOLD.name, replaced[1]?.status)
        assertEquals(WatchStatus.DROPPED.name, replaced[5]?.status)
        assertEquals(4, replaced[5]?.userRating)
    }
}
