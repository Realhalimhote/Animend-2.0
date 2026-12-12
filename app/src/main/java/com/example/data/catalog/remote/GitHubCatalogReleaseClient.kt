package com.example.data.catalog.remote

import android.util.JsonReader
import android.util.JsonToken
import com.example.data.remote.ConnectivityMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.UnknownHostException

data class GitHubReleaseAsset(
    val name: String,
    val browserDownloadUrl: String,
    val size: Long
)

data class GitHubRelease(
    val tagName: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val publishedAt: String?,
    val assets: List<GitHubReleaseAsset>
)

data class DiscoveredReleaseManifest(
    val release: GitHubRelease,
    val manifestAsset: GitHubReleaseAsset,
    val manifest: RemoteCatalogManifest
)

sealed interface ReleaseDiscoveryResult {
    data class Found(val discovered: DiscoveredReleaseManifest) : ReleaseDiscoveryResult
    data class Failed(val failure: CatalogUpdateFailure) : ReleaseDiscoveryResult
}

/**
 * Unauthenticated public GitHub Releases discovery client.
 * Queries `GET /repos/{owner}/{repo}/releases`, discovers the release containing the manifest asset,
 * and downloads + validates the manifest within strict size and timeout bounds.
 */
class GitHubCatalogReleaseClient(
    private val config: CatalogReleaseConfig,
    private val httpClient: OkHttpClient,
    private val connectivityMonitor: ConnectivityMonitor
) {

    suspend fun discoverLatestManifest(): ReleaseDiscoveryResult = withContext(Dispatchers.IO) {
        if (!connectivityMonitor.isCurrentlyOnline()) {
            return@withContext ReleaseDiscoveryResult.Failed(
                CatalogUpdateFailure.NetworkUnavailable(
                    "Cannot check for catalogue updates while offline."
                )
            )
        }

        val releasesUrl = buildReleasesUrl()
            ?: return@withContext ReleaseDiscoveryResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "Invalid GitHub API base URL: '${config.apiBaseUrl}'."
                )
            )

        val releasesResult = fetchReleases(releasesUrl)
        val releases = when (releasesResult) {
            is InternalResult.Error -> return@withContext ReleaseDiscoveryResult.Failed(releasesResult.failure)
            is InternalResult.Ok -> releasesResult.value
        }

        val publishedReleases = releases.filter { release ->
            !release.draft &&
                (config.includePrereleases || (!release.prerelease && !isTestOrPrereleaseTag(release.tagName)))
        }
        if (publishedReleases.isEmpty()) {
            return@withContext ReleaseDiscoveryResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "No published GitHub releases found for ${config.owner}/${config.repository}."
                )
            )
        }

        val targetRelease = publishedReleases.firstOrNull { release ->
            release.assets.any { it.name == config.manifestAssetName }
        } ?: return@withContext ReleaseDiscoveryResult.Failed(
            CatalogUpdateFailure.InvalidPackageMetadata(
                "No published GitHub release contains manifest asset '${config.manifestAssetName}'."
            )
        )

        val manifestAsset = targetRelease.assets.first { it.name == config.manifestAssetName }
        val manifestUrlCheck = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = manifestAsset.browserDownloadUrl,
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (manifestUrlCheck.isFailure) {
            return@withContext ReleaseDiscoveryResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    manifestUrlCheck.exceptionOrNull()?.message
                        ?: "Invalid manifest asset download URL."
                )
            )
        }
        if (manifestAsset.size > config.maxManifestBytes) {
            return@withContext ReleaseDiscoveryResult.Failed(
                CatalogUpdateFailure.PackageTooLarge(
                    reportedOrReadBytes = manifestAsset.size,
                    maxAllowedBytes = config.maxManifestBytes,
                    message = "Remote manifest asset '${manifestAsset.name}' (${manifestAsset.size} bytes) " +
                        "exceeds limit (${config.maxManifestBytes} bytes)."
                )
            )
        }

        val manifestBytes = when (val bytesRes = fetchBoundedManifestBytes(manifestUrlCheck.getOrThrow().toString())) {
            is InternalResult.Error -> return@withContext ReleaseDiscoveryResult.Failed(bytesRes.failure)
            is InternalResult.Ok -> bytesRes.value
        }

        when (
            val parsed = RemoteCatalogManifestParser.parse(
                inputStream = manifestBytes.inputStream(),
                allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
            )
        ) {
            is ManifestParseResult.Invalid -> ReleaseDiscoveryResult.Failed(parsed.failure)
            is ManifestParseResult.Valid -> ReleaseDiscoveryResult.Found(
                DiscoveredReleaseManifest(
                    release = targetRelease,
                    manifestAsset = manifestAsset,
                    manifest = parsed.manifest
                )
            )
        }
    }

    private fun buildReleasesUrl(): String? {
        val base = config.apiBaseUrl.trim().toHttpUrlOrNull() ?: return null
        val urlCheck = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = base.toString(),
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (urlCheck.isFailure) return null
        return base.newBuilder()
            .addPathSegment("repos")
            .addPathSegment(config.owner.trim())
            .addPathSegment(config.repository.trim())
            .addPathSegment("releases")
            .addQueryParameter("per_page", config.maxReleasesToInspect.toString())
            .build()
            .toString()
    }

    private fun fetchReleases(url: String): InternalResult<List<GitHubRelease>> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.HttpFailure(
                            httpCode = response.code,
                            url = url,
                            message = "GitHub Releases API returned HTTP ${response.code}."
                        )
                    )
                }
                val finalUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalUrlCheck.isFailure) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            finalUrlCheck.exceptionOrNull()?.message ?: "Unsafe redirect URL from releases endpoint."
                        )
                    )
                }
                val body = response.body ?: return InternalResult.Error(
                    CatalogUpdateFailure.DownloadInterrupted("GitHub Releases API returned an empty response body.")
                )
                val contentLength = body.contentLength()
                if (contentLength > MAX_RELEASES_API_BYTES) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.PackageTooLarge(
                            reportedOrReadBytes = contentLength,
                            maxAllowedBytes = MAX_RELEASES_API_BYTES,
                            message = "GitHub Releases API response ($contentLength bytes) exceeds safety limit."
                        )
                    )
                }
                val boundedStream = SizeLimitedInputStream(body.byteStream(), MAX_RELEASES_API_BYTES)
                parseReleasesJson(boundedStream)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            InternalResult.Error(classifyIoFailure(ioe, "Failed to query GitHub Releases"))
        }
    }

    private fun parseReleasesJson(inputStream: InputStream): InternalResult<List<GitHubRelease>> {
        return try {
            JsonReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            "GitHub Releases API response must be a JSON array."
                        )
                    )
                }
                val releases = ArrayList<GitHubRelease>()
                reader.beginArray()
                while (reader.hasNext()) {
                    releases.add(readSingleRelease(reader))
                }
                reader.endArray()
                InternalResult.Ok(releases)
            }
        } catch (e: SizeLimitExceededException) {
            InternalResult.Error(
                CatalogUpdateFailure.PackageTooLarge(
                    reportedOrReadBytes = e.bytesRead,
                    maxAllowedBytes = MAX_RELEASES_API_BYTES,
                    message = "GitHub Releases API response exceeded ${MAX_RELEASES_API_BYTES} bytes."
                )
            )
        } catch (e: InvalidReleasePayloadException) {
            InternalResult.Error(
                CatalogUpdateFailure.InvalidPackageMetadata(e.message)
            )
        } catch (e: Exception) {
            when (e) {
                is EOFException,
                is IllegalStateException,
                is NumberFormatException -> InternalResult.Error(
                    CatalogUpdateFailure.InvalidPackageMetadata(
                        "Malformed GitHub Releases JSON: ${e.message ?: e.javaClass.simpleName}"
                    )
                )
                is IOException -> InternalResult.Error(
                    classifyIoFailure(e, "Interrupted while reading GitHub Releases API response")
                )
                else -> throw e
            }
        }
    }

    private fun readSingleRelease(reader: JsonReader): GitHubRelease {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw InvalidReleasePayloadException("Each GitHub release entry must be a JSON object.")
        }
        var tagName: String? = null
        var draft = false
        var prerelease = false
        var publishedAt: String? = null
        val assets = ArrayList<GitHubReleaseAsset>()

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "tag_name" -> tagName = readNullableString(reader)
                "draft" -> draft = readBooleanOrDefault(reader, false)
                "prerelease" -> prerelease = readBooleanOrDefault(reader, false)
                "published_at" -> publishedAt = readNullableString(reader)
                "assets" -> readAssetsArray(reader, assets)
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        val resolvedTag = tagName?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw InvalidReleasePayloadException("GitHub release entry is missing 'tag_name'.")

        return GitHubRelease(
            tagName = resolvedTag,
            draft = draft,
            prerelease = prerelease,
            publishedAt = publishedAt,
            assets = assets
        )
    }

    private fun readAssetsArray(reader: JsonReader, out: MutableList<GitHubReleaseAsset>) {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return
        }
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw InvalidReleasePayloadException("GitHub release 'assets' must be a JSON array.")
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw InvalidReleasePayloadException("Each GitHub release asset must be a JSON object.")
            }
            var name: String? = null
            var downloadUrl: String? = null
            var size = 0L

            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "name" -> name = readNullableString(reader)
                    "browser_download_url" -> downloadUrl = readNullableString(reader)
                    "size" -> size = readLongOrDefault(reader, 0L)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
            val cleanUrl = downloadUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanName != null && cleanUrl != null) {
                out.add(
                    GitHubReleaseAsset(
                        name = cleanName,
                        browserDownloadUrl = cleanUrl,
                        size = size
                    )
                )
            }
        }
        reader.endArray()
    }

    private fun fetchBoundedManifestBytes(url: String): InternalResult<ByteArray> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.HttpFailure(
                            httpCode = response.code,
                            url = url,
                            message = "Manifest download returned HTTP ${response.code}."
                        )
                    )
                }
                val finalUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalUrlCheck.isFailure) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            finalUrlCheck.exceptionOrNull()?.message ?: "Unsafe redirect URL for manifest."
                        )
                    )
                }
                val body = response.body ?: return InternalResult.Error(
                    CatalogUpdateFailure.DownloadInterrupted("Manifest response body was empty.")
                )
                val contentLength = body.contentLength()
                if (contentLength > config.maxManifestBytes) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.PackageTooLarge(
                            reportedOrReadBytes = contentLength,
                            maxAllowedBytes = config.maxManifestBytes,
                            message = "Manifest Content-Length ($contentLength bytes) exceeds limit " +
                                "(${config.maxManifestBytes} bytes)."
                        )
                    )
                }

                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var totalRead = 0L
                body.byteStream().use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        totalRead += read
                        if (totalRead > config.maxManifestBytes) {
                            return InternalResult.Error(
                                CatalogUpdateFailure.PackageTooLarge(
                                    reportedOrReadBytes = totalRead,
                                    maxAllowedBytes = config.maxManifestBytes,
                                    message = "Manifest payload exceeded maximum size (${config.maxManifestBytes} bytes)."
                                )
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                if (contentLength >= 0L && totalRead != contentLength) {
                    return InternalResult.Error(
                        CatalogUpdateFailure.DownloadInterrupted(
                            "Manifest download truncated: expected $contentLength bytes, received $totalRead bytes."
                        )
                    )
                }
                InternalResult.Ok(out.toByteArray())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            InternalResult.Error(classifyIoFailure(ioe, "Manifest download interrupted"))
        }
    }

    private fun classifyIoFailure(ioe: IOException, prefix: String): CatalogUpdateFailure {
        return if (!connectivityMonitor.isCurrentlyOnline() || ioe is UnknownHostException) {
            CatalogUpdateFailure.NetworkUnavailable("$prefix: network unavailable (${ioe.message ?: "offline"}). ")
        } else {
            CatalogUpdateFailure.DownloadInterrupted("$prefix: ${ioe.message ?: ioe.javaClass.simpleName}")
        }
    }

    private fun readNullableString(reader: JsonReader): String? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> reader.nextString()
            else -> throw InvalidReleasePayloadException("Expected string or null in GitHub release JSON.")
        }
    }

    private fun readBooleanOrDefault(reader: JsonReader, default: Boolean): Boolean {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                default
            }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            else -> throw InvalidReleasePayloadException("Expected boolean in GitHub release JSON.")
        }
    }

    private fun readLongOrDefault(reader: JsonReader, default: Long): Long {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                default
            }
            JsonToken.NUMBER -> reader.nextLong()
            else -> throw InvalidReleasePayloadException("Expected integer in GitHub release JSON.")
        }
    }

    private sealed interface InternalResult<out T> {
        data class Ok<T>(val value: T) : InternalResult<T>
        data class Error(val failure: CatalogUpdateFailure) : InternalResult<Nothing>
    }

    private class InvalidReleasePayloadException(override val message: String) : IllegalArgumentException(message)

    private class SizeLimitExceededException(val bytesRead: Long) : IOException("Stream exceeded $bytesRead bytes")

    private class SizeLimitedInputStream(
        delegate: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(delegate) {
        private var totalRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                totalRead++
                if (totalRead > maxBytes) throw SizeLimitExceededException(totalRead)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                totalRead += count
                if (totalRead > maxBytes) throw SizeLimitExceededException(totalRead)
            }
            return count
        }
    }

    companion object {
        private const val MAX_RELEASES_API_BYTES = 2L * 1024L * 1024L // 2 MiB safety ceiling for releases list

        internal fun isTestOrPrereleaseTag(tagName: String): Boolean {
            val lower = tagName.trim().lowercase()
            return lower.startsWith("catalog-test-") ||
                lower.startsWith("test-") ||
                lower.contains("-test") ||
                lower.contains("-alpha") ||
                lower.contains("-beta") ||
                lower.contains("-rc") ||
                lower.contains("prerelease") ||
                lower.contains("staging")
        }
    }
}
