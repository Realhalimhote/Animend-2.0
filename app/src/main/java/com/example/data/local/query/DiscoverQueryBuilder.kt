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

        appendFacetAndSafetyFilters(criteria, whereClauses, args, tableAlias = "")

        val orderBy = buildOrderByClause(criteria.sortBy, tableAlias = "")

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

    /**
     * Builds an indexed FTS4 + alias + relaxed-variation candidate query for non-empty text search,
     * preserving active facets and explicit-content exclusion.
     */
    fun buildFtsCandidateQuery(
        criteria: FilterCriteria,
        limit: Int = 320
    ): BuiltQuery? {
        val trimmedQuery = criteria.query.trim()
        if (trimmedQuery.isEmpty()) return null

        val matchExpressions = LinkedHashSet<String>()
        TitleSearchNormalizer.buildFtsMatchQuery(trimmedQuery)?.let { matchExpressions.add(it) }
        TitleSearchNormalizer.resolveAliases(trimmedQuery).forEach { aliasTarget ->
            TitleSearchNormalizer.buildFtsMatchQuery(aliasTarget)?.let { matchExpressions.add(it) }
        }
        TitleSearchNormalizer.relaxedVariations(trimmedQuery).forEach { variant ->
            TitleSearchNormalizer.buildFtsMatchQuery(variant)?.let { matchExpressions.add(it) }
        }

        if (matchExpressions.isEmpty()) return null

        val whereClauses = ArrayList<String>()
        val args = ArrayList<Any>()

        val matchOr = matchExpressions.joinToString(" OR ") {
            "a.rowid IN (SELECT docid FROM anime_fts WHERE anime_fts MATCH ?)"
        }
        matchExpressions.forEach { expr -> args.add(expr) }
        whereClauses.add("($matchOr)")

        appendFacetAndSafetyFilters(criteria, whereClauses, args, tableAlias = "a.")

        val orderBy = buildOrderByClause(criteria.sortBy, tableAlias = "a.")
        val exactLower = trimmedQuery.lowercase()
        val sql = buildString {
            append(
                "SELECT a.animeId, a.title, a.englishTitle, a.japaneseTitle, a.type, a.year, a.score, " +
                    "a.rank, a.popularity, a.genresCsv, a.themesCsv, a.studiosCsv, a.coverUrl, a.searchNormalized " +
                    "FROM anime a WHERE "
            )
            append(whereClauses.joinToString(" AND "))
            append(
                " ORDER BY CASE WHEN LOWER(a.title) = ? OR LOWER(COALESCE(a.englishTitle, '')) = ? THEN 0 ELSE 1 END ASC, "
            )
            append(orderBy)
            append(" LIMIT ?")
        }
        args.add(exactLower)
        args.add(exactLower)
        args.add(limit)
        return BuiltQuery(sql = sql, args = args)
    }

    /**
     * Builds a normalized/raw LIKE fallback query for non-ASCII (e.g. CJK substring) queries,
     * or when FTS returns fewer results than expected.
     */
    fun buildLikeCandidateQuery(
        criteria: FilterCriteria,
        limit: Int = 200
    ): BuiltQuery? {
        val trimmedQuery = criteria.query.trim()
        if (trimmedQuery.isEmpty()) return null

        val likePatterns = LinkedHashSet<String>()
        likePatterns.add("%$trimmedQuery%")

        val normalized = TitleSearchNormalizer.normalize(trimmedQuery)
        if (normalized.isNotEmpty()) {
            likePatterns.add("%$normalized%")
        }
        TitleSearchNormalizer.resolveAliases(trimmedQuery).forEach { alias ->
            val normAlias = TitleSearchNormalizer.normalize(alias)
            if (normAlias.isNotEmpty()) likePatterns.add("%$normAlias%")
        }
        TitleSearchNormalizer.relaxedVariations(trimmedQuery).forEach { variant ->
            if (variant.length >= 3) likePatterns.add("%$variant%")
        }

        val whereClauses = ArrayList<String>()
        val args = ArrayList<Any>()

        val orParts = ArrayList<String>(likePatterns.size * 4)
        for (pattern in likePatterns) {
            orParts.add("title LIKE ?")
            args.add(pattern)
            orParts.add("englishTitle LIKE ?")
            args.add(pattern)
            orParts.add("japaneseTitle LIKE ?")
            args.add(pattern)
            orParts.add("searchNormalized LIKE ?")
            args.add(pattern)
        }
        whereClauses.add("(${orParts.joinToString(" OR ")})")

        appendFacetAndSafetyFilters(criteria, whereClauses, args, tableAlias = "")

        val orderBy = buildOrderByClause(criteria.sortBy, tableAlias = "")
        val sql = buildString {
            append(
                "SELECT animeId, title, englishTitle, japaneseTitle, type, year, score, rank, popularity, " +
                    "genresCsv, themesCsv, studiosCsv, coverUrl, searchNormalized FROM anime WHERE "
            )
            append(whereClauses.joinToString(" AND "))
            append(" ORDER BY ")
            append(orderBy)
            append(" LIMIT ?")
        }
        args.add(limit)
        return BuiltQuery(sql = sql, args = args)
    }

    private fun appendFacetAndSafetyFilters(
        criteria: FilterCriteria,
        whereClauses: MutableList<String>,
        args: MutableList<Any>,
        tableAlias: String
    ) {
        whereClauses.add("${tableAlias}isActive = 1")

        criteria.genres.forEach { genre ->
            whereClauses.add("${tableAlias}genresToken LIKE ?")
            args.add("%|$genre|%")
        }

        criteria.themes.forEach { theme ->
            whereClauses.add("${tableAlias}themesToken LIKE ?")
            args.add("%|$theme|%")
        }

        criteria.demographics.forEach { demo ->
            whereClauses.add("${tableAlias}demographicsToken LIKE ?")
            args.add("%|$demo|%")
        }

        criteria.studio?.takeIf { it.isNotBlank() }?.let { studio ->
            whereClauses.add("${tableAlias}studiosToken LIKE ?")
            args.add("%|$studio|%")
        }

        criteria.type?.takeIf { it.isNotBlank() }?.let { type ->
            whereClauses.add("${tableAlias}type = ?")
            args.add(type)
        }

        criteria.year?.let { year ->
            whereClauses.add("${tableAlias}year = ?")
            args.add(year)
        }

        criteria.season?.takeIf { it.isNotBlank() }?.let { season ->
            whereClauses.add("LOWER(TRIM(${tableAlias}season)) = LOWER(TRIM(?))")
            args.add(season)
        }

        val explicitlySelectedExplicitGenre = criteria.genres.any {
            it.equals("Hentai", ignoreCase = true) || it.equals("Erotica", ignoreCase = true)
        }
        val allowExplicit = criteria.includeExplicitContent || explicitlySelectedExplicitGenre
        if (!allowExplicit) {
            whereClauses.add(
                "(${tableAlias}rating IS NULL OR (LOWER(TRIM(${tableAlias}rating)) != 'rx - hentai' " +
                    "AND LOWER(TRIM(${tableAlias}rating)) != 'rx' " +
                    "AND LOWER(TRIM(${tableAlias}rating)) NOT LIKE 'rx - %'))"
            )
            whereClauses.add("LOWER(${tableAlias}genresToken) NOT LIKE '%|hentai|%'")
            whereClauses.add("LOWER(${tableAlias}genresToken) NOT LIKE '%|erotica|%'")
        }
    }

    private fun buildOrderByClause(sortBy: SortOption, tableAlias: String): String = when (sortBy) {
        SortOption.POPULARITY ->
            "CASE WHEN ${tableAlias}popularity IS NULL OR ${tableAlias}popularity <= 0 THEN 999999 ELSE ${tableAlias}popularity END ASC, ${tableAlias}animeId ASC"
        SortOption.RATING ->
            "CASE WHEN ${tableAlias}score IS NULL THEN 1 ELSE 0 END ASC, ${tableAlias}score DESC, CASE WHEN ${tableAlias}scoredBy IS NULL THEN 0 ELSE ${tableAlias}scoredBy END DESC, CASE WHEN ${tableAlias}popularity IS NULL OR ${tableAlias}popularity <= 0 THEN 999999 ELSE ${tableAlias}popularity END ASC, ${tableAlias}animeId ASC"
        SortOption.RANKING ->
            "CASE WHEN ${tableAlias}rank IS NULL OR ${tableAlias}rank <= 0 THEN 999999 ELSE ${tableAlias}rank END ASC, CASE WHEN ${tableAlias}popularity IS NULL OR ${tableAlias}popularity <= 0 THEN 999999 ELSE ${tableAlias}popularity END ASC, ${tableAlias}animeId ASC"
    }
}
