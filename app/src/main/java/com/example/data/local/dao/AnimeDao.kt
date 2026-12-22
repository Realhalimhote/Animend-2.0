package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.local.query.TitleSearchNormalizer
import kotlinx.coroutines.flow.Flow

data class ExistingAnimeCoverTuple(
    val animeId: Int,
    val coverUrl: String?
)

data class AnimeSummaryTuple(
    val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val type: String?,
    val year: Int?,
    val score: Double?,
    val rank: Int?,
    val popularity: Int?,
    val genresCsv: String,
    val themesCsv: String,
    val studiosCsv: String,
    val coverUrl: String?
)

data class AnimeSearchCandidateTuple(
    val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val type: String?,
    val year: Int?,
    val score: Double?,
    val rank: Int?,
    val popularity: Int?,
    val genresCsv: String,
    val themesCsv: String,
    val studiosCsv: String,
    val coverUrl: String?,
    val searchNormalized: String
)

data class AnimeCandidateTuple(
    val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val synopsis: String?,
    val type: String?,
    val year: Int?,
    val score: Double?,
    val rank: Int?,
    val popularity: Int?,
    val genresCsv: String,
    val themesCsv: String,
    val demographicsCsv: String,
    val studiosCsv: String,
    val coverUrl: String?
)

data class WatchlistJoinedTuple(
    val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val type: String?,
    val year: Int?,
    val score: Double?,
    val rank: Int?,
    val popularity: Int?,
    val genresCsv: String,
    val themesCsv: String,
    val studiosCsv: String,
    val coverUrl: String?,
    val status: String,
    val isFavourite: Boolean,
    val userRating: Int?,
    val updatedAt: Long
)

@Dao
interface AnimeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatchRaw(items: List<AnimeEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBatchIgnore(items: List<AnimeEntity>): List<Long>

    @Update
    suspend fun updateBatch(items: List<AnimeEntity>): Int

    @Query("SELECT animeId, coverUrl FROM anime WHERE animeId IN (:ids)")
    suspend fun getExistingCoversByIds(ids: List<Int>): List<ExistingAnimeCoverTuple>

    /**
     * minSdk=24 compatible non-destructive UPSERT preserving `COALESCE(incoming.coverUrl, existing.coverUrl)`
     * without triggering destructive DELETE+INSERT row replacement.
     */
    @Transaction
    suspend fun upsertCatalogPreservingCovers(items: List<AnimeEntity>) {
        if (items.isEmpty()) return
        val normalized = items.map { item ->
            if (item.searchNormalized.isNotBlank()) {
                item
            } else {
                item.copy(
                    searchNormalized = TitleSearchNormalizer.buildSearchNormalized(
                        title = item.title,
                        englishTitle = item.englishTitle,
                        japaneseTitle = item.japaneseTitle
                    )
                )
            }
        }
        val deduplicated = LinkedHashMap<Int, AnimeEntity>(normalized.size)
        for (item in normalized) {
            val previous = deduplicated[item.animeId]
            deduplicated[item.animeId] = if (previous == null) {
                item
            } else {
                item.copy(coverUrl = item.coverUrl ?: previous.coverUrl)
            }
        }
        deduplicated.values.chunked(500).forEach { chunk ->
            val existingCovers = getExistingCoversByIds(chunk.map { it.animeId })
                .associate { it.animeId to it.coverUrl }
            val toInsert = ArrayList<AnimeEntity>(chunk.size)
            val toUpdate = ArrayList<AnimeEntity>(chunk.size)
            for (item in chunk) {
                if (item.animeId in existingCovers) {
                    val preservedCover = item.coverUrl ?: existingCovers[item.animeId]
                    toUpdate.add(
                        if (preservedCover == item.coverUrl) item else item.copy(coverUrl = preservedCover)
                    )
                } else {
                    toInsert.add(item)
                }
            }
            if (toInsert.isNotEmpty()) {
                insertBatchIgnore(toInsert)
            }
            if (toUpdate.isNotEmpty()) {
                updateBatch(toUpdate)
            }
        }
    }

    suspend fun insertBatch(items: List<AnimeEntity>) {
        upsertCatalogPreservingCovers(items)
    }

    @Query("SELECT COUNT(*) FROM anime")
    suspend fun getAnimeCount(): Int

    @Query("SELECT * FROM anime WHERE animeId = :animeId LIMIT 1")
    suspend fun getAnimeById(animeId: Int): AnimeEntity?

    @Query("SELECT * FROM anime WHERE animeId IN (:ids)")
    suspend fun getAnimeByIds(ids: List<Int>): List<AnimeEntity>

    @Query("SELECT * FROM anime WHERE animeId = :animeId LIMIT 1")
    fun observeAnimeById(animeId: Int): Flow<AnimeEntity?>

    @Query("UPDATE anime SET coverUrl = :coverUrl WHERE animeId = :animeId")
    suspend fun updateCoverUrl(animeId: Int, coverUrl: String)

    @Query(
        """
        SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity,
               genresCsv, themesCsv, studiosCsv, coverUrl
        FROM anime
        WHERE isActive = 1
          AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
            AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        ORDER BY CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC
        LIMIT :limit
        """
    )
    fun observePopularAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummaryTuple>>

    @Query(
        """
        SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity,
               genresCsv, themesCsv, studiosCsv, coverUrl
        FROM anime
        WHERE isActive = 1
          AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
            AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        ORDER BY CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC
        LIMIT :limit
        """
    )
    fun observeTopRatedAnime(limit: Int = 20, includeExplicit: Boolean = false): Flow<List<AnimeSummaryTuple>>

    @Query(
        """
        SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity,
               genresCsv, themesCsv, studiosCsv, coverUrl
        FROM anime
        WHERE isActive = 1
          AND year IS NOT NULL
          AND year <= :currentYear
          AND (status IS NULL OR LOWER(TRIM(status)) != 'not yet aired')
          AND (
                year < :currentYear
                OR season IS NULL
                OR TRIM(season) = ''
                OR CASE LOWER(TRIM(season))
                       WHEN 'winter' THEN 1
                       WHEN 'spring' THEN 2
                       WHEN 'summer' THEN 3
                       WHEN 'fall' THEN 4
                       WHEN 'autumn' THEN 4
                       ELSE 0
                   END <= :currentSeasonOrder
              )
          AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
            AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        ORDER BY year DESC,
                 CASE LOWER(TRIM(COALESCE(season, '')))
                     WHEN 'fall' THEN 4
                     WHEN 'autumn' THEN 4
                     WHEN 'summer' THEN 3
                     WHEN 'spring' THEN 2
                     WHEN 'winter' THEN 1
                     ELSE 0
                 END DESC,
                 CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC,
                 animeId ASC
        LIMIT :limit
        """
    )
    fun observeRecentAnime(
        currentYear: Int,
        currentSeasonOrder: Int,
        limit: Int = 20,
        includeExplicit: Boolean = false
    ): Flow<List<AnimeSummaryTuple>>

    @Query(
        """
        SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity,
               genresCsv, themesCsv, studiosCsv, coverUrl
        FROM anime
        WHERE isActive = 1
          AND genresToken LIKE '%|' || :genre || '|%'
          AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
            AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        ORDER BY CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC
        LIMIT :limit
        """
    )
    fun observeByGenre(genre: String, limit: Int = 18, includeExplicit: Boolean = false): Flow<List<AnimeSummaryTuple>>

    @Query(
        """
        SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity,
               genresCsv, themesCsv, studiosCsv, coverUrl
        FROM anime
        WHERE isActive = 1
          AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
            AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        ORDER BY CASE WHEN popularity IS NOT NULL AND popularity BETWEEN 150 AND 2500 THEN 0 ELSE 1 END ASC,
                 CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC,
                 animeId ASC
        LIMIT :limit
        """
    )
    fun observeContinueExploring(limit: Int = 18, includeExplicit: Boolean = false): Flow<List<AnimeSummaryTuple>>

    @RawQuery
    suspend fun searchDiscoverPaged(query: SupportSQLiteQuery): List<AnimeSummaryTuple>

    @RawQuery
    suspend fun searchDiscoverCandidates(query: SupportSQLiteQuery): List<AnimeSearchCandidateTuple>

    @RawQuery
    suspend fun queryRecommendationCandidates(query: SupportSQLiteQuery): List<AnimeCandidateTuple>

    @Query("SELECT DISTINCT genresCsv FROM anime WHERE isActive = 1 AND genresCsv != ''")
    suspend fun getAllGenresCsv(): List<String>

    @Query("SELECT DISTINCT themesCsv FROM anime WHERE isActive = 1 AND themesCsv != ''")
    suspend fun getAllThemesCsv(): List<String>

    @Query("SELECT DISTINCT demographicsCsv FROM anime WHERE isActive = 1 AND demographicsCsv != ''")
    suspend fun getAllDemographicsCsv(): List<String>

    @Query("SELECT studiosCsv FROM anime WHERE isActive = 1 AND studiosCsv != ''")
    suspend fun getAllStudiosCsv(): List<String>

    @Query("SELECT DISTINCT type FROM anime WHERE isActive = 1 AND type IS NOT NULL AND type != '' ORDER BY type ASC")
    suspend fun getDistinctTypes(): List<String>

    @Query("SELECT DISTINCT year FROM anime WHERE isActive = 1 AND year IS NOT NULL AND year BETWEEN 1960 AND :maxYear ORDER BY year DESC")
    suspend fun getDistinctYears(maxYear: Int): List<Int>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM anime
            WHERE isActive = 1 AND score IS NOT NULL AND score > 0
              AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
                AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        )
        """
    )
    suspend fun hasAnyScoredAnime(includeExplicit: Boolean = false): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM anime
            WHERE isActive = 1 AND rank IS NOT NULL AND rank > 0
              AND (:includeExplicit = 1 OR ((rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))
                AND LOWER(genresToken) NOT LIKE '%|hentai|%' AND LOWER(genresToken) NOT LIKE '%|erotica|%'))
        )
        """
    )
    suspend fun hasAnyRankedAnime(includeExplicit: Boolean = false): Boolean

    @Query("SELECT animeId FROM anime WHERE animeId IN (:ids)")
    suspend fun getExistingAnimeIds(ids: List<Int>): List<Int>
}

@Dao
interface WatchlistDao {

    @Query(
        """
        SELECT a.animeId, a.title, a.englishTitle, a.japaneseTitle, a.type, a.year, a.score, a.rank,
               a.popularity, a.genresCsv, a.themesCsv, a.studiosCsv, a.coverUrl,
               w.status, w.isFavourite, w.userRating, w.updatedAt
        FROM watchlist_entries w
        INNER JOIN anime a ON a.animeId = w.animeId
        ORDER BY w.updatedAt DESC
        """
    )
    fun observeAllWatchlistItems(): Flow<List<WatchlistJoinedTuple>>

    @Query("SELECT * FROM watchlist_entries WHERE animeId = :animeId LIMIT 1")
    fun observeEntry(animeId: Int): Flow<WatchlistEntryEntity?>

    @Query("SELECT * FROM watchlist_entries WHERE animeId = :animeId LIMIT 1")
    suspend fun getEntry(animeId: Int): WatchlistEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntry(entry: WatchlistEntryEntity)

    @Query("DELETE FROM watchlist_entries WHERE animeId = :animeId")
    suspend fun deleteEntry(animeId: Int)

    @Query("SELECT * FROM watchlist_entries ORDER BY updatedAt DESC, animeId ASC")
    suspend fun getAllEntriesSnapshot(): List<WatchlistEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntries(entries: List<WatchlistEntryEntity>)

    @Query("DELETE FROM watchlist_entries")
    suspend fun deleteAllEntries()
}
