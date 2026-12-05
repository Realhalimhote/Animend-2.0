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
import com.example.data.csv.AnimeCsvParser
import com.example.data.local.AniMendDatabase
import com.example.data.local.dao.AnimeSummaryTuple
import com.example.data.local.dao.WatchlistJoinedTuple
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.local.query.DiscoverQueryBuilder
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanApiService
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import com.example.domain.model.CatalogFacets
import com.example.domain.model.FilterCriteria
import com.example.domain.model.UserPreferences
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import com.example.domain.recommendation.RecommendationEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.util.Collections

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
    private val jikanApiService: JikanApiService
) {
    private val animeDao = database.animeDao()
    private val watchlistDao = database.watchlistDao()
    val recommendationEngine = RecommendationEngine(animeDao)

    private val _importStatus = MutableStateFlow<ImportStatus>(ImportStatus.Checking)
    val importStatus: StateFlow<ImportStatus> = _importStatus.asStateFlow()

    private val importMutex = Mutex()
    private val backupMutex = Mutex()
    private val coverFetchMutex = Mutex()
    private val coverQueueSemaphore = Semaphore(permits = 6)
    private val attemptedCoverIds = Collections.synchronizedSet(HashSet<Int>())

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

    @Volatile
    private var cachedFacets: CatalogFacets? = null

    val userPreferences: Flow<UserPreferences> = preferencesManager.preferencesFlow

    suspend fun ensureCatalogImported() {
        importMutex.withLock {
            try {
                val prefs = preferencesManager.preferencesFlow.first()
                val existingCount = withContext(Dispatchers.IO) { animeDao.getAnimeCount() }
                if (prefs.importCompletedVersion >= CURRENT_IMPORT_VERSION &&
                    existingCount >= MIN_EXPECTED_CATALOG_RECORDS
                ) {
                    _importStatus.value = ImportStatus.Ready
                    return
                }

                _importStatus.value = ImportStatus.Importing(0, AnimeCsvParser.ESTIMATED_TOTAL_RECORDS)
                val parsedCount = withContext(Dispatchers.IO) {
                    val count = context.assets.open(DATASET_ASSET_NAME).use { stream ->
                        AnimeCsvParser.parseStream(
                            inputStream = stream,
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
                    if (count < MIN_EXPECTED_CATALOG_RECORDS || verifiedCount < MIN_EXPECTED_CATALOG_RECORDS) {
                        throw IllegalStateException(
                            "Catalog verification failed: parsed $count, stored $verifiedCount records."
                        )
                    }
                    preferencesManager.setImportCompleted(CURRENT_IMPORT_VERSION)
                    count
                }
                if (parsedCount > 0) {
                    cachedFacets = null
                    recommendationEngine.invalidateCache()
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

    fun observePopularAnime(limit: Int = 20): Flow<List<AnimeSummary>> =
        animeDao.observePopularAnime(limit).map { list -> list.map { it.toDomain() } }

    fun observeTopRatedAnime(limit: Int = 20): Flow<List<AnimeSummary>> =
        animeDao.observeTopRatedAnime(limit).map { list -> list.map { it.toDomain() } }

    fun observeRecentAnime(limit: Int = 20): Flow<List<AnimeSummary>> =
        animeDao.observeRecentAnime(maxYear = 2026, limit = limit).map { list -> list.map { it.toDomain() } }

    fun observeByGenre(genre: String, limit: Int = 18): Flow<List<AnimeSummary>> =
        animeDao.observeByGenre(genre, limit).map { list -> list.map { it.toDomain() } }

    fun observeContinueExploring(limit: Int = 18): Flow<List<AnimeSummary>> =
        animeDao.observeContinueExploring(limit).map { list -> list.map { it.toDomain() } }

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
        val positiveSeeds = watchlist
            .filter {
                it.isFavourite ||
                    (it.userRating ?: 0) >= 7 ||
                    it.status == WatchStatus.WATCHED ||
                    it.status == WatchStatus.WATCHING
            }
            .map { it.anime }
        val excluded = watchlist.map { it.anime.animeId }.toSet()

        recommendationEngine.getPersonalizedRecommendations(
            preferredGenres = preferences.preferredGenres,
            preferredThemes = preferences.preferredThemes,
            positiveSeedAnime = positiveSeeds,
            excludedAnimeIds = excluded,
            limit = 18
        )
    }

    suspend fun getSimilarAnime(detail: AnimeDetail): List<AnimeSummary> =
        withContext(Dispatchers.IO) {
            recommendationEngine.getSimilarAnime(detail, limit = 14)
        }

    suspend fun discoverAnimePaged(
        criteria: FilterCriteria,
        page: Int,
        pageSize: Int = 40
    ): List<AnimeSummary> = withContext(Dispatchers.IO) {
        val built = DiscoverQueryBuilder.buildDiscoverQuery(criteria, page, pageSize)
        animeDao.searchDiscoverPaged(built.toSupportSQLiteQuery())
            .map { it.toDomain() }
    }

    suspend fun getCatalogFacets(): CatalogFacets = withContext(Dispatchers.IO) {
        cachedFacets?.let { return@withContext it }

        val genres = animeDao.getAllGenresCsv()
            .flatMap { splitPipe(it) }
            .filter { it != "Hentai" && it != "Erotica" }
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
        val years = animeDao.getDistinctYears()

        CatalogFacets(
            genres = genres,
            themes = themes,
            demographics = demographics,
            studios = topStudios,
            types = types,
            years = years
        ).also { cachedFacets = it }
    }

    suspend fun fetchCoverIfMissing(animeId: Int) {
        if (animeId in attemptedCoverIds) return
        if (!coverQueueSemaphore.tryAcquire()) return
        try {
            withContext(Dispatchers.IO) {
                try {
                    val existing = animeDao.getAnimeById(animeId) ?: return@withContext
                    if (!existing.coverUrl.isNullOrBlank()) {
                        attemptedCoverIds.add(animeId)
                        return@withContext
                    }

                    coverFetchMutex.withLock {
                        if (!attemptedCoverIds.add(animeId)) return@withLock
                        val now = System.currentTimeMillis()
                        val waitMs = nextAllowedJikanRequestAtMs - now
                        if (waitMs > 0L) {
                            delay(waitMs)
                        }

                        try {
                            val response = jikanApiService.getAnimeById(animeId)
                            nextAllowedJikanRequestAtMs = System.currentTimeMillis() + JIKAN_COOLDOWN_MS
                            val url = response.data?.images?.jpg?.largeImageUrl
                                ?: response.data?.images?.jpg?.imageUrl
                                ?: response.data?.images?.webp?.largeImageUrl
                                ?: response.data?.images?.webp?.imageUrl
                            if (!url.isNullOrBlank()) {
                                animeDao.updateCoverUrl(animeId, url)
                                recommendationEngine.invalidateCache()
                            }
                        } catch (httpEx: HttpException) {
                            val backoff = if (httpEx.code() == 429) JIKAN_RATE_LIMIT_BACKOFF_MS else JIKAN_COOLDOWN_MS
                            nextAllowedJikanRequestAtMs = System.currentTimeMillis() + backoff
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Offline or transient network error: editorial typographic poster remains displayed
                }
            }
        } finally {
            coverQueueSemaphore.release()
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
        const val CURRENT_IMPORT_VERSION = 1
        private const val MIN_EXPECTED_CATALOG_RECORDS = 28000
        private const val DATASET_ASSET_NAME = "anime_full_dataset.csv"
        private const val JIKAN_COOLDOWN_MS = 420L
        private const val JIKAN_RATE_LIMIT_BACKOFF_MS = 2500L
    }
}
