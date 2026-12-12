package com.example.data.catalog.publisher

import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.AnimePatchRecord
import com.example.data.catalog.AnimeRelationUpsertRecord
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteDeltaPackageDescriptor
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

data class CatalogSnapshot(
    val catalogSequence: Int,
    val entries: List<AnimeInsertRecord>,
    val relations: List<AnimeRelationUpsertRecord> = emptyList()
)

data class CatalogGenerationInput(
    val packageId: String,
    val packageVersion: Int,
    val requiredBaseCatalogVersion: Int,
    val targetCatalogVersion: Int,
    val minCompatibleAppVersionCode: Int,
    val maxCompatibleAppVersionCode: Int? = null,
    val inserts: List<AnimeInsertRecord> = emptyList(),
    val patches: List<AnimePatchRecord> = emptyList(),
    val deactivations: List<AnimeDeactivationRecord> = emptyList(),
    val relations: List<AnimeRelationUpsertRecord> = emptyList(),
    val releaseNotes: String? = null,
    val releaseTag: String? = null,
    val publishedAt: String? = null,
    val additionalPackages: List<RemoteDeltaPackageDescriptor> = emptyList()
)

data class GeneratedCatalogPackageResult(
    val deltaFile: File,
    val manifestFile: File,
    val manifestBytes: ByteArray,
    val payloadSha256: String,
    val fileSha256: String,
    val sizeBytes: Long,
    val manifest: RemoteCatalogManifest
)

object CatalogPackageGenerator {

    private val EXCLUDED_NON_ANIME_TYPES = setOf(
        "music",
        "pv",
        "cm",
        "promo",
        "promotional",
        "commercial",
        "advertising"
    )

    fun isExcludedNonAnimeType(type: String?): Boolean {
        val normalized = type?.trim()?.lowercase(Locale.ROOT) ?: return false
        return normalized in EXCLUDED_NON_ANIME_TYPES
    }

    /**
     * Compares [previous] and [current] catalogue snapshots and emits deterministic, minimal
     * incremental operations while enforcing non-anime scope exclusions (`Music`, `PV`, `CM`,
     * promotional entries) and strict record validation.
     */
    fun diffSnapshots(
        previous: CatalogSnapshot,
        current: CatalogSnapshot
    ): CatalogDeltaOperations {
        require(previous.catalogSequence >= 1) {
            "Previous snapshot catalogSequence must be >= 1, got ${previous.catalogSequence}."
        }
        require(current.catalogSequence > previous.catalogSequence) {
            "Current snapshot catalogSequence (${current.catalogSequence}) must be > previous (${previous.catalogSequence})."
        }

        val prevById = indexAndValidateSnapshot(previous.entries, "previous")
        val currById = indexAndValidateSnapshot(current.entries, "current")

        val inserts = ArrayList<AnimeInsertRecord>()
        val patches = ArrayList<AnimePatchRecord>()
        val deactivations = ArrayList<AnimeDeactivationRecord>()

        val allIds = (prevById.keys + currById.keys).toSortedSet()
        for (id in allIds) {
            val prev = prevById[id]
            val curr = currById[id]

            val prevIncluded = prev != null && prev.isActive && !isExcludedNonAnimeType(prev.type)
            val currIncluded = curr != null && curr.isActive && !isExcludedNonAnimeType(curr.type)

            when {
                prev == null && curr != null && currIncluded -> {
                    inserts.add(normalizeInsert(curr))
                }
                prev != null && curr == null -> {
                    if (prevIncluded) {
                        deactivations.add(
                            AnimeDeactivationRecord(
                                animeId = id,
                                metadataSource = prev.metadataSource?.let { FieldPatch.Set(it) } ?: FieldPatch.Unchanged
                            )
                        )
                    }
                }
                prev != null && curr != null -> {
                    if (prevIncluded && !currIncluded) {
                        deactivations.add(
                            AnimeDeactivationRecord(
                                animeId = id,
                                supersededByAnimeId = if (curr.supersededByAnimeId != prev.supersededByAnimeId) {
                                    FieldPatch.Set(curr.supersededByAnimeId)
                                } else {
                                    FieldPatch.Unchanged
                                },
                                metadataSource = if (curr.metadataSource != prev.metadataSource) {
                                    FieldPatch.Set(curr.metadataSource)
                                } else {
                                    FieldPatch.Unchanged
                                },
                                metadataUpdatedAt = if (curr.metadataUpdatedAt != prev.metadataUpdatedAt) {
                                    FieldPatch.Set(curr.metadataUpdatedAt)
                                } else {
                                    FieldPatch.Unchanged
                                }
                            )
                        )
                    } else if (!prevIncluded && currIncluded) {
                        // Reactivating or bringing back an inactive record cleanly via sparse patch.
                        buildSparsePatch(normalizeInsert(prev), normalizeInsert(curr))?.let { patches.add(it) }
                    } else if (prevIncluded && currIncluded) {
                        buildSparsePatch(normalizeInsert(prev), normalizeInsert(curr))?.let { patches.add(it) }
                    }
                }
            }
        }

        val prevRelations = indexAndValidateRelations(previous.relations, "previous")
        val currRelations = indexAndValidateRelations(current.relations, "current")
        val relationUpserts = currRelations.entries
            .sortedWith(
                compareBy(
                    { it.key.first },
                    { it.key.second },
                    { it.key.third }
                )
            )
            .mapNotNull { (key, rel) ->
                val existing = prevRelations[key]
                if (existing == null || existing != rel) rel else null
            }

        return CatalogDeltaOperations(
            inserts = inserts,
            patches = patches,
            deactivations = deactivations,
            relations = relationUpserts
        )
    }

    fun generateFromSnapshots(
        previous: CatalogSnapshot,
        current: CatalogSnapshot,
        packageId: String,
        packageVersion: Int,
        minCompatibleAppVersionCode: Int,
        outputDir: File,
        downloadBaseUrl: String,
        maxCompatibleAppVersionCode: Int? = null,
        releaseNotes: String? = null,
        releaseTag: String? = null,
        publishedAt: String? = null
    ): GeneratedCatalogPackageResult {
        val operations = diffSnapshots(previous = previous, current = current)
        return generateDeltaAndManifest(
            input = CatalogGenerationInput(
                packageId = packageId,
                packageVersion = packageVersion,
                requiredBaseCatalogVersion = previous.catalogSequence,
                targetCatalogVersion = current.catalogSequence,
                minCompatibleAppVersionCode = minCompatibleAppVersionCode,
                maxCompatibleAppVersionCode = maxCompatibleAppVersionCode,
                inserts = operations.inserts,
                patches = operations.patches,
                deactivations = operations.deactivations,
                relations = operations.relations,
                releaseNotes = releaseNotes,
                releaseTag = releaseTag,
                publishedAt = publishedAt
            ),
            outputDir = outputDir,
            downloadBaseUrl = downloadBaseUrl
        )
    }

    fun generateDeltaAndManifest(
        input: CatalogGenerationInput,
        outputDir: File,
        downloadBaseUrl: String
    ): GeneratedCatalogPackageResult {
        require(input.packageId.isNotBlank()) { "Package ID must not be blank" }
        require(input.packageVersion > 0) { "Package version must be positive" }
        require(input.requiredBaseCatalogVersion > 0) { "Required base catalog version must be >= 1" }
        require(input.targetCatalogVersion > input.requiredBaseCatalogVersion) {
            "Target version must be strictly greater than required base version"
        }
        require(input.minCompatibleAppVersionCode >= 1) { "minCompatibleAppVersionCode must be >= 1" }
        require(
            input.maxCompatibleAppVersionCode == null ||
                input.maxCompatibleAppVersionCode >= input.minCompatibleAppVersionCode
        ) {
            "maxCompatibleAppVersionCode must be >= minCompatibleAppVersionCode"
        }

        val filteredInserts = input.inserts
            .filterNot { isExcludedNonAnimeType(it.type) }
            .sortedBy { it.animeId }
            .map { normalizeInsert(it) }
        val sortedPatches = input.patches.sortedBy { it.animeId }
        val sortedDeactivations = input.deactivations.sortedBy { it.animeId }
        val sortedRelations = input.relations.sortedWith(
            compareBy({ it.sourceAnimeId }, { it.targetAnimeId }, { it.relationType.name })
        )

        outputDir.mkdirs()
        val assetName = "${input.packageId}-v${input.packageVersion}-delta.json"
        val deltaFile = File(outputDir, assetName)

        val operations = CatalogDeltaOperations(
            inserts = filteredInserts,
            patches = sortedPatches,
            deactivations = sortedDeactivations,
            relations = sortedRelations
        )

        val payloadSha256 = CatalogDeltaCodec.computePayloadSha256(operations)
        val deltaJsonString = CatalogDeltaCodec.encode(
            packageId = input.packageId,
            packageVersion = input.packageVersion,
            requiredBaseCatalogVersion = input.requiredBaseCatalogVersion,
            targetCatalogVersion = input.targetCatalogVersion,
            minCompatibleAppVersionCode = input.minCompatibleAppVersionCode,
            releaseNotes = input.releaseNotes ?: "",
            operations = operations,
            overridePayloadSha256 = payloadSha256
        )

        val deltaBytes = deltaJsonString.toByteArray(Charsets.UTF_8)
        deltaFile.writeBytes(deltaBytes)

        val fileSha256 = sha256Hex(deltaBytes)
        val sizeBytes = deltaBytes.size.toLong()

        val descriptor = RemoteDeltaPackageDescriptor(
            packageId = input.packageId,
            packageVersion = input.packageVersion,
            requiredBaseSequence = input.requiredBaseCatalogVersion,
            targetSequence = input.targetCatalogVersion,
            minAppVersionCode = input.minCompatibleAppVersionCode,
            maxAppVersionCode = input.maxCompatibleAppVersionCode,
            assetName = assetName,
            downloadUrl = "${downloadBaseUrl.trimEnd('/')}/$assetName",
            sizeBytes = sizeBytes,
            sha256 = fileSha256
        )

        val resolvedTag = input.releaseTag?.trim()?.takeIf { it.isNotEmpty() }
            ?: "catalog-seq-${input.targetCatalogVersion}"
        val resolvedPublishedAt = input.publishedAt?.trim()?.takeIf { it.isNotEmpty() }
            ?: Instant.now().toString()

        val allPackages = (listOf(descriptor) + input.additionalPackages)
            .sortedBy { it.requiredBaseSequence }

        val manifest = RemoteCatalogManifest(
            latestCatalogSequence = input.targetCatalogVersion,
            publishedAt = resolvedPublishedAt,
            releaseTag = resolvedTag,
            notes = input.releaseNotes ?: "Automated incremental catalogue update package v${input.packageVersion}",
            packages = allPackages
        )

        val manifestBytes = RemoteCatalogManifestCodec.encode(manifest).toByteArray(Charsets.UTF_8)
        val manifestFile = File(outputDir, CatalogReleaseConfig.DEFAULT_MANIFEST_ASSET_NAME)
        manifestFile.writeBytes(manifestBytes)

        return GeneratedCatalogPackageResult(
            deltaFile = deltaFile,
            manifestFile = manifestFile,
            manifestBytes = manifestBytes,
            payloadSha256 = payloadSha256,
            fileSha256 = fileSha256,
            sizeBytes = sizeBytes,
            manifest = manifest
        )
    }

    private fun indexAndValidateSnapshot(
        entries: List<AnimeInsertRecord>,
        label: String
    ): Map<Int, AnimeInsertRecord> {
        val map = LinkedHashMap<Int, AnimeInsertRecord>(entries.size)
        for (entry in entries) {
            require(entry.animeId > 0) { "$label snapshot contains non-positive animeId=${entry.animeId}" }
            require(entry.title.trim().isNotEmpty()) { "$label snapshot animeId=${entry.animeId} has blank title" }
            require(entry.year == null || entry.year in 1900..2100) {
                "$label snapshot animeId=${entry.animeId} year=${entry.year} is outside 1900..2100"
            }
            require(entry.score == null || (entry.score.isFinite() && entry.score in 0.0..10.0)) {
                "$label snapshot animeId=${entry.animeId} score=${entry.score} is outside 0.0..10.0"
            }
            require(entry.supersededByAnimeId == null || entry.supersededByAnimeId != entry.animeId) {
                "$label snapshot animeId=${entry.animeId} cannot supersede itself"
            }
            val existing = map.put(entry.animeId, entry)
            require(existing == null) { "$label snapshot contains duplicate animeId=${entry.animeId}" }
        }
        return map
    }

    private fun indexAndValidateRelations(
        relations: List<AnimeRelationUpsertRecord>,
        label: String
    ): Map<Triple<Int, Int, String>, AnimeRelationUpsertRecord> {
        val map = LinkedHashMap<Triple<Int, Int, String>, AnimeRelationUpsertRecord>(relations.size)
        for (rel in relations) {
            require(rel.sourceAnimeId > 0 && rel.targetAnimeId > 0 && rel.sourceAnimeId != rel.targetAnimeId) {
                "$label snapshot contains invalid relation (${rel.sourceAnimeId} -> ${rel.targetAnimeId})"
            }
            val key = Triple(rel.sourceAnimeId, rel.targetAnimeId, rel.relationType.name)
            val existing = map.put(key, rel)
            require(existing == null) { "$label snapshot contains duplicate relation $key" }
        }
        return map
    }

    private fun normalizeInsert(r: AnimeInsertRecord): AnimeInsertRecord {
        return r.copy(
            title = r.title.trim(),
            englishTitle = r.englishTitle?.trim()?.takeIf { it.isNotEmpty() },
            japaneseTitle = r.japaneseTitle?.trim()?.takeIf { it.isNotEmpty() },
            synopsis = r.synopsis?.trim()?.takeIf { it.isNotEmpty() },
            type = r.type?.trim()?.takeIf { it.isNotEmpty() },
            source = r.source?.trim()?.takeIf { it.isNotEmpty() },
            status = r.status?.trim()?.takeIf { it.isNotEmpty() },
            duration = r.duration?.trim()?.takeIf { it.isNotEmpty() },
            rating = r.rating?.trim()?.takeIf { it.isNotEmpty() },
            season = r.season?.trim()?.takeIf { it.isNotEmpty() },
            genres = normalizeList(r.genres),
            themes = normalizeList(r.themes),
            demographics = normalizeList(r.demographics),
            studios = normalizeList(r.studios),
            coverUrl = r.coverUrl?.trim()?.takeIf { it.isNotEmpty() },
            franchiseId = r.franchiseId?.trim()?.takeIf { it.isNotEmpty() },
            metadataSource = r.metadataSource?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    private fun normalizeList(values: List<String>): List<String> =
        values.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun buildSparsePatch(prev: AnimeInsertRecord, curr: AnimeInsertRecord): AnimePatchRecord? {
        val patch = AnimePatchRecord(
            animeId = curr.animeId,
            title = diffField(prev.title, curr.title),
            englishTitle = diffField(prev.englishTitle, curr.englishTitle),
            japaneseTitle = diffField(prev.japaneseTitle, curr.japaneseTitle),
            synopsis = diffField(prev.synopsis, curr.synopsis),
            type = diffField(prev.type, curr.type),
            source = diffField(prev.source, curr.source),
            episodes = diffField(prev.episodes, curr.episodes),
            status = diffField(prev.status, curr.status),
            duration = diffField(prev.duration, curr.duration),
            rating = diffField(prev.rating, curr.rating),
            year = diffField(prev.year, curr.year),
            season = diffField(prev.season, curr.season),
            score = diffField(prev.score, curr.score),
            scoredBy = diffField(prev.scoredBy, curr.scoredBy),
            members = diffField(prev.members, curr.members),
            favorites = diffField(prev.favorites, curr.favorites),
            rank = diffField(prev.rank, curr.rank),
            popularity = diffField(prev.popularity, curr.popularity),
            genres = diffField(prev.genres, curr.genres),
            themes = diffField(prev.themes, curr.themes),
            demographics = diffField(prev.demographics, curr.demographics),
            studios = diffField(prev.studios, curr.studios),
            coverUrl = if (curr.coverUrl != null && curr.coverUrl != prev.coverUrl) {
                FieldPatch.Set(curr.coverUrl)
            } else {
                FieldPatch.Unchanged
            },
            franchiseId = diffField(prev.franchiseId, curr.franchiseId),
            installmentOrder = diffField(prev.installmentOrder, curr.installmentOrder),
            isActive = diffField(prev.isActive, curr.isActive),
            supersededByAnimeId = diffField(prev.supersededByAnimeId, curr.supersededByAnimeId),
            metadataSource = diffField(prev.metadataSource, curr.metadataSource),
            metadataUpdatedAt = diffField(prev.metadataUpdatedAt, curr.metadataUpdatedAt)
        )
        return patch.takeIf { it.hasAnyChange() }
    }

    private fun <T> diffField(oldValue: T, newValue: T): FieldPatch<T> =
        if (oldValue == newValue) FieldPatch.Unchanged else FieldPatch.Set(newValue)

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(bytes)
        return digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
