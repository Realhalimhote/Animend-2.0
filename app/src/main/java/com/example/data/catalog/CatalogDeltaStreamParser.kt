package com.example.data.catalog

import android.util.JsonReader
import android.util.JsonToken
import com.example.data.local.entity.AnimeRelationType
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Locale

internal class SectionedDeltaDigester {
    private val insertsDigest = CanonicalSectionDigest("I")
    private val patchesDigest = CanonicalSectionDigest("P")
    private val deactivationsDigest = CanonicalSectionDigest("D")
    private val relationsDigest = CanonicalSectionDigest("R")

    fun updateInsert(record: AnimeInsertRecord) = insertsDigest.updateInsert(record)
    fun updatePatch(record: AnimePatchRecord) = patchesDigest.updatePatch(record)
    fun updateDeactivation(record: AnimeDeactivationRecord) = deactivationsDigest.updateDeactivation(record)
    fun updateRelation(record: AnimeRelationUpsertRecord) = relationsDigest.updateRelation(record)

    fun computePayloadSha256(): String {
        val root = MessageDigest.getInstance("SHA-256")
        val combined = "animend-delta-v1|${insertsDigest.hex()}|${patchesDigest.hex()}|${deactivationsDigest.hex()}|${relationsDigest.hex()}"
        return root.digest(combined.toByteArray(Charsets.UTF_8))
            .joinToString("") { b -> "%02x".format(Locale.ROOT, b) }
    }
}

internal class CanonicalSectionDigest(sectionTag: String) {
    private val digest = MessageDigest.getInstance("SHA-256").apply {
        update("sec:$sectionTag\n".toByteArray(Charsets.UTF_8))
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
        if (record.title is FieldPatch.Set) appendNullableString("title", record.title.value)
        if (record.englishTitle is FieldPatch.Set) appendNullableString("englishTitle", record.englishTitle.value)
        if (record.japaneseTitle is FieldPatch.Set) appendNullableString("japaneseTitle", record.japaneseTitle.value)
        if (record.synopsis is FieldPatch.Set) appendNullableString("synopsis", record.synopsis.value)
        if (record.type is FieldPatch.Set) appendNullableString("type", record.type.value)
        if (record.source is FieldPatch.Set) appendNullableString("source", record.source.value)
        if (record.episodes is FieldPatch.Set) appendNullableInt("episodes", record.episodes.value)
        if (record.status is FieldPatch.Set) appendNullableString("status", record.status.value)
        if (record.duration is FieldPatch.Set) appendNullableString("duration", record.duration.value)
        if (record.rating is FieldPatch.Set) appendNullableString("rating", record.rating.value)
        if (record.year is FieldPatch.Set) appendNullableInt("year", record.year.value)
        if (record.season is FieldPatch.Set) appendNullableString("season", record.season.value)
        if (record.score is FieldPatch.Set) appendNullableDouble("score", record.score.value)
        if (record.scoredBy is FieldPatch.Set) appendNullableInt("scoredBy", record.scoredBy.value)
        if (record.members is FieldPatch.Set) appendNullableInt("members", record.members.value)
        if (record.favorites is FieldPatch.Set) appendNullableInt("favorites", record.favorites.value)
        if (record.rank is FieldPatch.Set) appendNullableInt("rank", record.rank.value)
        if (record.popularity is FieldPatch.Set) appendNullableInt("popularity", record.popularity.value)
        if (record.genres is FieldPatch.Set) appendStringList("genres", record.genres.value)
        if (record.themes is FieldPatch.Set) appendStringList("themes", record.themes.value)
        if (record.demographics is FieldPatch.Set) appendStringList("demographics", record.demographics.value)
        if (record.studios is FieldPatch.Set) appendStringList("studios", record.studios.value)
        if (record.coverUrl is FieldPatch.Set) appendNullableString("coverUrl", record.coverUrl.value)
        if (record.franchiseId is FieldPatch.Set) appendNullableString("franchiseId", record.franchiseId.value)
        if (record.installmentOrder is FieldPatch.Set) appendNullableInt("installmentOrder", record.installmentOrder.value)
        if (record.isActive is FieldPatch.Set) appendLine("isActive=${record.isActive.value}")
        if (record.supersededByAnimeId is FieldPatch.Set) appendNullableInt("supersededByAnimeId", record.supersededByAnimeId.value)
        if (record.metadataSource is FieldPatch.Set) appendNullableString("metadataSource", record.metadataSource.value)
        if (record.metadataUpdatedAt is FieldPatch.Set) appendNullableLong("metadataUpdatedAt", record.metadataUpdatedAt.value)
    }

    fun updateDeactivation(record: AnimeDeactivationRecord) {
        appendLine("D|${record.animeId}")
        if (record.supersededByAnimeId is FieldPatch.Set) appendNullableInt("supersededByAnimeId", record.supersededByAnimeId.value)
        if (record.metadataSource is FieldPatch.Set) appendNullableString("metadataSource", record.metadataSource.value)
        if (record.metadataUpdatedAt is FieldPatch.Set) appendNullableLong("metadataUpdatedAt", record.metadataUpdatedAt.value)
    }

    fun updateRelation(record: AnimeRelationUpsertRecord) {
        appendLine("R|${record.sourceAnimeId}|${record.targetAnimeId}|${record.relationType.name}")
        appendNullableString("franchiseId", record.franchiseId)
        appendNullableInt("relationOrder", record.relationOrder)
        appendNullableString("metadataSource", record.metadataSource)
        appendNullableLong("metadataUpdatedAt", record.metadataUpdatedAt)
    }

    fun hex(): String =
        digest.digest().joinToString("") { byte -> "%02x".format(Locale.ROOT, byte) }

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
        val formatted = value?.let { if (it == 0.0) "0.0" else it.toString() } ?: "NULL"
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

interface CatalogDeltaOperationSink {
    fun onInsert(record: AnimeInsertRecord)
    fun onPatch(record: AnimePatchRecord)
    fun onDeactivation(record: AnimeDeactivationRecord)
    fun onRelation(record: AnimeRelationUpsertRecord)
}

/**
 * Streaming JSON parser & strict validator for AniMend incremental catalog delta packages.
 * Uses [JsonReader] so package size does not require buffering full JSON strings in memory.
 */
object CatalogDeltaStreamParser {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun validateStream(
        inputStream: InputStream,
        onManifestValidated: (CatalogDeltaManifest) -> Unit = {}
    ): CatalogDeltaManifest {
        return parseInternal(
            inputStream = inputStream,
            verifyDigestAndCounts = true,
            onManifestValidated = onManifestValidated,
            sink = null
        )
    }

    fun streamOperations(
        inputStream: InputStream,
        sink: CatalogDeltaOperationSink
    ): CatalogDeltaManifest {
        return parseInternal(
            inputStream = inputStream,
            verifyDigestAndCounts = false,
            onManifestValidated = {},
            sink = sink
        )
    }

    private fun parseInternal(
        inputStream: InputStream,
        verifyDigestAndCounts: Boolean,
        onManifestValidated: (CatalogDeltaManifest) -> Unit,
        sink: CatalogDeltaOperationSink?
    ): CatalogDeltaManifest {
        val digester = if (verifyDigestAndCounts) SectionedDeltaDigester() else null
        var manifest: CatalogDeltaManifest? = null
        var seenOperations = false
        var actualInserts = 0
        var actualPatches = 0
        var actualDeactivations = 0
        var actualRelations = 0

        try {
            JsonReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_FORMAT,
                        "Delta package root must be a JSON object."
                    )
                }
                reader.beginObject()
                while (reader.hasNext()) {
                    when (val key = reader.nextName()) {
                        "manifest" -> {
                            if (manifest != null) {
                                throw DeltaRejectedException(
                                    DeltaRejectionReason.INVALID_MANIFEST,
                                    "Duplicate 'manifest' section."
                                )
                            }
                            manifest = readManifest(reader).also { parsed ->
                                onManifestValidated(parsed)
                            }
                        }
                        "operations" -> {
                            if (seenOperations) {
                                throw DeltaRejectedException(
                                    DeltaRejectionReason.INVALID_FORMAT,
                                    "Duplicate 'operations' section."
                                )
                            }
                            seenOperations = true
                            val counts = readOperations(reader, digester, sink)
                            actualInserts = counts.inserts
                            actualPatches = counts.patches
                            actualDeactivations = counts.deactivations
                            actualRelations = counts.relations
                        }
                        else -> throw DeltaRejectedException(
                            DeltaRejectionReason.UNKNOWN_FIELD,
                            "Unknown top-level field '$key' in delta package."
                        )
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_FORMAT,
                        "Unexpected trailing JSON content after package root."
                    )
                }
            }
        } catch (e: DeltaRejectedException) {
            throw e
        } catch (e: Exception) {
            when (e) {
                is EOFException,
                is IOException,
                is IllegalStateException,
                is NumberFormatException -> throw DeltaRejectedException(
                    DeltaRejectionReason.INVALID_FORMAT,
                    "Malformed delta JSON: ${e.message ?: e.javaClass.simpleName}"
                )
                else -> throw e
            }
        }

        val resolvedManifest = manifest ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "Delta package is missing 'manifest'."
        )
        if (!seenOperations) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_FORMAT,
                "Delta package is missing 'operations'."
            )
        }

        if (verifyDigestAndCounts) {
            val actualCounts = CatalogDeltaCounts(
                inserts = actualInserts,
                patches = actualPatches,
                deactivations = actualDeactivations,
                relations = actualRelations
            )
            if (actualCounts != resolvedManifest.counts) {
                throw DeltaRejectedException(
                    DeltaRejectionReason.COUNT_MISMATCH,
                    "Manifest counts ${resolvedManifest.counts} do not match actual operations $actualCounts."
                )
            }
            val actualSha = digester!!.computePayloadSha256()
            if (!actualSha.equals(resolvedManifest.payloadSha256, ignoreCase = true)) {
                throw DeltaRejectedException(
                    DeltaRejectionReason.INVALID_CHECKSUM,
                    "Package payload checksum mismatch: expected ${resolvedManifest.payloadSha256}, computed $actualSha."
                )
            }
        }

        return resolvedManifest
    }

    private fun readManifest(reader: JsonReader): CatalogDeltaManifest {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "'manifest' must be a JSON object."
            )
        }
        var format: String? = null
        var formatVersion: Int? = null
        var packageId: String? = null
        var packageVersion: Int? = null
        var requiredBaseCatalogVersion: Int? = null
        var targetCatalogVersion: Int? = null
        var minCompatibleAppVersionCode: Int? = null
        var payloadSha256: String? = null
        var counts: CatalogDeltaCounts? = null
        var releaseNotes = ""

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "format" -> format = readRequiredString(reader, "manifest.format")
                "formatVersion" -> formatVersion = readRequiredInt(reader, "manifest.formatVersion")
                "packageId" -> packageId = readRequiredString(reader, "manifest.packageId")
                "packageVersion" -> packageVersion = readRequiredInt(reader, "manifest.packageVersion")
                "requiredBaseCatalogVersion" ->
                    requiredBaseCatalogVersion = readRequiredInt(reader, "manifest.requiredBaseCatalogVersion")
                "targetCatalogVersion" ->
                    targetCatalogVersion = readRequiredInt(reader, "manifest.targetCatalogVersion")
                "minCompatibleAppVersionCode" ->
                    minCompatibleAppVersionCode = readRequiredInt(reader, "manifest.minCompatibleAppVersionCode")
                "payloadSha256" -> payloadSha256 = readRequiredString(reader, "manifest.payloadSha256")
                "counts" -> counts = readCounts(reader)
                "releaseNotes" -> releaseNotes = readRequiredNonNullStringAllowEmpty(reader, "manifest.releaseNotes")
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown manifest field '$key'."
                )
            }
        }
        reader.endObject()

        if (format != CatalogDeltaManifest.FORMAT_ID) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_FORMAT,
                "Unsupported delta format '$format'."
            )
        }
        if (formatVersion != CatalogDeltaManifest.CURRENT_FORMAT_VERSION) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_FORMAT,
                "Unsupported delta formatVersion '$formatVersion'."
            )
        }
        val cleanPackageId = packageId?.trim()
        if (cleanPackageId.isNullOrEmpty()) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.packageId must be non-blank."
            )
        }
        val pkgVersion = packageVersion ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "manifest.packageVersion is required."
        )
        if (pkgVersion < 1) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.packageVersion must be >= 1."
            )
        }
        val requiredBase = requiredBaseCatalogVersion ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "manifest.requiredBaseCatalogVersion is required."
        )
        if (requiredBase < 1) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.requiredBaseCatalogVersion must be >= 1."
            )
        }
        val targetVersion = targetCatalogVersion ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "manifest.targetCatalogVersion is required."
        )
        if (targetVersion <= requiredBase) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.targetCatalogVersion ($targetVersion) must be strictly greater than requiredBaseCatalogVersion ($requiredBase)."
            )
        }
        val minAppVersion = minCompatibleAppVersionCode ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "manifest.minCompatibleAppVersionCode is required."
        )
        if (minAppVersion < 1) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.minCompatibleAppVersionCode must be >= 1."
            )
        }
        val rawSha = payloadSha256?.trim().orEmpty()
        if (!SHA256_REGEX.matches(rawSha)) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_CHECKSUM,
                "manifest.payloadSha256 must be a valid 64-character hex SHA-256 digest."
            )
        }
        val resolvedCounts = counts ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_MANIFEST,
            "manifest.counts is required."
        )

        return CatalogDeltaManifest(
            format = format,
            formatVersion = formatVersion,
            packageId = cleanPackageId,
            packageVersion = pkgVersion,
            requiredBaseCatalogVersion = requiredBase,
            targetCatalogVersion = targetVersion,
            minCompatibleAppVersionCode = minAppVersion,
            payloadSha256 = rawSha.lowercase(Locale.ROOT),
            counts = resolvedCounts,
            releaseNotes = releaseNotes
        )
    }

    private fun readCounts(reader: JsonReader): CatalogDeltaCounts {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "manifest.counts must be a JSON object."
            )
        }
        var inserts = 0
        var patches = 0
        var deactivations = 0
        var relations = 0
        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "inserts" -> inserts = readNonNegativeInt(reader, "manifest.counts.inserts")
                "patches" -> patches = readNonNegativeInt(reader, "manifest.counts.patches")
                "deactivations" -> deactivations = readNonNegativeInt(reader, "manifest.counts.deactivations")
                "relations" -> relations = readNonNegativeInt(reader, "manifest.counts.relations")
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown manifest.counts field '$key'."
                )
            }
        }
        reader.endObject()
        return CatalogDeltaCounts(inserts, patches, deactivations, relations)
    }

    private fun readOperations(
        reader: JsonReader,
        digester: SectionedDeltaDigester?,
        sink: CatalogDeltaOperationSink?
    ): CatalogDeltaCounts {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_FORMAT,
                "'operations' must be a JSON object."
            )
        }
        var insertsCount = 0
        var patchesCount = 0
        var deactivationsCount = 0
        var relationsCount = 0
        var seenInserts = false
        var seenPatches = false
        var seenDeactivations = false
        var seenRelations = false

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "inserts" -> {
                    if (seenInserts) {
                        throw DeltaRejectedException(DeltaRejectionReason.INVALID_FORMAT, "Duplicate 'inserts' array.")
                    }
                    seenInserts = true
                    readArray(reader, "operations.inserts") {
                        val record = readInsert(reader)
                        insertsCount++
                        digester?.updateInsert(record)
                        sink?.onInsert(record)
                    }
                }
                "patches" -> {
                    if (seenPatches) {
                        throw DeltaRejectedException(DeltaRejectionReason.INVALID_FORMAT, "Duplicate 'patches' array.")
                    }
                    seenPatches = true
                    readArray(reader, "operations.patches") {
                        val record = readPatch(reader)
                        patchesCount++
                        digester?.updatePatch(record)
                        sink?.onPatch(record)
                    }
                }
                "deactivations" -> {
                    if (seenDeactivations) {
                        throw DeltaRejectedException(DeltaRejectionReason.INVALID_FORMAT, "Duplicate 'deactivations' array.")
                    }
                    seenDeactivations = true
                    readArray(reader, "operations.deactivations") {
                        val record = readDeactivation(reader)
                        deactivationsCount++
                        digester?.updateDeactivation(record)
                        sink?.onDeactivation(record)
                    }
                }
                "relations" -> {
                    if (seenRelations) {
                        throw DeltaRejectedException(DeltaRejectionReason.INVALID_FORMAT, "Duplicate 'relations' array.")
                    }
                    seenRelations = true
                    readArray(reader, "operations.relations") {
                        val record = readRelation(reader)
                        relationsCount++
                        digester?.updateRelation(record)
                        sink?.onRelation(record)
                    }
                }
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown operations section '$key'."
                )
            }
        }
        reader.endObject()
        return CatalogDeltaCounts(insertsCount, patchesCount, deactivationsCount, relationsCount)
    }

    private inline fun readArray(reader: JsonReader, name: String, onItem: () -> Unit) {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw DeltaRejectedException(DeltaRejectionReason.INVALID_FORMAT, "'$name' must be a JSON array.")
        }
        reader.beginArray()
        while (reader.hasNext()) {
            onItem()
        }
        reader.endArray()
    }

    private fun readInsert(reader: JsonReader): AnimeInsertRecord {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(DeltaRejectionReason.INVALID_OPERATION, "Each insert item must be an object.")
        }
        var animeId: Int? = null
        var title: String? = null
        var englishTitle: String? = null
        var japaneseTitle: String? = null
        var synopsis: String? = null
        var type: String? = null
        var source: String? = null
        var episodes: Int? = null
        var status: String? = null
        var duration: String? = null
        var rating: String? = null
        var year: Int? = null
        var season: String? = null
        var score: Double? = null
        var scoredBy: Int? = null
        var members: Int? = null
        var favorites: Int? = null
        var rank: Int? = null
        var popularity: Int? = null
        var genres: List<String> = emptyList()
        var themes: List<String> = emptyList()
        var demographics: List<String> = emptyList()
        var studios: List<String> = emptyList()
        var coverUrl: String? = null
        var franchiseId: String? = null
        var installmentOrder: Int? = null
        var isActive = true
        var supersededByAnimeId: Int? = null
        var metadataSource: String? = null
        var metadataUpdatedAt: Long? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "animeId" -> animeId = readPositiveId(reader, "insert.animeId")
                "title" -> title = readRequiredString(reader, "insert.title")
                "englishTitle" -> englishTitle = readNullableString(reader, "insert.englishTitle")
                "japaneseTitle" -> japaneseTitle = readNullableString(reader, "insert.japaneseTitle")
                "synopsis" -> synopsis = readNullableString(reader, "insert.synopsis")
                "type" -> type = readNullableString(reader, "insert.type")
                "source" -> source = readNullableString(reader, "insert.source")
                "episodes" -> episodes = readNullableNonNegativeInt(reader, "insert.episodes")
                "status" -> status = readNullableString(reader, "insert.status")
                "duration" -> duration = readNullableString(reader, "insert.duration")
                "rating" -> rating = readNullableString(reader, "insert.rating")
                "year" -> year = readNullableYear(reader, "insert.year")
                "season" -> season = readNullableString(reader, "insert.season")
                "score" -> score = readNullableScore(reader, "insert.score")
                "scoredBy" -> scoredBy = readNullableNonNegativeInt(reader, "insert.scoredBy")
                "members" -> members = readNullableNonNegativeInt(reader, "insert.members")
                "favorites" -> favorites = readNullableNonNegativeInt(reader, "insert.favorites")
                "rank" -> rank = readNullablePositiveInt(reader, "insert.rank")
                "popularity" -> popularity = readNullableNonNegativeInt(reader, "insert.popularity")
                "genres" -> genres = readStringList(reader, "insert.genres")
                "themes" -> themes = readStringList(reader, "insert.themes")
                "demographics" -> demographics = readStringList(reader, "insert.demographics")
                "studios" -> studios = readStringList(reader, "insert.studios")
                "coverUrl" -> coverUrl = readNullableString(reader, "insert.coverUrl")
                "franchiseId" -> franchiseId = readNullableNonBlankString(reader, "insert.franchiseId")
                "installmentOrder" -> installmentOrder = readNullableNonNegativeInt(reader, "insert.installmentOrder")
                "isActive" -> isActive = readRequiredBoolean(reader, "insert.isActive")
                "supersededByAnimeId" -> supersededByAnimeId = readNullablePositiveId(reader, "insert.supersededByAnimeId")
                "metadataSource" -> metadataSource = readNullableNonBlankString(reader, "insert.metadataSource")
                "metadataUpdatedAt" -> metadataUpdatedAt = readNullableNonNegativeLong(reader, "insert.metadataUpdatedAt")
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown insert field '$key'."
                )
            }
        }
        reader.endObject()

        val resolvedId = animeId ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_ID,
            "insert.animeId is required."
        )
        val resolvedTitle = title ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_OPERATION,
            "insert.title is required for animeId=$resolvedId."
        )
        if (supersededByAnimeId != null && supersededByAnimeId == resolvedId) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "animeId=$resolvedId cannot supersede itself."
            )
        }
        return AnimeInsertRecord(
            animeId = resolvedId,
            title = resolvedTitle,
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
            genres = genres,
            themes = themes,
            demographics = demographics,
            studios = studios,
            coverUrl = coverUrl,
            franchiseId = franchiseId,
            installmentOrder = installmentOrder,
            isActive = isActive,
            supersededByAnimeId = supersededByAnimeId,
            metadataSource = metadataSource,
            metadataUpdatedAt = metadataUpdatedAt
        )
    }

    private fun readPatch(reader: JsonReader): AnimePatchRecord {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(DeltaRejectionReason.INVALID_OPERATION, "Each patch item must be an object.")
        }
        var animeId: Int? = null
        var title: FieldPatch<String> = FieldPatch.Unchanged
        var englishTitle: FieldPatch<String?> = FieldPatch.Unchanged
        var japaneseTitle: FieldPatch<String?> = FieldPatch.Unchanged
        var synopsis: FieldPatch<String?> = FieldPatch.Unchanged
        var type: FieldPatch<String?> = FieldPatch.Unchanged
        var source: FieldPatch<String?> = FieldPatch.Unchanged
        var episodes: FieldPatch<Int?> = FieldPatch.Unchanged
        var status: FieldPatch<String?> = FieldPatch.Unchanged
        var duration: FieldPatch<String?> = FieldPatch.Unchanged
        var rating: FieldPatch<String?> = FieldPatch.Unchanged
        var year: FieldPatch<Int?> = FieldPatch.Unchanged
        var season: FieldPatch<String?> = FieldPatch.Unchanged
        var score: FieldPatch<Double?> = FieldPatch.Unchanged
        var scoredBy: FieldPatch<Int?> = FieldPatch.Unchanged
        var members: FieldPatch<Int?> = FieldPatch.Unchanged
        var favorites: FieldPatch<Int?> = FieldPatch.Unchanged
        var rank: FieldPatch<Int?> = FieldPatch.Unchanged
        var popularity: FieldPatch<Int?> = FieldPatch.Unchanged
        var genres: FieldPatch<List<String>> = FieldPatch.Unchanged
        var themes: FieldPatch<List<String>> = FieldPatch.Unchanged
        var demographics: FieldPatch<List<String>> = FieldPatch.Unchanged
        var studios: FieldPatch<List<String>> = FieldPatch.Unchanged
        var coverUrl: FieldPatch<String?> = FieldPatch.Unchanged
        var franchiseId: FieldPatch<String?> = FieldPatch.Unchanged
        var installmentOrder: FieldPatch<Int?> = FieldPatch.Unchanged
        var isActive: FieldPatch<Boolean> = FieldPatch.Unchanged
        var supersededByAnimeId: FieldPatch<Int?> = FieldPatch.Unchanged
        var metadataSource: FieldPatch<String?> = FieldPatch.Unchanged
        var metadataUpdatedAt: FieldPatch<Long?> = FieldPatch.Unchanged

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "animeId" -> animeId = readPositiveId(reader, "patch.animeId")
                "title" -> title = FieldPatch.Set(readRequiredString(reader, "patch.title"))
                "englishTitle" -> englishTitle = FieldPatch.Set(readNullableString(reader, "patch.englishTitle"))
                "japaneseTitle" -> japaneseTitle = FieldPatch.Set(readNullableString(reader, "patch.japaneseTitle"))
                "synopsis" -> synopsis = FieldPatch.Set(readNullableString(reader, "patch.synopsis"))
                "type" -> type = FieldPatch.Set(readNullableString(reader, "patch.type"))
                "source" -> source = FieldPatch.Set(readNullableString(reader, "patch.source"))
                "episodes" -> episodes = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.episodes"))
                "status" -> status = FieldPatch.Set(readNullableString(reader, "patch.status"))
                "duration" -> duration = FieldPatch.Set(readNullableString(reader, "patch.duration"))
                "rating" -> rating = FieldPatch.Set(readNullableString(reader, "patch.rating"))
                "year" -> year = FieldPatch.Set(readNullableYear(reader, "patch.year"))
                "season" -> season = FieldPatch.Set(readNullableString(reader, "patch.season"))
                "score" -> score = FieldPatch.Set(readNullableScore(reader, "patch.score"))
                "scoredBy" -> scoredBy = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.scoredBy"))
                "members" -> members = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.members"))
                "favorites" -> favorites = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.favorites"))
                "rank" -> rank = FieldPatch.Set(readNullablePositiveInt(reader, "patch.rank"))
                "popularity" -> popularity = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.popularity"))
                "genres" -> genres = FieldPatch.Set(readStringList(reader, "patch.genres"))
                "themes" -> themes = FieldPatch.Set(readStringList(reader, "patch.themes"))
                "demographics" -> demographics = FieldPatch.Set(readStringList(reader, "patch.demographics"))
                "studios" -> studios = FieldPatch.Set(readStringList(reader, "patch.studios"))
                "coverUrl" -> coverUrl = FieldPatch.Set(readNullableString(reader, "patch.coverUrl"))
                "franchiseId" -> franchiseId = FieldPatch.Set(readNullableNonBlankString(reader, "patch.franchiseId"))
                "installmentOrder" -> installmentOrder = FieldPatch.Set(readNullableNonNegativeInt(reader, "patch.installmentOrder"))
                "isActive" -> isActive = FieldPatch.Set(readRequiredBoolean(reader, "patch.isActive"))
                "supersededByAnimeId" -> supersededByAnimeId = FieldPatch.Set(readNullablePositiveId(reader, "patch.supersededByAnimeId"))
                "metadataSource" -> metadataSource = FieldPatch.Set(readNullableNonBlankString(reader, "patch.metadataSource"))
                "metadataUpdatedAt" -> metadataUpdatedAt = FieldPatch.Set(readNullableNonNegativeLong(reader, "patch.metadataUpdatedAt"))
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown patch field '$key'."
                )
            }
        }
        reader.endObject()

        val resolvedId = animeId ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_ID,
            "patch.animeId is required."
        )
        if (supersededByAnimeId is FieldPatch.Set && supersededByAnimeId.value == resolvedId) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "animeId=$resolvedId cannot supersede itself."
            )
        }

        val patch = AnimePatchRecord(
            animeId = resolvedId,
            title = title,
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
            genres = genres,
            themes = themes,
            demographics = demographics,
            studios = studios,
            coverUrl = coverUrl,
            franchiseId = franchiseId,
            installmentOrder = installmentOrder,
            isActive = isActive,
            supersededByAnimeId = supersededByAnimeId,
            metadataSource = metadataSource,
            metadataUpdatedAt = metadataUpdatedAt
        )
        if (!patch.hasAnyChange()) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Patch for animeId=$resolvedId must modify at least one field."
            )
        }
        return patch
    }

    private fun readDeactivation(reader: JsonReader): AnimeDeactivationRecord {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(DeltaRejectionReason.INVALID_OPERATION, "Each deactivation item must be an object.")
        }
        var animeId: Int? = null
        var supersededByAnimeId: FieldPatch<Int?> = FieldPatch.Unchanged
        var metadataSource: FieldPatch<String?> = FieldPatch.Unchanged
        var metadataUpdatedAt: FieldPatch<Long?> = FieldPatch.Unchanged

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "animeId" -> animeId = readPositiveId(reader, "deactivation.animeId")
                "supersededByAnimeId" ->
                    supersededByAnimeId = FieldPatch.Set(readNullablePositiveId(reader, "deactivation.supersededByAnimeId"))
                "metadataSource" ->
                    metadataSource = FieldPatch.Set(readNullableNonBlankString(reader, "deactivation.metadataSource"))
                "metadataUpdatedAt" ->
                    metadataUpdatedAt = FieldPatch.Set(readNullableNonNegativeLong(reader, "deactivation.metadataUpdatedAt"))
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown deactivation field '$key'."
                )
            }
        }
        reader.endObject()

        val resolvedId = animeId ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_ID,
            "deactivation.animeId is required."
        )
        if (supersededByAnimeId is FieldPatch.Set && supersededByAnimeId.value == resolvedId) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "animeId=$resolvedId cannot supersede itself."
            )
        }
        return AnimeDeactivationRecord(
            animeId = resolvedId,
            supersededByAnimeId = supersededByAnimeId,
            metadataSource = metadataSource,
            metadataUpdatedAt = metadataUpdatedAt
        )
    }

    private fun readRelation(reader: JsonReader): AnimeRelationUpsertRecord {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw DeltaRejectedException(DeltaRejectionReason.INVALID_OPERATION, "Each relation item must be an object.")
        }
        var sourceAnimeId: Int? = null
        var targetAnimeId: Int? = null
        var relationTypeRaw: String? = null
        var franchiseId: String? = null
        var relationOrder: Int? = null
        var metadataSource: String? = null
        var metadataUpdatedAt: Long? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (val key = reader.nextName()) {
                "sourceAnimeId" -> sourceAnimeId = readPositiveId(reader, "relation.sourceAnimeId")
                "targetAnimeId" -> targetAnimeId = readPositiveId(reader, "relation.targetAnimeId")
                "relationType" -> relationTypeRaw = readRequiredString(reader, "relation.relationType")
                "franchiseId" -> franchiseId = readNullableNonBlankString(reader, "relation.franchiseId")
                "relationOrder" -> relationOrder = readNullableNonNegativeInt(reader, "relation.relationOrder")
                "metadataSource" -> metadataSource = readRequiredString(reader, "relation.metadataSource")
                "metadataUpdatedAt" -> metadataUpdatedAt = readNonNegativeLong(reader, "relation.metadataUpdatedAt")
                else -> throw DeltaRejectedException(
                    DeltaRejectionReason.UNKNOWN_FIELD,
                    "Unknown relation field '$key'."
                )
            }
        }
        reader.endObject()

        val src = sourceAnimeId ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_ID,
            "relation.sourceAnimeId is required."
        )
        val dst = targetAnimeId ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_ID,
            "relation.targetAnimeId is required."
        )
        if (src == dst) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "Self-referential relation for animeId=$src is not allowed."
            )
        }
        val relTypeName = relationTypeRaw?.trim()
        val relType = AnimeRelationType.entries.firstOrNull { it.name == relTypeName }
            ?: throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_RELATION_TYPE,
                "Invalid relationType '$relationTypeRaw'."
            )
        val source = metadataSource ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_OPERATION,
            "relation.metadataSource is required."
        )
        val updatedAt = metadataUpdatedAt ?: throw DeltaRejectedException(
            DeltaRejectionReason.INVALID_OPERATION,
            "relation.metadataUpdatedAt is required."
        )

        return AnimeRelationUpsertRecord(
            sourceAnimeId = src,
            targetAnimeId = dst,
            relationType = relType,
            franchiseId = franchiseId,
            relationOrder = relationOrder,
            metadataSource = source,
            metadataUpdatedAt = updatedAt
        )
    }

    private fun readRequiredString(reader: JsonReader, field: String): String {
        if (reader.peek() != JsonToken.STRING) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a non-null string."
            )
        }
        val value = reader.nextString().trim()
        if (value.isEmpty()) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must not be blank."
            )
        }
        return value
    }

    private fun readRequiredNonNullStringAllowEmpty(reader: JsonReader, field: String): String {
        if (reader.peek() != JsonToken.STRING) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_MANIFEST,
                "Field '$field' must be a non-null string."
            )
        }
        return reader.nextString()
    }

    private fun readNullableString(reader: JsonReader, field: String): String? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> reader.nextString().trim().takeIf { it.isNotEmpty() }
            else -> throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a string or null."
            )
        }
    }

    private fun readNullableNonBlankString(reader: JsonReader, field: String): String? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> {
                val value = reader.nextString().trim()
                if (value.isEmpty()) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_OPERATION,
                        "Field '$field' must not be an empty string (use null to clear)."
                    )
                }
                value
            }
            else -> throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a string or null."
            )
        }
    }

    private fun readRequiredInt(reader: JsonReader, field: String): Int {
        if (reader.peek() != JsonToken.NUMBER) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be an integer."
            )
        }
        return reader.nextInt()
    }

    private fun readNonNegativeInt(reader: JsonReader, field: String): Int {
        val value = readRequiredInt(reader, field)
        if (value < 0) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be >= 0."
            )
        }
        return value
    }

    private fun readPositiveId(reader: JsonReader, field: String): Int {
        if (reader.peek() != JsonToken.NUMBER) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "Field '$field' must be a positive integer ID."
            )
        }
        val value = reader.nextInt()
        if (value <= 0) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_ID,
                "Field '$field' must be > 0 (got $value)."
            )
        }
        return value
    }

    private fun readNullablePositiveId(reader: JsonReader, field: String): Int? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> readPositiveId(reader, field)
        }
    }

    private fun readNullableNonNegativeInt(reader: JsonReader, field: String): Int? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> readNonNegativeInt(reader, field)
        }
    }

    private fun readNullablePositiveInt(reader: JsonReader, field: String): Int? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> {
                val value = readRequiredInt(reader, field)
                if (value <= 0) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_OPERATION,
                        "Field '$field' must be > 0."
                    )
                }
                value
            }
        }
    }

    private fun readNullableYear(reader: JsonReader, field: String): Int? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> {
                val value = readRequiredInt(reader, field)
                if (value !in 1900..2100) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_OPERATION,
                        "Field '$field' ($value) is outside supported range 1900..2100."
                    )
                }
                value
            }
        }
    }

    private fun readNullableScore(reader: JsonReader, field: String): Double? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.NUMBER -> {
                val value = reader.nextDouble()
                if (!value.isFinite() || value < 0.0 || value > 10.0) {
                    throw DeltaRejectedException(
                        DeltaRejectionReason.INVALID_OPERATION,
                        "Field '$field' ($value) must be in 0.0..10.0."
                    )
                }
                value
            }
            else -> throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a number or null."
            )
        }
    }

    private fun readNonNegativeLong(reader: JsonReader, field: String): Long {
        if (reader.peek() != JsonToken.NUMBER) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a non-negative integer timestamp."
            )
        }
        val value = reader.nextLong()
        if (value < 0L) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be >= 0."
            )
        }
        return value
    }

    private fun readNullableNonNegativeLong(reader: JsonReader, field: String): Long? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            else -> readNonNegativeLong(reader, field)
        }
    }

    private fun readRequiredBoolean(reader: JsonReader, field: String): Boolean {
        if (reader.peek() != JsonToken.BOOLEAN) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a non-null boolean."
            )
        }
        return reader.nextBoolean()
    }

    private fun readStringList(reader: JsonReader, field: String): List<String> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw DeltaRejectedException(
                DeltaRejectionReason.INVALID_OPERATION,
                "Field '$field' must be a non-null array of strings (use [] to clear)."
            )
        }
        val items = ArrayList<String>(4)
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.STRING) {
                throw DeltaRejectedException(
                    DeltaRejectionReason.INVALID_OPERATION,
                    "Elements of '$field' must be non-null strings."
                )
            }
            val token = reader.nextString().trim()
            if (token.isEmpty()) {
                throw DeltaRejectedException(
                    DeltaRejectionReason.INVALID_OPERATION,
                    "Elements of '$field' must not be blank."
                )
            }
            if (token !in items) items.add(token)
        }
        reader.endArray()
        return items
    }
}
