package com.example.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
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
    @Json(name = "large_image_url") val largeImageUrl: String?
)

interface JikanApiService {

    @GET("anime/{id}")
    suspend fun getAnimeById(@Path("id") animeId: Int): JikanAnimeResponse

    companion object {
        private const val BASE_URL = "https://api.jikan.moe/v4/"

        fun create(): JikanApiService {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()

            return Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create())
                .build()
                .create(JikanApiService::class.java)
        }
    }
}
