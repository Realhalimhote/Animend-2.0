package com.example.data.backup

import com.example.data.local.entity.WatchlistEntryEntity
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

object BackupCodec {

    const val BACKUP_FORMAT = "animend-backup"
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_BACKUP_BYTES = 25 * 1024 * 1024 // 25 MiB safety bound

    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val envelopeAdapter: JsonAdapter<BackupEnvelope> by lazy {
        moshi.adapter(BackupEnvelope::class.java).indent("  ").failOnUnknown()
    }

    fun encode(
        applicationId: String,
        appVersionName: String,
        appVersionCode: Int,
        exportedAtEpochMs: Long,
        entries: List<WatchlistEntryEntity>,
        preferences: UserPreferences
    ): Pair<String, BackupEnvelope> {
        val normalizedEntries = entries
            .sortedBy { it.animeId }
            .map { entry ->
                BackupWatchlistEntry(
                    animeId = entry.animeId,
                    status = WatchStatus.fromStorage(entry.status).name,
                    isFavourite = entry.isFavourite,
                    userRating = entry.userRating?.coerceIn(1, 10),
                    updatedAt = entry.updatedAt.coerceAtLeast(0L)
                )
            }

        val normalizedPrefs = BackupPreferences(
            preferredGenres = preferences.preferredGenres.map { it.trim() }.filter { it.isNotBlank() }.distinct().sorted(),
            preferredThemes = preferences.preferredThemes.map { it.trim() }.filter { it.isNotBlank() }.distinct().sorted(),
            onboardingCompleted = preferences.onboardingCompleted,
            includeExplicitContent = preferences.includeExplicitContent
        )

        val checksum = computePayloadChecksum(
            format = BACKUP_FORMAT,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            applicationId = applicationId,
            exportedAtEpochMs = exportedAtEpochMs,
            entries = normalizedEntries,
            preferences = normalizedPrefs
        )

        val envelope = BackupEnvelope(
            format = BACKUP_FORMAT,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            applicationId = applicationId,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            exportedAtEpochMs = exportedAtEpochMs,
            checksumSha256 = checksum,
            watchlistEntries = normalizedEntries,
            preferences = normalizedPrefs
        )

        return envelopeAdapter.toJson(envelope) to envelope
    }

    fun decodeAndValidate(
        rawBytes: ByteArray,
        expectedApplicationId: String
    ): BackupValidationResult {
        if (rawBytes.isEmpty()) {
            return BackupValidationResult.Invalid("Selected backup file is empty.")
        }
        if (rawBytes.size > MAX_BACKUP_BYTES) {
            return BackupValidationResult.Invalid("Backup file exceeds the 25 MB safety limit.")
        }

        val jsonText = try {
            rawBytes.toString(StandardCharsets.UTF_8)
        } catch (_: Exception) {
            return BackupValidationResult.Invalid("Backup file is not valid UTF-8 text.")
        }

        if (jsonText.isBlank()) {
            return BackupValidationResult.Invalid("Selected backup file contains no data.")
        }

        val envelope = try {
            envelopeAdapter.fromJson(jsonText)
        } catch (e: Exception) {
            return BackupValidationResult.Invalid(
                "File is not a valid AniMend JSON backup (${e.javaClass.simpleName})."
            )
        } ?: return BackupValidationResult.Invalid("Backup JSON decoded to null.")

        if (envelope.format != BACKUP_FORMAT) {
            return BackupValidationResult.Invalid(
                "Unrecognized backup format '${envelope.format}'. Expected '$BACKUP_FORMAT'."
            )
        }

        if (envelope.schemaVersion < 1) {
            return BackupValidationResult.Invalid(
                "Invalid backup schema version (${envelope.schemaVersion})."
            )
        }

        if (envelope.schemaVersion > CURRENT_SCHEMA_VERSION) {
            return BackupValidationResult.Invalid(
                "Unsupported backup schema version v${envelope.schemaVersion}. This build supports up to v$CURRENT_SCHEMA_VERSION. Update AniMend before restoring this file."
            )
        }

        if (envelope.applicationId != expectedApplicationId) {
            return BackupValidationResult.Invalid(
                "Backup belongs to application '${envelope.applicationId}', expected '$expectedApplicationId'."
            )
        }

        if (envelope.exportedAtEpochMs <= 0L) {
            return BackupValidationResult.Invalid("Backup export timestamp is missing or invalid.")
        }

        val normalizedHex = envelope.checksumSha256.trim().lowercase(Locale.ROOT)
        if (normalizedHex.length != 64 || !normalizedHex.all { it in '0'..'9' || it in 'a'..'f' }) {
            return BackupValidationResult.Invalid("Backup integrity checksum format is invalid.")
        }

        val expectedChecksum = computePayloadChecksum(
            format = envelope.format,
            schemaVersion = envelope.schemaVersion,
            applicationId = envelope.applicationId,
            exportedAtEpochMs = envelope.exportedAtEpochMs,
            entries = envelope.watchlistEntries,
            preferences = envelope.preferences
        )

        if (normalizedHex != expectedChecksum) {
            return BackupValidationResult.Invalid(
                "Backup integrity check failed (SHA-256 mismatch). The file may be corrupted or modified."
            )
        }

        val seenAnimeIds = HashSet<Int>(envelope.watchlistEntries.size)
        val validStatusNames = WatchStatus.entries.map { it.name }.toSet()
        val entities = ArrayList<WatchlistEntryEntity>(envelope.watchlistEntries.size)

        for (entry in envelope.watchlistEntries) {
            if (entry.animeId <= 0) {
                return BackupValidationResult.Invalid("Backup contains an invalid animeId (${entry.animeId}).")
            }
            if (!seenAnimeIds.add(entry.animeId)) {
                return BackupValidationResult.Invalid("Backup contains duplicate entry for animeId ${entry.animeId}.")
            }
            if (entry.status !in validStatusNames) {
                return BackupValidationResult.Invalid(
                    "Backup contains unsupported watch status '${entry.status}' for animeId ${entry.animeId}."
                )
            }
            if (entry.userRating != null && entry.userRating !in 1..10) {
                return BackupValidationResult.Invalid(
                    "Backup contains out-of-range rating (${entry.userRating}) for animeId ${entry.animeId}."
                )
            }
            if (entry.updatedAt < 0L) {
                return BackupValidationResult.Invalid(
                    "Backup contains negative timestamp for animeId ${entry.animeId}."
                )
            }
            entities.add(
                WatchlistEntryEntity(
                    animeId = entry.animeId,
                    status = entry.status,
                    isFavourite = entry.isFavourite,
                    userRating = entry.userRating,
                    updatedAt = entry.updatedAt
                )
            )
        }

        if (envelope.preferences.preferredGenres.any { it.isBlank() } ||
            envelope.preferences.preferredThemes.any { it.isBlank() }
        ) {
            return BackupValidationResult.Invalid("Backup preferences contain blank genre or theme entries.")
        }

        val normalizedPrefs = BackupPreferences(
            preferredGenres = envelope.preferences.preferredGenres.map { it.trim() }.distinct().sorted(),
            preferredThemes = envelope.preferences.preferredThemes.map { it.trim() }.distinct().sorted(),
            onboardingCompleted = envelope.preferences.onboardingCompleted,
            includeExplicitContent = envelope.preferences.includeExplicitContent
        )

        return BackupValidationResult.Valid(
            envelope = envelope,
            normalizedEntries = entities,
            normalizedPreferences = normalizedPrefs
        )
    }

    internal fun computePayloadChecksum(
        format: String,
        schemaVersion: Int,
        applicationId: String,
        exportedAtEpochMs: Long,
        entries: List<BackupWatchlistEntry>,
        preferences: BackupPreferences
    ): String {
        val canonical = buildString {
            append(format).append('|')
            append(schemaVersion).append('|')
            append(applicationId).append('|')
            append(exportedAtEpochMs).append('\n')

            entries.sortedBy { it.animeId }.forEach { e ->
                append("E:")
                    .append(e.animeId).append('|')
                    .append(e.status).append('|')
                    .append(e.isFavourite).append('|')
                    .append(e.userRating?.toString() ?: "null").append('|')
                    .append(e.updatedAt)
                    .append('\n')
            }

            append("G:")
                .append(preferences.preferredGenres.map { it.trim() }.sorted().joinToString(","))
                .append('\n')
            append("T:")
                .append(preferences.preferredThemes.map { it.trim() }.sorted().joinToString(","))
                .append('\n')
            append("O:")
                .append(preferences.onboardingCompleted)
                .append('\n')
            if (preferences.includeExplicitContent != null) {
                append("X:")
                    .append(preferences.includeExplicitContent)
                    .append('\n')
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    /**
     * Exact deterministic conflict-resolution rules for Merge mode:
     * - Local-only entries are preserved.
     * - Backup-only entries are inserted.
     * - When an animeId exists in both local and backup:
     *   - Higher `updatedAt` wins outright.
     *   - On equal `updatedAt`, favourites OR together, non-null rating is preserved
     *     (preferring incoming on dual ratings), and non-NONE watch status is preserved
     *     (preferring local if already set).
     */
    fun mergeWatchlistEntries(
        localEntries: List<WatchlistEntryEntity>,
        incomingEntries: List<WatchlistEntryEntity>
    ): List<WatchlistEntryEntity> {
        val mergedById = LinkedHashMap<Int, WatchlistEntryEntity>(localEntries.size + incomingEntries.size)
        localEntries.forEach { mergedById[it.animeId] = it }

        incomingEntries.forEach { incoming ->
            val local = mergedById[incoming.animeId]
            mergedById[incoming.animeId] = when {
                local == null -> incoming
                incoming.updatedAt > local.updatedAt -> incoming
                local.updatedAt > incoming.updatedAt -> local
                else -> WatchlistEntryEntity(
                    animeId = incoming.animeId,
                    status = if (local.status != WatchStatus.NONE.name) local.status else incoming.status,
                    isFavourite = local.isFavourite || incoming.isFavourite,
                    userRating = incoming.userRating ?: local.userRating,
                    updatedAt = local.updatedAt
                )
            }
        }
        return mergedById.values.toList()
    }
}
