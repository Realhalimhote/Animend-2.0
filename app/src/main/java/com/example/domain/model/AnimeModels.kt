package com.example.domain.model

enum class WatchStatus(val label: String) {
    NONE("Not in Library"),
    PLANNED("Planned"),
    WATCHING("Watching"),
    WATCHED("Watched"),
    ON_HOLD("On Hold"),
    DROPPED("Dropped");

    companion object {
        val trackedStatuses: List<WatchStatus> = listOf(
            PLANNED,
            WATCHING,
            WATCHED,
            ON_HOLD,
            DROPPED
        )

        fun fromStorage(raw: String?): WatchStatus {
            val normalized = raw?.trim()?.uppercase()
            return when (normalized) {
                "ON HOLD", "ON_HOLD", "ONHOLD" -> ON_HOLD
                else -> entries.firstOrNull { it.name == normalized } ?: NONE
            }
        }
    }
}

enum class SortOption(val label: String) {
    POPULARITY("Popularity"),
    RATING("Highest Rated"),
    RANKING("Top Ranked")
}

data class AnimeSummary(
    val animeId: Int,
    val title: String,
    val englishTitle: String?,
    val japaneseTitle: String?,
    val type: String?,
    val year: Int?,
    val score: Double?,
    val rank: Int?,
    val popularity: Int?,
    val genres: List<String>,
    val themes: List<String>,
    val studios: List<String>,
    val coverUrl: String?,
    val matchReason: String? = null
) {
    val displayTitle: String
        get() = englishTitle?.takeIf { it.isNotBlank() } ?: title
}

data class AnimeDetail(
    val animeId: Int,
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
    val genres: List<String>,
    val themes: List<String>,
    val demographics: List<String>,
    val studios: List<String>,
    val coverUrl: String?,
    val watchStatus: WatchStatus = WatchStatus.NONE,
    val isFavourite: Boolean = false,
    val userRating: Int? = null
) {
    val displayTitle: String
        get() = englishTitle?.takeIf { it.isNotBlank() } ?: title

    val alternativeTitles: List<String>
        get() = buildList {
            if (!englishTitle.isNullOrBlank() && englishTitle != title) {
                add(title)
            }
            if (!japaneseTitle.isNullOrBlank() && japaneseTitle != displayTitle && japaneseTitle != title) {
                add(japaneseTitle)
            }
        }
}

data class WatchlistItem(
    val anime: AnimeSummary,
    val status: WatchStatus,
    val isFavourite: Boolean,
    val userRating: Int?,
    val updatedAt: Long
)

data class FilterCriteria(
    val query: String = "",
    val genres: Set<String> = emptySet(),
    val themes: Set<String> = emptySet(),
    val demographics: Set<String> = emptySet(),
    val studio: String? = null,
    val type: String? = null,
    val year: Int? = null,
    val season: String? = null,
    val sortBy: SortOption = SortOption.POPULARITY,
    val includeExplicitContent: Boolean = false
) {
    val activeFilterCount: Int
        get() = genres.size +
            themes.size +
            demographics.size +
            (if (studio != null) 1 else 0) +
            (if (type != null) 1 else 0) +
            (if (year != null) 1 else 0) +
            (if (season != null) 1 else 0)
}

data class CatalogFacets(
    val genres: List<String> = emptyList(),
    val themes: List<String> = emptyList(),
    val demographics: List<String> = emptyList(),
    val studios: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
    val seasons: List<String> = DEFAULT_SEASONS,
    val hasScores: Boolean = false,
    val hasRanks: Boolean = false
) {
    val availableSortOptions: List<SortOption>
        get() = buildList {
            add(SortOption.POPULARITY)
            if (hasScores) add(SortOption.RATING)
            if (hasRanks) add(SortOption.RANKING)
        }

    companion object {
        val DEFAULT_SEASONS: List<String> = listOf("Winter", "Spring", "Summer", "Fall")
    }
}

data class UserPreferences(
    val importCompletedVersion: Int = 0,
    val onboardingCompleted: Boolean = false,
    val preferredGenres: List<String> = emptyList(),
    val preferredThemes: List<String> = emptyList(),
    val includeExplicitContent: Boolean? = null,
    val lastBackupAtMs: Long? = null,
    val lastBackupFileName: String? = null,
    val firstLaunchCatalogUpdateEnqueued: Boolean = false,
    val periodicCatalogUpdateScheduled: Boolean = false,
    val lastAppUpdateCheckAtMs: Long = 0L,
    val lastSeenPatchNotesVersionCode: Int = 0,
    val cachedReleaseNotesVersionCode: Int = 0,
    val cachedReleaseNotesMarkdown: String? = null
)

data class DroppedResurfaceHistory(
    val lastDroppedSurfacedIds: List<Int> = emptyList(),
    val lastDroppedWindow: Long? = null
)

data class ProfileStats(
    val totalWatched: Int = 0,
    val totalWatchlist: Int = 0,
    val totalWatching: Int = 0,
    val totalPlanned: Int = 0,
    val totalOnHold: Int = 0,
    val totalDropped: Int = 0,
    val totalFavourites: Int = 0,
    val averagePersonalRating: Double? = null
)
