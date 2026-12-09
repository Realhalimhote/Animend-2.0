package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Core anime catalog entry stored in Room (`anime` table, schema v3).
 *
 * Catalogue scope policy (enforced by future catalog remediation/update packages):
 * AniMend is exclusively an anime discovery and personal-library application.
 * Supported formats are TV, Movie, OVA, ONA, and Special; non-anime entries
 * (Music, PV, CM, advertising/promotional material) are excluded from active catalog ingestion.
 */
@Entity(
    tableName = "anime",
    indices = [
        Index(value = ["title"]),
        Index(value = ["englishTitle"]),
        Index(value = ["japaneseTitle"]),
        Index(value = ["score"]),
        Index(value = ["popularity"]),
        Index(value = ["rank"]),
        Index(value = ["year"]),
        Index(value = ["type"]),
        Index(value = ["members"]),
        Index(value = ["franchiseId"]),
        Index(value = ["isActive"])
    ]
)
data class AnimeEntity(
    @PrimaryKey val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val synopsis: String?,
    val type: String?,
    val source: String?,
    val episodes: Int?,
    val status: String?,
    val duration: String?,
    val rating: String?,
    val year: Int?,
    val season: String?,
    val score: Double?,
    val scoredBy: Int?,
    val members: Int?,
    val favorites: Int?,
    val rank: Int?,
    val popularity: Int?,
    val genresCsv: String,
    val themesCsv: String,
    val demographicsCsv: String,
    val studiosCsv: String,
    val genresToken: String,
    val themesToken: String,
    val demographicsToken: String,
    val studiosToken: String,
    val coverUrl: String? = null,
    val searchNormalized: String = "",
    val franchiseId: String? = null,
    val installmentOrder: Int? = null,
    @ColumnInfo(defaultValue = "1") val isActive: Boolean = true,
    val supersededByAnimeId: Int? = null,
    val metadataSource: String? = null,
    val metadataUpdatedAt: Long? = null
)

@Fts4(contentEntity = AnimeEntity::class)
@Entity(tableName = "anime_fts")
data class AnimeFtsEntity(
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val searchNormalized: String
)

@Entity(
    tableName = "watchlist_entries",
    indices = [
        Index(value = ["status"]),
        Index(value = ["isFavourite"]),
        Index(value = ["updatedAt"])
    ]
)
data class WatchlistEntryEntity(
    @PrimaryKey val animeId: Int,
    val status: String,
    val isFavourite: Boolean,
    val userRating: Int?,
    val updatedAt: Long
)

enum class AnimeRelationType {
    SEQUEL,
    PREQUEL,
    SIDE_STORY,
    SPIN_OFF,
    ALTERNATIVE_VERSION,
    ALTERNATIVE_SETTING,
    COMPILATION,
    RECAP,
    SUMMARY,
    PARENT_STORY,
    CHARACTER_CROSSOVER,
    OTHER;

    companion object {
        fun fromStorage(raw: String?): AnimeRelationType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OTHER
    }
}

@Entity(
    tableName = "anime_relations",
    primaryKeys = ["sourceAnimeId", "targetAnimeId", "relationType"],
    indices = [
        Index(value = ["sourceAnimeId"]),
        Index(value = ["targetAnimeId"]),
        Index(value = ["franchiseId"])
    ]
)
data class AnimeRelationEntity(
    val sourceAnimeId: Int,
    val targetAnimeId: Int,
    val relationType: String,
    val franchiseId: String? = null,
    val relationOrder: Int? = null,
    val metadataSource: String,
    val metadataUpdatedAt: Long
)

@Entity(tableName = "catalog_sync_state")
data class CatalogSyncStateEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val baseCatalogVersion: Int = 0,
    val currentCatalogVersion: Int = 0,
    val baselineInitialized: Boolean = false,
    val lastPatchId: String? = null,
    val baselineInitializedAtMs: Long? = null,
    val lastUpdatedAtMs: Long = 0L
) {
    companion object {
        const val SINGLETON_ID = 1

        fun uninitialized(updatedAtMs: Long = 0L): CatalogSyncStateEntity =
            CatalogSyncStateEntity(
                id = SINGLETON_ID,
                baseCatalogVersion = 0,
                currentCatalogVersion = 0,
                baselineInitialized = false,
                lastPatchId = null,
                baselineInitializedAtMs = null,
                lastUpdatedAtMs = updatedAtMs
            )
    }
}

@Entity(
    tableName = "applied_catalog_packages",
    primaryKeys = ["packageId", "packageVersion"],
    indices = [
        Index(value = ["packageId"]),
        Index(value = ["targetCatalogVersion"]),
        Index(value = ["appliedAtMs"])
    ]
)
data class AppliedCatalogPackageEntity(
    val packageId: String,
    val packageVersion: Int,
    val requiredBaseCatalogVersion: Int,
    val targetCatalogVersion: Int,
    val payloadSha256: String,
    val appliedAtMs: Long
)
