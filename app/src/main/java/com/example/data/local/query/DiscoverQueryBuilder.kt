package com.example.data.local.query

import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption

data class BuiltQuery(
    val sql: String,
    val args: List<Any>
) {
    fun toSupportSQLiteQuery(): SimpleSQLiteQuery = SimpleSQLiteQuery(sql, args.toTypedArray())
}

object DiscoverQueryBuilder {

    fun buildDiscoverQuery(
        criteria: FilterCriteria,
        page: Int,
        pageSize: Int
    ): BuiltQuery {
        val whereClauses = ArrayList<String>()
        val args = ArrayList<Any>()

        val trimmedQuery = criteria.query.trim()
        if (trimmedQuery.isNotEmpty()) {
            val like = "%$trimmedQuery%"
            whereClauses.add("(title LIKE ? OR englishTitle LIKE ? OR japaneseTitle LIKE ?)")
            args.add(like)
            args.add(like)
            args.add(like)
        }

        criteria.genres.forEach { genre ->
            whereClauses.add("genresToken LIKE ?")
            args.add("%|$genre|%")
        }

        criteria.themes.forEach { theme ->
            whereClauses.add("themesToken LIKE ?")
            args.add("%|$theme|%")
        }

        criteria.demographics.forEach { demo ->
            whereClauses.add("demographicsToken LIKE ?")
            args.add("%|$demo|%")
        }

        criteria.studio?.takeIf { it.isNotBlank() }?.let { studio ->
            whereClauses.add("studiosToken LIKE ?")
            args.add("%|$studio|%")
        }

        criteria.type?.takeIf { it.isNotBlank() }?.let { type ->
            whereClauses.add("type = ?")
            args.add(type)
        }

        criteria.year?.let { year ->
            whereClauses.add("year = ?")
            args.add(year)
        }

        val includesExplicit = criteria.genres.any {
            it.equals("Hentai", ignoreCase = true) || it.equals("Erotica", ignoreCase = true)
        }
        if (!includesExplicit && trimmedQuery.isEmpty()) {
            whereClauses.add("genresToken NOT LIKE '%|Hentai|%'")
            whereClauses.add("genresToken NOT LIKE '%|Erotica|%'")
        }

        val orderBy = when (criteria.sortBy) {
            SortOption.POPULARITY ->
                "CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC"
            SortOption.RATING ->
                "CASE WHEN score IS NULL THEN 0 ELSE score END DESC, CASE WHEN scoredBy IS NULL THEN 0 ELSE scoredBy END DESC, animeId ASC"
            SortOption.RANKING ->
                "CASE WHEN rank IS NULL OR rank <= 0 THEN 999999 ELSE rank END ASC, animeId ASC"
        }

        val sql = buildString {
            append(
                "SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity, " +
                    "genresCsv, themesCsv, studiosCsv, coverUrl FROM anime"
            )
            if (whereClauses.isNotEmpty()) {
                append(" WHERE ")
                append(whereClauses.joinToString(" AND "))
            }
            append(" ORDER BY ")
            append(orderBy)
            append(" LIMIT ? OFFSET ?")
        }

        args.add(pageSize)
        args.add(page * pageSize)

        return BuiltQuery(sql = sql, args = args)
    }
}
