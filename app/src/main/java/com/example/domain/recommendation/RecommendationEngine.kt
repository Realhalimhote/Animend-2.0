package com.example.domain.recommendation

import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.data.local.dao.AnimeCandidateTuple
import com.example.data.local.dao.AnimeDao
import com.example.domain.model.AnimeDetail
import com.example.domain.model.AnimeSummary
import java.time.Clock
import java.util.Collections
import java.util.Locale
import kotlin.math.ln

open class RecommendationEngine(
    private val animeDao: AnimeDao,
    private val clock: Clock = Clock.systemUTC()
) {
    private val similarCache: MutableMap<SimilarCacheKey, List<AnimeSummary>> = Collections.synchronizedMap(
        object : LinkedHashMap<SimilarCacheKey, List<AnimeSummary>>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SimilarCacheKey, List<AnimeSummary>>?): Boolean {
                return size > 120
            }
        }
    )

    private val personalizedCache: MutableMap<PersonalizedCacheKey, List<AnimeSummary>> = Collections.synchronizedMap(
        object : LinkedHashMap<PersonalizedCacheKey, List<AnimeSummary>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PersonalizedCacheKey, List<AnimeSummary>>?): Boolean {
                return size > 24
            }
        }
    )

    private data class SimilarCacheKey(
        val animeId: Int,
        val includeExplicit: Boolean,
        val excludedIds: Set<Int>,
        val droppedIds: Set<Int>,
        val allowDroppedResurface: Boolean,
        val previouslySurfacedDroppedIds: List<Int>,
        val droppedRotationBucket: Long?
    )

    private data class PersonalizedCacheKey(
        val targetGenres: List<String>,
        val targetThemes: List<String>,
        val targetStudios: List<String>,
        val excludedIds: Set<Int>,
        val limit: Int,
        val includeExplicit: Boolean
    )

    open suspend fun getSimilarAnime(
        source: AnimeDetail,
        limit: Int = 14,
        includeExplicit: Boolean = false,
        excludedAnimeIds: Set<Int> = emptySet(),
        droppedAnimeIds: Set<Int> = emptySet(),
        resurfaceBucket: Long = currentResurfaceBucket(),
        previouslySurfacedDroppedIds: List<Int> = emptyList(),
        lastResurfacedWindow: Long? = null
    ): List<AnimeSummary> {
        if (limit <= 0) return emptyList()
        val normalizedExcluded = excludedAnimeIds.toSet()
        val normalizedDropped = droppedAnimeIds.filterNot { it in normalizedExcluded }.toSet()
        val normalizedHistory = previouslySurfacedDroppedIds.distinct()
        val allowDroppedResurface = normalizedDropped.isNotEmpty() &&
            (lastResurfacedWindow == null || resurfaceBucket > lastResurfacedWindow) &&
            shouldAllowDroppedResurface(source.animeId, resurfaceBucket)

        val cacheKey = SimilarCacheKey(
            animeId = source.animeId,
            includeExplicit = includeExplicit,
            excludedIds = normalizedExcluded,
            droppedIds = normalizedDropped,
            allowDroppedResurface = allowDroppedResurface,
            previouslySurfacedDroppedIds = if (allowDroppedResurface) normalizedHistory else emptyList(),
            droppedRotationBucket = if (allowDroppedResurface) resurfaceBucket else null
        )
        similarCache[cacheKey]?.let { cached ->
            if (cached.size >= limit) return cached.take(limit)
        }

        val candidates = fetchCandidates(
            source = source,
            includeExplicit = includeExplicit,
            excludedAnimeIds = normalizedExcluded,
            droppedAnimeIds = normalizedDropped,
            allowDroppedResurface = allowDroppedResurface
        )
        if (candidates.isEmpty()) return emptyList()

        val selected = scoreAndDiversifyCandidates(
            source = source,
            candidates = candidates,
            limit = limit,
            excludedAnimeIds = normalizedExcluded,
            droppedAnimeIds = normalizedDropped,
            allowDroppedResurface = allowDroppedResurface,
            previouslySurfacedDroppedIds = normalizedHistory,
            resurfaceBucket = resurfaceBucket
        )
        similarCache[cacheKey] = selected
        return selected
    }

    internal fun currentResurfaceBucket(nowMs: Long = clock.millis()): Long =
        nowMs / DROPPED_RESURFACE_WINDOW_MS

    internal fun shouldAllowDroppedResurface(
        sourceAnimeId: Int,
        resurfaceBucket: Long
    ): Boolean {
        val mixed = (sourceAnimeId.toLong() * 2654435761L) xor
            (resurfaceBucket * 2246822519L) xor
            ((sourceAnimeId.toLong() shl 17) + resurfaceBucket)
        val scrambled = mixed xor (mixed ushr 29)
        return Math.floorMod(scrambled, DROPPED_RESURFACE_PERIOD) == 0L
    }

    internal fun scoreAndDiversifyCandidates(
        source: AnimeDetail,
        candidates: List<AnimeCandidateTuple>,
        limit: Int = 14,
        excludedAnimeIds: Set<Int> = emptySet(),
        droppedAnimeIds: Set<Int> = emptySet(),
        allowDroppedResurface: Boolean = false,
        previouslySurfacedDroppedIds: List<Int> = emptyList(),
        resurfaceBucket: Long = 0L
    ): List<AnimeSummary> {
        if (limit <= 0) return emptyList()

        val sourceGenres = filterNarrativeGenres(source.genres)
        val sourceThemes = source.themes.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceDemos = source.demographics.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceStudios = source.studios.map { it.lowercase(Locale.ROOT) }.toSet()
        val sourceType = source.type?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val sourceKeywords = extractKeywords(source.synopsis)
        val sourceFranchiseKeys = extractFranchiseKeys(source.title, source.englishTitle)

        // Dynamic active weight sum: missing metadata on source never collapses weights to zero.
        val hasGenres = sourceGenres.isNotEmpty()
        val hasThemes = sourceThemes.isNotEmpty()
        val hasSynopsis = sourceKeywords.isNotEmpty()
        val hasStudios = sourceStudios.isNotEmpty()
        val hasDemos = sourceDemos.isNotEmpty()
        val hasType = sourceType != null

        val activeWeightSum = (
            (if (hasGenres) WEIGHT_GENRE else 0.0) +
                (if (hasThemes) WEIGHT_THEME else 0.0) +
                (if (hasSynopsis) WEIGHT_SYNOPSIS else 0.0) +
                (if (hasStudios) WEIGHT_STUDIO else 0.0) +
                (if (hasDemos) WEIGHT_DEMOGRAPHIC else 0.0) +
                (if (hasType) WEIGHT_TYPE else 0.0) +
                WEIGHT_QUALITY
            ).coerceAtLeast(0.01)

        val scored = candidates.asSequence()
            .filter { candidate ->
                candidate.animeId != source.animeId &&
                    candidate.animeId !in excludedAnimeIds &&
                    (allowDroppedResurface || candidate.animeId !in droppedAnimeIds)
            }
            .distinctBy { it.animeId }
            .map { candidate ->
                val cGenresRaw = splitPipeList(candidate.genresCsv)
                val cThemesRaw = splitPipeList(candidate.themesCsv)
                val cStudiosRaw = splitPipeList(candidate.studiosCsv)

                val cGenres = filterNarrativeGenres(cGenresRaw)
                val cThemes = cThemesRaw.map { it.lowercase(Locale.ROOT) }.toSet()
                val cDemos = splitPipeList(candidate.demographicsCsv).map { it.lowercase(Locale.ROOT) }.toSet()
                val cStudios = cStudiosRaw.map { it.lowercase(Locale.ROOT) }.toSet()

                val genreScore = if (hasGenres) jaccard(sourceGenres, cGenres) else 0.0
                val themeScore = if (hasThemes) jaccard(sourceThemes, cThemes) else 0.0
                val demoScore = if (hasDemos) jaccard(sourceDemos, cDemos) else 0.0
                val studioMatch = if (hasStudios && sourceStudios.any { it in cStudios }) 1.0 else 0.0
                val typeMatch = if (hasType && candidate.type?.trim()?.lowercase(Locale.ROOT) == sourceType) 1.0 else 0.0

                val synopsisScore = if (hasSynopsis && !candidate.synopsis.isNullOrBlank()) {
                    jaccard(sourceKeywords, extractKeywords(candidate.synopsis))
                } else {
                    0.0
                }

                val qualityBoost = popularityBoost(candidate.popularity)

                val weightedSignals = (if (hasGenres) genreScore * WEIGHT_GENRE else 0.0) +
                    (if (hasThemes) themeScore * WEIGHT_THEME else 0.0) +
                    (if (hasSynopsis) synopsisScore * WEIGHT_SYNOPSIS else 0.0) +
                    (if (hasStudios) studioMatch * WEIGHT_STUDIO else 0.0) +
                    (if (hasDemos) demoScore * WEIGHT_DEMOGRAPHIC else 0.0) +
                    (if (hasType) typeMatch * WEIGHT_TYPE else 0.0) +
                    (qualityBoost * WEIGHT_QUALITY)

                val normalizedBaseScore = weightedSignals / activeWeightSum

                val matchedGenres = if (hasGenres) {
                    cGenresRaw.filter { it.lowercase(Locale.ROOT) in sourceGenres && !isNonNarrativeGenre(it) }
                } else {
                    emptyList()
                }
                val matchedThemes = if (hasThemes) {
                    cThemesRaw.filter { it.lowercase(Locale.ROOT) in sourceThemes }
                } else {
                    emptyList()
                }
                val matchedStudios = if (hasStudios) {
                    cStudiosRaw.filter { it.lowercase(Locale.ROOT) in sourceStudios }
                } else {
                    emptyList()
                }

                // Reward true multi-signal overlap above broad single-tag matches.
                val multiSignalBonus =
                    (if (matchedGenres.size >= 2) 0.04 else 0.0) +
                        (if (matchedGenres.isNotEmpty() && matchedThemes.isNotEmpty()) 0.04 else 0.0) +
                        (if (matchedStudios.isNotEmpty() && (matchedGenres.isNotEmpty() || matchedThemes.isNotEmpty())) 0.03 else 0.0)

                val cFranchiseKeys = extractFranchiseKeys(candidate.title, candidate.englishTitle)
                val isSameFranchise = sharesFranchise(sourceFranchiseKeys, cFranchiseKeys)
                val franchisePenalty = if (isSameFranchise) SAME_FRANCHISE_PENALTY else 0.0

                val totalScore = normalizedBaseScore + multiSignalBonus - franchisePenalty

                val reason = buildSimilarityReason(
                    isSameFranchise = isSameFranchise,
                    matchedGenres = matchedGenres,
                    matchedThemes = matchedThemes,
                    matchedStudios = matchedStudios,
                    synopsisScore = synopsisScore,
                    typeMatch = typeMatch > 0.0,
                    candidateType = candidate.type
                )

                ScoredCandidate(
                    candidate = candidate,
                    score = totalScore,
                    normalizedBaseScore = normalizedBaseScore,
                    isSameFranchise = isSameFranchise,
                    isDropped = candidate.animeId in droppedAnimeIds,
                    franchiseKeys = cFranchiseKeys,
                    reason = reason
                )
            }
            .sortedByDescending { it.score }
            .toList()

        // Diversity pass: at most 1 entry per franchise in primary slots.
        // Backfill from deferred only if fewer than `limit` distinct franchises exist.
        // Dropped entries never participate in backfill and at most 1 strong match can resurface.
        val targetDroppedId = if (allowDroppedResurface) {
            selectResurfaceDroppedCandidateId(
                sourceAnimeId = source.animeId,
                resurfaceBucket = resurfaceBucket,
                scored = scored,
                limit = limit,
                previouslySurfacedDroppedIds = previouslySurfacedDroppedIds
            )
        } else {
            null
        }

        val selected = ArrayList<AnimeSummary>(limit)
        val selectedFranchises = ArrayList<Set<String>>(limit)
        val deferred = ArrayList<ScoredCandidate>()
        var droppedResurfaced = false

        for (item in scored) {
            if (item.isDropped) {
                if (targetDroppedId == null ||
                    droppedResurfaced ||
                    item.candidate.animeId != targetDroppedId
                ) {
                    continue
                }
            }
            val alreadySeen = selectedFranchises.any { existing ->
                sharesFranchise(existing, item.franchiseKeys)
            }
            if (!alreadySeen) {
                val reason = if (item.isDropped) {
                    formatDroppedResurfaceReason(item.reason)
                } else {
                    item.reason
                }
                selected.add(item.candidate.toSummary(matchReason = reason))
                selectedFranchises.add(item.franchiseKeys)
                if (item.isDropped) {
                    droppedResurfaced = true
                }
                if (selected.size >= limit) break
            } else if (!item.isDropped) {
                deferred.add(item)
            }
        }

        if (selected.size < limit) {
            for (item in deferred) {
                if (selected.size >= limit) break
                selected.add(item.candidate.toSummary(matchReason = item.reason))
            }
        }

        return selected
    }

    private fun selectResurfaceDroppedCandidateId(
        sourceAnimeId: Int,
        resurfaceBucket: Long,
        scored: List<ScoredCandidate>,
        limit: Int,
        previouslySurfacedDroppedIds: List<Int>
    ): Int? {
        val eligibleDropped = scored.filter { item ->
            item.isDropped &&
                !item.isSameFranchise &&
                item.normalizedBaseScore >= DROPPED_RESURFACE_MIN_AFFINITY
        }
        if (eligibleDropped.isEmpty()) return null

        val historyIndexById = previouslySurfacedDroppedIds.withIndex()
            .associate { it.value to it.index }
        val freshCandidates = eligibleDropped.filter { it.candidate.animeId !in historyIndexById }
        val historicalCandidates = eligibleDropped.filter { it.candidate.animeId in historyIndexById }

        val orderedFresh = if (freshCandidates.size > 1) {
            val topScore = freshCandidates.first().score
            val topTied = freshCandidates.filter { topScore - it.score <= DROPPED_SCORE_TIE_EPSILON }
            if (topTied.size > 1) {
                val startOffset = Math.floorMod(
                    sourceAnimeId.toLong() + resurfaceBucket * 31L,
                    topTied.size.toLong()
                ).toInt()
                val rotatedTop = (0 until topTied.size).map { idx ->
                    topTied[(startOffset + idx) % topTied.size]
                }
                rotatedTop + freshCandidates.drop(topTied.size)
            } else {
                freshCandidates
            }
        } else {
            freshCandidates
        }

        val mostRecentId = previouslySurfacedDroppedIds.lastOrNull()
        val orderedHistorical = if (historicalCandidates.size > 1 && mostRecentId != null) {
            val withoutMostRecent = historicalCandidates
                .filter { it.candidate.animeId != mostRecentId }
                .sortedWith(
                    compareBy<ScoredCandidate> { historyIndexById[it.candidate.animeId] ?: Int.MAX_VALUE }
                        .thenByDescending { it.score }
                )
            val mostRecentEntry = historicalCandidates.filter { it.candidate.animeId == mostRecentId }
            withoutMostRecent + mostRecentEntry
        } else {
            historicalCandidates
        }

        val preferredOrder = orderedFresh + orderedHistorical
        for (candidate in preferredOrder) {
            val nonDroppedFranchisesAbove = ArrayList<Set<String>>()
            var blockedByFranchise = false
            for (higher in scored) {
                if (higher.candidate.animeId == candidate.candidate.animeId) break
                if (higher.isDropped) continue
                if (sharesFranchise(higher.franchiseKeys, candidate.franchiseKeys)) {
                    blockedByFranchise = true
                    break
                }
                if (nonDroppedFranchisesAbove.none { sharesFranchise(it, higher.franchiseKeys) }) {
                    nonDroppedFranchisesAbove.add(higher.franchiseKeys)
                }
            }
            if (!blockedByFranchise && nonDroppedFranchisesAbove.size < limit) {
                return candidate.candidate.animeId
            }
        }
        return null
    }

    suspend fun getPersonalizedRecommendations(
        preferredGenres: List<String>,
        preferredThemes: List<String>,
        positiveSeedAnime: List<AnimeSummary>,
        excludedAnimeIds: Set<Int>,
        limit: Int = 18,
        includeExplicit: Boolean = false,
        positiveSeedRatings: Map<Int, Int> = emptyMap()
    ): List<AnimeSummary> {
        if (limit <= 0) return emptyList()

        val genreWeights = HashMap<String, Int>()
        preferredGenres.forEach { g ->
            if (!isNonNarrativeGenre(g) && (includeExplicit || !isExplicitGenre(g))) {
                genreWeights[g] = (genreWeights[g] ?: 0) + 2
            }
        }
        val themeWeights = HashMap<String, Int>()
        preferredThemes.forEach { t ->
            themeWeights[t] = (themeWeights[t] ?: 0) + 2
        }
        val studioWeights = HashMap<String, Int>()

        for (seed in positiveSeedAnime) {
            val weight = userRatingWeight(positiveSeedRatings[seed.animeId])
            seed.genres.forEach { g ->
                if (!isNonNarrativeGenre(g) && (includeExplicit || !isExplicitGenre(g))) {
                    genreWeights[g] = (genreWeights[g] ?: 0) + weight
                }
            }
            seed.themes.forEach { t ->
                themeWeights[t] = (themeWeights[t] ?: 0) + weight
            }
            seed.studios.forEach { s ->
                studioWeights[s] = (studioWeights[s] ?: 0) + weight
            }
        }

        val targetGenres = genreWeights.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
            .map { it.key }

        val targetThemes = themeWeights.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(4)
            .map { it.key }

        val targetStudios = studioWeights.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(4)
            .map { it.key }

        if (targetGenres.isEmpty() && targetThemes.isEmpty() && targetStudios.isEmpty()) {
            return emptyList()
        }

        val cacheKey = PersonalizedCacheKey(
            targetGenres = targetGenres,
            targetThemes = targetThemes,
            targetStudios = targetStudios,
            excludedIds = excludedAnimeIds,
            limit = limit,
            includeExplicit = includeExplicit
        )
        personalizedCache[cacheKey]?.let { return it }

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
        for (s in targetStudios) {
            clauses.add("studiosToken LIKE ?")
            args.add("%|$s|%")
        }

        val explicitClause = if (includeExplicit) {
            ""
        } else {
            "\n                  AND (rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))" +
                "\n                  AND LOWER(genresToken) NOT LIKE '%|hentai|%'" +
                "\n                  AND LOWER(genresToken) NOT LIKE '%|erotica|%'"
        }

        val sql = buildString {
            append(
                """
                SELECT animeId, title, englishTitle, japaneseTitle, synopsis, type, year, score, rank,
                       popularity, genresCsv, themesCsv, demographicsCsv, studiosCsv, coverUrl
                FROM anime
                WHERE isActive = 1$explicitClause
                  AND (
                """.trimIndent()
            )
            append(clauses.joinToString(" OR "))
            append(") ORDER BY CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC LIMIT 160")
        }

        val candidates = animeDao.queryRecommendationCandidates(
            SimpleSQLiteQuery(sql, args.toTypedArray())
        )

        val genreSet = targetGenres.map { it.lowercase(Locale.ROOT) }.toSet()
        val themeSet = targetThemes.map { it.lowercase(Locale.ROOT) }.toSet()
        val studioSet = targetStudios.map { it.lowercase(Locale.ROOT) }.toSet()
        val genreWeightByLower = targetGenres.associate { it.lowercase(Locale.ROOT) to (genreWeights[it] ?: 1).toDouble() }
        val themeWeightByLower = targetThemes.associate { it.lowercase(Locale.ROOT) to (themeWeights[it] ?: 1).toDouble() }
        val studioWeightByLower = targetStudios.associate { it.lowercase(Locale.ROOT) to (studioWeights[it] ?: 1).toDouble() }
        val totalGenreWeight = genreWeightByLower.values.sum().coerceAtLeast(1.0)
        val totalThemeWeight = themeWeightByLower.values.sum().coerceAtLeast(1.0)
        val totalStudioWeight = studioWeightByLower.values.sum().coerceAtLeast(1.0)
        val hasGenres = genreSet.isNotEmpty()
        val hasThemes = themeSet.isNotEmpty()
        val hasStudios = studioSet.isNotEmpty()
        val activeWeightSum = (
            (if (hasGenres) 0.45 else 0.0) +
                (if (hasThemes) 0.25 else 0.0) +
                (if (hasStudios) 0.15 else 0.0) +
                0.15
            ).coerceAtLeast(0.01)

        val scored = candidates.asSequence()
            .filter { it.animeId !in excludedAnimeIds }
            .mapNotNull { candidate ->
                val cGenresRaw = splitPipeList(candidate.genresCsv)
                val cThemesRaw = splitPipeList(candidate.themesCsv)
                val cStudiosRaw = splitPipeList(candidate.studiosCsv)
                val cGenres = filterNarrativeGenres(cGenresRaw)
                val cThemes = cThemesRaw.map { it.lowercase(Locale.ROOT) }.toSet()
                val cStudios = cStudiosRaw.map { it.lowercase(Locale.ROOT) }.toSet()

                val genreMatchedWeight = if (hasGenres) {
                    cGenres.sumOf { genreWeightByLower[it] ?: 0.0 }
                } else {
                    0.0
                }
                val themeMatchedWeight = if (hasThemes) {
                    cThemes.sumOf { themeWeightByLower[it] ?: 0.0 }
                } else {
                    0.0
                }
                val studioMatchedWeight = if (hasStudios) {
                    cStudios.sumOf { studioWeightByLower[it] ?: 0.0 }
                } else {
                    0.0
                }

                // Do not let a shared studio pull in an entry with completely unrelated genres.
                // Studio-only matches remain eligible when the candidate (or user profile) has no genres.
                if (hasGenres && cGenres.isNotEmpty() && genreMatchedWeight == 0.0 && themeMatchedWeight == 0.0) {
                    return@mapNotNull null
                }

                val genreHits = if (hasGenres) genreMatchedWeight / totalGenreWeight else 0.0
                val themeHits = if (hasThemes) themeMatchedWeight / totalThemeWeight else 0.0
                val studioHits = if (hasStudios) studioMatchedWeight / totalStudioWeight else 0.0
                val popScore = popularityBoost(candidate.popularity)
                val rankScore = (
                    (if (hasGenres) genreHits * 0.45 else 0.0) +
                        (if (hasThemes) themeHits * 0.25 else 0.0) +
                        (if (hasStudios) studioHits * 0.15 else 0.0) +
                        (popScore * 0.15)
                    ) / activeWeightSum

                val matchedGenres = cGenresRaw.filter { it.lowercase(Locale.ROOT) in genreSet }
                val matchedThemes = cThemesRaw.filter { it.lowercase(Locale.ROOT) in themeSet }
                val matchedStudios = cStudiosRaw.filter { it.lowercase(Locale.ROOT) in studioSet }
                val reason = buildPersonalizedReason(matchedGenres, matchedThemes, matchedStudios)

                ScoredCandidate(
                    candidate = candidate,
                    score = rankScore,
                    normalizedBaseScore = rankScore,
                    isSameFranchise = false,
                    isDropped = false,
                    franchiseKeys = extractFranchiseKeys(candidate.title, candidate.englishTitle),
                    reason = reason
                )
            }
            .sortedByDescending { it.score }
            .toList()

        val selectedFranchises = ArrayList<Set<String>>(limit)
        val result = ArrayList<AnimeSummary>(limit)
        for (item in scored) {
            val alreadySeen = selectedFranchises.any { existing ->
                sharesFranchise(existing, item.franchiseKeys)
            }
            if (!alreadySeen) {
                result.add(item.candidate.toSummary(matchReason = item.reason))
                selectedFranchises.add(item.franchiseKeys)
                if (result.size >= limit) break
            }
        }
        personalizedCache[cacheKey] = result
        return result
    }

    private suspend fun fetchCandidates(
        source: AnimeDetail,
        includeExplicit: Boolean,
        excludedAnimeIds: Set<Int> = emptySet(),
        droppedAnimeIds: Set<Int> = emptySet(),
        allowDroppedResurface: Boolean = false
    ): List<AnimeCandidateTuple> {
        val clauses = ArrayList<String>()
        val clauseArgs = ArrayList<Any>()
        val scoreTerms = ArrayList<String>()
        val scoreArgs = ArrayList<Any>()

        val narrativeGenres = source.genres.filterNot { isNonNarrativeGenre(it) }
        val queryGenres = if (narrativeGenres.isNotEmpty()) narrativeGenres else source.genres

        queryGenres.take(3).forEach { genre ->
            clauses.add("genresToken LIKE ?")
            val pattern = "%|$genre|%"
            clauseArgs.add(pattern)
            scoreTerms.add("(CASE WHEN genresToken LIKE ? THEN 2 ELSE 0 END)")
            scoreArgs.add(pattern)
        }
        source.themes.take(3).forEach { theme ->
            clauses.add("themesToken LIKE ?")
            val pattern = "%|$theme|%"
            clauseArgs.add(pattern)
            scoreTerms.add("(CASE WHEN themesToken LIKE ? THEN 2 ELSE 0 END)")
            scoreArgs.add(pattern)
        }
        source.studios.take(1).forEach { studio ->
            clauses.add("studiosToken LIKE ?")
            val pattern = "%|$studio|%"
            clauseArgs.add(pattern)
            scoreTerms.add("(CASE WHEN studiosToken LIKE ? THEN 1 ELSE 0 END)")
            scoreArgs.add(pattern)
        }

        if (clauses.isEmpty() && !source.type.isNullOrBlank()) {
            clauses.add("type = ?")
            clauseArgs.add(source.type)
        }

        val explicitFilter = if (includeExplicit) {
            ""
        } else {
            " AND (rating IS NULL OR (LOWER(TRIM(rating)) != 'rx - hentai' AND LOWER(TRIM(rating)) != 'rx' AND LOWER(TRIM(rating)) NOT LIKE 'rx - %'))" +
                " AND LOWER(genresToken) NOT LIKE '%|hentai|%'" +
                " AND LOWER(genresToken) NOT LIKE '%|erotica|%'"
        }

        val sqlExcludedIds = (if (allowDroppedResurface) {
            excludedAnimeIds
        } else {
            excludedAnimeIds + droppedAnimeIds
        }).filter { it != source.animeId }
            .take(MAX_SQL_EXCLUDED_IDS)

        val excludedClause = if (sqlExcludedIds.isNotEmpty()) {
            val placeholders = List(sqlExcludedIds.size) { "?" }.joinToString(",")
            " AND animeId NOT IN ($placeholders)"
        } else {
            ""
        }

        val matchScoreSql = if (scoreTerms.isNotEmpty()) {
            scoreTerms.joinToString(" + ")
        } else {
            "0"
        }

        val hasTagClauses = clauses.isNotEmpty()
        val whereBody = buildString {
            append("WHERE animeId != ? AND isActive = 1")
            append(excludedClause)
            append(explicitFilter)
            if (hasTagClauses) {
                append(" AND (")
                append(clauses.joinToString(" OR "))
                append(")")
            }
        }

        // Bucket 1: Multi-signal + popularity-ordered candidates so close multi-tag matches aren't crowded out
        val multiSignalSql = buildString {
            append(
                """
                SELECT animeId, title, englishTitle, japaneseTitle, synopsis, type, year, score, rank,
                       popularity, genresCsv, themesCsv, demographicsCsv, studiosCsv, coverUrl
                FROM anime
                """.trimIndent()
            )
            append(" ")
            append(whereBody)
            append(" ORDER BY (")
            append(matchScoreSql)
            append(") DESC, CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC LIMIT 140")
        }
        val multiArgs = ArrayList<Any>(1 + sqlExcludedIds.size + clauseArgs.size + scoreArgs.size).apply {
            add(source.animeId)
            addAll(sqlExcludedIds)
            addAll(clauseArgs)
            addAll(scoreArgs)
        }
        val multiBucket = animeDao.queryRecommendationCandidates(
            SimpleSQLiteQuery(multiSignalSql, multiArgs.toTypedArray())
        )

        // Bucket 2: Popularity-balanced candidates with matching signals (avoid missing iconic series)
        val popularitySql = buildString {
            append(
                """
                SELECT animeId, title, englishTitle, japaneseTitle, synopsis, type, year, score, rank,
                       popularity, genresCsv, themesCsv, demographicsCsv, studiosCsv, coverUrl
                FROM anime
                """.trimIndent()
            )
            append(" ")
            append(whereBody)
            append(" ORDER BY (")
            append(matchScoreSql)
            append(") DESC, CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC LIMIT 60")
        }
        val popBucket = animeDao.queryRecommendationCandidates(
            SimpleSQLiteQuery(popularitySql, multiArgs.toTypedArray())
        )

        if (popBucket.isEmpty()) return multiBucket
        val merged = LinkedHashMap<Int, AnimeCandidateTuple>(multiBucket.size + popBucket.size)
        multiBucket.forEach { merged.putIfAbsent(it.animeId, it) }
        popBucket.forEach { merged.putIfAbsent(it.animeId, it) }
        return merged.values.toList()
    }

    fun invalidateCache() {
        similarCache.clear()
        personalizedCache.clear()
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

    internal fun isGeneratedSynopsis(synopsis: String?): Boolean {
        val text = synopsis?.trim() ?: return false
        if (text.isEmpty() || '\n' in text) return false
        return GENERATED_SYNOPSIS_REGEX.matches(text)
    }

    internal fun popularityBoost(popularity: Int?): Double {
        if (popularity == null || popularity <= 0) return 0.35
        return (1.0 / (1.0 + ln(popularity.toDouble() + 1.0) / 3.0)).coerceIn(0.0, 1.0)
    }

    private fun userRatingWeight(userRating: Int?): Int = when {
        userRating == null -> 1
        userRating >= 10 -> 4
        userRating >= 9 -> 3
        userRating >= 8 -> 2
        else -> 1
    }

    internal fun extractKeywords(synopsis: String?): Set<String> {
        if (synopsis.isNullOrBlank() || isGeneratedSynopsis(synopsis)) return emptySet()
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
        val rawLower = title.trim().lowercase(Locale.ROOT)
            .replace("×", " x ")
        val withoutParens = PAREN_BRACKET_REGEX.replace(rawLower, " ")
        val afterColon = truncateAtSubtitleDelimiter(withoutParens, ":")
        val afterDash = afterColon
            .substringBefore(" - ")
            .substringBefore(" — ")
        val afterDotArc = truncateAtDotArc(afterDash)
        val withoutDecorators = FRANCHISE_DECORATOR_REGEX.replace(afterDotArc, " ")
        val withoutSuffixes = SEASON_SUFFIX_REGEX.replace(withoutDecorators, " ")
        val cleanedWords = withoutSuffixes
            .replace(NON_WORD_REGEX, " ")
            .trim()
            .split(WHITESPACE_REGEX)
            .filter { it.isNotBlank() }

        val finalWords = if (cleanedWords.isEmpty()) {
            withoutDecorators.replace(NON_WORD_REGEX, " ").trim()
                .split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        } else {
            cleanedWords
        }
        return finalWords.take(4).joinToString(" ")
    }

    private fun truncateAtSubtitleDelimiter(text: String, delimiter: String): String {
        val idx = text.indexOf(delimiter)
        if (idx < 0) return text
        val prefix = text.substring(0, idx).trim()
        // Avoid truncating short stylised prefixes such as "Re:Zero" vs "Re:CREATORS".
        return if (prefix.length >= 3) prefix else text
    }

    private fun truncateAtDotArc(text: String): String {
        val idx = text.indexOf(". ")
        if (idx < 0) return text
        val prefix = text.substring(0, idx).trim()
        val lastWord = prefix.substringAfterLast(' ').trim()
        // Avoid truncating honorifics like "Dr. Stone" or "Mr. Tonegawa" while still collapsing "Gintama. Porori-hen".
        return if (lastWord.length >= 5) prefix else text
    }

    internal fun extractFranchiseKeys(title: String, englishTitle: String? = null): Set<String> {
        val keys = LinkedHashSet<String>(2)
        normalizeFranchiseKey(title).takeIf { it.isNotEmpty() }?.let { keys.add(it) }
        if (!englishTitle.isNullOrBlank()) {
            normalizeFranchiseKey(englishTitle).takeIf { it.isNotEmpty() }?.let { keys.add(it) }
        }
        return keys
    }

    internal fun sharesFranchise(keysA: Set<String>, keysB: Set<String>): Boolean {
        if (keysA.isEmpty() || keysB.isEmpty()) return false
        for (a in keysA) {
            for (b in keysB) {
                if (a == b) return true
                // Allow multi-word root containment (e.g. "one piece" -> "one piece adventures")
                // without merging unrelated single-word series like "dragon ball" and "dragon crisis".
                if (isMultiWordRootMatch(a, b) || isMultiWordRootMatch(b, a)) {
                    return true
                }
            }
        }
        return false
    }

    private fun isMultiWordRootMatch(shorter: String, longer: String): Boolean {
        if (longer.length <= shorter.length) return false
        val wordCount = shorter.count { it == ' ' } + 1
        if (wordCount < 2 || shorter.length < 7) return false
        return longer.startsWith("$shorter ")
    }

    private fun filterNarrativeGenres(genres: List<String>): Set<String> {
        return genres
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isNonNarrativeGenre(it) }
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
    }

    private fun isNonNarrativeGenre(genre: String): Boolean {
        return genre.trim().lowercase(Locale.ROOT) in NON_NARRATIVE_GENRES
    }

    private fun isExplicitGenre(genre: String): Boolean {
        val lowered = genre.trim().lowercase(Locale.ROOT)
        return lowered == "hentai" || lowered == "erotica"
    }

    private fun buildSimilarityReason(
        isSameFranchise: Boolean,
        matchedGenres: List<String>,
        matchedThemes: List<String>,
        matchedStudios: List<String>,
        synopsisScore: Double,
        typeMatch: Boolean,
        candidateType: String?
    ): String? {
        if (isSameFranchise) return "Related in franchise"
        return when {
            matchedGenres.isNotEmpty() && matchedThemes.isNotEmpty() ->
                "Similar genre and themes"
            matchedGenres.size >= 2 && matchedStudios.isNotEmpty() ->
                "Similar genres · ${matchedStudios.first()}"
            matchedGenres.size >= 2 ->
                "Similar genres"
            matchedThemes.isNotEmpty() && matchedStudios.isNotEmpty() ->
                "Shared themes · ${matchedStudios.first()}"
            matchedThemes.size >= 2 ->
                "Shared themes"
            matchedStudios.isNotEmpty() && matchedGenres.isNotEmpty() ->
                "${matchedGenres.first()} · ${matchedStudios.first()}"
            matchedStudios.isNotEmpty() ->
                "Same studio"
            synopsisScore >= 0.04 ->
                "Similar storyline"
            matchedThemes.isNotEmpty() ->
                "Shared theme: ${matchedThemes.first()}"
            matchedGenres.isNotEmpty() ->
                "Similar genre: ${matchedGenres.first()}"
            typeMatch && !candidateType.isNullOrBlank() ->
                "Similar $candidateType pick"
            else -> null
        }
    }

    private fun buildPersonalizedReason(
        matchedGenres: List<String>,
        matchedThemes: List<String>,
        matchedStudios: List<String> = emptyList()
    ): String? {
        return when {
            matchedGenres.isNotEmpty() && matchedThemes.isNotEmpty() ->
                "${matchedGenres.first()} · ${matchedThemes.first()}"
            matchedGenres.isNotEmpty() && matchedStudios.isNotEmpty() ->
                "${matchedGenres.first()} · ${matchedStudios.first()}"
            matchedGenres.size >= 2 ->
                "${matchedGenres[0]} · ${matchedGenres[1]}"
            matchedGenres.isNotEmpty() ->
                "Matches ${matchedGenres.first()}"
            matchedThemes.isNotEmpty() && matchedStudios.isNotEmpty() ->
                "${matchedThemes.first()} · ${matchedStudios.first()}"
            matchedThemes.isNotEmpty() ->
                "Shared theme: ${matchedThemes.first()}"
            matchedStudios.isNotEmpty() ->
                "From ${matchedStudios.first()}"
            else -> null
        }
    }

    private fun splitPipeList(raw: String): List<String> {
        return if (raw.isBlank()) emptyList() else raw.split("|").filter { it.isNotBlank() }
    }

    private fun AnimeCandidateTuple.toSummary(matchReason: String? = null): AnimeSummary {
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
            coverUrl = coverUrl,
            matchReason = matchReason
        )
    }

    private fun formatDroppedResurfaceReason(baseReason: String?): String {
        return if (!baseReason.isNullOrBlank()) {
            "Revisit · $baseReason"
        } else {
            "Worth another look"
        }
    }

    private data class ScoredCandidate(
        val candidate: AnimeCandidateTuple,
        val score: Double,
        val normalizedBaseScore: Double,
        val isSameFranchise: Boolean,
        val isDropped: Boolean,
        val franchiseKeys: Set<String>,
        val reason: String?
    )

    companion object {
        private const val WEIGHT_GENRE = 0.43
        private const val WEIGHT_THEME = 0.30
        private const val WEIGHT_SYNOPSIS = 0.13
        private const val WEIGHT_STUDIO = 0.05
        private const val WEIGHT_DEMOGRAPHIC = 0.04
        private const val WEIGHT_TYPE = 0.03
        private const val WEIGHT_QUALITY = 0.04
        private const val SAME_FRANCHISE_PENALTY = 0.20
        private const val MAX_SQL_EXCLUDED_IDS = 800
        internal const val DROPPED_RESURFACE_WINDOW_MS = 6L * 60L * 60L * 1000L
        private const val DROPPED_RESURFACE_PERIOD = 4L
        internal const val DROPPED_RESURFACE_MIN_AFFINITY = 0.42
        private const val DROPPED_SCORE_TIE_EPSILON = 1e-6

        private val NON_NARRATIVE_GENRES = setOf("award winning")
        private val GENERATED_SYNOPSIS_REGEX = Regex(
            """^(?:A|An)\s+(?:\d{4}\s+)?(?:[a-z][a-z\s-]{0,40}\s+)?(?:TV anime|anime film|OVA|ONA|TV special|anime)(?:\s+from\s+.+?)?(?:,\s*\d+\s+episodes?|,\s*\d+\s*(?:hr\s+\d+\s*min|hr|min))?\.$"""
        )
        private val NON_WORD_REGEX = Regex("[^a-z0-9]+")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val PAREN_BRACKET_REGEX = Regex("\\([^)]*\\)|\\[[^\\]]*\\]")
        private val FRANCHISE_DECORATOR_REGEX = Regex("['’`°★☆•!?]")
        private val SEASON_SUFFIX_REGEX = Regex(
            "\\b(" +
                "(the\\s+)?final\\s+season|" +
                "season\\s*\\d+|" +
                "\\d+(st|nd|rd|th)\\s*season|" +
                "part\\s*\\d+|" +
                "cour\\s*\\d+|" +
                "on\\s+theater(?:\\s+\\d*d)?|" +
                "the\\s+movie|" +
                "movie\\s*\\d*|" +
                "film\\s*\\d*|" +
                "ova|oad|ona|specials?|recap|chronicle|picture\\s+drama|" +
                "gaiden|fan\\s+letter|pilot|" +
                "kanketsu[- ]hen|porori[- ]hen|enchousen|" +
                "[a-z]+[- ]hen|" +
                "ii|iii|iv|v|" +
                "\\d+" +
                ")\\b"
        )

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
