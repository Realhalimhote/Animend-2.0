package com.example

import androidx.sqlite.db.SupportSQLiteQuery
import com.example.data.local.dao.AnimeCandidateTuple
import com.example.data.local.dao.AnimeDao
import com.example.data.local.dao.AnimeSearchCandidateTuple
import com.example.data.local.dao.AnimeSummaryTuple
import com.example.data.local.dao.ExistingAnimeCoverTuple
import com.example.data.local.entity.AnimeEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

object UnusedAnimeDaoStub : AnimeDao {
    override suspend fun insertBatchRaw(items: List<AnimeEntity>) = Unit
    override suspend fun insertBatchIgnore(items: List<AnimeEntity>): List<Long> = emptyList()
    override suspend fun updateBatch(items: List<AnimeEntity>): Int = 0
    override suspend fun getExistingCoversByIds(ids: List<Int>): List<ExistingAnimeCoverTuple> = emptyList()
    override suspend fun insertBatch(items: List<AnimeEntity>) = Unit
    override suspend fun getAnimeCount(): Int = 0
    override suspend fun getAnimeById(animeId: Int): AnimeEntity? = null
    override suspend fun getAnimeByIds(ids: List<Int>): List<AnimeEntity> = emptyList()
    override fun observeAnimeById(animeId: Int): Flow<AnimeEntity?> = emptyFlow()
    override suspend fun updateCoverUrl(animeId: Int, coverUrl: String) = Unit
    override fun observePopularAnime(limit: Int, includeExplicit: Boolean): Flow<List<AnimeSummaryTuple>> = emptyFlow()
    override fun observeTopRatedAnime(limit: Int, includeExplicit: Boolean): Flow<List<AnimeSummaryTuple>> = emptyFlow()
    override fun observeRecentAnime(
        currentYear: Int,
        currentSeasonOrder: Int,
        limit: Int,
        includeExplicit: Boolean
    ): Flow<List<AnimeSummaryTuple>> = emptyFlow()
    override fun observeByGenre(genre: String, limit: Int, includeExplicit: Boolean): Flow<List<AnimeSummaryTuple>> = emptyFlow()
    override fun observeContinueExploring(limit: Int, includeExplicit: Boolean): Flow<List<AnimeSummaryTuple>> = emptyFlow()
    override suspend fun searchDiscoverPaged(query: SupportSQLiteQuery): List<AnimeSummaryTuple> = emptyList()
    override suspend fun searchDiscoverCandidates(query: SupportSQLiteQuery): List<AnimeSearchCandidateTuple> = emptyList()
    override suspend fun queryRecommendationCandidates(query: SupportSQLiteQuery): List<AnimeCandidateTuple> = emptyList()
    override suspend fun getAllGenresCsv(): List<String> = emptyList()
    override suspend fun getAllThemesCsv(): List<String> = emptyList()
    override suspend fun getAllDemographicsCsv(): List<String> = emptyList()
    override suspend fun getAllStudiosCsv(): List<String> = emptyList()
    override suspend fun getDistinctTypes(): List<String> = emptyList()
    override suspend fun getDistinctYears(maxYear: Int): List<Int> = emptyList()
    override suspend fun hasAnyScoredAnime(includeExplicit: Boolean): Boolean = false
    override suspend fun hasAnyRankedAnime(includeExplicit: Boolean): Boolean = false
    override suspend fun getExistingAnimeIds(ids: List<Int>): List<Int> = emptyList()
}
