package com.example.data.remote

import com.example.BuildConfig
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import java.util.Locale
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class JikanAnimeResponse(
    val data: JikanAnimeData?
)

@JsonClass(generateAdapter = true)
data class JikanAnimeData(
    @Json(name = "mal_id") val malId: Int?,
    val images: JikanImages?
)

@JsonClass(generateAdapter = true)
data class JikanImages(
    val jpg: JikanImageUrls?,
    val webp: JikanImageUrls?
)

@JsonClass(generateAdapter = true)
data class JikanImageUrls(
    @Json(name = "image_url") val imageUrl: String?,
    @Json(name = "small_image_url") val smallImageUrl: String? = null,
    @Json(name = "large_image_url") val largeImageUrl: String?
)

object CoverUrlUtils {
    private val PLACEHOLDER_MARKERS = listOf(
        "qm_50.gif",
        "questionmark_23.gif",
        "apple-touch-icon"
    )

    fun normalizeCoverUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val httpsUrl = when {
            trimmed.startsWith("https://", ignoreCase = true) ->
                "https://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) ->
                "https://" + trimmed.substring(7)
            trimmed.startsWith("//") ->
                "https:$trimmed"
            else -> return null
        }
        val withoutFragment = httpsUrl.substringBefore('#')
        val authorityEnd = withoutFragment.indexOf('/', startIndex = 8)
        val canonicalUrl = if (authorityEnd > 8) {
            val hostPart = withoutFragment.substring(8, authorityEnd).lowercase(Locale.ROOT)
            val pathAndQuery = withoutFragment.substring(authorityEnd)
            "https://$hostPart$pathAndQuery"
        } else {
            "https://" + withoutFragment.substring(8).lowercase(Locale.ROOT)
        }
        val lower = canonicalUrl.lowercase(Locale.ROOT)
        if (PLACEHOLDER_MARKERS.any { lower.contains(it) }) {
            return null
        }
        return canonicalUrl
    }

    fun selectBestCoverUrl(response: JikanAnimeResponse?): String? =
        selectCoverCandidates(response).firstOrNull()

    fun selectCoverCandidates(response: JikanAnimeResponse?): List<String> {
        val images = response?.data?.images ?: return emptyList()
        val rawCandidates = listOf(
            images.jpg?.largeImageUrl,
            images.jpg?.imageUrl,
            images.webp?.largeImageUrl,
            images.webp?.imageUrl,
            images.jpg?.smallImageUrl,
            images.webp?.smallImageUrl
        )
        return rawCandidates.mapNotNull { normalizeCoverUrl(it) }.distinct()
    }
}

interface JikanApiService {

    @GET("anime/{id}")
    suspend fun getAnimeById(@Path("id") animeId: Int): JikanAnimeResponse

    companion object {
        private const val BASE_URL = "https://api.jikan.moe/v4/"

        fun defaultOkHttpClient(): OkHttpClient {
            val userAgent = "AniMend/${BuildConfig.VERSION_NAME} (Android)"
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor { chain ->
                    val request = chain.request().newBuilder()
                        .header("Accept", "application/json")
                        .header("User-Agent", userAgent)
                        .build()
                    chain.proceed(request)
                }
                .build()
        }

        fun create(
            baseUrl: String = BASE_URL,
            client: OkHttpClient = defaultOkHttpClient()
        ): JikanApiService {
            return Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create())
                .build()
                .create(JikanApiService::class.java)
        }
    }
}
