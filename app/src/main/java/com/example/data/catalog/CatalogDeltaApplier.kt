package com.example.data.catalog

import androidx.room.withTransaction
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.query.TitleSearchNormalizer
import com.example.data.preferences.UserPreferencesManager
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.time.Clock

/**
 * Transactional, non-destructive incremental catalogue delta engine (Phase 2).
 *
 * Responsibilities:
 * - Strict Pass-1 streaming validation (format, schema, checksum, version sequence, receipts).
 * - Coalesced, bounded-memory Pass-2 application inside a single Room SQLite transaction.
 * - `minSdk = 24`-compatible non-destructive updates preserving cached `coverUrl`s and
 *   all user-owned `watchlist_entries` and DataStore preferences.
 */
class CatalogDeltaApplier(
    private val database: AniMendDatabase,
    private val preferencesManager: UserPreferencesManager,
    private val appVersionCode: Int,
    private val clock: Clock = Clock.systemUTC(),
    private val onBeforeCommitInTransaction: (suspend () -> Unit)? = null,
    private val onCatalogMutated: () -> Unit = {}
) {
    private val animeDao = database.animeDao()
    private val catalogSyncDao = database.catalogSyncDao()
    private val applyMutex = Mutex()

    suspend fun applyFromFile(file: File): DeltaApplyResult {
        if (!file.isFile) {
            return DeltaApplyResult.Rejected(
                DeltaRejectionReason.INVALID_FORMAT,
                "Delta package file does not exist: ${file.name}"
            )
        }
        return applyFromStreamProvider { file.inputStream().buffered() }
    }

    suspend fun applyFromJsonString(json: String): DeltaApplyResult {
        val bytes = json.toByteArray(Charsets.UTF_8)
        return applyFromStreamProvider { bytes.inputStream() }
    }

    suspend fun applyFromStreamProvider(streamProvider: () -> InputStream): DeltaApplyResult =
        applyMutex.withLock {
            val manifest = try {
                withContext(Dispatchers.IO) {
                    streamProvider().use { pass1Stream ->
                        CatalogDeltaStreamParser.validateStream(pass1Stream) { parsedManifest ->
                            if (appVersionCode < parsedManifest.minCompatibleAppVersionCode) {
                                throw DeltaRejectedException(
                                    DeltaRejectionReason.INCOMPATIBLE_APP_VERSION,
                                    "Delta package '${parsedManifest.packageId}' requires appVersionCode >= " +
                                        "${parsedManifest.minCompatibleAppVersionCode}, current is $appVersionCode."
                                )
                            }
                        }
                    }
                }
            } catch (e: DeltaRejectedException) {
                return@withLock DeltaApplyResult.Rejected(e.reason, e.message)
            }

            val prefs = preferencesManager.preferencesFlow.first()
            val precheckResult = withContext(Dispatchers.IO) {
                val syncState = catalogSyncDao.getSyncState()
                val existingReceipt = catalogSyncDao.getAppliedPackage(
                    packageId = manifest.packageId,
                    packageVersion = manifest.packageVersion
                )
                validateStateAndReceipt(
                    manifest = manifest,
                    syncState = syncState,
                    importCompletedVersion = prefs.importCompletedVersion,
                    existingReceipt = existingReceipt
                )
            }
            if (precheckResult != null) {
                return@withLock precheckResult
            }

            val txResult = try {
                withContext(Dispatchers.IO) {
                    database.withTransaction {
                        val syncState = catalogSyncDao.getSyncState()
                        val existingReceipt = catalogSyncDao.getAppliedPackage(
                            packageId = manifest.packageId,
                            packageVersion = manifest.packageVersion
                        )
                        val guardResult = validateStateAndReceipt(
                            manifest = manifest,
                            syncState = syncState,
                            importCompletedVersion = prefs.importCompletedVersion,
                            existingReceipt = existingReceipt
                        )
                        if (guardResult != null) {
                            return@withTransaction guardResult
                        }
                        val validSync = syncState!!

                        val accumulator = BoundedCoalescingAccumulator()
                        streamProvider().use { pass2Stream ->
                            CatalogDeltaStreamParser.streamOperations(
                                inputStream = pass2Stream,
                                sink = object : CatalogDeltaOperationSink {
                                    override fun onInsert(record: AnimeInsertRecord) {
                                        accumulator.addInsert(record)
                                        if (accumulator.shouldFlushAnime()) {
                                            kotlinx.coroutines.runBlocking {
                                                flushAnimeBatch(accumulator)
                                            }
                                        }
                                    }

                                    override fun onPatch(record: AnimePatchRecord) {
                                        accumulator.addPatch(record)
                                        if (accumulator.shouldFlushAnime()) {
                                            kotlinx.coroutines.runBlocking {
                                                flushAnimeBatch(accumulator)
                                            }
                                        }
                                    }

                                    override fun onDeactivation(record: AnimeDeactivationRecord) {
                                        accumulator.addDeactivation(record)
                                        if (accumulator.shouldFlushAnime()) {
                                            kotlinx.coroutines.runBlocking {
                                                flushAnimeBatch(accumulator)
                                            }
                                        }
                                    }

                                    override fun onRelation(record: AnimeRelationUpsertRecord) {
                                        accumulator.addRelation(record)
                                        if (accumulator.shouldFlushRelations()) {
                                            kotlinx.coroutines.runBlocking {
                                                flushRelationBatch(accumulator)
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        flushAnimeBatch(accumulator)
                        flushRelationBatch(accumulator)

                        onBeforeCommitInTransaction?.invoke()

                        val now = clock.millis()
                        catalogSyncDao.insertAppliedPackage(
                            AppliedCatalogPackageEntity(
                                packageId = manifest.packageId,
                                packageVersion = manifest.packageVersion,
                                requiredBaseCatalogVersion = manifest.requiredBaseCatalogVersion,
                                targetCatalogVersion = manifest.targetCatalogVersion,
                                payloadSha256 = manifest.payloadSha256,
                                appliedAtMs = now
                            )
                        )
                        catalogSyncDao.pruneAppliedPackages(MAX_APPLIED_RECEIPTS)
                        catalogSyncDao.upsertSyncState(
                            validSync.copy(
                                currentCatalogVersion = manifest.targetCatalogVersion,
                                lastPatchId = manifest.packageId,
                                lastUpdatedAtMs = now
                            )
                        )

                        DeltaApplyResult.Applied(
                            packageId = manifest.packageId,
                            packageVersion = manifest.packageVersion,
                            previousCatalogVersion = validSync.currentCatalogVersion,
                            newCatalogVersion = manifest.targetCatalogVersion,
                            insertedCount = accumulator.insertedCount,
                            updatedCount = accumulator.updatedCount,
                            deactivatedCount = accumulator.deactivatedCount,
                            relationsUpsertedCount = accumulator.relationsUpsertedCount
                        )
                    }
                }
            } catch (e: DeltaRejectedException) {
                return@withLock DeltaApplyResult.Rejected(e.reason, e.message)
            }

            if (txResult is DeltaApplyResult.Applied) {
                onCatalogMutated()
            }
            return@withLock txResult
        }

    private fun validateStateAndReceipt(
        manifest: CatalogDeltaManifest,
        syncState: CatalogSyncStateEntity?,
        importCompletedVersion: Int,
        existingReceipt: AppliedCatalogPackageEntity?
    ): DeltaApplyResult? {
        if (syncState == null ||
            !syncState.baselineInitialized ||
            syncState.currentCatalogVersion < AnimeRepository.BASELINE_CATALOG_VERSION ||
            importCompletedVersion < AnimeRepository.CURRENT_IMPORT_VERSION
        ) {
            return DeltaApplyResult.Rejected(
                DeltaRejectionReason.BASELINE_NOT_INITIALIZED,
                "Cannot apply incremental delta '${manifest.packageId}': catalog baseline is not initialized."
            )
        }

        if (existingReceipt != null) {
            val matchesReceipt =
                existingReceipt.payloadSha256.equals(manifest.payloadSha256, ignoreCase = true) &&
                    existingReceipt.requiredBaseCatalogVersion == manifest.requiredBaseCatalogVersion &&
                    existingReceipt.targetCatalogVersion == manifest.targetCatalogVersion
            return if (matchesReceipt) {
                DeltaApplyResult.AlreadyApplied(
                    packageId = manifest.packageId,
                    packageVersion = manifest.packageVersion,
                    appliedAtMs = existingReceipt.appliedAtMs,
                    currentCatalogVersion = syncState.currentCatalogVersion
                )
            } else {
                DeltaApplyResult.Rejected(
                    DeltaRejectionReason.CONFLICTING_PACKAGE_RECEIPT,
                    "Package (${manifest.packageId}, v${manifest.packageVersion}) was already applied with a different checksum or version bounds."
                )
            }
        }

        if (manifest.targetCatalogVersion <= syncState.currentCatalogVersion) {
            return DeltaApplyResult.Rejected(
                DeltaRejectionReason.STALE_PACKAGE,
                "Stale package '${manifest.packageId}': targetCatalogVersion=${manifest.targetCatalogVersion} " +
                    "is not newer than currentCatalogVersion=${syncState.currentCatalogVersion}."
            )
        }

        if (manifest.requiredBaseCatalogVersion != syncState.currentCatalogVersion) {
            return DeltaApplyResult.Rejected(
                DeltaRejectionReason.WRONG_BASE_VERSION,
                "Package '${manifest.packageId}' requires baseCatalogVersion=${manifest.requiredBaseCatalogVersion}, " +
                    "but currentCatalogVersion=${syncState.currentCatalogVersion}."
            )
        }

        return null
    }

    private suspend fun flushAnimeBatch(accumulator: BoundedCoalescingAccumulator) {
        if (accumulator.pendingAnime.isEmpty()) return
        val batch = accumulator.drainAnime()
        val ids = batch.keys.toList()
        val existingById = animeDao.getAnimeByIds(ids).associateBy { it.animeId }

        val toInsert = ArrayList<AnimeEntity>(batch.size)
        val toUpdate = ArrayList<AnimeEntity>(batch.size)

        for ((animeId, mutation) in batch) {
            val existing = existingById[animeId]
            when (mutation) {
                is CoalescedMutation.Upsert -> {
                    val entity = mutation.entity
                    if (existing == null) {
                        toInsert.add(entity)
                        accumulator.insertedCount++
                        if (!entity.isActive) {
                            accumulator.deactivatedCount++
                        }
                    } else {
                        val merged = entity.copy(
                            coverUrl = entity.coverUrl ?: existing.coverUrl
                        )
                        toUpdate.add(merged)
                        accumulator.updatedCount++
                        if (existing.isActive && !merged.isActive) {
                            accumulator.deactivatedCount++
                        }
                    }
                }
                is CoalescedMutation.SparsePatch -> {
                    if (existing == null) {
                        throw DeltaRejectedException(
                            DeltaRejectionReason.TARGET_NOT_FOUND,
                            "Cannot patch or deactivate non-existent animeId=$animeId."
                        )
                    }
                    val updated = applySparsePatch(existing, mutation.patch)
                    toUpdate.add(updated)
                    accumulator.updatedCount++
                    if ((existing.isActive && !updated.isActive) || mutation.explicitDeactivation) {
                        accumulator.deactivatedCount++
                    }
                }
            }
        }

        if (toInsert.isNotEmpty()) {
            animeDao.insertBatchIgnore(toInsert)
        }
        if (toUpdate.isNotEmpty()) {
            animeDao.updateBatch(toUpdate)
        }
    }

    private suspend fun flushRelationBatch(accumulator: BoundedCoalescingAccumulator) {
        if (accumulator.pendingRelations.isEmpty()) return
        val batch = accumulator.drainRelations()
        catalogSyncDao.upsertRelations(batch.map { it.toEntity() })
        accumulator.relationsUpsertedCount += batch.size
    }

    private sealed interface CoalescedMutation {
        data class Upsert(val entity: AnimeEntity) : CoalescedMutation
        data class SparsePatch(
            val patch: AnimePatchRecord,
            val explicitDeactivation: Boolean = false
        ) : CoalescedMutation
    }

    private class BoundedCoalescingAccumulator {
        val pendingAnime = LinkedHashMap<Int, CoalescedMutation>()
        val pendingRelations = ArrayList<AnimeRelationUpsertRecord>()
        var insertedCount = 0
        var updatedCount = 0
        var deactivatedCount = 0
        var relationsUpsertedCount = 0

        fun shouldFlushAnime(): Boolean = pendingAnime.size >= BATCH_FLUSH_THRESHOLD
        fun shouldFlushRelations(): Boolean = pendingRelations.size >= BATCH_FLUSH_THRESHOLD

        fun drainAnime(): Map<Int, CoalescedMutation> {
            val copy = LinkedHashMap(pendingAnime)
            pendingAnime.clear()
            return copy
        }

        fun drainRelations(): List<AnimeRelationUpsertRecord> {
            val copy = ArrayList(pendingRelations)
            pendingRelations.clear()
            return copy
        }

        fun addInsert(record: AnimeInsertRecord) {
            val entity = record.toEntity()
            val prev = pendingAnime[record.animeId]
            pendingAnime[record.animeId] = when (prev) {
                null -> CoalescedMutation.Upsert(entity)
                is CoalescedMutation.Upsert -> CoalescedMutation.Upsert(
                    entity.copy(coverUrl = entity.coverUrl ?: prev.entity.coverUrl)
                )
                is CoalescedMutation.SparsePatch -> CoalescedMutation.Upsert(
                    entity.copy(
                        coverUrl = entity.coverUrl ?: (prev.patch.coverUrl as? FieldPatch.Set)?.value
                    )
                )
            }
        }

        fun addPatch(record: AnimePatchRecord) {
            val prev = pendingAnime[record.animeId]
            pendingAnime[record.animeId] = when (prev) {
                null -> CoalescedMutation.SparsePatch(record)
                is CoalescedMutation.Upsert -> CoalescedMutation.Upsert(
                    applySparsePatch(prev.entity, record)
                )
                is CoalescedMutation.SparsePatch -> CoalescedMutation.SparsePatch(
                    patch = mergeSparsePatches(prev.patch, record),
                    explicitDeactivation = prev.explicitDeactivation
                )
            }
        }

        fun addDeactivation(record: AnimeDeactivationRecord) {
            val patch = record.toPatchRecord()
            val prev = pendingAnime[record.animeId]
            pendingAnime[record.animeId] = when (prev) {
                null -> CoalescedMutation.SparsePatch(patch, explicitDeactivation = true)
                is CoalescedMutation.Upsert -> CoalescedMutation.Upsert(
                    applySparsePatch(prev.entity, patch)
                )
                is CoalescedMutation.SparsePatch -> CoalescedMutation.SparsePatch(
                    patch = mergeSparsePatches(prev.patch, patch),
                    explicitDeactivation = true
                )
            }
        }

        fun addRelation(record: AnimeRelationUpsertRecord) {
            pendingRelations.add(record)
        }
    }

    companion object {
        private const val BATCH_FLUSH_THRESHOLD = 500
        const val MAX_APPLIED_RECEIPTS = 20

        private fun applySparsePatch(base: AnimeEntity, patch: AnimePatchRecord): AnimeEntity {
            val nextTitle = patch.title.resolve(base.title)
            val nextEnglish = patch.englishTitle.resolve(base.englishTitle)
            val nextJapanese = patch.japaneseTitle.resolve(base.japaneseTitle)
            val titleChanged = patch.title is FieldPatch.Set ||
                patch.englishTitle is FieldPatch.Set ||
                patch.japaneseTitle is FieldPatch.Set

            val nextSearchNormalized = if (titleChanged) {
                TitleSearchNormalizer.buildSearchNormalized(
                    title = nextTitle,
                    englishTitle = nextEnglish,
                    japaneseTitle = nextJapanese
                )
            } else {
                base.searchNormalized
            }

            val (nextGenresCsv, nextGenresToken) = resolveListColumns(
                patch.genres,
                base.genresCsv,
                base.genresToken
            )
            val (nextThemesCsv, nextThemesToken) = resolveListColumns(
                patch.themes,
                base.themesCsv,
                base.themesToken
            )
            val (nextDemographicsCsv, nextDemographicsToken) = resolveListColumns(
                patch.demographics,
                base.demographicsCsv,
                base.demographicsToken
            )
            val (nextStudiosCsv, nextStudiosToken) = resolveListColumns(
                patch.studios,
                base.studiosCsv,
                base.studiosToken
            )

            // Explicit null on coverUrl intentionally preserves the locally cached coverUrl.
            val nextCoverUrl = when (val cov = patch.coverUrl) {
                is FieldPatch.Unchanged -> base.coverUrl
                is FieldPatch.Set -> cov.value ?: base.coverUrl
            }

            return base.copy(
                title = nextTitle,
                englishTitle = nextEnglish,
                japaneseTitle = nextJapanese,
                synopsis = patch.synopsis.resolve(base.synopsis),
                type = patch.type.resolve(base.type),
                source = patch.source.resolve(base.source),
                episodes = patch.episodes.resolve(base.episodes),
                status = patch.status.resolve(base.status),
                duration = patch.duration.resolve(base.duration),
                rating = patch.rating.resolve(base.rating),
                year = patch.year.resolve(base.year),
                season = patch.season.resolve(base.season),
                score = patch.score.resolve(base.score),
                scoredBy = patch.scoredBy.resolve(base.scoredBy),
                members = patch.members.resolve(base.members),
                favorites = patch.favorites.resolve(base.favorites),
                rank = patch.rank.resolve(base.rank),
                popularity = patch.popularity.resolve(base.popularity),
                genresCsv = nextGenresCsv,
                themesCsv = nextThemesCsv,
                demographicsCsv = nextDemographicsCsv,
                studiosCsv = nextStudiosCsv,
                genresToken = nextGenresToken,
                themesToken = nextThemesToken,
                demographicsToken = nextDemographicsToken,
                studiosToken = nextStudiosToken,
                coverUrl = nextCoverUrl,
                searchNormalized = nextSearchNormalized,
                franchiseId = patch.franchiseId.resolve(base.franchiseId),
                installmentOrder = patch.installmentOrder.resolve(base.installmentOrder),
                isActive = patch.isActive.resolve(base.isActive),
                supersededByAnimeId = patch.supersededByAnimeId.resolve(base.supersededByAnimeId),
                metadataSource = patch.metadataSource.resolve(base.metadataSource),
                metadataUpdatedAt = patch.metadataUpdatedAt.resolve(base.metadataUpdatedAt)
            )
        }

        private fun mergeSparsePatches(
            first: AnimePatchRecord,
            second: AnimePatchRecord
        ): AnimePatchRecord {
            val mergedCover = when (val secondCover = second.coverUrl) {
                is FieldPatch.Unchanged -> first.coverUrl
                is FieldPatch.Set -> if (secondCover.value != null) secondCover else first.coverUrl
            }
            return AnimePatchRecord(
                animeId = first.animeId,
                title = second.title.orFallback(first.title),
                englishTitle = second.englishTitle.orFallback(first.englishTitle),
                japaneseTitle = second.japaneseTitle.orFallback(first.japaneseTitle),
                synopsis = second.synopsis.orFallback(first.synopsis),
                type = second.type.orFallback(first.type),
                source = second.source.orFallback(first.source),
                episodes = second.episodes.orFallback(first.episodes),
                status = second.status.orFallback(first.status),
                duration = second.duration.orFallback(first.duration),
                rating = second.rating.orFallback(first.rating),
                year = second.year.orFallback(first.year),
                season = second.season.orFallback(first.season),
                score = second.score.orFallback(first.score),
                scoredBy = second.scoredBy.orFallback(first.scoredBy),
                members = second.members.orFallback(first.members),
                favorites = second.favorites.orFallback(first.favorites),
                rank = second.rank.orFallback(first.rank),
                popularity = second.popularity.orFallback(first.popularity),
                genres = second.genres.orFallback(first.genres),
                themes = second.themes.orFallback(first.themes),
                demographics = second.demographics.orFallback(first.demographics),
                studios = second.studios.orFallback(first.studios),
                coverUrl = mergedCover,
                franchiseId = second.franchiseId.orFallback(first.franchiseId),
                installmentOrder = second.installmentOrder.orFallback(first.installmentOrder),
                isActive = second.isActive.orFallback(first.isActive),
                supersededByAnimeId = second.supersededByAnimeId.orFallback(first.supersededByAnimeId),
                metadataSource = second.metadataSource.orFallback(first.metadataSource),
                metadataUpdatedAt = second.metadataUpdatedAt.orFallback(first.metadataUpdatedAt)
            )
        }

        private fun resolveListColumns(
            patch: FieldPatch<List<String>>,
            currentCsv: String,
            currentToken: String
        ): Pair<String, String> {
            return when (patch) {
                is FieldPatch.Unchanged -> currentCsv to currentToken
                is FieldPatch.Set -> {
                    val clean = patch.value.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    clean.joinToString("|") to toSearchToken(clean)
                }
            }
        }

        private fun <T> FieldPatch<T>.resolve(current: T): T = when (this) {
            is FieldPatch.Unchanged -> current
            is FieldPatch.Set -> value
        }

        private fun <T> FieldPatch<T>.orFallback(fallback: FieldPatch<T>): FieldPatch<T> = when (this) {
            is FieldPatch.Unchanged -> fallback
            is FieldPatch.Set -> this
        }
    }
}
