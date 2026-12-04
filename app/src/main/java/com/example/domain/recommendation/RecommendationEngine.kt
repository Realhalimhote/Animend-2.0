package com.example.domain.recommendation

import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.data.local.dao.AnimeCandidateTuple
import com.example.data.local.dao.AnimeDao
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import java.util.Collections
import java.util.Locale
import kotlin.math.min

class RecommendationEngine(
    private val animeDao: AnimeDao
) {
    private val cache: MutableMap<Int, List<AnimeSummary>> = Collections.synchronizedMap(
        object : LinkedHashMap<Int, List<AnimeSummary>>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<AnimeSummary>>?): Boolean {
                return size > 120
            }
        }
    )

    suspend fun getSimilarAnime(
        source: AnimeDetail,
        limit: Int = 14
    ): List<AnimeSummary> {
        cache[source.animeId]?.let { return it }

        val candidates = fetchCandidates(source)
        if (candidates.isEmpty()) return emptyList()

        val selected = scoreAndDiversifyCandidates(source, candidates, limit)
        cache[source.animeId] = selected
        return selected
    }

    internal fun scoreAndDiversifyCandidates(
        source: AnimeDetail,
        candidates: List<AnimeCandidateTuple>,
        limit: Int = 14
    ): List<AnimeSummary> {
        val sourceGenres = source.genres.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceThemes = source.themes.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceDemos = source.demographics.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceStudios = source.studios.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceType = source.type?.lowercase(Locale.ROOT)
        val sourceKeywords = extractKeywords(source.synopsis)
        val sourceFranchise = normalizeFranchiseKey(source.title)

        val scored = candidates.asSequence()
            .filter { it.animeId != source.animeId }
            .distinctBy { it.animeId }
            .map { candidate ->
                val cGenres = splitPipeList(candidate.genresCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val cThemes = splitPipeList(candidate.themesCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val cDemos = splitPipeList(candidate.demographicsCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val cStudios = splitPipeList(candidate.studiosCsv).map { it.lowercase(Locale.ROOT) }.toSet()

                val genreScore = jaccard(sourceGenres, cGenres)
                val themeScore = jaccard(sourceThemes, cThemes)
                val demoScore = jaccard(sourceDemos, cDemos)
                val studioMatch = if (sourceStudios.isNotEmpty() && sourceStudios.any { it in cStudios }) 1.0 else 0.0
                val typeMatch = if (!sourceType.isNullOrBlank() && candidate.type?.lowercase(Locale.ROOT) == sourceType) 1.0 else 0.0

                val synopsisScore = if (sourceKeywords.isNotEmpty() && !candidate.synopsis.isNullOrBlank()) {
                    jaccard(sourceKeywords, extractKeywords(candidate.synopsis))
                } else {
                    0.0
                }

                val qualityBoost = ((candidate.score ?: 5.5) / 10.0).coerceIn(0.0, 1.0)
                val franchisePenalty = if (normalizeFranchiseKey(candidate.title) == sourceFranchise) 0.14 else 0.0

                val totalScore = (genreScore * 0.43) +
                    (themeScore * 0.30) +
                    (synopsisScore * 0.13) +
                    (studioMatch * 0.05) +
                    (demoScore * 0.04) +
                    (typeMatch * 0.03) +
                    (qualityBoost * 0.04) -
                    franchisePenalty

                ScoredCandidate(candidate, totalScore)
            }
            .sortedByDescending { it.score }
            .toList()

        // Diversity pass: avoid flooding results with multiple seasons/OVAs of the exact same franchise
        val selected = ArrayList<AnimeSummary>(limit)
        val franchiseCounts = HashMap<String, Int>()
        val deferred = ArrayList<ScoredCandidate>()

        for (item in scored) {
            val key = normalizeFranchiseKey(item.candidate.title)
            val count = franchiseCounts[key] ?: 0
            if (count < 1) {
                selected.add(item.candidate.toSummary())
                franchiseCounts[key] = count + 1
                if (selected.size >= limit) break
            } else {
                deferred.add(item)
            }
        }

        if (selected.size < limit) {
            for (item in deferred) {
                if (selected.size >= limit) break
                selected.add(item.candidate.toSummary())
            }
        }

        return selected
    }

    suspend fun getPersonalizedRecommendations(
        preferredGenres: List<String>,
        preferredThemes: List<String>,
        positiveSeedAnime: List<AnimeSummary>,
        excludedAnimeIds: Set<Int>,
        limit: Int = 18
    ): List<AnimeSummary> {
        val targetGenres = (preferredGenres + positiveSeedAnime.flatMap { it.genres })
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key }

        val targetThemes = (preferredThemes + positiveSeedAnime.flatMap { it.themes })
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(4)
            .map { it.key }

        if (targetGenres.isEmpty() && targetThemes.isEmpty()) {
            return emptyList()
        }

        val clauses = ArrayList<String>()
        val args = ArrayList<Any>()
        for (g in targetGenres) {
            clauses.add("genresToken LIKE ?")
            args.add("%|$g|%")
        }
        for (t in targetThemes) {
            clauses.add("themesToken LIKE ?")
            args.add("%|$t|%")
        }

        val sql = buildString {
            append(
                """
                SELECT animeId, title, englishTitle, japaneseTitle, synopsis, type, year, score, rank,
                       popularity, genresCsv, themesCsv, demographicsCsv, studiosCsv, coverUrl
                FROM anime
                WHERE score IS NOT NULL AND score >= 6.5
                  AND genresToken NOT LIKE '%|Hentai|%' AND genresToken NOT LIKE '%|Erotica|%'
                  AND (
                """.trimIndent()
            )
            append(clauses.joinToString(" OR "))
            append(") ORDER BY CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC LIMIT 160")
        }

        val candidates = animeDao.queryRecommendationCandidates(
            SimpleSQLiteQuery(sql, args.toTypedArray())
        )

        val genreSet = targetGenres.map { it.lowercase(Locale.ROOT) }.toSet()
        val themeSet = targetThemes.map { it.lowercase(Locale.ROOT) }.toSet()

        val scored = candidates.asSequence()
            .filter { it.animeId !in excludedAnimeIds }
            .map { candidate ->
                val cGenres = splitPipeList(candidate.genresCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val cThemes = splitPipeList(candidate.themesCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val genreHits = cGenres.count { it in genreSet }.toDouble() / genreSet.size.coerceAtLeast(1)
                val themeHits = cThemes.count { it in themeSet }.toDouble() / themeSet.size.coerceAtLeast(1)
                val ratingScore = ((candidate.score ?: 6.5) - 5.0).coerceIn(0.0, 5.0) / 5.0
                val rankScore = (genreHits * 0.50) + (themeHits * 0.30) + (ratingScore * 0.20)
                ScoredCandidate(candidate, rankScore)
            }
            .sortedByDescending { it.score }
            .toList()

        val seenFranchises = HashSet<String>()
        val result = ArrayList<AnimeSummary>(limit)
        for (item in scored) {
            val key = normalizeFranchiseKey(item.candidate.title)
            if (seenFranchises.add(key)) {
                result.add(item.candidate.toSummary())
                if (result.size >= limit) break
            }
        }
        return result
    }

    private suspend fun fetchCandidates(source: AnimeDetail): List<AnimeCandidateTuple> {
        val clauses = ArrayList<String>()
        val args = ArrayList<Any>()

        source.genres.take(3).forEach { genre ->
            clauses.add("genresToken LIKE ?")
            args.add("%|$genre|%")
        }
        source.themes.take(3).forEach { theme ->
            clauses.add("themesToken LIKE ?")
            args.add("%|$theme|%")
        }
        source.studios.take(1).forEach { studio ->
            clauses.add("studiosToken LIKE ?")
            args.add("%|$studio|%")
        }

        if (clauses.isEmpty() && !source.type.isNullOrBlank()) {
            clauses.add("type = ?")
            args.add(source.type)
        }
        if (clauses.isEmpty()) return emptyList()

        val allowExplicit = source.genres.any { it.equals("Hentai", true) || it.equals("Erotica", true) }
        val explicitFilter = if (allowExplicit) {
            ""
        } else {
            " AND genresToken NOT LIKE '%|Hentai|%' AND genresToken NOT LIKE '%|Erotica|%'"
        }

        val sql = buildString {
            append(
                """
                SELECT animeId, title, englishTitle, japaneseTitle, synopsis, type, year, score, rank,
                       popularity, genresCsv, themesCsv, demographicsCsv, studiosCsv, coverUrl
                FROM anime
                WHERE animeId != ?
                """.trimIndent()
            )
            append(explicitFilter)
            append(" AND (")
            append(clauses.joinToString(" OR "))
            append(") ORDER BY CASE WHEN score IS NULL THEN 0 ELSE score END DESC, CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC LIMIT 180")
        }

        val fullArgs = ArrayList<Any>(args.size + 1)
        fullArgs.add(source.animeId)
        fullArgs.addAll(args)

        return animeDao.queryRecommendationCandidates(
            SimpleSQLiteQuery(sql, fullArgs.toTypedArray())
        )
    }

    fun invalidateCache() {
        cache.clear()
    }

    internal fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var intersection = 0
        val smaller = if (a.size <= b.size) a else b
        val larger = if (a.size <= b.size) b else a
        for (item in smaller) {
            if (item in larger) intersection++
        }
        val union = a.size + b.size - intersection
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    internal fun extractKeywords(synopsis: String?): Set<String> {
        if (synopsis.isNullOrBlank()) return emptySet()
        val cleaned = synopsis
            .replace("[Written by MAL Rewrite]", "", ignoreCase = true)
            .lowercase(Locale.ROOT)
        val tokens = cleaned.split(NON_WORD_REGEX)
        val result = HashSet<String>(24)
        for (token in tokens) {
            if (token.length >= 4 && token !in STOPWORDS) {
                result.add(token)
                if (result.size >= 28) break
            }
        }
        return result
    }

    internal fun normalizeFranchiseKey(title: String): String {
        val base = title
            .lowercase(Locale.ROOT)
            .substringBefore(":")
            .substringBefore(" - ")
            .replace(SEASON_SUFFIX_REGEX, "")
            .trim()
        val words = base.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        return words.take(min(3, words.size)).joinToString(" ")
    }

    private fun splitPipeList(raw: String): List<String> {
        return if (raw.isBlank()) emptyList() else raw.split("|").filter { it.isNotBlank() }
    }

    private fun AnimeCandidateTuple.toSummary(): AnimeSummary {
        return AnimeSummary(
            animeId = animeId,
            title = title,
            englishTitle = englishTitle,
            japaneseTitle = japaneseTitle,
            type = type,
            year = year,
            score = score,
            rank = rank,
            popularity = popularity,
            genres = splitPipeList(genresCsv),
            themes = splitPipeList(themesCsv),
            studios = splitPipeList(studiosCsv),
            coverUrl = coverUrl
        )
    }

    private data class ScoredCandidate(
        val candidate: AnimeCandidateTuple,
        val score: Double
    )

    companion object {
        private val NON_WORD_REGEX = Regex("[^a-z0-9]+")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SEASON_SUFFIX_REGEX = Regex("\\b(season\\s*\\d+|\\d+(st|nd|rd|th)\\s*season|part\\s*\\d+|movie\\s*\\d*|ova|specials?|ii|iii|iv)\\b")
        private val STOPWORDS = setOf(
            "about", "after", "against", "along", "also", "although", "another", "around",
            "because", "become", "becomes", "before", "begin", "begins", "being", "between",
            "both", "could", "despite", "during", "each", "even", "ever", "every", "finds",
            "first", "from", "have", "having", "herself", "himself", "however", "into",
            "just", "known", "life", "like", "lives", "make", "makes", "many", "more",
            "most", "much", "must", "neither", "never", "only", "other", "over", "same",
            "seems", "series", "since", "some", "soon", "story", "such", "take", "takes",
            "than", "that", "their", "them", "then", "there", "these", "they", "this",
            "those", "though", "through", "time", "under", "until", "upon", "very", "want",
            "wants", "were", "what", "when", "where", "which", "while", "whom", "whose",
            "will", "with", "within", "without", "world", "would", "years", "young", "source",
            "written", "rewrite"
        )
    }
}
