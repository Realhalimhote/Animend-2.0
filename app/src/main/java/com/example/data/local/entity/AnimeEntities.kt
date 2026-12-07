package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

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
        Index(value = ["members"])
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
    val searchNormalized: String = ""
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
