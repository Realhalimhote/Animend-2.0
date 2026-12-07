package com.example.data.backup

import com.example.data.local.entity.WatchlistEntryEntity
import com.example.domain.model.WatchStatus
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class BackupEnvelope(
    val format: String,
    val schemaVersion: Int,
    val applicationId: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val exportedAtEpochMs: Long,
    val checksumSha256: String,
    val watchlistEntries: List<BackupWatchlistEntry>,
    val preferences: BackupPreferences
)

@JsonClass(generateAdapter = true)
data class BackupWatchlistEntry(
    val animeId: Int,
    val status: String,
    val isFavourite: Boolean,
    val userRating: Int?,
    val updatedAt: Long
)

@JsonClass(generateAdapter = true)
data class BackupPreferences(
    val preferredGenres: List<String>,
    val preferredThemes: List<String>,
    val onboardingCompleted: Boolean,
    val includeExplicitContent: Boolean? = null
)

enum class RestoreMode(val label: String, val description: String) {
    REPLACE(
        label = "Replace Current Data",
        description = "Clears your current watchlist, favourites, ratings, and taste tags, then restores the exact backup state. Bundled 28,820-title catalog is never modified."
    ),
    MERGE(
        label = "Merge with Existing",
        description = "Keeps all local entries not in the backup, adds new entries from the backup, keeps the newer timestamp when an anime exists in both (unions favourites & fills missing ratings on ties), and unions preferred genres and themes."
    )
}

sealed interface BackupValidationResult {
    data class Valid(
        val envelope: BackupEnvelope,
        val normalizedEntries: List<WatchlistEntryEntity>,
        val normalizedPreferences: BackupPreferences
    ) : BackupValidationResult

    data class Invalid(val reason: String) : BackupValidationResult
}

data class BackupInspectSummary(
    val envelope: BackupEnvelope,
    val validEntries: List<WatchlistEntryEntity>,
    val skippedUnknownAnimeIds: List<Int>,
    val normalizedPreferences: BackupPreferences,
    val totalWatchlistCount: Int,
    val favouritesCount: Int,
    val ratedCount: Int
)

data class BackupExportResult(
    val fileName: String,
    val exportedEntriesCount: Int,
    val favouritesCount: Int,
    val ratedCount: Int,
    val genresCount: Int,
    val themesCount: Int,
    val exportedAtEpochMs: Long,
    val checksumSha256: String
)

data class BackupRestoreResult(
    val mode: RestoreMode,
    val restoredEntriesCount: Int,
    val skippedUnknownIdsCount: Int,
    val genresCount: Int,
    val themesCount: Int
)

class RestoreFailedException(
    message: String,
    val roomRolledBack: Boolean,
    cause: Throwable? = null
) : RuntimeException(message, cause)
