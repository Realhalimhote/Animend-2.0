package com.example.data.catalog

import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeRelationEntity
import com.example.data.local.entity.AnimeRelationType
import com.example.data.local.query.TitleSearchNormalizer
import java.security.MessageDigest
import java.util.Locale

/**
 * Tri-state wrapper distinguishing omitted fields ([Unchanged]) from explicitly supplied
 * values including explicit `null` ([Set]).
 */
sealed interface FieldPatch<out T> {
    data object Unchanged : FieldPatch<Nothing>
    data class Set<T>(val value: T) : FieldPatch<T>
}

data class CatalogDeltaCounts(
    val inserts: Int = 0,
    val patches: Int = 0,
    val deactivations: Int = 0,
    val relations: Int = 0
)

data class CatalogDeltaManifest(
    val format: String = FORMAT_ID,
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val packageId: String,
    val packageVersion: Int,
    val requiredBaseCatalogVersion: Int,
    val targetCatalogVersion: Int,
    val minCompatibleAppVersionCode: Int,
    val payloadSha256: String,
    val counts: CatalogDeltaCounts,
    val releaseNotes: String = ""
) {
    companion object {
        const val FORMAT_ID = "animend-catalog-delta"
        const val CURRENT_FORMAT_VERSION = 1
    }
}

data class AnimeInsertRecord(
    val animeId: Int,
    val title: String,
    val englishTitle: String? = null,
    val japaneseTitle: String? = null,
    val synopsis: String? = null,
    val type: String? = null,
    val source: String? = null,
    val episodes: Int? = null,
    val status: String? = null,
    val duration: String? = null,
    val rating: String? = null,
    val year: Int? = null,
    val season: String? = null,
    val score: Double? = null,
    val scoredBy: Int? = null,
    val members: Int? = null,
    val favorites: Int? = null,
    val rank: Int? = null,
    val popularity: Int? = null,
    val genres: List<String> = emptyList(),
    val themes: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val coverUrl: String? = null,
    val franchiseId: String? = null,
    val installmentOrder: Int? = null,
    val isActive: Boolean = true,
    val supersededByAnimeId: Int? = null,
    val metadataSource: String? = null,
    val metadataUpdatedAt: Long? = null
) {
    fun toEntity(): AnimeEntity {
        val cleanGenres = genres.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanThemes = themes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanDemographics = demographics.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanStudios = studios.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return AnimeEntity(
            animeId = animeId,
            title = title.trim(),
            englishTitle = englishTitle,
            japaneseTitle = japaneseTitle,
            synopsis = synopsis,
            type = type,
            source = source,
            episodes = episodes,
            status = status,
            duration = duration,
            rating = rating,
            year = year,
            season = season,
            score = score,
            scoredBy = scoredBy,
            members = members,
            favorites = favorites,
            rank = rank,
            popularity = popularity,
            genresCsv = cleanGenres.joinToString("|"),
            themesCsv = cleanThemes.joinToString("|"),
            demographicsCsv = cleanDemographics.joinToString("|"),
            studiosCsv = cleanStudios.joinToString("|"),
            genresToken = toSearchToken(cleanGenres),
            themesToken = toSearchToken(cleanThemes),
            demographicsToken = toSearchToken(cleanDemographics),
            studiosToken = toSearchToken(cleanStudios),
            coverUrl = coverUrl,
            searchNormalized = TitleSearchNormalizer.buildSearchNormalized(
                title = title.trim(),
                englishTitle = englishTitle,
                japaneseTitle = japaneseTitle
            ),
            franchiseId = franchiseId,
            installmentOrder = installmentOrder,
            isActive = isActive,
            supersededByAnimeId = supersededByAnimeId,
            metadataSource = metadataSource,
            metadataUpdatedAt = metadataUpdatedAt
        )
    }
}

/**
 * Sparse field-level patch for an existing `anime` row.
 *
 * Documented field semantics:
 * - [FieldPatch.Unchanged] (key omitted in JSON): leaves existing database column untouched.
 * - Nullable columns (`englishTitle`, `japaneseTitle`, `synopsis`, `type`, `source`, `episodes`,
 *   `status`, `duration`, `rating`, `year`, `season`, `score`, `scoredBy`, `members`, `favorites`,
 *   `rank`, `popularity`, `franchiseId`, `installmentOrder`, `supersededByAnimeId`,
 *   `metadataSource`, `metadataUpdatedAt`): explicit `null` clears the column to `NULL`.
 * - `coverUrl`: explicit `null` preserves the existing locally cached `coverUrl` (`COALESCE` policy);
 *   non-null replaces `coverUrl`.
 * - Non-nullable scalar fields (`title`, `isActive`): explicit `null` is rejected at validation.
 * - List fields (`genres`, `themes`, `demographics`, `studios`): explicit `null` is rejected at
 *   validation (supply `[]` to clear both CSV and token columns).
 */
data class AnimePatchRecord(
    val animeId: Int,
    val title: FieldPatch<String> = FieldPatch.Unchanged,
    val englishTitle: FieldPatch<String?> = FieldPatch.Unchanged,
    val japaneseTitle: FieldPatch<String?> = FieldPatch.Unchanged,
    val synopsis: FieldPatch<String?> = FieldPatch.Unchanged,
    val type: FieldPatch<String?> = FieldPatch.Unchanged,
    val source: FieldPatch<String?> = FieldPatch.Unchanged,
    val episodes: FieldPatch<Int?> = FieldPatch.Unchanged,
    val status: FieldPatch<String?> = FieldPatch.Unchanged,
    val duration: FieldPatch<String?> = FieldPatch.Unchanged,
    val rating: FieldPatch<String?> = FieldPatch.Unchanged,
    val year: FieldPatch<Int?> = FieldPatch.Unchanged,
    val season: FieldPatch<String?> = FieldPatch.Unchanged,
    val score: FieldPatch<Double?> = FieldPatch.Unchanged,
    val scoredBy: FieldPatch<Int?> = FieldPatch.Unchanged,
    val members: FieldPatch<Int?> = FieldPatch.Unchanged,
    val favorites: FieldPatch<Int?> = FieldPatch.Unchanged,
    val rank: FieldPatch<Int?> = FieldPatch.Unchanged,
    val popularity: FieldPatch<Int?> = FieldPatch.Unchanged,
    val genres: FieldPatch<List<String>> = FieldPatch.Unchanged,
    val themes: FieldPatch<List<String>> = FieldPatch.Unchanged,
    val demographics: FieldPatch<List<String>> = FieldPatch.Unchanged,
    val studios: FieldPatch<List<String>> = FieldPatch.Unchanged,
    val coverUrl: FieldPatch<String?> = FieldPatch.Unchanged,
    val franchiseId: FieldPatch<String?> = FieldPatch.Unchanged,
    val installmentOrder: FieldPatch<Int?> = FieldPatch.Unchanged,
    val isActive: FieldPatch<Boolean> = FieldPatch.Unchanged,
    val supersededByAnimeId: FieldPatch<Int?> = FieldPatch.Unchanged,
    val metadataSource: FieldPatch<String?> = FieldPatch.Unchanged,
    val metadataUpdatedAt: FieldPatch<Long?> = FieldPatch.Unchanged
) {
    fun hasAnyChange(): Boolean =
        title !is FieldPatch.Unchanged ||
            englishTitle !is FieldPatch.Unchanged ||
            japaneseTitle !is FieldPatch.Unchanged ||
            synopsis !is FieldPatch.Unchanged ||
            type !is FieldPatch.Unchanged ||
            source !is FieldPatch.Unchanged ||
            episodes !is FieldPatch.Unchanged ||
            status !is FieldPatch.Unchanged ||
            duration !is FieldPatch.Unchanged ||
            rating !is FieldPatch.Unchanged ||
            year !is FieldPatch.Unchanged ||
            season !is FieldPatch.Unchanged ||
            score !is FieldPatch.Unchanged ||
            scoredBy !is FieldPatch.Unchanged ||
            members !is FieldPatch.Unchanged ||
            favorites !is FieldPatch.Unchanged ||
            rank !is FieldPatch.Unchanged ||
            popularity !is FieldPatch.Unchanged ||
            genres !is FieldPatch.Unchanged ||
            themes !is FieldPatch.Unchanged ||
            demographics !is FieldPatch.Unchanged ||
            studios !is FieldPatch.Unchanged ||
            coverUrl !is FieldPatch.Unchanged ||
            franchiseId !is FieldPatch.Unchanged ||
            installmentOrder !is FieldPatch.Unchanged ||
            isActive !is FieldPatch.Unchanged ||
            supersededByAnimeId !is FieldPatch.Unchanged ||
            metadataSource !is FieldPatch.Unchanged ||
            metadataUpdatedAt !is FieldPatch.Unchanged
}

data class AnimeDeactivationRecord(
    val animeId: Int,
    val supersededByAnimeId: FieldPatch<Int?> = FieldPatch.Unchanged,
    val metadataSource: FieldPatch<String?> = FieldPatch.Unchanged,
    val metadataUpdatedAt: FieldPatch<Long?> = FieldPatch.Unchanged
) {
    fun toPatchRecord(): AnimePatchRecord = AnimePatchRecord(
        animeId = animeId,
        isActive = FieldPatch.Set(false),
        supersededByAnimeId = supersededByAnimeId,
        metadataSource = metadataSource,
        metadataUpdatedAt = metadataUpdatedAt
    )
}

data class AnimeRelationUpsertRecord(
    val sourceAnimeId: Int,
    val targetAnimeId: Int,
    val relationType: AnimeRelationType,
    val franchiseId: String? = null,
    val relationOrder: Int? = null,
    val metadataSource: String,
    val metadataUpdatedAt: Long
) {
    fun toEntity(): AnimeRelationEntity = AnimeRelationEntity(
        sourceAnimeId = sourceAnimeId,
        targetAnimeId = targetAnimeId,
        relationType = relationType.name,
        franchiseId = franchiseId,
        relationOrder = relationOrder,
        metadataSource = metadataSource.trim(),
        metadataUpdatedAt = metadataUpdatedAt
    )
}

data class CatalogDeltaOperations(
    val inserts: List<AnimeInsertRecord> = emptyList(),
    val patches: List<AnimePatchRecord> = emptyList(),
    val deactivations: List<AnimeDeactivationRecord> = emptyList(),
    val relations: List<AnimeRelationUpsertRecord> = emptyList()
)

sealed interface DeltaApplyResult {
    data class Applied(
        val packageId: String,
        val packageVersion: Int,
        val previousCatalogVersion: Int,
        val newCatalogVersion: Int,
        val insertedCount: Int,
        val updatedCount: Int,
        val deactivatedCount: Int,
        val relationsUpsertedCount: Int
    ) : DeltaApplyResult

    data class AlreadyApplied(
        val packageId: String,
        val packageVersion: Int,
        val appliedAtMs: Long,
        val currentCatalogVersion: Int
    ) : DeltaApplyResult

    data class Rejected(
        val reason: DeltaRejectionReason,
        val message: String
    ) : DeltaApplyResult
}

enum class DeltaRejectionReason {
    BASELINE_NOT_INITIALIZED,
    INVALID_FORMAT,
    INVALID_MANIFEST,
    INVALID_CHECKSUM,
    INCOMPATIBLE_APP_VERSION,
    WRONG_BASE_VERSION,
    STALE_PACKAGE,
    CONFLICTING_PACKAGE_RECEIPT,
    UNKNOWN_FIELD,
    INVALID_OPERATION,
    INVALID_RELATION_TYPE,
    INVALID_ID,
    COUNT_MISMATCH,
    TARGET_NOT_FOUND
}

internal class DeltaRejectedException(
    val reason: DeltaRejectionReason,
    override val message: String
) : IllegalArgumentException(message)

internal fun toSearchToken(values: List<String>): String =
    if (values.isEmpty()) "" else "|${values.joinToString("|")}|"

/**
 * Deterministic canonical operation digester used both during streaming verification and
 * package encoding so SHA-256 verification executes in O(1) memory without materializing
 * full raw package files.
 */
internal class CanonicalDeltaDigest {
    private val digest = MessageDigest.getInstance("SHA-256").apply {
        update("animend-delta-ops-v1\n".toByteArray(Charsets.UTF_8))
    }

    fun updateInsert(record: AnimeInsertRecord) {
        appendLine("I|${record.animeId}")
        appendNullableString("title", record.title)
        appendNullableString("englishTitle", record.englishTitle)
        appendNullableString("japaneseTitle", record.japaneseTitle)
        appendNullableString("synopsis", record.synopsis)
        appendNullableString("type", record.type)
        appendNullableString("source", record.source)
        appendNullableInt("episodes", record.episodes)
        appendNullableString("status", record.status)
        appendNullableString("duration", record.duration)
        appendNullableString("rating", record.rating)
        appendNullableInt("year", record.year)
        appendNullableString("season", record.season)
        appendNullableDouble("score", record.score)
        appendNullableInt("scoredBy", record.scoredBy)
        appendNullableInt("members", record.members)
        appendNullableInt("favorites", record.favorites)
        appendNullableInt("rank", record.rank)
        appendNullableInt("popularity", record.popularity)
        appendStringList("genres", record.genres)
        appendStringList("themes", record.themes)
        appendStringList("demographics", record.demographics)
        appendStringList("studios", record.studios)
        appendNullableString("coverUrl", record.coverUrl)
        appendNullableString("franchiseId", record.franchiseId)
        appendNullableInt("installmentOrder", record.installmentOrder)
        appendLine("isActive=${record.isActive}")
        appendNullableInt("supersededByAnimeId", record.supersededByAnimeId)
        appendNullableString("metadataSource", record.metadataSource)
        appendNullableLong("metadataUpdatedAt", record.metadataUpdatedAt)
    }

    fun updatePatch(record: AnimePatchRecord) {
        appendLine("P|${record.animeId}")
        appendStringPatch("title", record.title)
        appendNullableStringPatch("englishTitle", record.englishTitle)
        appendNullableStringPatch("japaneseTitle", record.japaneseTitle)
        appendNullableStringPatch("synopsis", record.synopsis)
        appendNullableStringPatch("type", record.type)
        appendNullableStringPatch("source", record.source)
        appendNullableIntPatch("episodes", record.episodes)
        appendNullableStringPatch("status", record.status)
        appendNullableStringPatch("duration", record.duration)
        appendNullableStringPatch("rating", record.rating)
        appendNullableIntPatch("year", record.year)
        appendNullableStringPatch("season", record.season)
        appendNullableDoublePatch("score", record.score)
        appendNullableIntPatch("scoredBy", record.scoredBy)
        appendNullableIntPatch("members", record.members)
        appendNullableIntPatch("favorites", record.favorites)
        appendNullableIntPatch("rank", record.rank)
        appendNullableIntPatch("popularity", record.popularity)
        appendStringListPatch("genres", record.genres)
        appendStringListPatch("themes", record.themes)
        appendStringListPatch("demographics", record.demographics)
        appendStringListPatch("studios", record.studios)
        appendNullableStringPatch("coverUrl", record.coverUrl)
        appendNullableStringPatch("franchiseId", record.franchiseId)
        appendNullableIntPatch("installmentOrder", record.installmentOrder)
        appendBooleanPatch("isActive", record.isActive)
        appendNullableIntPatch("supersededByAnimeId", record.supersededByAnimeId)
        appendNullableStringPatch("metadataSource", record.metadataSource)
        appendNullableLongPatch("metadataUpdatedAt", record.metadataUpdatedAt)
    }

    fun updateDeactivation(record: AnimeDeactivationRecord) {
        appendLine("D|${record.animeId}")
        appendNullableIntPatch("supersededByAnimeId", record.supersededByAnimeId)
        appendNullableStringPatch("metadataSource", record.metadataSource)
        appendNullableLongPatch("metadataUpdatedAt", record.metadataUpdatedAt)
    }

    fun updateRelation(record: AnimeRelationUpsertRecord) {
        appendLine("R|${record.sourceAnimeId}|${record.targetAnimeId}|${record.relationType.name}")
        appendNullableString("franchiseId", record.franchiseId)
        appendNullableInt("relationOrder", record.relationOrder)
        appendNullableString("metadataSource", record.metadataSource)
        appendNullableLong("metadataUpdatedAt", record.metadataUpdatedAt)
    }

    fun sha256Hex(): String =
        digest.digest().joinToString("") { byte -> "%02x".format(Locale.ROOT, byte) }

    private fun appendStringPatch(name: String, patch: FieldPatch<String>) {
        if (patch is FieldPatch.Set) appendNullableString(name, patch.value)
    }

    private fun appendNullableStringPatch(name: String, patch: FieldPatch<String?>) {
        if (patch is FieldPatch.Set) appendNullableString(name, patch.value)
    }

    private fun appendNullableIntPatch(name: String, patch: FieldPatch<Int?>) {
        if (patch is FieldPatch.Set) appendNullableInt(name, patch.value)
    }

    private fun appendNullableLongPatch(name: String, patch: FieldPatch<Long?>) {
        if (patch is FieldPatch.Set) appendNullableLong(name, patch.value)
    }

    private fun appendNullableDoublePatch(name: String, patch: FieldPatch<Double?>) {
        if (patch is FieldPatch.Set) appendNullableDouble(name, patch.value)
    }

    private fun appendBooleanPatch(name: String, patch: FieldPatch<Boolean>) {
        if (patch is FieldPatch.Set) appendLine("$name=${patch.value}")
    }

    private fun appendStringListPatch(name: String, patch: FieldPatch<List<String>>) {
        if (patch is FieldPatch.Set) appendStringList(name, patch.value)
    }

    private fun appendNullableString(name: String, value: String?) {
        if (value == null) {
            appendLine("$name=NULL")
        } else {
            val bytes = value.toByteArray(Charsets.UTF_8)
            appendLine("$name=S:${bytes.size}:")
            digest.update(bytes)
            digest.update('\n'.code.toByte())
        }
    }

    private fun appendNullableInt(name: String, value: Int?) {
        appendLine("$name=${value?.toString() ?: "NULL"}")
    }

    private fun appendNullableLong(name: String, value: Long?) {
        appendLine("$name=${value?.toString() ?: "NULL"}")
    }

    private fun appendNullableDouble(name: String, value: Double?) {
        val formatted = value?.let {
            if (it == 0.0) "0.0" else it.toString()
        } ?: "NULL"
        appendLine("$name=$formatted")
    }

    private fun appendStringList(name: String, values: List<String>) {
        appendLine("$name=L:${values.size}")
        values.forEachIndexed { idx, v -> appendNullableString("$name[$idx]", v) }
    }

    private fun appendLine(line: String) {
        digest.update(line.toByteArray(Charsets.UTF_8))
        digest.update('\n'.code.toByte())
    }
}
