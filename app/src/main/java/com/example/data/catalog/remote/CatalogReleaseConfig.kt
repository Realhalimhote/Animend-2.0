package com.example.data.catalog.remote

import com.example.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Single maintainable configuration point for public GitHub Releases catalogue update discovery
 * and bounded streaming downloads (Phase C).
 *
 * Uses unauthenticated public GitHub Releases endpoints with no tokens or secrets.
 */
data class CatalogReleaseConfig(
    val owner: String = DEFAULT_OWNER,
    val repository: String = DEFAULT_REPOSITORY,
    val apiBaseUrl: String = DEFAULT_GITHUB_API_BASE_URL,
    val manifestAssetName: String = DEFAULT_MANIFEST_ASSET_NAME,
    val includePrereleases: Boolean = false,
    val maxReleasesToInspect: Int = DEFAULT_MAX_RELEASES_TO_INSPECT,
    val maxManifestBytes: Long = DEFAULT_MAX_MANIFEST_BYTES,
    val maxPackageBytes: Long = DEFAULT_MAX_PACKAGE_BYTES,
    val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
    val writeTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_MS,
    val allowLoopbackHttpForTesting: Boolean = false
) {
    init {
        require(owner.isNotBlank()) { "owner must not be blank" }
        require(repository.isNotBlank()) { "repository must not be blank" }
        require(apiBaseUrl.isNotBlank()) { "apiBaseUrl must not be blank" }
        require(CatalogUrlValidator.isSafeAssetName(manifestAssetName)) {
            "manifestAssetName must be a safe single filename"
        }
        require(maxReleasesToInspect in 1..50) { "maxReleasesToInspect must be between 1 and 50" }
        require(maxManifestBytes > 0L) { "maxManifestBytes must be positive" }
        require(maxPackageBytes > 0L) { "maxPackageBytes must be positive" }
        require(connectTimeoutMs > 0L && readTimeoutMs > 0L && writeTimeoutMs > 0L) {
            "timeouts must be positive"
        }
    }

    companion object {
        const val DEFAULT_OWNER = "Realhalimhote"
        const val DEFAULT_REPOSITORY = "Animend-2.0"
        const val DEFAULT_GITHUB_API_BASE_URL = "https://api.github.com/"
        const val DEFAULT_MANIFEST_ASSET_NAME = "animend-catalog-manifest.json"
        const val DEFAULT_MAX_RELEASES_TO_INSPECT = 10
        const val DEFAULT_MAX_MANIFEST_BYTES = 512L * 1024L // 512 KiB
        const val DEFAULT_MAX_PACKAGE_BYTES = 16L * 1024L * 1024L // 16 MiB
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
        const val DEFAULT_READ_TIMEOUT_MS = 20_000L
        const val DEFAULT_WRITE_TIMEOUT_MS = 20_000L

        fun createHttpClient(
            config: CatalogReleaseConfig,
            userAgent: String = "AniMend/${BuildConfig.VERSION_NAME} (Android)"
        ): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(config.writeTimeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(false)
                .addInterceptor { chain ->
                    val request = chain.request().newBuilder()
                        .header("User-Agent", userAgent)
                        .build()
                    chain.proceed(request)
                }
                .build()
        }
    }
}

internal object CatalogUrlValidator {

    private val SAFE_ASSET_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,159}$")
    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    fun isSafeAssetName(rawName: String?): Boolean {
        val name = rawName?.trim() ?: return false
        if (!SAFE_ASSET_NAME_REGEX.matches(name)) return false
        if (name.contains("..")) return false
        return true
    }

    fun sanitizeFileComponent(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
            .take(80)
        return cleaned.ifEmpty { "pkg" }
    }

    fun validateDownloadUrl(
        rawUrl: String?,
        allowLoopbackHttpForTesting: Boolean
    ): Result<HttpUrl> {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.failure(IllegalArgumentException("Download URL must not be blank."))

        val parsed = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Malformed download URL: '$trimmed'."))

        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return Result.failure(IllegalArgumentException("Download URL must not embed credentials."))
        }

        val host = parsed.host.trim().lowercase(Locale.ROOT)
        if (host.isEmpty()) {
            return Result.failure(IllegalArgumentException("Download URL host must not be empty."))
        }

        val isLoopbackHost = isLoopbackLiteralOrHostname(host)
        if (parsed.scheme.equals("https", ignoreCase = true)) {
            if (!allowLoopbackHttpForTesting && isPrivateOrLocalAddress(host)) {
                return Result.failure(
                    IllegalArgumentException("Download URL host '$host' is a non-public address.")
                )
            }
            return Result.success(parsed)
        }

        if (allowLoopbackHttpForTesting &&
            parsed.scheme.equals("http", ignoreCase = true) &&
            isLoopbackHost
        ) {
            return Result.success(parsed)
        }

        return Result.failure(
            IllegalArgumentException("Download URL must use HTTPS scheme: '$trimmed'.")
        )
    }

    private fun isLoopbackLiteralOrHostname(host: String): Boolean {
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host == "::1" ||
            host == "[::1]"
    }

    private fun isPrivateOrLocalAddress(host: String): Boolean {
        if (isLoopbackLiteralOrHostname(host) || host == "0.0.0.0" || host.endsWith(".local")) {
            return true
        }
        val ipv4Match = IPV4_REGEX.matchEntire(host)
        if (ipv4Match != null) {
            val octets = ipv4Match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
            if (octets.size != 4 || octets.any { it !in 0..255 }) return true
            val (a, b) = octets[0] to octets[1]
            return a == 10 ||
                a == 127 ||
                a == 0 ||
                (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168)
        }
        if (host.contains(':')) {
            val normalized = host.removePrefix("[").removeSuffix("]")
            return normalized == "::1" ||
                normalized == "::" ||
                normalized.startsWith("fe80:") ||
                normalized.startsWith("fc") ||
                normalized.startsWith("fd")
        }
        val literal = runCatching {
            if (host.all { it.isDigit() || it == '.' || it == ':' }) {
                InetAddress.getByName(host)
            } else {
                null
            }
        }.getOrNull()
        if (literal != null) {
            return literal.isAnyLocalAddress ||
                literal.isLoopbackAddress ||
                literal.isLinkLocalAddress ||
                literal.isSiteLocalAddress
        }
        return false
    }
}
