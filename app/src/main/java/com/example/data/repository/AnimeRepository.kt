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
import android.util.Log
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.AndroidConnectivityMonitor
import com.example.data.remote.ArtworkBatchService
import com.example.data.remote.ConnectivityMonitor
import com.example.data.remote.CoverUrlUtils
import com.example.data.remote.JikanApiService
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.HttpException
import java.time.Clock
import java.util.Calendar
import java.util.Collections
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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
    private val jikanApiService: JikanApiService? = null,
    private val connectivityMonitor: ConnectivityMonitor = AndroidConnectivityMonitor(context),
    private val artworkBatchService: ArtworkBatchService? = null,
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
            appVersionCode = BuildConfig.VERSION_CODE
        )
    }
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _importStatus = MutableStateFlow<ImportStatus>(ImportStatus.Checking)
    val importStatus: StateFlow<ImportStatus> = _importStatus.asStateFlow()

    private val importMutex = Mutex()
    private val backupMutex = Mutex()
    private val coverFetchMutex = Mutex()
    private val jikanFetchMutex = Mutex()
    private val coverQueueSemaphore = Semaphore(permits = MAX_QUEUED_COVER_REQUESTS)
    private val inFlightCoverIds = ConcurrentHashMap.newKeySet<Int>()
    private val coverCooldowns = ConcurrentHashMap<Int, CoverCooldown>()
    private val attemptedBrokenCoverUrls = Collections.synchronizedSet(HashSet<String>())
    private val pendingOfflineCoverIds = Collections.synchronizedSet(LinkedHashSet<Int>())
    private val pendingBatchCoverIds = Collections.synchronizedSet(LinkedHashSet<Int>())
    private val batchCooldownUntilMs = AtomicLong(0L)
    @Volatile
    private var pendingDrainJob: kotlinx.coroutines.Job? = null
    private val _coverUpdates = MutableStateFlow<Map<Int, String>>(emptyMap())
    val coverUpdates: StateFlow<Map<Int, String>> = _coverUpdates.asStateFlow()
    private val _catalogRevision = MutableStateFlow(0L)
    val catalogRevision: StateFlow<Long> = _catalogRevision.asStateFlow()
    val isCatalogSyncInProgress: StateFlow<Boolean>
        get() = catalogUpdateCoordinator.isSyncInProgress
    val isOnline: StateFlow<Boolean> = connectivityMonitor.isOnline

    private data class CoverCooldown(
        val retryAtMs: Long,
        val isTransient: Boolean
    )

    init {
        repositoryScope.launch {
            var wasOnline = connectivityMonitor.isCurrentlyOnline()
            connectivityMonitor.isOnline
                .collect { online ->
                    if (online && !wasOnline) {
                        onConnectivityRestored()
                    }
                    wasOnline = online
                }
        }
    }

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

    @Volatile
    private var nextAllowedJikanRequestAtMs: Long = 0L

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

    fun observeRecentAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummary>> =
        animeDao.observeRecentAnime(
            maxYear = currentMaxCatalogYear(),
            limit = limit,
            includeExplicit = includeExplicit
        ).map { list -> list.map { it.toDomain() } }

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
        applyCachedCoverUpdates(base)
    }

    fun currentTimeMillis(): Long = clock.millis()

    suspend fun getCurrentIncludeExplicitContent(): Boolean =
        preferencesManager.preferencesFlow.first().includeExplicitContent == true

    private fun currentMaxCatalogYear(): Int {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        calendar.timeInMillis = clock.millis()
        return calendar.get(Calendar.YEAR) + 1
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
            applyCachedCoverUpdates(rawRecommendations)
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

        applyCachedCoverUpdates(ranked)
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

        CatalogFacets(
            genres = genres,
            themes = themes,
            demographics = demographics,
            studios = topStudios,
            types = types,
            years = years
        ).also { cachedFacetsByExplicit[includeExplicit] = it }
    }

    suspend fun fetchCoverIfMissing(animeId: Int, highPriority: Boolean = false) {
        if (_coverUpdates.value.containsKey(animeId)) return

        val cooldown = coverCooldowns[animeId]
        if (cooldown != null && System.currentTimeMillis() < cooldown.retryAtMs) return

        if (!inFlightCoverIds.add(animeId)) return

        var acquiredPermit = false
        try {
            if (!highPriority) {
                acquiredPermit = coverQueueSemaphore.tryAcquire()
                if (!acquiredPermit) {
                    enqueuePendingCoverId(animeId)
                    if (connectivityMonitor.isCurrentlyOnline()) {
                        schedulePendingCoverDrain()
                    }
                    return
                }
            }

            withContext(Dispatchers.IO) {
                try {
                    val existing = animeDao.getAnimeById(animeId) ?: return@withContext
                    val existingNormalized = CoverUrlUtils.normalizeCoverUrl(existing.coverUrl)
                    if (existingNormalized != null) {
                        if (existingNormalized != existing.coverUrl) {
                            animeDao.updateCoverUrl(animeId, existingNormalized)
                        }
                        publishCoverUrl(animeId, existingNormalized)
                        return@withContext
                    }

                    if (!connectivityMonitor.isCurrentlyOnline()) {
                        enqueuePendingCoverId(animeId)
                        return@withContext
                    }

                    val canBatch = artworkBatchService != null &&
                        System.currentTimeMillis() >= batchCooldownUntilMs.get()
                    if (canBatch) {
                        synchronized(pendingBatchCoverIds) {
                            pendingBatchCoverIds.add(animeId)
                        }
                        if (!highPriority) {
                            delay(BATCH_COLLECT_WINDOW_MS)
                        }
                        val remainingForJikan = coverFetchMutex.withLock {
                            val batch = drainPendingBatchLocked(ensureIncludedId = animeId)
                            if (batch.isNotEmpty()) {
                                resolveBatchLocked(batch)
                            } else {
                                emptyList()
                            }
                        }
                        if (remainingForJikan.isNotEmpty()) {
                            jikanFetchMutex.withLock {
                                fetchMissingFromJikanLocked(remainingForJikan)
                            }
                        }
                    } else {
                        jikanFetchMutex.withLock {
                            fetchSingleFromJikanLocked(animeId)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    coverCooldowns[animeId] = CoverCooldown(
                        retryAtMs = System.currentTimeMillis() + TRANSIENT_ERROR_COOLDOWN_MS,
                        isTransient = true
                    )
                    if (!connectivityMonitor.isCurrentlyOnline()) {
                        enqueuePendingCoverId(animeId)
                    }
                    logCoverWarning("Transient error fetching cover for animeId=$animeId: ${e.message}", e)
                }
            }
        } finally {
            if (acquiredPermit) {
                coverQueueSemaphore.release()
            }
            pendingBatchCoverIds.remove(animeId)
            inFlightCoverIds.remove(animeId)
        }
    }

    /**
     * Bounded recovery hook for persisted or fetched URLs that permanently fail image loading
     * (e.g. HTTP 404/410) while online. Never overwrites valid cached entries on offline or
     * transient network errors, and retries at most once per `(animeId, failedUrl)` per session.
     */
    suspend fun reportCoverLoadFailed(
        animeId: Int,
        failedUrl: String,
        isPermanentHttpOrDecodeFailure: Boolean
    ) {
        if (!isPermanentHttpOrDecodeFailure || !connectivityMonitor.isCurrentlyOnline()) return
        val normalizedFailed = CoverUrlUtils.normalizeCoverUrl(failedUrl) ?: return
        val attemptKey = "$animeId|$normalizedFailed"
        synchronized(attemptedBrokenCoverUrls) {
            if (!attemptedBrokenCoverUrls.add(attemptKey)) return
        }

        withContext(Dispatchers.IO) {
            try {
                val existing = animeDao.getAnimeById(animeId) ?: return@withContext
                val currentStored = CoverUrlUtils.normalizeCoverUrl(existing.coverUrl)
                val currentPublished = _coverUpdates.value[animeId]
                if ((currentStored != null && currentStored != normalizedFailed) ||
                    (currentPublished != null && currentPublished != normalizedFailed)
                ) {
                    return@withContext
                }

                val aniListCandidate = if (artworkBatchService != null &&
                    System.currentTimeMillis() >= batchCooldownUntilMs.get()
                ) {
                    runCatching { artworkBatchService.fetchCoversByMalIds(listOf(animeId))[animeId] }
                        .getOrNull()
                        ?.let { CoverUrlUtils.normalizeCoverUrl(it) }
                        ?.takeIf { it != normalizedFailed }
                } else {
                    null
                }

                val replacement = aniListCandidate ?: jikanApiService?.let { service ->
                    jikanFetchMutex.withLock {
                        val waitMs = nextAllowedJikanRequestAtMs - System.currentTimeMillis()
                        if (waitMs > 0L) delay(waitMs)
                        if (!connectivityMonitor.isCurrentlyOnline()) return@withLock null
                        val response = runCatching {
                            service.getAnimeById(animeId).also {
                                nextAllowedJikanRequestAtMs = System.currentTimeMillis() + JIKAN_COOLDOWN_MS
                            }
                        }.getOrNull()
                        CoverUrlUtils.selectCoverCandidates(response)
                            .firstOrNull { it != normalizedFailed }
                    }
                }

                if (replacement != null) {
                    animeDao.updateCoverUrl(animeId, replacement)
                    publishCoverUrl(animeId, replacement)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                logCoverWarning("Fallback cover recovery failed for animeId=$animeId: ${e.message}", e)
            }
        }
    }

    private fun drainPendingBatchLocked(ensureIncludedId: Int? = null): List<Int> {
        val drained = ArrayList<Int>(MAX_BATCH_COVER_IDS)
        synchronized(pendingBatchCoverIds) {
            if (ensureIncludedId != null && ensureIncludedId in pendingBatchCoverIds) {
                pendingBatchCoverIds.remove(ensureIncludedId)
                drained.add(ensureIncludedId)
            }
            val iterator = pendingBatchCoverIds.iterator()
            while (iterator.hasNext() && drained.size < MAX_BATCH_COVER_IDS) {
                drained.add(iterator.next())
                iterator.remove()
            }
        }
        return drained
    }

    private suspend fun resolveBatchLocked(candidateIds: List<Int>): List<Int> {
        val now = System.currentTimeMillis()
        val missingIds = ArrayList<Int>(candidateIds.size)
        val dbHits = LinkedHashMap<Int, String>()

        for (id in candidateIds) {
            if (_coverUpdates.value.containsKey(id)) continue
            val cooldown = coverCooldowns[id]
            if (cooldown != null && now < cooldown.retryAtMs) continue

            val entity = animeDao.getAnimeById(id) ?: continue
            val existingNormalized = CoverUrlUtils.normalizeCoverUrl(entity.coverUrl)
            if (existingNormalized != null) {
                if (existingNormalized != entity.coverUrl) {
                    animeDao.updateCoverUrl(id, existingNormalized)
                }
                dbHits[id] = existingNormalized
            } else {
                missingIds.add(id)
            }
        }

        if (dbHits.isNotEmpty()) {
            publishCoverUrls(dbHits)
        }
        if (missingIds.isEmpty()) return emptyList()

        if (!connectivityMonitor.isCurrentlyOnline()) {
            missingIds.forEach { enqueuePendingCoverId(it) }
            return emptyList()
        }

        val batchResolved = if (artworkBatchService != null && System.currentTimeMillis() >= batchCooldownUntilMs.get()) {
            try {
                artworkBatchService.fetchCoversByMalIds(missingIds)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                batchCooldownUntilMs.set(System.currentTimeMillis() + BATCH_ERROR_COOLDOWN_MS)
                logCoverWarning("Batch artwork lookup failed (${e.message}); falling back to Jikan", e)
                emptyMap()
            }
        } else {
            emptyMap()
        }

        val validBatchCovers = LinkedHashMap<Int, String>(batchResolved.size)
        for ((id, rawUrl) in batchResolved) {
            if (id !in missingIds) continue
            val normalized = CoverUrlUtils.normalizeCoverUrl(rawUrl)
            if (normalized != null) {
                validBatchCovers[id] = normalized
            }
        }

        if (validBatchCovers.isNotEmpty()) {
            database.withTransaction {
                for ((id, url) in validBatchCovers) {
                    animeDao.updateCoverUrl(id, url)
                    coverCooldowns.remove(id)
                    synchronized(pendingOfflineCoverIds) {
                        pendingOfflineCoverIds.remove(id)
                    }
                }
            }
            publishCoverUrls(validBatchCovers)
        }

        return missingIds.filterNot { it in validBatchCovers }
    }

    private suspend fun fetchMissingFromJikanLocked(remainingIds: List<Int>) {
        for (id in remainingIds) {
            if (!connectivityMonitor.isCurrentlyOnline()) {
                enqueuePendingCoverId(id)
                continue
            }
            try {
                fetchSingleFromJikanLocked(id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                coverCooldowns[id] = CoverCooldown(
                    retryAtMs = System.currentTimeMillis() + TRANSIENT_ERROR_COOLDOWN_MS,
                    isTransient = true
                )
                logCoverWarning("Jikan fallback isolated error for animeId=$id: ${e.message}", e)
            }
        }
    }

    private suspend fun fetchSingleFromJikanLocked(animeId: Int) {
        if (_coverUpdates.value.containsKey(animeId)) return
        val lockedCooldown = coverCooldowns[animeId]
        if (lockedCooldown != null && System.currentTimeMillis() < lockedCooldown.retryAtMs) {
            return
        }

        val rechecked = animeDao.getAnimeById(animeId) ?: return
        val recheckedNormalized = CoverUrlUtils.normalizeCoverUrl(rechecked.coverUrl)
        if (recheckedNormalized != null) {
            if (recheckedNormalized != rechecked.coverUrl) {
                animeDao.updateCoverUrl(animeId, recheckedNormalized)
            }
            publishCoverUrl(animeId, recheckedNormalized)
            return
        }

        if (!connectivityMonitor.isCurrentlyOnline()) {
            enqueuePendingCoverId(animeId)
            return
        }

        var attempt = 0
        while (attempt < 2) {
            val waitMs = nextAllowedJikanRequestAtMs - System.currentTimeMillis()
            if (waitMs > 0L) {
                delay(waitMs)
            }
            if (!connectivityMonitor.isCurrentlyOnline()) {
                enqueuePendingCoverId(animeId)
                break
            }

            try {
                val service = jikanApiService ?: return
                val response = service.getAnimeById(animeId)
                nextAllowedJikanRequestAtMs = System.currentTimeMillis() + JIKAN_COOLDOWN_MS
                val url = CoverUrlUtils.selectBestCoverUrl(response)
                if (url != null) {
                    animeDao.updateCoverUrl(animeId, url)
                    publishCoverUrl(animeId, url)
                    coverCooldowns.remove(animeId)
                    synchronized(pendingOfflineCoverIds) {
                        pendingOfflineCoverIds.remove(animeId)
                    }
                } else {
                    coverCooldowns[animeId] = CoverCooldown(
                        retryAtMs = System.currentTimeMillis() + NOT_FOUND_COOLDOWN_MS,
                        isTransient = false
                    )
                    synchronized(pendingOfflineCoverIds) {
                        pendingOfflineCoverIds.remove(animeId)
                    }
                    logCoverWarning("Jikan returned no usable artwork URL for animeId=$animeId", null)
                }
                break
            } catch (httpEx: HttpException) {
                val code = httpEx.code()
                if (code == 429 && attempt == 0) {
                    val backoff = parseRetryAfterMs(httpEx) ?: JIKAN_RATE_LIMIT_BACKOFF_MS
                    nextAllowedJikanRequestAtMs = System.currentTimeMillis() + backoff
                    attempt++
                    continue
                }
                val backoff = if (code == 429) {
                    parseRetryAfterMs(httpEx) ?: JIKAN_RATE_LIMIT_BACKOFF_MS
                } else {
                    JIKAN_COOLDOWN_MS
                }
                nextAllowedJikanRequestAtMs = System.currentTimeMillis() + backoff
                val isNotFound = code == 404
                val itemCooldown = if (isNotFound) {
                    NOT_FOUND_COOLDOWN_MS
                } else {
                    TRANSIENT_ERROR_COOLDOWN_MS
                }
                coverCooldowns[animeId] = CoverCooldown(
                    retryAtMs = System.currentTimeMillis() + itemCooldown,
                    isTransient = !isNotFound
                )
                if (!isNotFound && !connectivityMonitor.isCurrentlyOnline()) {
                    enqueuePendingCoverId(animeId)
                }
                logCoverWarning("Jikan HTTP $code while fetching cover for animeId=$animeId", httpEx)
                break
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                nextAllowedJikanRequestAtMs = System.currentTimeMillis() + JIKAN_COOLDOWN_MS
                coverCooldowns[animeId] = CoverCooldown(
                    retryAtMs = System.currentTimeMillis() + TRANSIENT_ERROR_COOLDOWN_MS,
                    isTransient = true
                )
                if (!connectivityMonitor.isCurrentlyOnline()) {
                    enqueuePendingCoverId(animeId)
                }
                logCoverWarning("Jikan request failed for animeId=$animeId: ${e.message}", e)
                break
            }
        }
    }

    private fun enqueuePendingCoverId(animeId: Int) {
        synchronized(pendingOfflineCoverIds) {
            if (pendingOfflineCoverIds.size >= MAX_QUEUED_COVER_REQUESTS && animeId !in pendingOfflineCoverIds) {
                val oldest = pendingOfflineCoverIds.firstOrNull()
                if (oldest != null) {
                    pendingOfflineCoverIds.remove(oldest)
                }
            }
            pendingOfflineCoverIds.add(animeId)
        }
    }

    private fun schedulePendingCoverDrain() {
        val currentJob = pendingDrainJob
        if (currentJob != null && currentJob.isActive) return
        pendingDrainJob = repositoryScope.launch {
            delay(BATCH_COLLECT_WINDOW_MS)
            drainPendingCoversWhileOnline()
        }
    }

    private suspend fun drainPendingCoversWhileOnline() {
        while (connectivityMonitor.isCurrentlyOnline()) {
            val chunk = synchronized(pendingOfflineCoverIds) {
                if (pendingOfflineCoverIds.isEmpty()) {
                    emptyList()
                } else {
                    val drained = pendingOfflineCoverIds.take(MAX_BATCH_COVER_IDS)
                    drained.forEach { pendingOfflineCoverIds.remove(it) }
                    drained
                }
            }
            if (chunk.isEmpty()) break

            if (artworkBatchService != null) {
                val remaining = coverFetchMutex.withLock {
                    resolveBatchLocked(chunk)
                }
                if (remaining.isNotEmpty()) {
                    jikanFetchMutex.withLock {
                        fetchMissingFromJikanLocked(remaining)
                    }
                }
            } else {
                jikanFetchMutex.withLock {
                    fetchMissingFromJikanLocked(chunk)
                }
            }
        }
    }

    private suspend fun onConnectivityRestored() {
        // Clear transient network cooldowns so previously failed items can resume once back online,
        // while keeping long NOT_FOUND cooldowns intact.
        val iterator = coverCooldowns.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.isTransient) {
                iterator.remove()
            }
        }
        batchCooldownUntilMs.set(0L)

        val pendingIds = synchronized(pendingOfflineCoverIds) {
            val copy = pendingOfflineCoverIds.toList()
            pendingOfflineCoverIds.clear()
            copy
        }
        if (pendingIds.isEmpty()) return

        if (artworkBatchService != null) {
            for (chunk in pendingIds.chunked(MAX_BATCH_COVER_IDS)) {
                val remaining = coverFetchMutex.withLock {
                    resolveBatchLocked(chunk)
                }
                if (remaining.isNotEmpty()) {
                    jikanFetchMutex.withLock {
                        fetchMissingFromJikanLocked(remaining)
                    }
                }
            }
        } else {
            for (animeId in pendingIds) {
                if (!connectivityMonitor.isCurrentlyOnline()) {
                    enqueuePendingCoverId(animeId)
                    break
                }
                fetchCoverIfMissing(animeId)
            }
        }
    }

    private fun publishCoverUrl(animeId: Int, url: String) {
        _coverUpdates.update { current ->
            if (current[animeId] == url) current else current + (animeId to url)
        }
    }

    private fun publishCoverUrls(updates: Map<Int, String>) {
        if (updates.isEmpty()) return
        _coverUpdates.update { current ->
            var changed = false
            for ((id, url) in updates) {
                if (current[id] != url) {
                    changed = true
                    break
                }
            }
            if (!changed) current else current + updates
        }
    }

    private fun parseRetryAfterMs(httpEx: HttpException): Long? {
        val raw = httpEx.response()?.headers()?.get("Retry-After")?.trim() ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return (seconds * 1000L).coerceIn(JIKAN_COOLDOWN_MS, MAX_RETRY_AFTER_MS)
    }

    private fun logCoverWarning(message: String, error: Throwable?) {
        runCatching {
            if (error != null) {
                Log.w(TAG, message, error)
            } else {
                Log.w(TAG, message)
            }
        }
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

    private fun applyCachedCoverUpdates(items: List<AnimeSummary>): List<AnimeSummary> {
        val updates = _coverUpdates.value
        if (updates.isEmpty() || items.isEmpty()) return items
        return items.map { item ->
            val updated = updates[item.animeId]
            if (!updated.isNullOrBlank() && item.coverUrl != updated) {
                item.copy(coverUrl = updated)
            } else {
                item
            }
        }
    }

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
        private const val TAG = "AnimeRepository"
        const val CURRENT_IMPORT_VERSION = 1
        const val BASELINE_CATALOG_VERSION = 1
        private const val MIN_EXPECTED_CATALOG_RECORDS = 28000
        private const val DATASET_ASSET_NAME = "anime_full_dataset.csv"
        private const val MAX_QUEUED_COVER_REQUESTS = 128
        private const val MAX_BATCH_COVER_IDS = 25
        private const val BATCH_COLLECT_WINDOW_MS = 65L
        private const val BATCH_ERROR_COOLDOWN_MS = 10_000L
        private const val JIKAN_COOLDOWN_MS = 650L
        private const val JIKAN_RATE_LIMIT_BACKOFF_MS = 2500L
        private const val MAX_RETRY_AFTER_MS = 10_000L
        private const val TRANSIENT_ERROR_COOLDOWN_MS = 15_000L
        private const val NOT_FOUND_COOLDOWN_MS = 3_600_000L
        private const val SEARCH_CANDIDATE_FLOOR = 320
        private const val MIN_FTS_SUPPLEMENT_THRESHOLD = 40
    }
}
