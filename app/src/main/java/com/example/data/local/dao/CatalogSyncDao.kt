package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.AnimeRelationEntity
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogSyncDao {

    @Query("SELECT * FROM catalog_sync_state WHERE id = ${CatalogSyncStateEntity.SINGLETON_ID} LIMIT 1")
    suspend fun getSyncState(): CatalogSyncStateEntity?

    @Query("SELECT * FROM catalog_sync_state WHERE id = ${CatalogSyncStateEntity.SINGLETON_ID} LIMIT 1")
    fun observeSyncState(): Flow<CatalogSyncStateEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: CatalogSyncStateEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncStateIfAbsent(state: CatalogSyncStateEntity)

    @Query("SELECT * FROM applied_catalog_packages ORDER BY appliedAtMs ASC, packageVersion ASC")
    suspend fun getAppliedPackages(): List<AppliedCatalogPackageEntity>

    @Query(
        "SELECT * FROM applied_catalog_packages WHERE packageId = :packageId AND packageVersion = :packageVersion LIMIT 1"
    )
    suspend fun getAppliedPackage(packageId: String, packageVersion: Int): AppliedCatalogPackageEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAppliedPackage(pkg: AppliedCatalogPackageEntity)

    @Query(
        """
        DELETE FROM applied_catalog_packages
        WHERE rowid NOT IN (
            SELECT rowid FROM applied_catalog_packages
            ORDER BY appliedAtMs DESC, packageVersion DESC, targetCatalogVersion DESC
            LIMIT :maxKeep
        )
        """
    )
    suspend fun pruneAppliedPackages(maxKeep: Int = 20)

    @Query(
        "SELECT * FROM anime_relations WHERE sourceAnimeId = :animeId OR targetAnimeId = :animeId ORDER BY relationOrder ASC, targetAnimeId ASC"
    )
    suspend fun getRelationsForAnime(animeId: Int): List<AnimeRelationEntity>

    @Query("SELECT * FROM anime_relations WHERE franchiseId = :franchiseId ORDER BY relationOrder ASC, sourceAnimeId ASC, targetAnimeId ASC")
    suspend fun getRelationsForFranchise(franchiseId: String): List<AnimeRelationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRelations(relations: List<AnimeRelationEntity>)

    @Query("SELECT COUNT(*) FROM anime WHERE animeId > 0 AND TRIM(title) != ''")
    suspend fun countValidCatalogRecords(): Int
}
