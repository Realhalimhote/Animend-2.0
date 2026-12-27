package com.example

import com.example.data.csv.AnimeCsvParser
import com.example.data.local.dao.AnimeCandidateTuple
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.query.DiscoverQueryBuilder
import com.example.domain.model.AnimeDetail
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import com.example.domain.model.WatchStatus
import com.example.domain.recommendation.RecommendationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class AnimeCatalogUnitTest {

    @Test
    fun csvParser_recoversFromMalformedQuotesMultilineSynopsesAnd404Rows() {
        val sampleCsv = """
            "anime_id","title","english_title","japanese_title","synopsis","type","source","episodes","status","duration","rating","year","season","score","scored_by","members","favorites","rank","popularity","genres","explicit_genres","themes","demographics","studios"
            "1","Cowboy Bebop","Cowboy Bebop","カウボーイビバップ","Line one.
            
            Line two with ""quotes"".","TV","Original","26.0","Finished Airing","24 min per ep","R - 17+","1998.0","spring","8.75","1050193","2033582","88901","47","42","[""Action"", ""Sci-Fi""]","[]","[""Adult Cast"", ""Space""]","[]","[""Sunrise""]"
            "","","","" ,"","BadResponseException","","","404","","","","","","","","","","","[]","[]","[]","[]","[]"
            novel","16.0","Finished Airing","19 min per ep","PG-13","","","7.66","2195.0","7415","48","1495.0","8066","[""Comedy""]","[]","[]","[]","[""Foch Film""]"
            "11887.0","Kokoro Connect","","ココロコネクト","Drama club body swap.","TV","Light novel","13.0","Finished Airing","24 min","PG-13","2012.0","summer","7.77","400000","800000","5000","950","180","[""Drama"", ""Supernatural""]","[]","[""School""]","[]","[""Silver Link.""]"
        """.trimIndent()

        val parsed = mutableListOf<AnimeEntity>()
        val count = AnimeCsvParser.parseStream(ByteArrayInputStream(sampleCsv.toByteArray())) { batch, _ ->
            parsed.addAll(batch)
        }

        assertEquals(2, count)
        assertEquals(1, parsed[0].animeId)
        assertEquals(1998, parsed[0].year)
        assertEquals("Spring", parsed[0].season)
        assertTrue(parsed[0].synopsis!!.contains("Line two with \"quotes\"."))
        assertTrue(parsed[0].genresToken.contains("|Action|"))
        assertTrue(parsed[0].themesToken.contains("|Space|"))
        assertEquals(11887, parsed[1].animeId)
        assertEquals(13, parsed[1].episodes)
    }

    @Test
    fun realDatasetCsv_parsesScorelessWikidataRecordsCleanly() {
        val csvFile = listOf(
            File("src/main/assets/anime_full_dataset.csv"),
            File("app/src/main/assets/anime_full_dataset.csv")
        ).firstOrNull { it.exists() }

        assertNotNull("anime_full_dataset.csv must exist in assets", csvFile)

        val seenIds = HashSet<Int>(10_000)
        var neonGenesisEvangelion: AnimeEntity? = null
        var yourName: AnimeEntity? = null
        var cowboyBebop: AnimeEntity? = null

        var adultTaggedCount = 0
        val total = csvFile!!.inputStream().use { stream ->
            AnimeCsvParser.parseStream(stream, batchSize = 2000) { batch, _ ->
                batch.forEach { entity ->
                    assertTrue("Every row must have a non-blank title (id=${entity.animeId})", entity.title.isNotBlank())
                    assertEquals("Wikidata baseline must have null score (id=${entity.animeId})", null, entity.score)
                    assertEquals("Wikidata baseline must have null rank (id=${entity.animeId})", null, entity.rank)
                    if (entity.rating != null) {
                        assertEquals(
                            "Unexpected rating on Wikidata row id=${entity.animeId}",
                            "Rx - Hentai",
                            entity.rating
                        )
                        val lowerGenres = entity.genresCsv.lowercase()
                        assertTrue(
                            "Rx - Hentai row id=${entity.animeId} must carry Hentai or Erotica in genres",
                            lowerGenres.split("|").any { it == "hentai" || it == "erotica" }
                        )
                        adultTaggedCount++
                    }
                    assertTrue("Duplicate anime_id ${entity.animeId}", seenIds.add(entity.animeId))
                    when (entity.animeId) {
                        1000001 -> neonGenesisEvangelion = entity
                        1002609 -> yourName = entity
                        1003911 -> cowboyBebop = entity
                    }
                }
            }
        }

        assertTrue("Expected at least 5000 records, got $total", total >= 5000)
        assertTrue("Expected adult titles tagged Rx - Hentai in bundled catalogue", adultTaggedCount > 0)
        assertTrue(
            "Expected total records between 75% and 125% of ${AnimeCsvParser.ESTIMATED_TOTAL_RECORDS}, got $total",
            total >= AnimeCsvParser.ESTIMATED_TOTAL_RECORDS * 0.75 &&
                total <= AnimeCsvParser.ESTIMATED_TOTAL_RECORDS * 1.25
        )
        assertEquals(total, seenIds.size)
        assertFalse(seenIds.contains(0))
        assertNotNull(neonGenesisEvangelion)
        assertEquals("Neon Genesis Evangelion", neonGenesisEvangelion?.title)
        assertNotNull(yourName)
        assertEquals("Your Name", yourName?.title)
        assertNotNull(cowboyBebop)
        assertEquals("Cowboy Bebop", cowboyBebop?.title)
    }

    @Test
    fun bundledDatasetAsset_matchesSourceCatalogueExactly() {
        val bundledFile = listOf(
            File("src/main/assets/anime_full_dataset.csv"),
            File("app/src/main/assets/anime_full_dataset.csv")
        ).firstOrNull { it.exists() }
        val sourceCatalogueFile = listOf(
            File("../catalogue/animend_catalogue.csv"),
            File("catalogue/animend_catalogue.csv")
        ).firstOrNull { it.exists() }
        val idRegistryFile = listOf(
            File("../catalogue/animend_ids.csv"),
            File("catalogue/animend_ids.csv")
        ).firstOrNull { it.exists() }

        assertNotNull("app/src/main/assets/anime_full_dataset.csv must exist", bundledFile)
        assertNotNull("catalogue/animend_catalogue.csv must exist", sourceCatalogueFile)
        assertNotNull("catalogue/animend_ids.csv must exist", idRegistryFile)

        fun validateDataset(file: File): Set<Int> {
            val seenIds = HashSet<Int>(10_000)
            val total = file.inputStream().use { stream ->
                AnimeCsvParser.parseStream(stream, batchSize = 2000) { batch, _ ->
                    batch.forEach { entity ->
                        assertTrue("ID ${entity.animeId} must be >= 1000001 in ${file.name}", entity.animeId >= 1_000_001)
                        assertTrue("Duplicate anime_id ${entity.animeId} in ${file.name}", seenIds.add(entity.animeId))
                        val isAdult = entity.genresCsv.lowercase().split("|").any { it == "hentai" || it == "erotica" } ||
                            (entity.rating?.lowercase()?.startsWith("rx") == true)
                        if (isAdult) {
                            assertEquals(
                                "Adult-tagged row ${entity.animeId} in ${file.name} must have rating 'Rx - Hentai'",
                                "Rx - Hentai",
                                entity.rating
                            )
                        }
                    }
                }
            }
            assertTrue("Expected at least 5000 rows in ${file.name}, got $total", total >= 5000)
            assertEquals(total, seenIds.size)
            return seenIds
        }

        validateDataset(bundledFile!!)
        val catalogueIds = validateDataset(sourceCatalogueFile!!)

        val registryIds = HashSet<Int>(10_000)
        idRegistryFile!!.bufferedReader().useLines { lines ->
            lines.drop(1).forEach { line ->
                val firstField = line.substringBefore(",").trim().trim('"')
                val id = firstField.toIntOrNull()
                if (id != null) {
                    registryIds.add(id)
                }
            }
        }
        val missingIds = catalogueIds - registryIds
        assertTrue(
            "ID registry missing catalogue IDs: ${missingIds.sorted().take(10)}",
            missingIds.isEmpty()
        )
    }

    @Test
    fun discoverQueryBuilder_buildsMultiFacetSearchAndPaginationSql() {
        val criteria = FilterCriteria(
            query = "Bebop",
            genres = setOf("Action", "Sci-Fi"),
            themes = setOf("Space"),
            demographics = setOf("Seinen"),
            studio = "Sunrise",
            type = "TV",
            year = 1998,
            sortBy = SortOption.RATING
        )

        val built = DiscoverQueryBuilder.buildDiscoverQuery(criteria, page = 2, pageSize = 40)

        assertTrue(built.sql.contains("title LIKE ? OR englishTitle LIKE ? OR japaneseTitle LIKE ?"))
        assertTrue(built.sql.contains("genresToken LIKE ?"))
        assertTrue(built.sql.contains("themesToken LIKE ?"))
        assertTrue(built.sql.contains("demographicsToken LIKE ?"))
        assertTrue(built.sql.contains("studiosToken LIKE ?"))
        assertTrue(built.sql.contains("type = ?"))
        assertTrue(built.sql.contains("year = ?"))
        assertTrue(built.sql.contains("ORDER BY CASE WHEN score IS NULL THEN 1 ELSE 0 END ASC, score DESC, CASE WHEN scoredBy IS NULL THEN 0 ELSE scoredBy END DESC, CASE WHEN popularity IS NULL OR popularity <= 0 THEN 999999 ELSE popularity END ASC, animeId ASC"))
        assertTrue(built.sql.endsWith("LIMIT ? OFFSET ?"))
        assertEquals(listOf("%Bebop%", "%Bebop%", "%Bebop%", "%|Action|%", "%|Sci-Fi|%", "%|Space|%", "%|Seinen|%", "%|Sunrise|%", "TV", 1998, 40, 80), built.args)
        assertEquals(7, criteria.activeFilterCount)
    }

    @Test
    fun recommendationScoring_prioritizesGenreThemeAndSynopsisWithFranchiseDiversity() {
        val source = AnimeDetail(
            animeId = 1,
            title = "Cowboy Bebop",
            englishTitle = "Cowboy Bebop",
            japaneseTitle = "カウボーイビバップ",
            synopsis = "Intergalactic bounty hunters pursue criminals across planets in deep space.",
            type = "TV",
            source = "Original",
            episodes = 26,
            status = "Finished Airing",
            duration = "24 min",
            rating = "R",
            year = 1998,
            season = "Spring",
            score = 8.75,
            scoredBy = 1050193,
            members = 2033582,
            favorites = 88901,
            rank = 47,
            popularity = 42,
            genres = listOf("Action", "Sci-Fi"),
            themes = listOf("Adult Cast", "Space"),
            demographics = emptyList(),
            studios = listOf("Sunrise"),
            coverUrl = null
        )

        val candidates = listOf(
            // Duplicate of source (must be excluded)
            AnimeCandidateTuple(
                animeId = 1, title = "Cowboy Bebop", englishTitle = "Cowboy Bebop", japaneseTitle = null,
                synopsis = source.synopsis, type = "TV", year = 1998, score = 8.75, rank = 47, popularity = 42,
                genresCsv = "Action|Sci-Fi", themesCsv = "Adult Cast|Space", demographicsCsv = "", studiosCsv = "Sunrise", coverUrl = null
            ),
            // Strong genre + theme + synopsis match, distinct franchise
            AnimeCandidateTuple(
                animeId = 400, title = "Outlaw Star", englishTitle = "Outlaw Star", japaneseTitle = null,
                synopsis = "Space outlaw bounty hunters pursue treasure across planets.", type = "TV", year = 1998, score = 7.84, rank = 850, popularity = 500,
                genresCsv = "Action|Sci-Fi", themesCsv = "Adult Cast|Space", demographicsCsv = "", studiosCsv = "Sunrise", coverUrl = null
            ),
            // Same franchise sequel/movie (penalized & capped by diversity pass)
            AnimeCandidateTuple(
                animeId = 5, title = "Cowboy Bebop: Tengoku no Tobira", englishTitle = "Cowboy Bebop: The Movie", japaneseTitle = null,
                synopsis = "Bounty hunters investigate bioterrorism on Mars.", type = "Movie", year = 2001, score = 8.38, rank = 200, popularity = 300,
                genresCsv = "Action|Sci-Fi", themesCsv = "Adult Cast|Space", demographicsCsv = "", studiosCsv = "Bones", coverUrl = null
            ),
            // Duplicate candidate ID
            AnimeCandidateTuple(
                animeId = 400, title = "Outlaw Star", englishTitle = "Outlaw Star", japaneseTitle = null,
                synopsis = "Space outlaw bounty hunters pursue treasure across planets.", type = "TV", year = 1998, score = 7.84, rank = 850, popularity = 500,
                genresCsv = "Action|Sci-Fi", themesCsv = "Adult Cast|Space", demographicsCsv = "", studiosCsv = "Sunrise", coverUrl = null
            ),
            // Unrelated comedy slice-of-life (must rank below Outlaw Star)
            AnimeCandidateTuple(
                animeId = 900, title = "Generic School Comedy", englishTitle = null, japaneseTitle = null,
                synopsis = "High school friends bake pastries after class.", type = "TV", year = 2020, score = 8.90, rank = 30, popularity = 100,
                genresCsv = "Comedy", themesCsv = "School", demographicsCsv = "", studiosCsv = "Other", coverUrl = null
            )
        )

        val engine = RecommendationEngine(UnusedAnimeDaoStub)
        val recs = engine.scoreAndDiversifyCandidates(source, candidates, limit = 5)

        assertFalse(recs.any { it.animeId == 1 })
        assertEquals(recs.distinctBy { it.animeId }.size, recs.size)
        assertEquals(400, recs.first().animeId)
        assertTrue(recs.indexOfFirst { it.animeId == 400 } < recs.indexOfFirst { it.animeId == 900 })
    }

    @Test
    fun domainWatchStatusAndTitleFallbacks_behavePredictably() {
        assertEquals(WatchStatus.WATCHED, WatchStatus.fromStorage("WATCHED"))
        assertEquals(WatchStatus.NONE, WatchStatus.fromStorage("INVALID"))
        assertEquals(WatchStatus.NONE, WatchStatus.fromStorage(null))
    }
}
