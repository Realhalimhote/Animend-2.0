package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.data.backup.BackupCodec
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupInspectSummary
import com.example.data.backup.BackupRestoreCoordinator
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.RestoreMode
import com.example.data.backup.WatchlistTransactionStore
import com.example.data.catalog.CatalogDeltaApplier
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.remote.CatalogPackageDownloadResult
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateCheckResult
import com.example.data.catalog.remote.CatalogUpdateCoordinator
import com.example.data.catalog.remote.CatalogUpdateFetchResult
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.GitHubCatalogReleaseClient
import com.example.data.catalog.remote.StreamingCatalogDownloader
import com.example.data.csv.AnimeCsvParser
import com.example.data.local.AniMendDatabase
import com.example.data.local.dao.AnimeSearchCandidateTuple
import com.example.data.local.dao.AnimeSummaryTuple
import com.example.data.local.dao.WatchlistJoinedTuple
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeRelationEntity
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.local.query.DiscoverQueryBuilder
import com.example.data.local.query.TitleSearchNormalizer
import java.io.File
import java.io.InputStream
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.AndroidConnectivityMonitor
import com.example.data.remote.ConnectivityMonitor
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import com.example.domain.model.CatalogFacets
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import com.example.domain.recommendation.RecommendationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.time.Clock
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

sealed interface ImportStatus {
    data object Checking : ImportStatus
    data class Importing(val importedCount: Int, val totalEstimated: Int) : ImportStatus
    data object Ready : ImportStatus
    data class Error(val message: String) : ImportStatus
}

class AnimeRepository(
    private val context: Context,
    private val database: AniMendDatabase,
    private val preferencesManager: UserPreferencesManager,
    private val connectivityMonitor: ConnectivityMonitor = AndroidConnectivityMonitor(context),
    val recommendationEngine: RecommendationEngine = RecommendationEngine(database.animeDao()),
    private val clock: Clock = Clock.systemUTC(),
    private val catalogAssetStreamProvider: (() -> InputStream)? = null,
    private val onAfterDataStoreImportMarkerBeforeRoomBaseline: (suspend () -> Unit)? = null,
    private val catalogReleaseConfig: CatalogReleaseConfig = CatalogReleaseConfig(),
    private val catalogUpdateHttpClient: OkHttpClient? = null,
    private val catalogUpdatesDir: File? = null
) {
    private val animeDao = database.animeDao()
    private val watchlistDao = database.watchlistDao()
    private val catalogSyncDao = database.catalogSyncDao()
    private val catalogDeltaApplier = CatalogDeltaApplier(
        database = database,
        preferencesManager = preferencesManager,
        appVersionCode = BuildConfig.VERSION_CODE,
        clock = clock,
        onCatalogMutated = { invalidateCatalogDerivedCaches() }
    )
    private val catalogUpdateCoordinator: CatalogUpdateCoordinator by lazy {
        val httpClient = catalogUpdateHttpClient ?: CatalogReleaseConfig.createHttpClient(catalogReleaseConfig)
        val updatesDirectory = catalogUpdatesDir ?: File(context.cacheDir, "catalog_updates")
        CatalogUpdateCoordinator(
            catalogSyncDao = catalogSyncDao,
            preferencesManager = preferencesManager,
            releaseClient = GitHubCatalogReleaseClient(
                config = catalogReleaseConfig,
                httpClient = httpClient,
                connectivityMonitor = connectivityMonitor
            ),
            downloader = StreamingCatalogDownloader(
                updatesDir = updatesDirectory,
                config = catalogReleaseConfig,
                httpClient = httpClient,
                connectivityMonitor = connectivityMonitor,
                appVersionCode = BuildConfig.VERSION_CODE
            ),
            catalogDeltaApplier = catalogDeltaApplier,
            appVersionCode = BuildConfig.VERSION_CODE,
            onFallbackToBaseSnapshot = {
                ensureCatalogImported()
                true
            }
        )
    }
    private val _importStatus = MutableStateFlow<ImportStatus>(ImportStatus.Checking)
    val importStatus: StateFlow<ImportStatus> = _importStatus.asStateFlow()

    private val importMutex = Mutex()
    private val backupMutex = Mutex()
    private val _catalogRevision = MutableStateFlow(0L)
    val catalogRevision: StateFlow<Long> = _catalogRevision.asStateFlow()
    val isCatalogSyncInProgress: StateFlow<Boolean>
        get() = catalogUpdateCoordinator.isSyncInProgress
    val isOnline: StateFlow<Boolean> = connectivityMonitor.isOnline

    private val watchlistTransactionStore = object : WatchlistTransactionStore {
        override suspend fun getExistingCatalogIds(ids: List<Int>): Set<Int> {
            val found = HashSet<Int>(ids.size)
            ids.distinct().chunked(500).forEach { chunk ->
                found.addAll(animeDao.getExistingAnimeIds(chunk))
            }
            return found
        }

        override suspend fun getAllEntriesSnapshot(): List<WatchlistEntryEntity> =
            watchlistDao.getAllEntriesSnapshot()

        override suspend fun runInTransaction(block: suspend () -> Unit) {
            database.withTransaction { block() }
        }

        override suspend fun deleteAllEntries() {
            watchlistDao.deleteAllEntries()
        }

        override suspend fun upsertEntries(entries: List<WatchlistEntryEntity>) {
            watchlistDao.upsertEntries(entries)
        }
    }

    val backupCoordinator = BackupRestoreCoordinator(
        watchlistStore = watchlistTransactionStore,
        preferencesStore = preferencesManager,
        applicationId = BuildConfig.APPLICATION_ID,
        appVersionName = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE
    )


    private val cachedFacetsByExplicit = ConcurrentHashMap<Boolean, CatalogFacets>()

    val userPreferences: Flow<UserPreferences> = preferencesManager.preferencesFlow

    suspend fun ensureCatalogImported() {
        importMutex.withLock {
            try {
                val prefs = preferencesManager.preferencesFlow.first()
                val existingState = withContext(Dispatchers.IO) {
                    val totalCount = animeDao.getAnimeCount()
                    val validCount = catalogSyncDao.countValidCatalogRecords()
                    val syncState = catalogSyncDao.getSyncState()
                    Triple(totalCount, validCount, syncState)
                }
                val (existingCount, validCount, syncState) = existingState
                val integrityOk = existingCount >= MIN_EXPECTED_CATALOG_RECORDS && validCount == existingCount

                if (syncState?.baselineInitialized == true &&
                    syncState.currentCatalogVersion >= BASELINE_CATALOG_VERSION &&
                    prefs.importCompletedVersion >= CURRENT_IMPORT_VERSION &&
                    integrityOk
                ) {
                    _importStatus.value = ImportStatus.Ready
                    return
                }

                if (prefs.importCompletedVersion >= CURRENT_IMPORT_VERSION && integrityOk) {
                    withContext(Dispatchers.IO) {
                        val now = clock.millis()
                        database.withTransaction {
                            val current = catalogSyncDao.getSyncState()
                            if (current == null || !current.baselineInitialized) {
                                catalogSyncDao.upsertSyncState(
                                    CatalogSyncStateEntity(
                                        id = CatalogSyncStateEntity.SINGLETON_ID,
                                        baseCatalogVersion = BASELINE_CATALOG_VERSION,
                                        currentCatalogVersion = maxOf(
                                            current?.currentCatalogVersion ?: 0,
                                            BASELINE_CATALOG_VERSION
                                        ),
                                        baselineInitialized = true,
                                        lastPatchId = current?.lastPatchId,
                                        baselineInitializedAtMs = current?.baselineInitializedAtMs ?: now,
                                        lastUpdatedAtMs = now
                                    )
                                )
                            }
                        }
                    }
                    _importStatus.value = ImportStatus.Ready
                    return
                }

                // Ensure any inconsistent/corrupt prior Room sync state is explicitly uninitialized
                // before attempting recovery import.
                withContext(Dispatchers.IO) {
                    database.withTransaction {
                        val current = catalogSyncDao.getSyncState()
                        if (current == null || current.baselineInitialized) {
                            catalogSyncDao.upsertSyncState(
                                CatalogSyncStateEntity.uninitialized(updatedAtMs = clock.millis())
                            )
                        }
                    }
                }

                _importStatus.value = ImportStatus.Importing(0, AnimeCsvParser.ESTIMATED_TOTAL_RECORDS)
                val parsedCount = withContext(Dispatchers.IO) {
                    val stream = catalogAssetStreamProvider?.invoke()
                        ?: context.assets.open(DATASET_ASSET_NAME)
                    val count = stream.use { inputStream ->
                        AnimeCsvParser.parseStream(
                            inputStream = inputStream,
                            batchSize = 1000
                        ) { batch, totalImported ->
                            kotlinx.coroutines.runBlocking {
                                database.withTransaction {
                                    animeDao.insertBatch(batch)
                                }
                            }
                            _importStatus.value = ImportStatus.Importing(
                                importedCount = totalImported,
                                totalEstimated = AnimeCsvParser.ESTIMATED_TOTAL_RECORDS
                            )
                        }
                    }
                    val verifiedCount = animeDao.getAnimeCount()
                    val verifiedValidCount = catalogSyncDao.countValidCatalogRecords()
                    if (count < MIN_EXPECTED_CATALOG_RECORDS ||
                        verifiedCount < MIN_EXPECTED_CATALOG_RECORDS ||
                        verifiedValidCount != verifiedCount
                    ) {
                        throw IllegalStateException(
                            "Catalog verification failed: parsed $count, stored $verifiedCount, valid $verifiedValidCount records."
                        )
                    }
                    count
                }

                // Persist DataStore import completion before committing Room baselineInitialized=true
                // so process death between updates cannot leave Room falsely marked baseline-complete.
                preferencesManager.setImportCompleted(CURRENT_IMPORT_VERSION)
                onAfterDataStoreImportMarkerBeforeRoomBaseline?.invoke()

                withContext(Dispatchers.IO) {
                    val now = clock.millis()
                    database.withTransaction {
                        catalogSyncDao.upsertSyncState(
                            CatalogSyncStateEntity(
                                id = CatalogSyncStateEntity.SINGLETON_ID,
                                baseCatalogVersion = BASELINE_CATALOG_VERSION,
                                currentCatalogVersion = BASELINE_CATALOG_VERSION,
                                baselineInitialized = true,
                                lastPatchId = null,
                                baselineInitializedAtMs = now,
                                lastUpdatedAtMs = now
                            )
                        )
                    }
                }
                if (parsedCount > 0) {
                    invalidateCatalogDerivedCaches()
                }
                _importStatus.value = ImportStatus.Ready
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _importStatus.value = ImportStatus.Error(
                    e.message ?: "Unable to import anime catalog."
                )
            }
        }
    }

    suspend fun getCatalogSyncState(): CatalogSyncStateEntity = withContext(Dispatchers.IO) {
        catalogSyncDao.getSyncState() ?: CatalogSyncStateEntity.uninitialized()
    }

    suspend fun isBaselineVerifiedComplete(): Boolean {
        val prefs = preferencesManager.preferencesFlow.first()
        return withContext(Dispatchers.IO) {
            val syncState = catalogSyncDao.getSyncState()
            val totalCount = animeDao.getAnimeCount()
            val validCount = catalogSyncDao.countValidCatalogRecords()
            prefs.importCompletedVersion >= CURRENT_IMPORT_VERSION &&
                syncState?.baselineInitialized == true &&
                syncState.currentCatalogVersion >= BASELINE_CATALOG_VERSION &&
                totalCount >= MIN_EXPECTED_CATALOG_RECORDS &&
                validCount == totalCount
        }
    }

    suspend fun applyCatalogDelta(packageFile: File): DeltaApplyResult =
        catalogDeltaApplier.applyFromFile(packageFile)

    suspend fun applyCatalogDeltaJson(json: String): DeltaApplyResult =
        catalogDeltaApplier.applyFromJsonString(json)

    suspend fun applyCatalogDelta(streamProvider: () -> InputStream): DeltaApplyResult =
        catalogDeltaApplier.applyFromStreamProvider(streamProvider)

    suspend fun checkForCatalogUpdate(): CatalogUpdateCheckResult =
        catalogUpdateCoordinator.checkForUpdate()

    suspend fun downloadCatalogUpdate(
        update: CatalogUpdateCheckResult.UpdateAvailable
    ): CatalogPackageDownloadResult =
        catalogUpdateCoordinator.downloadAndVerifyUpdate(update)

    suspend fun checkAndDownloadCatalogUpdate(): CatalogUpdateFetchResult =
        catalogUpdateCoordinator.checkAndDownloadUpdate()

    suspend fun applyVerifiedCatalogUpdate(
        verified: CatalogPackageDownloadResult.Verified
    ): DeltaApplyResult =
        catalogUpdateCoordinator.applyVerifiedUpdate(verified)

    suspend fun syncCatalogUpdateOnce(): CatalogUpdateSyncResult =
        catalogUpdateCoordinator.syncCatalogUpdateOnce()

    suspend fun getAppliedCatalogPackages(): List<AppliedCatalogPackageEntity> =
        withContext(Dispatchers.IO) { catalogSyncDao.getAppliedPackages() }

    suspend fun getAnimeRelations(animeId: Int): List<AnimeRelationEntity> =
        withContext(Dispatchers.IO) { catalogSyncDao.getRelationsForAnime(animeId) }

    /**
     * Non-destructive catalog record upsert: preserves cached `coverUrl` values on all
     * supported API levels (`minSdk = 24`), keeps `searchNormalized` & FTS4 triggers updated,
     * and invalidates catalog/recommendation caches without touching user data.
     */
    suspend fun upsertCatalogRecords(records: List<AnimeEntity>) = withContext(Dispatchers.IO) {
        if (records.isEmpty()) return@withContext
        database.withTransaction {
            animeDao.upsertCatalogPreservingCovers(records)
        }
        invalidateCatalogDerivedCaches()
    }

    suspend fun recordCatalogUpdateScheduled(
        markFirstLaunch: Boolean,
        markPeriodic: Boolean
    ) {
        preferencesManager.recordCatalogUpdateScheduled(
            markFirstLaunch = markFirstLaunch,
            markPeriodic = markPeriodic
        )
    }

    fun invalidateCatalogDerivedCaches() {
        cachedFacetsByExplicit.clear()
        recommendationEngine.invalidateCache()
        _catalogRevision.update { it + 1L }
    }

    fun observePopularAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummary>> =
        animeDao.observePopularAnime(limit, includeExplicit).map { list -> list.map { it.toDomain() } }

    fun observeTopRatedAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummary>> =
        animeDao.observeTopRatedAnime(limit, includeExplicit).map { list -> list.map { it.toDomain() } }

    fun observeRecentAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummary>> {
        val (currentYear, currentSeasonOrder) = currentCatalogYearAndSeasonOrder()
        return animeDao.observeRecentAnime(
            currentYear = currentYear,
            currentSeasonOrder = currentSeasonOrder,
            limit = limit,
            includeExplicit = includeExplicit
        ).map { list -> list.map { it.toDomain() } }
    }

    fun observeByGenre(
        genre: String,
        limit: Int = 18,
        includeExplicit: Boolean = false
    ): Flow<List<AnimeSummary>> =
        animeDao.observeByGenre(genre, limit, includeExplicit).map { list -> list.map { it.toDomain() } }

    fun observeContinueExploring(limit: Int = 18, includeExplicit: Boolean = false): Flow<List<AnimeSummary>> =
        animeDao.observeContinueExploring(limit, includeExplicit).map { list -> list.map { it.toDomain() } }

    fun observeWatchlistItems(): Flow<List<WatchlistItem>> =
        watchlistDao.observeAllWatchlistItems().map { list -> list.map { it.toDomain() } }

    fun observeAnimeDetail(animeId: Int): Flow<AnimeDetail?> =
        combine(
            animeDao.observeAnimeById(animeId),
            watchlistDao.observeEntry(animeId)
        ) { entity, entry ->
            entity?.toDetail(entry)
        }

    suspend fun getPersonalizedHomeAnime(
        preferences: UserPreferences,
        watchlist: List<WatchlistItem>
    ): List<AnimeSummary> = withContext(Dispatchers.IO) {
        val positiveItems = watchlist.filter {
            it.isFavourite ||
                (it.userRating ?: 0) >= 7 ||
                it.status == WatchStatus.WATCHED ||
                it.status == WatchStatus.WATCHING
        }
        val positiveSeeds = positiveItems.map { it.anime }
        val positiveSeedRatings = positiveItems
            .mapNotNull { item -> item.userRating?.let { item.anime.animeId to it } }
            .toMap()
        val excluded = watchlist.map { it.anime.animeId }.toSet()

        val base = recommendationEngine.getPersonalizedRecommendations(
            preferredGenres = preferences.preferredGenres,
            preferredThemes = preferences.preferredThemes,
            positiveSeedAnime = positiveSeeds,
            excludedAnimeIds = excluded,
            limit = 18,
            includeExplicit = preferences.includeExplicitContent == true,
            positiveSeedRatings = positiveSeedRatings
        )
        base
    }

    fun currentTimeMillis(): Long = clock.millis()

    suspend fun getCurrentIncludeExplicitContent(): Boolean =
        preferencesManager.preferencesFlow.first().includeExplicitContent == true

    private fun currentMaxCatalogYear(): Int {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        calendar.timeInMillis = clock.millis()
        return calendar.get(Calendar.YEAR) + 1
    }

    private fun currentCatalogYearAndSeasonOrder(): Pair<Int, Int> {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        calendar.timeInMillis = clock.millis()
        val year = calendar.get(Calendar.YEAR)
        val seasonOrder = when (calendar.get(Calendar.MONTH)) {
            Calendar.JANUARY, Calendar.FEBRUARY, Calendar.MARCH -> 1
            Calendar.APRIL, Calendar.MAY, Calendar.JUNE -> 2
            Calendar.JULY, Calendar.AUGUST, Calendar.SEPTEMBER -> 3
            else -> 4
        }
        return year to seasonOrder
    }

    fun resurfaceBucketFor(nowMs: Long = clock.millis()): Long =
        recommendationEngine.currentResurfaceBucket(nowMs)

    suspend fun getSimilarAnime(
        detail: AnimeDetail,
        includeExplicit: Boolean? = null,
        excludedAnimeIds: Set<Int>? = null,
        droppedAnimeIds: Set<Int>? = null,
        resurfaceBucket: Long = resurfaceBucketFor()
    ): List<AnimeSummary> =
        withContext(Dispatchers.IO) {
            val effectiveIncludeExplicit = includeExplicit
                ?: (preferencesManager.preferencesFlow.first().includeExplicitContent == true)
            val effectiveExcludedIds: Set<Int>
            val effectiveDroppedIds: Set<Int>
            if (excludedAnimeIds != null && droppedAnimeIds != null) {
                effectiveExcludedIds = excludedAnimeIds
                effectiveDroppedIds = droppedAnimeIds
            } else {
                val entries = watchlistDao.getAllEntriesSnapshot()
                val computedExcluded = HashSet<Int>()
                val computedDropped = HashSet<Int>()
                for (entry in entries) {
                    when (WatchStatus.fromStorage(entry.status)) {
                        WatchStatus.WATCHED, WatchStatus.WATCHING -> computedExcluded.add(entry.animeId)
                        WatchStatus.DROPPED -> computedDropped.add(entry.animeId)
                        WatchStatus.PLANNED, WatchStatus.ON_HOLD, WatchStatus.NONE -> Unit
                    }
                }
                effectiveExcludedIds = excludedAnimeIds ?: computedExcluded
                effectiveDroppedIds = droppedAnimeIds ?: computedDropped
            }
            val hasResurfaceableDropped = effectiveDroppedIds.any { it !in effectiveExcludedIds }
            val rawRecommendations = if (hasResurfaceableDropped) {
                preferencesManager.withDroppedResurfaceLock {
                    val history = preferencesManager.getDroppedResurfaceHistory()
                    val computed = recommendationEngine.getSimilarAnime(
                        source = detail,
                        limit = 14,
                        includeExplicit = effectiveIncludeExplicit,
                        excludedAnimeIds = effectiveExcludedIds,
                        droppedAnimeIds = effectiveDroppedIds,
                        resurfaceBucket = resurfaceBucket,
                        previouslySurfacedDroppedIds = history.lastDroppedSurfacedIds,
                        lastResurfacedWindow = history.lastDroppedWindow
                    )
                    val surfacedDroppedId = computed
                        .firstOrNull { it.animeId in effectiveDroppedIds }
                        ?.animeId
                    if (surfacedDroppedId != null) {
                        preferencesManager.recordDroppedResurface(
                            animeId = surfacedDroppedId,
                            window = resurfaceBucket
                        )
                    }
                    computed
                }
            } else {
                recommendationEngine.getSimilarAnime(
                    source = detail,
                    limit = 14,
                    includeExplicit = effectiveIncludeExplicit,
                    excludedAnimeIds = effectiveExcludedIds,
                    droppedAnimeIds = effectiveDroppedIds,
                    resurfaceBucket = resurfaceBucket
                )
            }
            rawRecommendations
        }

    suspend fun discoverAnimePaged(
        criteria: FilterCriteria,
        page: Int,
        pageSize: Int = 40
    ): List<AnimeSummary> = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(0)
        val trimmedQuery = criteria.query.trim()
        if (trimmedQuery.isEmpty()) {
            val built = DiscoverQueryBuilder.buildDiscoverQuery(criteria, safePage, pageSize)
            return@withContext animeDao.searchDiscoverPaged(built.toSupportSQLiteQuery())
                .map { it.toDomain() }
        }

        val candidateLimit = maxOf(SEARCH_CANDIDATE_FLOOR, (safePage + 1) * pageSize + 120)
        val merged = LinkedHashMap<Int, AnimeSearchCandidateTuple>(candidateLimit)

        val ftsQuery = DiscoverQueryBuilder.buildFtsCandidateQuery(criteria, limit = candidateLimit)
        val ftsResults = if (ftsQuery != null) {
            animeDao.searchDiscoverCandidates(ftsQuery.toSupportSQLiteQuery())
        } else {
            emptyList()
        }
        ftsResults.forEach { merged.putIfAbsent(it.animeId, it) }

        if (ftsQuery == null || ftsResults.size < MIN_FTS_SUPPLEMENT_THRESHOLD) {
            DiscoverQueryBuilder.buildLikeCandidateQuery(criteria, limit = 200)?.let { likeBuilt ->
                animeDao.searchDiscoverCandidates(likeBuilt.toSupportSQLiteQuery())
                    .forEach { merged.putIfAbsent(it.animeId, it) }
            }
        }

        val ranked = merged.values
            .map { candidate ->
                RankedSearchCandidate(
                    candidate = candidate,
                    tier = TitleSearchNormalizer.rankMatchTier(
                        rawQuery = trimmedQuery,
                        title = candidate.title,
                        englishTitle = candidate.englishTitle,
                        japaneseTitle = candidate.japaneseTitle,
                        searchNormalized = candidate.searchNormalized
                    ),
                    subPriority = TitleSearchNormalizer.rankMatchSubPriority(
                        rawQuery = trimmedQuery,
                        title = candidate.title,
                        englishTitle = candidate.englishTitle,
                        japaneseTitle = candidate.japaneseTitle,
                        searchNormalized = candidate.searchNormalized
                    )
                )
            }
            .sortedWith(buildSearchComparator(criteria.sortBy))
            .drop(safePage * pageSize)
            .take(pageSize)
            .map { it.candidate.toDomain() }

        ranked
    }

    private fun buildSearchComparator(sortBy: SortOption): Comparator<RankedSearchCandidate> =
        Comparator { a, b ->
            val tierCmp = a.tier.compareTo(b.tier)
            if (tierCmp != 0) return@Comparator tierCmp

            val subCmp = a.subPriority.compareTo(b.subPriority)
            if (subCmp != 0) return@Comparator subCmp

            val ca = a.candidate
            val cb = b.candidate
            val secondaryCmp = when (sortBy) {
                SortOption.POPULARITY -> {
                    val pa = ca.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                    val pb = cb.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                    pa.compareTo(pb)
                }
                SortOption.RATING -> {
                    val sa = ca.score ?: -1.0
                    val sb = cb.score ?: -1.0
                    val scoreCmp = sb.compareTo(sa)
                    if (scoreCmp != 0) scoreCmp else {
                        val pa = ca.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                        val pb = cb.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                        pa.compareTo(pb)
                    }
                }
                SortOption.RANKING -> {
                    val ra = ca.rank?.takeIf { it > 0 } ?: Int.MAX_VALUE
                    val rb = cb.rank?.takeIf { it > 0 } ?: Int.MAX_VALUE
                    val rankCmp = ra.compareTo(rb)
                    if (rankCmp != 0) rankCmp else {
                        val pa = ca.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                        val pb = cb.popularity?.takeIf { it > 0 } ?: Int.MAX_VALUE
                        pa.compareTo(pb)
                    }
                }
            }
            if (secondaryCmp != 0) return@Comparator secondaryCmp
            ca.animeId.compareTo(cb.animeId)
        }

    private data class RankedSearchCandidate(
        val candidate: AnimeSearchCandidateTuple,
        val tier: Int,
        val subPriority: Int
    )

    suspend fun getCatalogFacets(includeExplicit: Boolean = false): CatalogFacets = withContext(Dispatchers.IO) {
        cachedFacetsByExplicit[includeExplicit]?.let { return@withContext it }

        val genres = animeDao.getAllGenresCsv()
            .flatMap { splitPipe(it) }
            .filter { includeExplicit || (!it.equals("Hentai", ignoreCase = true) && !it.equals("Erotica", ignoreCase = true)) }
            .distinct()
            .sorted()

        val themes = animeDao.getAllThemesCsv()
            .flatMap { splitPipe(it) }
            .distinct()
            .sorted()

        val demographics = animeDao.getAllDemographicsCsv()
            .flatMap { splitPipe(it) }
            .distinct()
            .sorted()

        val studioCounts = HashMap<String, Int>()
        animeDao.getAllStudiosCsv().forEach { row ->
            splitPipe(row).forEach { studio ->
                studioCounts[studio] = (studioCounts[studio] ?: 0) + 1
            }
        }
        val topStudios = studioCounts.entries
            .sortedByDescending { it.value }
            .take(60)
            .map { it.key }
            .sorted()

        val types = animeDao.getDistinctTypes()
        val years = animeDao.getDistinctYears(maxYear = currentMaxCatalogYear())
        val hasScores = animeDao.hasAnyScoredAnime(includeExplicit = includeExplicit)
        val hasRanks = animeDao.hasAnyRankedAnime(includeExplicit = includeExplicit)

        CatalogFacets(
            genres = genres,
            themes = themes,
            demographics = demographics,
            studios = topStudios,
            types = types,
            years = years,
            hasScores = hasScores,
            hasRanks = hasRanks
        ).also { cachedFacetsByExplicit[includeExplicit] = it }
    }


    suspend fun setWatchStatus(animeId: Int, status: WatchStatus) = withContext(Dispatchers.IO) {
        val current = watchlistDao.getEntry(animeId)
        val now = System.currentTimeMillis()
        if (status == WatchStatus.NONE && current?.isFavourite != true && current?.userRating == null) {
            watchlistDao.deleteEntry(animeId)
        } else {
            watchlistDao.upsertEntry(
                WatchlistEntryEntity(
                    animeId = animeId,
                    status = status.name,
                    isFavourite = current?.isFavourite ?: false,
                    userRating = current?.userRating,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun toggleFavourite(animeId: Int) = withContext(Dispatchers.IO) {
        val current = watchlistDao.getEntry(animeId)
        val now = System.currentTimeMillis()
        val nextFav = !(current?.isFavourite ?: false)
        val status = current?.status ?: WatchStatus.NONE.name
        if (!nextFav && status == WatchStatus.NONE.name && current.userRating == null) {
            watchlistDao.deleteEntry(animeId)
        } else {
            watchlistDao.upsertEntry(
                WatchlistEntryEntity(
                    animeId = animeId,
                    status = status,
                    isFavourite = nextFav,
                    userRating = current?.userRating,
                    updatedAt = now
                )
            )
        }
    }

    suspend fun setUserRating(animeId: Int, rating: Int?) = withContext(Dispatchers.IO) {
        val current = watchlistDao.getEntry(animeId)
        val now = System.currentTimeMillis()
        val status = current?.status ?: WatchStatus.NONE.name
        val fav = current?.isFavourite ?: false
        if (rating == null && !fav && status == WatchStatus.NONE.name) {
            watchlistDao.deleteEntry(animeId)
        } else {
            watchlistDao.upsertEntry(
                WatchlistEntryEntity(
                    animeId = animeId,
                    status = status,
                    isFavourite = fav,
                    userRating = rating?.coerceIn(1, 10),
                    updatedAt = now
                )
            )
        }
    }

    suspend fun removeFromWatchlist(animeId: Int) = withContext(Dispatchers.IO) {
        watchlistDao.deleteEntry(animeId)
    }

    suspend fun saveOnboardingPreferences(genres: Set<String>, themes: Set<String>) {
        preferencesManager.saveOnboardingPreferences(genres, themes)
    }

    suspend fun skipOnboarding() {
        preferencesManager.setOnboardingCompleted(true)
    }

    suspend fun setIncludeExplicitContent(includeExplicit: Boolean) {
        preferencesManager.setIncludeExplicitContent(includeExplicit)
    }

    suspend fun togglePreferredGenre(genre: String) {
        preferencesManager.togglePreferredGenre(genre)
    }

    suspend fun togglePreferredTheme(theme: String) {
        preferencesManager.togglePreferredTheme(theme)
    }

    suspend fun getWatchlistSnapshotCount(): Int = withContext(Dispatchers.IO) {
        watchlistDao.getAllEntriesSnapshot().size
    }

    suspend fun exportBackupToUri(uri: Uri): Result<BackupExportResult> = backupMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val (json, baseResult) = backupCoordinator.exportJson()
                val stream = context.contentResolver.openOutputStream(uri, "wt")
                    ?: context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Unable to open destination file for writing.")
                stream.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                val fileName = resolveDisplayName(uri) ?: "animend-backup.json"
                preferencesManager.setLastBackupMetadata(
                    timestampMs = baseResult.exportedAtEpochMs,
                    fileName = fileName
                )
                baseResult.copy(fileName = fileName)
            }
        }
    }

    suspend fun inspectBackupFromUri(uri: Uri): Result<BackupInspectSummary> = backupMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: return@withContext Result.failure(
                        IllegalStateException("Unable to open selected backup file.")
                    )
                val bytes = inputStream.use { stream ->
                    readBoundedBytes(stream, BackupCodec.MAX_BACKUP_BYTES + 1)
                }
                backupCoordinator.inspectBackup(bytes)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun restoreBackup(
        summary: BackupInspectSummary,
        mode: RestoreMode
    ): Result<BackupRestoreResult> = backupMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                Result.success(backupCoordinator.restore(summary, mode))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                return ByteArray(maxBytes) // Triggers explicit > MAX_BACKUP_BYTES error in BackupCodec
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun splitPipe(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else raw.split("|").filter { it.isNotBlank() }


    private fun AnimeSummaryTuple.toDomain(): AnimeSummary = AnimeSummary(
        animeId = animeId,
        title = title,
        englishTitle = englishTitle,
        japaneseTitle = japaneseTitle,
        type = type,
        year = year,
        score = score,
        rank = rank,
        popularity = popularity,
        genres = splitPipe(genresCsv),
        themes = splitPipe(themesCsv),
        studios = splitPipe(studiosCsv),
        coverUrl = coverUrl
    )

    private fun AnimeSearchCandidateTuple.toDomain(): AnimeSummary = AnimeSummary(
        animeId = animeId,
        title = title,
        englishTitle = englishTitle,
        japaneseTitle = japaneseTitle,
        type = type,
        year = year,
        score = score,
        rank = rank,
        popularity = popularity,
        genres = splitPipe(genresCsv),
        themes = splitPipe(themesCsv),
        studios = splitPipe(studiosCsv),
        coverUrl = coverUrl
    )

    private fun WatchlistJoinedTuple.toDomain(): WatchlistItem = WatchlistItem(
        anime = AnimeSummary(
            animeId = animeId,
            title = title,
            englishTitle = englishTitle,
            japaneseTitle = japaneseTitle,
            type = type,
            year = year,
            score = score,
            rank = rank,
            popularity = popularity,
            genres = splitPipe(genresCsv),
            themes = splitPipe(themesCsv),
            studios = splitPipe(studiosCsv),
            coverUrl = coverUrl
        ),
        status = WatchStatus.fromStorage(status),
        isFavourite = isFavourite,
        userRating = userRating,
        updatedAt = updatedAt
    )

    private fun AnimeEntity.toDetail(entry: WatchlistEntryEntity?): AnimeDetail = AnimeDetail(
        animeId = animeId,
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
        genres = splitPipe(genresCsv),
        themes = splitPipe(themesCsv),
        demographics = splitPipe(demographicsCsv),
        studios = splitPipe(studiosCsv),
        coverUrl = coverUrl,
        watchStatus = WatchStatus.fromStorage(entry?.status),
        isFavourite = entry?.isFavourite ?: false,
        userRating = entry?.userRating
    )

    companion object {
        const val CURRENT_IMPORT_VERSION = 2
        const val BASELINE_CATALOG_VERSION = 1
        private const val MIN_EXPECTED_CATALOG_RECORDS = 5000
        private const val DATASET_ASSET_NAME = "anime_full_dataset.csv"
        private const val SEARCH_CANDIDATE_FLOOR = 320
        private const val MIN_FTS_SUPPLEMENT_THRESHOLD = 40
    }
}
