package com.example.data.csv

import com.example.data.local.entity.AnimeEntity
import com.example.data.local.query.TitleSearchNormalizer
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

object AnimeCsvParser {

    const val ESTIMATED_TOTAL_RECORDS = 28820

    fun parseStream(
        inputStream: InputStream,
        batchSize: Int = 1000,
        onBatch: (batch: List<AnimeEntity>, totalImported: Int) -> Unit
    ): Int {
        BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 64 * 1024).use { reader ->
            val header = readNextRecord(reader) ?: return 0
            val colIndex = header.withIndex().associate { (index, name) ->
                name.trim().removePrefix("\uFEFF") to index
            }

            val idIdx = colIndex["anime_id"] ?: return 0
            val titleIdx = colIndex["title"] ?: return 0
            val engIdx = colIndex["english_title"]
            val jpIdx = colIndex["japanese_title"]
            val synopsisIdx = colIndex["synopsis"]
            val typeIdx = colIndex["type"]
            val sourceIdx = colIndex["source"]
            val episodesIdx = colIndex["episodes"]
            val statusIdx = colIndex["status"]
            val durationIdx = colIndex["duration"]
            val ratingIdx = colIndex["rating"]
            val yearIdx = colIndex["year"]
            val seasonIdx = colIndex["season"]
            val scoreIdx = colIndex["score"]
            val scoredByIdx = colIndex["scored_by"]
            val membersIdx = colIndex["members"]
            val favoritesIdx = colIndex["favorites"]
            val rankIdx = colIndex["rank"]
            val popularityIdx = colIndex["popularity"]
            val genresIdx = colIndex["genres"]
            val themesIdx = colIndex["themes"]
            val demographicsIdx = colIndex["demographics"]
            val studiosIdx = colIndex["studios"]

            val expectedColumns = header.size
            val batch = ArrayList<AnimeEntity>(batchSize)
            var totalImported = 0

            while (true) {
                val fields = readNextRecord(reader) ?: break
                if (fields.size != expectedColumns) continue

                val animeId = parseFlexibleInt(fields.getOrNull(idIdx)) ?: continue
                if (animeId <= 0) continue

                val title = fields.getOrNull(titleIdx)?.trim().orEmpty()
                if (title.isEmpty()) continue

                val genres = parseListField(genresIdx?.let { fields.getOrNull(it) })
                val themes = parseListField(themesIdx?.let { fields.getOrNull(it) })
                val demographics = parseListField(demographicsIdx?.let { fields.getOrNull(it) })
                val studios = parseListField(studiosIdx?.let { fields.getOrNull(it) })

                val englishTitle = engIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
                val japaneseTitle = jpIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }

                val entity = AnimeEntity(
                    animeId = animeId,
                    title = title,
                    englishTitle = englishTitle,
                    japaneseTitle = japaneseTitle,
                    synopsis = synopsisIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    type = typeIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    source = sourceIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    episodes = episodesIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    status = statusIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    duration = durationIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    rating = ratingIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() },
                    year = yearIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    season = seasonIdx?.let { fields.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
                        ?.replaceFirstChar { it.uppercase() },
                    score = scoreIdx?.let { fields.getOrNull(it)?.trim()?.toDoubleOrNull() },
                    scoredBy = scoredByIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    members = membersIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    favorites = favoritesIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    rank = rankIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    popularity = popularityIdx?.let { parseFlexibleInt(fields.getOrNull(it)) },
                    genresCsv = genres.joinToString("|"),
                    themesCsv = themes.joinToString("|"),
                    demographicsCsv = demographics.joinToString("|"),
                    studiosCsv = studios.joinToString("|"),
                    genresToken = toSearchToken(genres),
                    themesToken = toSearchToken(themes),
                    demographicsToken = toSearchToken(demographics),
                    studiosToken = toSearchToken(studios),
                    coverUrl = null,
                    searchNormalized = TitleSearchNormalizer.buildSearchNormalized(
                        title = title,
                        englishTitle = englishTitle,
                        japaneseTitle = japaneseTitle
                    )
                )

                batch.add(entity)
                if (batch.size >= batchSize) {
                    totalImported += batch.size
                    onBatch(batch.toList(), totalImported)
                    batch.clear()
                }
            }

            if (batch.isNotEmpty()) {
                totalImported += batch.size
                onBatch(batch.toList(), totalImported)
                batch.clear()
            }

            return totalImported
        }
    }

    internal fun parseFlexibleInt(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed.toIntOrNull() ?: trimmed.toDoubleOrNull()?.toInt()
    }

    internal fun parseListField(raw: String?): List<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return trimmed.split(",").mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
        }
        val inner = trimmed.substring(1, trimmed.length - 1)
        val result = ArrayList<String>(4)
        val current = StringBuilder()
        var inQuotes = false
        var quoteChar = '"'
        var i = 0
        while (i < inner.length) {
            val ch = inner[i]
            if (inQuotes) {
                if (ch == '\\' && i + 1 < inner.length) {
                    current.append(inner[i + 1])
                    i += 2
                    continue
                } else if (ch == quoteChar) {
                    if (i + 1 < inner.length && inner[i + 1] == quoteChar) {
                        current.append(quoteChar)
                        i += 2
                        continue
                    }
                    inQuotes = false
                } else {
                    current.append(ch)
                }
            } else {
                when (ch) {
                    '"', '\'' -> {
                        inQuotes = true
                        quoteChar = ch
                    }
                    ',' -> {
                        val token = current.toString().trim()
                        if (token.isNotEmpty()) result.add(token)
                        current.setLength(0)
                    }
                    else -> current.append(ch)
                }
            }
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) result.add(tail)
        return result.distinct()
    }

    private fun toSearchToken(values: List<String>): String {
        return if (values.isEmpty()) "" else "|${values.joinToString("|")}|"
    }

    private fun readNextRecord(reader: BufferedReader): List<String>? {
        val firstCharInt = reader.read()
        if (firstCharInt == -1) return null

        val fields = ArrayList<String>(24)
        val current = StringBuilder(64)
        var inQuotes = false
        var chInt = firstCharInt

        while (chInt != -1) {
            val ch = chInt.toChar()
            if (inQuotes) {
                if (ch == '"') {
                    reader.mark(1)
                    val next = reader.read()
                    if (next == '"'.code) {
                        current.append('"')
                    } else {
                        inQuotes = false
                        if (next != -1) {
                            chInt = next
                            continue
                        }
                    }
                } else {
                    current.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (current.isEmpty()) {
                            inQuotes = true
                        } else {
                            current.append(ch)
                        }
                    }
                    ',' -> {
                        fields.add(current.toString())
                        current.setLength(0)
                    }
                    '\r' -> {
                        reader.mark(1)
                        val next = reader.read()
                        if (next != '\n'.code && next != -1) {
                            reader.reset()
                        }
                        fields.add(current.toString())
                        return fields
                    }
                    '\n' -> {
                        fields.add(current.toString())
                        return fields
                    }
                    else -> current.append(ch)
                }
            }
            chInt = reader.read()
        }

        if (current.isNotEmpty() || fields.isNotEmpty()) {
            fields.add(current.toString())
            return fields
        }
        return null
    }
}
