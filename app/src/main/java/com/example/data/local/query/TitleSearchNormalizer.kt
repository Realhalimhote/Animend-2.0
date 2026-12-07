package com.example.data.local.query

import java.util.Locale

object TitleSearchNormalizer {

    private val DECORATOR_CHARS_REGEX = Regex("['’`°★☆•・]")
    private val MULTIPLICATION_REGEX = Regex("[×✕✖]")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val COMPOUND_EXPANSIONS: List<Pair<String, String>> = listOf(
        "fullmetal" to "full metal",
        "rezero" to "re zero",
        "konosuba" to "kono suba",
        "onepunch" to "one punch",
        "bluelock" to "blue lock",
        "oshinoko" to "oshi no ko"
    )

    /**
     * Curated anime abbreviation / synonym lookup keyed by normalized query string.
     * Targets are matched against any catalog record (including future incremental updates).
     */
    private val ALIASES: Map<String, List<String>> = mapOf(
        "aot" to listOf("Attack on Titan", "Shingeki no Kyojin"),
        "snk" to listOf("Shingeki no Kyojin", "Attack on Titan"),
        "hxh" to listOf("Hunter x Hunter"),
        "fmab" to listOf("Fullmetal Alchemist: Brotherhood"),
        "fma" to listOf("Fullmetal Alchemist"),
        "jjk" to listOf("Jujutsu Kaisen"),
        "mha" to listOf("My Hero Academia", "Boku no Hero Academia"),
        "bnha" to listOf("Boku no Hero Academia", "My Hero Academia"),
        "sao" to listOf("Sword Art Online"),
        "re zero" to listOf("Re:Zero", "Re:Zero kara Hajimeru Isekai Seikatsu"),
        "rezero" to listOf("Re:Zero", "Re:Zero kara Hajimeru Isekai Seikatsu"),
        "opm" to listOf("One Punch Man", "One-Punch Man"),
        "kny" to listOf("Kimetsu no Yaiba", "Demon Slayer"),
        "csm" to listOf("Chainsaw Man"),
        "dbz" to listOf("Dragon Ball Z"),
        "dbs" to listOf("Dragon Ball Super"),
        "nge" to listOf("Neon Genesis Evangelion", "Shinseiki Evangelion"),
        "ttgl" to listOf("Tengen Toppa Gurren Lagann", "Gurren Lagann"),
        "mp100" to listOf("Mob Psycho 100"),
        "lotgh" to listOf("Legend of the Galactic Heroes", "Ginga Eiyuu Densetsu"),
        "sxf" to listOf("Spy x Family"),
        "tybw" to listOf("Bleach: Sennen Kessen-hen"),
        "oregairu" to listOf("Yahari Ore no Seishun Love Comedy wa Machigatteiru"),
        "danmachi" to listOf("Dungeon ni Deai wo Motomeru no wa Machigatteiru Darou ka"),
        "konosuba" to listOf("Kono Subarashii Sekai ni Shukufuku wo"),
        "tensura" to listOf("Tensei shitara Slime Datta Ken"),
        "frieren" to listOf("Sousou no Frieren", "Frieren: Beyond Journey's End"),
        "solo leveling" to listOf("Ore dake Level Up na Ken", "Solo Leveling"),
        "apothecary diaries" to listOf("Kusuriya no Hitorigoto", "The Apothecary Diaries"),
        "bunny girl senpai" to listOf("Seishun Buta Yarou wa Bunny Girl Senpai no Yume wo Minai"),
        "demon slayer" to listOf("Kimetsu no Yaiba"),
        "attack on titan" to listOf("Shingeki no Kyojin"),
        "your name" to listOf("Kimi no Na wa"),
        "bocchi" to listOf("Bocchi the Rock")
    )

    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val lowered = raw.trim().lowercase(Locale.ROOT)
        val xNormalized = MULTIPLICATION_REGEX.replace(lowered, " x ")
        val withoutDecorators = DECORATOR_CHARS_REGEX.replace(xNormalized, "")
        val alnumOnly = NON_ALNUM_REGEX.replace(withoutDecorators, " ")
        return WHITESPACE_REGEX.replace(alnumOnly, " ").trim()
    }

    fun tokenize(raw: String?): List<String> {
        val norm = normalize(raw)
        if (norm.isEmpty()) return emptyList()
        return norm.split(" ").filter { it.isNotBlank() }
    }

    fun buildSearchNormalized(
        title: String,
        englishTitle: String?,
        japaneseTitle: String?
    ): String {
        val baseParts = listOfNotNull(
            normalize(title).takeIf { it.isNotEmpty() },
            normalize(englishTitle).takeIf { it.isNotEmpty() },
            normalize(japaneseTitle).takeIf { it.isNotEmpty() }
        ).distinct()

        if (baseParts.isEmpty()) return ""
        val expanded = LinkedHashSet<String>(baseParts)
        for (part in baseParts) {
            for ((compact, spaced) in COMPOUND_EXPANSIONS) {
                if (part.contains(compact)) {
                    expanded.add(part.replace(compact, spaced))
                }
                if (part.contains(spaced)) {
                    expanded.add(part.replace(spaced, compact))
                }
            }
        }
        return expanded.joinToString(" | ")
    }

    fun resolveAliases(rawQuery: String): List<String> {
        val norm = normalize(rawQuery)
        if (norm.isEmpty()) return emptyList()
        ALIASES[norm]?.let { return it }
        val compact = norm.replace(" ", "")
        if (compact.length >= 3) {
            ALIASES[compact]?.let { return it }
        }
        return emptyList()
    }

    fun relaxedVariations(rawQuery: String): List<String> {
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return emptyList()

        val variations = LinkedHashSet<String>()

        // Conservative singular/plural fallback on tokens >= 4 chars (never on short 2-3 char tokens)
        var changedPlural = false
        val singularized = tokens.map { token ->
            when {
                token.length >= 5 && token.endsWith("ies") -> {
                    changedPlural = true
                    token.dropLast(3) + "y"
                }
                token.length >= 4 &&
                    token.endsWith("s") &&
                    !token.endsWith("ss") &&
                    !token.endsWith("us") &&
                    !token.endsWith("is") &&
                    !token.endsWith("as") &&
                    !token.endsWith("os") -> {
                    changedPlural = true
                    token.dropLast(1)
                }
                else -> token
            }
        }
        if (changedPlural) {
            val candidate = singularized.joinToString(" ")
            if (candidate.length >= 3) {
                variations.add(candidate)
            }
        }

        // Compound spelling variations (e.g., "full metal" <-> "fullmetal")
        val norm = tokens.joinToString(" ")
        for ((compact, spaced) in COMPOUND_EXPANSIONS) {
            if (norm.contains(spaced)) {
                variations.add(norm.replace(spaced, compact))
            } else if (norm.contains(compact)) {
                variations.add(norm.replace(compact, spaced))
            }
        }

        variations.remove(norm)
        return variations.toList()
    }

    /**
     * Returns true when every token in [queryTokens] matches at least one token in [targetTokens]
     * either exactly or as a prefix (with a min 2-char prefix guard against ultra-broad 1-char hits).
     */
    fun containsAllTokens(queryTokens: List<String>, targetTokens: List<String>): Boolean {
        if (queryTokens.isEmpty() || targetTokens.isEmpty()) return false
        return queryTokens.all { qTok ->
            targetTokens.any { tTok ->
                tTok == qTok || (qTok.length >= 2 && tTok.startsWith(qTok))
            }
        }
    }

    fun containsAllTokensStrictOrWordStart(queryTokens: List<String>, normalizedTargets: List<String>): Boolean {
        if (queryTokens.isEmpty() || normalizedTargets.isEmpty()) return false
        val allTargetTokens = normalizedTargets.flatMap { it.split(" ") }.filter { it.isNotBlank() }
        return containsAllTokens(queryTokens, allTargetTokens)
    }

    /**
     * Ranks a candidate according to the 7-tier relevance hierarchy:
     * 1. Exact title match
     * 2. Exact English or Japanese title match
     * 3. Prefix match
     * 4. All-token match
     * 5. Alias match
     * 6. Relaxed plural / variation match
     * 7. Popularity / rating / substring fallback
     */
    fun rankMatchTier(
        rawQuery: String,
        title: String,
        englishTitle: String?,
        japaneseTitle: String?,
        searchNormalized: String = buildSearchNormalized(title, englishTitle, japaneseTitle)
    ): Int {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return 7

        val normQuery = normalize(trimmed)
        val normTitle = normalize(title)
        val normEnglish = normalize(englishTitle)
        val normJapanese = normalize(japaneseTitle)

        // Tier 1: Exact title match
        if (title.equals(trimmed, ignoreCase = true) || (normQuery.isNotEmpty() && normTitle == normQuery)) {
            return 1
        }

        // Tier 2: Exact English or Japanese title match
        if ((!englishTitle.isNullOrBlank() && englishTitle.equals(trimmed, ignoreCase = true)) ||
            (!japaneseTitle.isNullOrBlank() && japaneseTitle.equals(trimmed, ignoreCase = true)) ||
            (normQuery.isNotEmpty() && (normEnglish == normQuery || normJapanese == normQuery))
        ) {
            return 2
        }

        // Tier 3: Prefix match
        val lowered = trimmed.lowercase(Locale.ROOT)
        if (title.lowercase(Locale.ROOT).startsWith(lowered) ||
            englishTitle?.lowercase(Locale.ROOT)?.startsWith(lowered) == true ||
            japaneseTitle?.lowercase(Locale.ROOT)?.startsWith(lowered) == true ||
            (normQuery.isNotEmpty() && (
                normTitle.startsWith(normQuery) ||
                    normEnglish.startsWith(normQuery) ||
                    normJapanese.startsWith(normQuery)
                ))
        ) {
            return 3
        }

        // Tier 4: All-token match across normalized title fields
        val queryTokens = tokenize(trimmed)
        val normalizedFieldSegments = buildList {
            if (normTitle.isNotEmpty()) add(normTitle)
            if (normEnglish.isNotEmpty()) add(normEnglish)
            if (normJapanese.isNotEmpty()) add(normJapanese)
            searchNormalized.split("|").forEach { segment ->
                val s = segment.trim()
                if (s.isNotEmpty()) add(s)
            }
        }.distinct()

        if (queryTokens.isNotEmpty() && containsAllTokensStrictOrWordStart(queryTokens, normalizedFieldSegments)) {
            return 4
        }

        // Tier 5: Alias match
        val aliases = resolveAliases(trimmed)
        if (aliases.isNotEmpty()) {
            for (alias in aliases) {
                val aliasTokens = tokenize(alias)
                if (aliasTokens.isNotEmpty() && containsAllTokensStrictOrWordStart(aliasTokens, normalizedFieldSegments)) {
                    return 5
                }
            }
        }

        // Tier 6: Relaxed plural / variation match
        val variations = relaxedVariations(trimmed)
        if (variations.isNotEmpty()) {
            for (variant in variations) {
                val varTokens = tokenize(variant)
                if (varTokens.isNotEmpty() && containsAllTokensStrictOrWordStart(varTokens, normalizedFieldSegments)) {
                    return 6
                }
            }
        }

        // Tier 7: Substring / popularity / rating fallback
        return 7
    }

    /**
     * Secondary sub-priority within the same match tier (0 = exact match to raw/alias/variant target,
     * 1 = prefix match to raw/alias/variant target, 2 = token/substring match).
     */
    fun rankMatchSubPriority(
        rawQuery: String,
        title: String,
        englishTitle: String?,
        japaneseTitle: String?,
        searchNormalized: String = buildSearchNormalized(title, englishTitle, japaneseTitle)
    ): Int {
        val normQuery = normalize(rawQuery)
        if (normQuery.isEmpty()) return 2

        val normTitle = normalize(title)
        val normEnglish = normalize(englishTitle)
        val normJapanese = normalize(japaneseTitle)

        val candidateTargets = LinkedHashSet<String>()
        candidateTargets.add(normQuery)
        resolveAliases(rawQuery).forEach { alias ->
            normalize(alias).takeIf { it.isNotEmpty() }?.let { candidateTargets.add(it) }
        }
        relaxedVariations(rawQuery).forEach { variant ->
            normalize(variant).takeIf { it.isNotEmpty() }?.let { candidateTargets.add(it) }
        }

        val normalizedTitles = listOfNotNull(
            normTitle.takeIf { it.isNotEmpty() },
            normEnglish.takeIf { it.isNotEmpty() },
            normJapanese.takeIf { it.isNotEmpty() }
        ) + searchNormalized.split("|").map { it.trim() }.filter { it.isNotEmpty() }

        if (candidateTargets.any { target -> normalizedTitles.any { it == target } }) {
            return 0
        }
        if (candidateTargets.any { target -> normalizedTitles.any { it.startsWith(target) } }) {
            return 1
        }
        return 2
    }

    /**
     * Builds a safe SQLite FTS4 MATCH expression using prefix matching on alphanumeric tokens.
     * Returns null when the query contains non-ASCII text (e.g., CJK substrings) or has no usable tokens.
     */
    fun buildFtsMatchQuery(rawText: String): String? {
        val tokens = tokenize(rawText)
        if (tokens.isEmpty()) return null
        // FTS4 simple tokenizer splits on spaces/ASCII punctuation, not inside CJK strings;
        // use LIKE fallback for non-ASCII tokens so Japanese substring searches stay intact.
        if (tokens.any { token -> token.any { ch -> ch.code > 0x7F } }) {
            return null
        }
        val usable = tokens.filter { it.isNotBlank() }
        if (usable.isEmpty()) return null
        // Require at least one 2+ char token for FTS prefix scan unless the whole query is 1 char
        return usable.joinToString(" ") { token -> "$token*" }
    }
}
