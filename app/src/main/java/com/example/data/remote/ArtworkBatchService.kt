package com.example.data.remote

import com.example.BuildConfig
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

interface ArtworkBatchService {
    suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String>
}

@JsonClass(generateAdapter = true)
data class AniListGraphQlRequest(
    val query: String,
    val variables: AniListIdsVariables
)

@JsonClass(generateAdapter = true)
data class AniListIdsVariables(
    val ids: List<Int>
)

@JsonClass(generateAdapter = true)
data class AniListGraphQlResponse(
    val data: AniListPageData?
)

@JsonClass(generateAdapter = true)
data class AniListPageData(
    @Json(name = "Page") val page: AniListMediaPage?
)

@JsonClass(generateAdapter = true)
data class AniListMediaPage(
    val media: List<AniListMediaItem>?
)

@JsonClass(generateAdapter = true)
data class AniListMediaItem(
    val idMal: Int?,
    val coverImage: AniListCoverImage?
)

@JsonClass(generateAdapter = true)
data class AniListCoverImage(
    val extraLarge: String? = null,
    val large: String? = null,
    val medium: String? = null
)

interface AniListGraphQlApi {
    @POST(".")
    suspend fun queryMediaByMalIds(@Body body: AniListGraphQlRequest): AniListGraphQlResponse
}

class AniListArtworkService(
    private val api: AniListGraphQlApi
) : ArtworkBatchService {

    override suspend fun fetchCoversByMalIds(malIds: List<Int>): Map<Int, String> {
        val distinctIds = malIds.filter { it > 0 }.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val resolved = LinkedHashMap<Int, String>(distinctIds.size)
        for (chunk in distinctIds.chunked(MAX_PER_PAGE)) {
            val response = api.queryMediaByMalIds(
                AniListGraphQlRequest(
                    query = BATCH_COVER_QUERY,
                    variables = AniListIdsVariables(ids = chunk)
                )
            )
            val mediaItems = response.data?.page?.media.orEmpty()
            for (item in mediaItems) {
                val malId = item.idMal ?: continue
                val cover = item.coverImage ?: continue
                val bestUrl = CoverUrlUtils.normalizeCoverUrl(cover.large)
                    ?: CoverUrlUtils.normalizeCoverUrl(cover.extraLarge)
                    ?: CoverUrlUtils.normalizeCoverUrl(cover.medium)
                if (bestUrl != null) {
                    resolved[malId] = bestUrl
                }
            }
        }
        return resolved
    }

    companion object {
        private const val BASE_URL = "https://graphql.anilist.co/"
        private const val MAX_PER_PAGE = 50
        private val BATCH_COVER_QUERY = """
            query (${'$'}ids: [Int]) {
              Page(page: 1, perPage: 50) {
                media(idMal_in: ${'$'}ids, type: ANIME) {
                  idMal
                  coverImage {
                    extraLarge
                    large
                    medium
                  }
                }
              }
            }
        """.trimIndent()

        fun defaultOkHttpClient(): OkHttpClient {
            val userAgent = "AniMend/${BuildConfig.VERSION_NAME} (Android)"
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor { chain ->
                    val request = chain.request().newBuilder()
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("User-Agent", userAgent)
                        .build()
                    chain.proceed(request)
                }
                .build()
        }

        fun create(
            baseUrl: String = BASE_URL,
            client: OkHttpClient = defaultOkHttpClient()
        ): AniListArtworkService {
            val api = Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create())
                .build()
                .create(AniListGraphQlApi::class.java)
            return AniListArtworkService(api)
        }
    }
}
