package com.example.data.update

import android.util.JsonReader
import android.util.JsonToken
import com.example.data.catalog.remote.CatalogUrlValidator
import com.example.data.catalog.remote.GitHubReleaseAsset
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

internal data class GitHubAppReleaseEntry(
    val tagName: String,
    val name: String?,
    val draft: Boolean,
    val prerelease: Boolean,
    val publishedAt: String?,
    val body: String?,
    val assets: List<GitHubReleaseAsset>
)

/**
 * Queries public GitHub Releases for stable AniMend APK releases (`draft == false && !prerelease`),
 * skipping catalog-data releases or ZIP-only releases and validating numeric `versionCode` + SHA-256.
 */
class GitHubAppReleaseClient(
    private val config: AppUpdateConfig,
    private val httpClient: OkHttpClient,
    private val connectivityMonitor: ConnectivityMonitor
) {

    suspend fun findLatestCompatibleRelease(
        currentVersionCode: Int,
        currentVersionName: String,
        nowMs: Long
    ): AppUpdateDiscoveryResult = withContext(Dispatchers.IO) {
        if (!connectivityMonitor.isCurrentlyOnline()) {
            return@withContext AppUpdateDiscoveryResult.Failed(
                AppUpdateFailure.NetworkUnavailable(
                    "Connect to the internet to check for AniMend updates."
                )
            )
        }

        val releasesUrl = buildReleasesUrl()
            ?: return@withContext AppUpdateDiscoveryResult.Failed(
                AppUpdateFailure.InvalidMetadata("Invalid GitHub Releases URL configuration.")
            )

        val entries = when (val fetched = fetchReleases(releasesUrl)) {
            is InternalResult.Error -> return@withContext AppUpdateDiscoveryResult.Failed(fetched.failure)
            is InternalResult.Ok -> fetched.value
        }

        val stableEntries = entries.filter { entry ->
            !entry.draft && !entry.prerelease && !isPrereleaseTag(entry.tagName)
        }

        val candidateReleases = ArrayList<RemoteAppRelease>()
        var sawMalformedApkRelease = false
        var lastApkMetadataError: AppUpdateFailure? = null

        for (entry in stableEntries) {
            val apkAsset = entry.assets.firstOrNull { asset ->
                asset.name.endsWith(".apk", ignoreCase = true) &&
                    CatalogUrlValidator.isSafeAssetName(asset.name)
            } ?: continue

            val parsedRelease = resolveRemoteAppRelease(entry, apkAsset)
            when (parsedRelease) {
                is InternalResult.Ok -> candidateReleases.add(parsedRelease.value)
                is InternalResult.Error -> {
                    sawMalformedApkRelease = true
                    lastApkMetadataError = parsedRelease.failure
                }
            }
        }

        val bestNewer = candidateReleases
            .filter { it.versionCode > currentVersionCode }
            .maxByOrNull { it.versionCode }

        if (bestNewer != null) {
            return@withContext AppUpdateDiscoveryResult.UpdateAvailable(
                release = bestNewer,
                checkedAtMs = nowMs
            )
        }

        if (candidateReleases.isEmpty() && sawMalformedApkRelease && lastApkMetadataError != null) {
            return@withContext AppUpdateDiscoveryResult.Failed(lastApkMetadataError)
        }

        AppUpdateDiscoveryResult.UpToDate(
            currentVersionCode = currentVersionCode,
            currentVersionName = currentVersionName,
            checkedAtMs = nowMs
        )
    }

    private fun resolveRemoteAppRelease(
        entry: GitHubAppReleaseEntry,
        apkAsset: GitHubReleaseAsset
    ): InternalResult<RemoteAppRelease> {
        val apkUrlCheck = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = apkAsset.browserDownloadUrl,
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (apkUrlCheck.isFailure) {
            return InternalResult.Error(
                AppUpdateFailure.InvalidMetadata(
                    apkUrlCheck.exceptionOrNull()?.message ?: "Unsafe APK download URL."
                )
            )
        }
        if (apkAsset.size <= 0L || apkAsset.size > config.maxApkBytes) {
            return InternalResult.Error(
                AppUpdateFailure.PackageTooLarge(
                    "Release APK '${apkAsset.name}' size (${apkAsset.size} bytes) is outside allowed bounds."
                )
            )
        }

        val footer = PatchNotesParser.extractMetadataFooter(entry.body)
        val versionCode = footer.versionCode
            ?: return InternalResult.Error(
                AppUpdateFailure.InvalidMetadata(
                    "Release '${entry.tagName}' does not expose numeric versionCode metadata."
                )
            )
        if (versionCode <= 0) {
            return InternalResult.Error(
                AppUpdateFailure.InvalidMetadata("Release '${entry.tagName}' has non-positive versionCode.")
            )
        }

        val resolvedVersionName = footer.versionName
            ?: entry.tagName.trim().removePrefix("v").takeIf { it.isNotBlank() }
            ?: return InternalResult.Error(
                AppUpdateFailure.InvalidMetadata("Release '${entry.tagName}' is missing versionName.")
            )

        val expectedSha256 = resolveSha256(entry, apkAsset, footer.sha256)
        val shaHex = when (expectedSha256) {
            is InternalResult.Error -> return InternalResult.Error(expectedSha256.failure)
            is InternalResult.Ok -> expectedSha256.value
        }

        val notes = PatchNotesParser.parseReleaseBody(
            markdown = entry.body,
            versionName = resolvedVersionName,
            versionCode = versionCode,
            publishedAt = entry.publishedAt
        )

        return InternalResult.Ok(
            RemoteAppRelease(
                versionCode = versionCode,
                versionName = resolvedVersionName,
                tagName = entry.tagName,
                publishedAt = entry.publishedAt,
                apkAssetName = apkAsset.name,
                apkDownloadUrl = apkUrlCheck.getOrThrow().toString(),
                apkSizeBytes = apkAsset.size,
                expectedSha256 = shaHex,
                releaseNotes = notes
            )
        )
    }

    private fun resolveSha256(
        entry: GitHubAppReleaseEntry,
        apkAsset: GitHubReleaseAsset,
        footerSha256: String?
    ): InternalResult<String> {
        val shaAsset = entry.assets.firstOrNull { asset ->
            asset.name.equals("${apkAsset.name}.sha256", ignoreCase = true) ||
                asset.name.equals("${apkAsset.name}.sha256.txt", ignoreCase = true)
        }
        if (shaAsset != null) {
            val shaUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                rawUrl = shaAsset.browserDownloadUrl,
                allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
            )
            if (shaUrlCheck.isFailure) {
                return InternalResult.Error(
                    AppUpdateFailure.InvalidMetadata("Invalid checksum asset URL for '${shaAsset.name}'.")
                )
            }
            if (shaAsset.size > config.maxChecksumAssetBytes) {
                return InternalResult.Error(
                    AppUpdateFailure.InvalidMetadata("Checksum asset '${shaAsset.name}' exceeds size limit.")
                )
            }
            val textResult = fetchBoundedText(shaUrlCheck.getOrThrow().toString(), config.maxChecksumAssetBytes)
            when (textResult) {
                is InternalResult.Error -> return InternalResult.Error(textResult.failure)
                is InternalResult.Ok -> {
                    val parsed = SHA256_TOKEN_REGEX.find(textResult.value)?.groupValues?.getOrNull(1)?.lowercase()
                    if (parsed != null) {
                        return InternalResult.Ok(parsed)
                    }
                    return InternalResult.Error(
                        AppUpdateFailure.InvalidMetadata("Checksum asset '${shaAsset.name}' did not contain a valid SHA-256 digest.")
                    )
                }
            }
        }

        if (footerSha256 != null && SHA256_EXACT_REGEX.matches(footerSha256)) {
            return InternalResult.Ok(footerSha256.lowercase())
        }

        return InternalResult.Error(
            AppUpdateFailure.InvalidMetadata(
                "Release '${entry.tagName}' does not provide a verifiable SHA-256 checksum for '${apkAsset.name}'."
            )
        )
    }

    private fun buildReleasesUrl(): String? {
        val base = config.apiBaseUrl.trim().toHttpUrlOrNull() ?: return null
        val check = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = base.toString(),
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (check.isFailure) return null
        return base.newBuilder()
            .addPathSegment("repos")
            .addPathSegment(config.owner.trim())
            .addPathSegment(config.repository.trim())
            .addPathSegment("releases")
            .addQueryParameter("per_page", config.maxReleasesToInspect.toString())
            .build()
            .toString()
    }

    private fun fetchReleases(url: String): InternalResult<List<GitHubAppReleaseEntry>> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return InternalResult.Error(classifyHttpFailure(response.code, response.header("X-RateLimit-Remaining")))
                }
                val finalUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalUrlCheck.isFailure) {
                    return InternalResult.Error(
                        AppUpdateFailure.InvalidMetadata("Unsafe redirect target from GitHub Releases endpoint.")
                    )
                }
                val body = response.body ?: return InternalResult.Error(
                    AppUpdateFailure.DownloadInterrupted("GitHub Releases returned an empty response body.")
                )
                val contentLength = body.contentLength()
                if (contentLength > MAX_RELEASES_API_BYTES) {
                    return InternalResult.Error(
                        AppUpdateFailure.PackageTooLarge("GitHub Releases API response exceeds safety ceiling.")
                    )
                }
                parseReleasesJson(SizeLimitedInputStream(body.byteStream(), MAX_RELEASES_API_BYTES))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            InternalResult.Error(classifyIoFailure(ioe, "Unable to reach GitHub Releases"))
        }
    }

    private fun fetchBoundedText(url: String, maxBytes: Long): InternalResult<String> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/plain, application/octet-stream")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return InternalResult.Error(classifyHttpFailure(response.code, response.header("X-RateLimit-Remaining")))
                }
                val finalCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalCheck.isFailure) {
                    return InternalResult.Error(
                        AppUpdateFailure.InvalidMetadata("Unsafe redirect URL for checksum asset.")
                    )
                }
                val body = response.body ?: return InternalResult.Error(
                    AppUpdateFailure.DownloadInterrupted("Empty checksum asset response.")
                )
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                var total = 0L
                body.byteStream().use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            return InternalResult.Error(
                                AppUpdateFailure.InvalidMetadata("Checksum asset exceeded $maxBytes bytes.")
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                InternalResult.Ok(out.toByteArray().toString(Charsets.UTF_8))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            InternalResult.Error(classifyIoFailure(ioe, "Failed to download release checksum"))
        }
    }

    private fun parseReleasesJson(inputStream: InputStream): InternalResult<List<GitHubAppReleaseEntry>> {
        return try {
            JsonReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                    return InternalResult.Error(
                        AppUpdateFailure.InvalidMetadata("GitHub Releases response must be a JSON array.")
                    )
                }
                val releases = ArrayList<GitHubAppReleaseEntry>()
                reader.beginArray()
                while (reader.hasNext()) {
                    releases.add(readSingleRelease(reader))
                }
                reader.endArray()
                InternalResult.Ok(releases)
            }
        } catch (e: SizeLimitExceededException) {
            InternalResult.Error(
                AppUpdateFailure.PackageTooLarge("GitHub Releases response exceeded $MAX_RELEASES_API_BYTES bytes.")
            )
        } catch (e: InvalidReleasePayloadException) {
            InternalResult.Error(AppUpdateFailure.InvalidMetadata(e.message))
        } catch (e: Exception) {
            when (e) {
                is EOFException,
                is IllegalStateException,
                is NumberFormatException -> InternalResult.Error(
                    AppUpdateFailure.InvalidMetadata("Malformed GitHub Releases JSON: ${e.message ?: e.javaClass.simpleName}")
                )
                is IOException -> InternalResult.Error(
                    classifyIoFailure(e, "Interrupted reading GitHub Releases response")
                )
                else -> throw e
            }
        }
    }

    private fun readSingleRelease(reader: JsonReader): GitHubAppReleaseEntry {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw InvalidReleasePayloadException("Each release entry must be a JSON object.")
        }
        var tagName: String? = null
        var name: String? = null
        var draft = false
        var prerelease = false
        var publishedAt: String? = null
        var body: String? = null
        val assets = ArrayList<GitHubReleaseAsset>()

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "tag_name" -> tagName = readNullableString(reader)
                "name" -> name = readNullableString(reader)
                "draft" -> draft = readBooleanOrDefault(reader, false)
                "prerelease" -> prerelease = readBooleanOrDefault(reader, false)
                "published_at" -> publishedAt = readNullableString(reader)
                "body" -> body = readNullableString(reader)
                "assets" -> readAssetsArray(reader, assets)
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        val resolvedTag = tagName?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw InvalidReleasePayloadException("GitHub release entry is missing 'tag_name'.")

        return GitHubAppReleaseEntry(
            tagName = resolvedTag,
            name = name,
            draft = draft,
            prerelease = prerelease,
            publishedAt = publishedAt,
            body = body,
            assets = assets
        )
    }

    private fun readAssetsArray(reader: JsonReader, out: MutableList<GitHubReleaseAsset>) {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return
        }
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw InvalidReleasePayloadException("Release 'assets' must be a JSON array.")
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw InvalidReleasePayloadException("Release asset must be a JSON object.")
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

    private fun isPrereleaseTag(tagName: String): Boolean {
        val lower = tagName.lowercase()
        return lower.contains("-alpha") ||
            lower.contains("-beta") ||
            lower.contains("-rc") ||
            lower.contains("prerelease")
    }

    private fun classifyHttpFailure(code: Int, rateRemaining: String?): AppUpdateFailure {
        if (code == 429 || (code == 403 && rateRemaining == "0")) {
            return AppUpdateFailure.RateLimited(
                "GitHub update check rate-limited (HTTP $code). Please try again later."
            )
        }
        if (code == 404) {
            return AppUpdateFailure.HttpFailure(
                httpCode = 404,
                message = "No published app releases found yet (HTTP 404)."
            )
        }
        return AppUpdateFailure.HttpFailure(
            httpCode = code,
            message = "Update server returned HTTP $code."
        )
    }

    private fun classifyIoFailure(ioe: IOException, prefix: String): AppUpdateFailure {
        return if (!connectivityMonitor.isCurrentlyOnline() || ioe is UnknownHostException) {
            AppUpdateFailure.NetworkUnavailable("$prefix: network unavailable.")
        } else {
            AppUpdateFailure.DownloadInterrupted("$prefix: ${ioe.message ?: ioe.javaClass.simpleName}")
        }
    }

    private fun readNullableString(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.NULL -> {
            reader.nextNull()
            null
        }
        JsonToken.STRING -> reader.nextString()
        else -> throw InvalidReleasePayloadException("Expected string in GitHub Releases JSON.")
    }

    private fun readBooleanOrDefault(reader: JsonReader, default: Boolean): Boolean = when (reader.peek()) {
        JsonToken.NULL -> {
            reader.nextNull()
            default
        }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        else -> throw InvalidReleasePayloadException("Expected boolean in GitHub Releases JSON.")
    }

    private fun readLongOrDefault(reader: JsonReader, default: Long): Long = when (reader.peek()) {
        JsonToken.NULL -> {
            reader.nextNull()
            default
        }
        JsonToken.NUMBER -> reader.nextLong()
        else -> throw InvalidReleasePayloadException("Expected integer in GitHub Releases JSON.")
    }

    private sealed interface InternalResult<out T> {
        data class Ok<T>(val value: T) : InternalResult<T>
        data class Error(val failure: AppUpdateFailure) : InternalResult<Nothing>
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
        private const val MAX_RELEASES_API_BYTES = 2L * 1024L * 1024L
        private val SHA256_TOKEN_REGEX = Regex("""\b([0-9a-fA-F]{64})\b""")
        private val SHA256_EXACT_REGEX = Regex("""^[0-9a-fA-F]{64}$""")
    }
}
