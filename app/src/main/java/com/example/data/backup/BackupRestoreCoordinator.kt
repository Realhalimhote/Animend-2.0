package com.example.data.backup

import com.example.data.local.entity.WatchlistEntryEntity
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

interface WatchlistTransactionStore {
    suspend fun getExistingCatalogIds(ids: List<Int>): Set<Int>
    suspend fun getAllEntriesSnapshot(): List<WatchlistEntryEntity>
    suspend fun runInTransaction(block: suspend () -> Unit)
    suspend fun deleteAllEntries()
    suspend fun upsertEntries(entries: List<WatchlistEntryEntity>)
}

interface UserPreferencesStore {
    suspend fun getSnapshot(): UserPreferences
    suspend fun applyReplace(
        genres: Set<String>,
        themes: Set<String>,
        onboardingCompleted: Boolean,
        includeExplicitContent: Boolean? = null
    )

    suspend fun applyMerge(
        genres: Set<String>,
        themes: Set<String>,
        onboardingCompleted: Boolean,
        includeExplicitContent: Boolean? = null
    )
}

/**
 * Coordinates backup export, pre-import validation against the catalog, and two-stage restoration
 * across Room (`watchlist_entries`) and DataStore (`UserPreferencesManager`).
 *
 * Because Room SQLite and Jetpack DataStore cannot participate in one shared atomic transaction:
 * 1. A full snapshot of `watchlist_entries` is captured before mutation.
 * 2. Room mutations run atomically inside [WatchlistTransactionStore.runInTransaction].
 * 3. DataStore preferences are updated afterwards; if Stage 2 fails or is cancelled after Stage 1
 *    committed, a `NonCancellable` compensating transaction restores `watchlist_entries` back to
 *    its pre-restore snapshot.
 *
 * The bundled `anime` catalog table and `import_version` preference are never modified.
 */
class BackupRestoreCoordinator(
    private val watchlistStore: WatchlistTransactionStore,
    private val preferencesStore: UserPreferencesStore,
    private val applicationId: String,
    private val appVersionName: String,
    private val appVersionCode: Int
) {
    suspend fun exportJson(nowEpochMs: Long = System.currentTimeMillis()): Pair<String, BackupExportResult> {
        val entries = watchlistStore.getAllEntriesSnapshot()
        val prefs = preferencesStore.getSnapshot()
        val (json, envelope) = BackupCodec.encode(
            applicationId = applicationId,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            exportedAtEpochMs = nowEpochMs,
            entries = entries,
            preferences = prefs
        )

        val result = BackupExportResult(
            fileName = "",
            exportedEntriesCount = entries.size,
            favouritesCount = entries.count { it.isFavourite },
            ratedCount = entries.count { it.userRating != null },
            genresCount = envelope.preferences.preferredGenres.size,
            themesCount = envelope.preferences.preferredThemes.size,
            exportedAtEpochMs = nowEpochMs,
            checksumSha256 = envelope.checksumSha256
        )
        return json to result
    }

    suspend fun inspectBackup(rawBytes: ByteArray): Result<BackupInspectSummary> {
        return when (val decoded = BackupCodec.decodeAndValidate(rawBytes, applicationId)) {
            is BackupValidationResult.Invalid -> {
                Result.failure(IllegalArgumentException(decoded.reason))
            }

            is BackupValidationResult.Valid -> {
                val allIds = decoded.normalizedEntries.map { it.animeId }
                val existingIds = if (allIds.isEmpty()) {
                    emptySet()
                } else {
                    watchlistStore.getExistingCatalogIds(allIds)
                }

                val validEntries = decoded.normalizedEntries.filter { it.animeId in existingIds }
                val skippedIds = decoded.normalizedEntries
                    .map { it.animeId }
                    .filter { it !in existingIds }

                if (decoded.normalizedEntries.isNotEmpty() && validEntries.isEmpty()) {
                    return Result.failure(
                        IllegalArgumentException(
                            "None of the ${decoded.normalizedEntries.size} entries in this backup exist in the bundled catalog."
                        )
                    )
                }

                Result.success(
                    BackupInspectSummary(
                        envelope = decoded.envelope,
                        validEntries = validEntries,
                        skippedUnknownAnimeIds = skippedIds,
                        normalizedPreferences = decoded.normalizedPreferences,
                        totalWatchlistCount = validEntries.count {
                            it.status != WatchStatus.NONE.name
                        },
                        favouritesCount = validEntries.count { it.isFavourite },
                        ratedCount = validEntries.count { it.userRating != null }
                    )
                )
            }
        }
    }

    suspend fun restore(
        summary: BackupInspectSummary,
        mode: RestoreMode
    ): BackupRestoreResult {
        val preRestoreEntries = watchlistStore.getAllEntriesSnapshot()
        val incomingEntries = summary.validEntries

        // Stage 1: Atomic Room restoration on `watchlist_entries` only (`anime` catalog untouched).
        watchlistStore.runInTransaction {
            when (mode) {
                RestoreMode.REPLACE -> {
                    watchlistStore.deleteAllEntries()
                    if (incomingEntries.isNotEmpty()) {
                        watchlistStore.upsertEntries(incomingEntries)
                    }
                }

                RestoreMode.MERGE -> {
                    val merged = BackupCodec.mergeWatchlistEntries(
                        localEntries = preRestoreEntries,
                        incomingEntries = incomingEntries
                    )
                    if (merged.isNotEmpty()) {
                        watchlistStore.upsertEntries(merged)
                    }
                }
            }
        }

        // Stage 2: DataStore restoration (`import_version` untouched) with compensating Room rollback.
        val genres = summary.normalizedPreferences.preferredGenres.toSet()
        val themes = summary.normalizedPreferences.preferredThemes.toSet()
        val onboardingCompleted = summary.normalizedPreferences.onboardingCompleted
        val includeExplicitContent = summary.normalizedPreferences.includeExplicitContent

        try {
            when (mode) {
                RestoreMode.REPLACE -> preferencesStore.applyReplace(
                    genres = genres,
                    themes = themes,
                    onboardingCompleted = onboardingCompleted,
                    includeExplicitContent = includeExplicitContent
                )

                RestoreMode.MERGE -> preferencesStore.applyMerge(
                    genres = genres,
                    themes = themes,
                    onboardingCompleted = onboardingCompleted,
                    includeExplicitContent = includeExplicitContent
                )
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                runCatching { rollbackWatchlist(preRestoreEntries) }
            }
            throw ce
        } catch (prefsError: Exception) {
            val rollbackSucceeded = withContext(NonCancellable) {
                runCatching { rollbackWatchlist(preRestoreEntries) }.isSuccess
            }
            throw RestoreFailedException(
                message = if (rollbackSucceeded) {
                    "Preferences restore failed (${prefsError.message ?: "I/O error"}). Watchlist changes were safely rolled back."
                } else {
                    "Preferences restore failed and automatic library rollback failed (${prefsError.message ?: "I/O error"}). Please retry restore."
                },
                roomRolledBack = rollbackSucceeded,
                cause = prefsError
            )
        }

        return BackupRestoreResult(
            mode = mode,
            restoredEntriesCount = incomingEntries.size,
            skippedUnknownIdsCount = summary.skippedUnknownAnimeIds.size,
            genresCount = genres.size,
            themesCount = themes.size
        )
    }

    private suspend fun rollbackWatchlist(snapshot: List<WatchlistEntryEntity>) {
        watchlistStore.runInTransaction {
            watchlistStore.deleteAllEntries()
            if (snapshot.isNotEmpty()) {
                watchlistStore.upsertEntries(snapshot)
            }
        }
    }
}
