package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.query.TitleSearchNormalizer
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.FilterCriteria
import com.example.domain.model.SortOption
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SearchIntelligenceRobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: AniMendDatabase
    private lateinit var repository: AnimeRepository

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(id: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefsFile = tempFolder.newFile("search_prefs.preferences_pb")
        val prefs = UserPreferencesManager(PreferenceDataStoreFactory.create(produceFile = { prefsFile }))
        repository = AnimeRepository(
            context = context,
            database = database,
            preferencesManager = prefs,
            jikanApiService = dummyJikan,
            connectivityMonitor = MutableConnectivityMonitor(false)
        )

        database.animeDao().insertBatch(buildTestCatalog())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun acronymAndAliasQueries_findCanonicalAnimeThroughFts4AndRanking() = runBlocking {
        val aotResults = repository.discoverAnimePaged(FilterCriteria(query = "aot"), page = 0)
        assertTrue(aotResults.isNotEmpty())
        assertEquals(16498, aotResults.first().animeId)

        val hxhResults = repository.discoverAnimePaged(FilterCriteria(query = "hxh"), page = 0)
        assertTrue(hxhResults.any { it.animeId == 11061 })

        val fmabResults = repository.discoverAnimePaged(FilterCriteria(query = "fmab"), page = 0)
        assertEquals(5114, fmabResults.firstOrNull()?.animeId)

        val jjkResults = repository.discoverAnimePaged(FilterCriteria(query = "jjk"), page = 0)
        assertEquals(40748, jjkResults.firstOrNull()?.animeId)

        val mhaResults = repository.discoverAnimePaged(FilterCriteria(query = "mha"), page = 0)
        assertEquals(31964, mhaResults.firstOrNull()?.animeId)

        val bnhaResults = repository.discoverAnimePaged(FilterCriteria(query = "bnha"), page = 0)
        assertEquals(31964, bnhaResults.firstOrNull()?.animeId)

        val saoResults = repository.discoverAnimePaged(FilterCriteria(query = "sao"), page = 0)
        assertEquals(11757, saoResults.firstOrNull()?.animeId)

        val opmResults = repository.discoverAnimePaged(FilterCriteria(query = "opm"), page = 0)
        assertEquals(30276, opmResults.firstOrNull()?.animeId)

        val reZeroResults = repository.discoverAnimePaged(FilterCriteria(query = "re:zero"), page = 0)
        assertEquals(31240, reZeroResults.firstOrNull()?.animeId)
    }

    @Test
    fun punctuationMultiplicationSignAndCompoundVariations_matchReliably() = runBlocking {
        // 'x' matches '×'
        val hxhTyped = repository.discoverAnimePaged(FilterCriteria(query = "hunter x hunter"), page = 0)
        assertTrue(hxhTyped.any { it.animeId == 11061 })

        // Semicolon stripped: "steins gate" -> "Steins;Gate"
        val steinsResults = repository.discoverAnimePaged(FilterCriteria(query = "steins gate"), page = 0)
        assertEquals(9253, steinsResults.firstOrNull()?.animeId)

        // Hyphen & spacing: "kaguya sama" -> "Kaguya-sama wa Kokurasetai"
        val kaguyaResults = repository.discoverAnimePaged(FilterCriteria(query = "kaguya sama"), page = 0)
        assertEquals(37999, kaguyaResults.firstOrNull()?.animeId)

        // Compound spacing variation: "full metal alchemist" -> "Fullmetal Alchemist"
        val fmaResults = repository.discoverAnimePaged(FilterCriteria(query = "full metal alchemist"), page = 0)
        assertTrue(fmaResults.any { it.animeId == 121 || it.animeId == 5114 })
    }

    @Test
    fun relaxedPluralFallback_resolvesAttackOnTitansWithoutPollutingShortTokens() = runBlocking {
        val pluralResults = repository.discoverAnimePaged(FilterCriteria(query = "attack on titans"), page = 0)
        assertTrue(pluralResults.isNotEmpty())
        assertEquals(16498, pluralResults.first().animeId)

        // Short tokens (e.g. "is", "as", "os") must never strip trailing 's'
        assertTrue(TitleSearchNormalizer.relaxedVariations("is").isEmpty())
        assertTrue(TitleSearchNormalizer.relaxedVariations("was").isEmpty())
    }

    @Test
    fun sevenTierRelevanceHierarchy_ranksExactAbovePrefixTokensAliasAndRelaxed() {
        val tier1 = TitleSearchNormalizer.rankMatchTier("Cowboy Bebop", "Cowboy Bebop", "Cowboy Bebop", null)
        val tier2 = TitleSearchNormalizer.rankMatchTier("Attack on Titan", "Shingeki no Kyojin", "Attack on Titan", null)
        val tier3 = TitleSearchNormalizer.rankMatchTier("Steins", "Steins;Gate", null, null)
        val tier4 = TitleSearchNormalizer.rankMatchTier("Bebop Cowboy", "Cowboy Bebop", null, null)
        val tier5 = TitleSearchNormalizer.rankMatchTier("aot", "Shingeki no Kyojin", "Attack on Titan", null)
        val tier6 = TitleSearchNormalizer.rankMatchTier("attack on titans", "Shingeki no Kyojin", "Attack on Titan", null)
        val tier7 = TitleSearchNormalizer.rankMatchTier("zzznomatch", "Cowboy Bebop", null, null)

        assertEquals(1, tier1)
        assertEquals(2, tier2)
        assertEquals(3, tier3)
        assertEquals(4, tier4)
        assertEquals(5, tier5)
        assertEquals(6, tier6)
        assertEquals(7, tier7)
    }

    @Test
    fun explicitContentIsExcludedFromSearchUnlessExplicitlyFiltered() = runBlocking {
        val defaultSearch = repository.discoverAnimePaged(FilterCriteria(query = "secret"), page = 0)
        assertTrue(defaultSearch.any { it.animeId == 70001 })
        assertFalse("Hentai entry must not appear when not explicitly selected", defaultSearch.any { it.animeId == 99001 })
        assertFalse("Erotica entry must not appear when not explicitly selected", defaultSearch.any { it.animeId == 99002 })

        val explicitHentaiSearch = repository.discoverAnimePaged(
            FilterCriteria(query = "secret", genres = setOf("Hentai")),
            page = 0
        )
        assertTrue(explicitHentaiSearch.any { it.animeId == 99001 })
        assertFalse(explicitHentaiSearch.any { it.animeId == 70001 })
    }

    @Test
    fun multiFacetFiltersAndCjkSearchWorkAlongsideFts() = runBlocking {
        // Faceted search: "attack" + type="Movie"
        val movieOnly = repository.discoverAnimePaged(
            FilterCriteria(query = "aot", type = "Movie"),
            page = 0
        )
        assertTrue(movieOnly.isEmpty())

        val tvOnly = repository.discoverAnimePaged(
            FilterCriteria(query = "aot", type = "TV", genres = setOf("Action")),
            page = 0
        )
        assertEquals(listOf(16498, 25777), tvOnly.map { it.animeId }.filter { it == 16498 || it == 25777 })

        // Empty query uses existing faceted sort order cleanly
        val clearedQuery = repository.discoverAnimePaged(
            FilterCriteria(query = "", genres = setOf("Drama"), sortBy = SortOption.RATING),
            page = 0
        )
        assertTrue(clearedQuery.isNotEmpty())
        assertFalse(clearedQuery.any { it.animeId == 99001 || it.animeId == 99002 })

        // Japanese CJK substring search uses normalized/raw LIKE fallback
        val cjkResults = repository.discoverAnimePaged(FilterCriteria(query = "進撃の巨人"), page = 0)
        assertEquals(16498, cjkResults.firstOrNull()?.animeId)
    }

    @Test
    fun upsertCatalogRecords_makesFutureRecordsImmediatelySearchableViaFts() = runBlocking {
        val newlyAdded = entity(
            id = 58000,
            title = "Sousou no Frieren 2nd Season",
            english = "Frieren: Beyond Journey's End Season 2",
            japanese = "葬送のフリーレン 第2期",
            genres = listOf("Adventure", "Drama", "Fantasy"),
            popularity = 35,
            score = 9.25
        )
        repository.upsertCatalogRecords(listOf(newlyAdded))

        val found = repository.discoverAnimePaged(FilterCriteria(query = "frieren"), page = 0)
        assertTrue(found.any { it.animeId == 58000 })
    }

    private fun buildTestCatalog(): List<AnimeEntity> = listOf(
        entity(16498, "Shingeki no Kyojin", "Attack on Titan", "進撃の巨人", listOf("Action", "Drama"), popularity = 1, score = 8.56, rank = 110, type = "TV"),
        entity(25777, "Shingeki no Kyojin Season 2", "Attack on Titan Season 2", "進撃の巨人 Season 2", listOf("Action", "Drama"), popularity = 12, score = 8.53, rank = 125, type = "TV"),
        entity(31374, "Shingeki! Kyojin Chuugakkou", "Attack on Titan: Junior High", "進撃！巨人中学校", listOf("Comedy"), popularity = 320, score = 7.15, rank = 3400, type = "TV"),
        entity(11061, "Hunter × Hunter (2011)", "Hunter x Hunter", "ハンター×ハンター", listOf("Action", "Adventure", "Fantasy"), popularity = 9, score = 9.03, rank = 8, type = "TV"),
        entity(5114, "Fullmetal Alchemist: Brotherhood", "Fullmetal Alchemist: Brotherhood", "鋼の錬金術師 FULLMETAL ALCHEMIST", listOf("Action", "Adventure", "Drama"), popularity = 3, score = 9.10, rank = 1, type = "TV"),
        entity(121, "Fullmetal Alchemist", "Fullmetal Alchemist", "鋼の錬金術師", listOf("Action", "Adventure", "Drama"), popularity = 55, score = 8.11, rank = 490, type = "TV"),
        entity(40748, "Jujutsu Kaisen", "Jujutsu Kaisen", "呪術廻戦", listOf("Action", "Supernatural"), popularity = 14, score = 8.58, rank = 95, type = "TV"),
        entity(31964, "Boku no Hero Academia", "My Hero Academia", "僕のヒーローアカデミア", listOf("Action"), popularity = 6, score = 7.84, rank = 910, type = "TV"),
        entity(11757, "Sword Art Online", "Sword Art Online", "ソードアート・オンライン", listOf("Action", "Adventure", "Fantasy"), popularity = 5, score = 7.21, rank = 3100, type = "TV"),
        entity(30276, "One Punch Man", "One Punch Man", "ワンパンマン", listOf("Action", "Comedy"), popularity = 4, score = 8.49, rank = 145, type = "TV"),
        entity(31240, "Re:Zero kara Hajimeru Isekai Seikatsu", "Re:ZERO -Starting Life in Another World-", "Re：ゼロから始める異世界生活", listOf("Drama", "Fantasy", "Suspense"), popularity = 22, score = 8.23, rank = 330, type = "TV"),
        entity(9253, "Steins;Gate", "Steins;Gate", "シュタインズ・ゲート", listOf("Drama", "Sci-Fi", "Suspense"), popularity = 13, score = 9.07, rank = 3, type = "TV"),
        entity(37999, "Kaguya-sama wa Kokurasetai: Tensai-tachi no Renai Zunousen", "Kaguya-sama: Love is War", "かぐや様は告らせたい", listOf("Comedy", "Romance"), popularity = 30, score = 8.40, rank = 180, type = "TV"),
        entity(70001, "Secret of Cerulean Sand", "Patapata Hikousen no Bouken", null, listOf("Adventure", "Sci-Fi"), popularity = 1500, score = 7.30, rank = 2500, type = "TV"),
        entity(99001, "Secret Night Hentai", null, null, listOf("Hentai"), popularity = 500, score = 6.90, rank = null, type = "OVA"),
        entity(99002, "Secret Garden Erotica", null, null, listOf("Romance", "Erotica"), popularity = 700, score = 6.70, rank = 4000, type = "OVA")
    )

    private fun entity(
        id: Int,
        title: String,
        english: String?,
        japanese: String?,
        genres: List<String>,
        popularity: Int = 100,
        score: Double = 8.0,
        rank: Int? = 200,
        type: String = "TV"
    ): AnimeEntity {
        return AnimeEntity(
            animeId = id,
            title = title,
            englishTitle = english,
            japaneseTitle = japanese,
            synopsis = "Sample synopsis for $title.",
            type = type,
            source = "Manga",
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = "PG-13",
            year = 2020,
            season = "Spring",
            score = score,
            scoredBy = 100000,
            members = 250000,
            favorites = 5000,
            rank = rank,
            popularity = popularity,
            genresCsv = genres.joinToString("|"),
            themesCsv = "",
            demographicsCsv = "",
            studiosCsv = "Bones",
            genresToken = if (genres.isEmpty()) "" else genres.joinToString("|", "|", "|"),
            themesToken = "",
            demographicsToken = "",
            studiosToken = "|Bones|",
            coverUrl = null
        )
    }
}
