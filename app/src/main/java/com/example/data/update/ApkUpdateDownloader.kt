package com.example.data.update

import com.example.data.catalog.remote.CatalogUrlValidator
import com.example.data.remote.ConnectivityMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.UnknownHostException
import java.security.MessageDigest

/**
 * Memory-bounded streaming APK downloader using an 8 KiB buffer and incremental SHA-256 verification.
 * Cleans up partial and mismatched files immediately before ever exposing an APK to installation.
 */
class ApkUpdateDownloader(
    private val updatesDir: File,
    private val config: AppUpdateConfig,
    private val httpClient: OkHttpClient,
    private val connectivityMonitor: ConnectivityMonitor
) {

    suspend fun downloadAndVerifyApk(
        release: RemoteAppRelease,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ApkDownloadResult = withContext(Dispatchers.IO) {
        if (!connectivityMonitor.isCurrentlyOnline()) {
            return@withContext ApkDownloadResult.Failed(
                AppUpdateFailure.NetworkUnavailable("Connect to the internet to download the update APK.")
            )
        }

        val initialUrlCheck = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = release.apkDownloadUrl,
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (initialUrlCheck.isFailure) {
            return@withContext ApkDownloadResult.Failed(
                AppUpdateFailure.InvalidMetadata(
                    initialUrlCheck.exceptionOrNull()?.message ?: "Unsafe APK download URL."
                )
            )
        }

        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return@withContext ApkDownloadResult.Failed(
                AppUpdateFailure.DownloadInterrupted("Unable to prepare update cache directory.")
            )
        }

        val safeBaseName = CatalogUrlValidator.sanitizeFileComponent(release.apkAssetName)
        val targetFile = File(updatesDir, "${release.versionCode}_$safeBaseName")
        val tempFile = File(updatesDir, "${release.versionCode}_$safeBaseName.part")

        cleanupStalePartFiles(except = tempFile)
        if (tempFile.exists()) {
            tempFile.delete()
        }

        // Reuse already-downloaded APK only if its SHA-256 matches the expected release hash
        if (targetFile.isFile) {
            val cachedDigest = computeFileSha256(targetFile)
            if (cachedDigest.equals(release.expectedSha256, ignoreCase = true)) {
                val len = targetFile.length()
                onProgress(len, len)
                return@withContext ApkDownloadResult.Verified(
                    apkFilePath = targetFile.absolutePath,
                    sha256Hex = cachedDigest,
                    bytesDownloaded = len
                )
            } else {
                targetFile.delete()
            }
        }

        val request = Request.Builder()
            .url(initialUrlCheck.getOrThrow())
            .header("Accept", "application/vnd.android.package-archive, application/octet-stream")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        var succeeded = false
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val code = response.code
                    return@withContext ApkDownloadResult.Failed(
                        if (code == 429 || (code == 403 && response.header("X-RateLimit-Remaining") == "0")) {
                            AppUpdateFailure.RateLimited("Download rate-limited by GitHub (HTTP $code).")
                        } else {
                            AppUpdateFailure.HttpFailure(
                                httpCode = code,
                                message = "Failed to download APK (HTTP $code)."
                            )
                        }
                    )
                }

                val finalUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalUrlCheck.isFailure) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.InvalidMetadata("APK redirect target failed HTTPS security validation.")
                    )
                }

                val body = response.body ?: return@withContext ApkDownloadResult.Failed(
                    AppUpdateFailure.DownloadInterrupted("APK download returned an empty body.")
                )

                val contentLength = body.contentLength()
                if (contentLength > config.maxApkBytes) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.PackageTooLarge(
                            "APK size ($contentLength bytes) exceeds safety limit (${config.maxApkBytes} bytes)."
                        )
                    )
                }

                val expectedTotal = when {
                    contentLength > 0L -> contentLength
                    release.apkSizeBytes > 0L -> release.apkSizeBytes
                    else -> -1L
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var totalRead = 0L
                var lastProgressBytes = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read > 0) {
                                totalRead += read
                                if (totalRead > config.maxApkBytes) {
                                    return@withContext ApkDownloadResult.Failed(
                                        AppUpdateFailure.PackageTooLarge(
                                            "APK download exceeded safety limit (${config.maxApkBytes} bytes)."
                                        )
                                    )
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                                if (totalRead - lastProgressBytes >= PROGRESS_STEP_BYTES) {
                                    lastProgressBytes = totalRead
                                    onProgress(totalRead, expectedTotal)
                                }
                            }
                        }
                        output.flush()
                    }
                }

                if (contentLength >= 0L && totalRead != contentLength) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.DownloadInterrupted(
                            "APK download truncated: expected $contentLength bytes, received $totalRead bytes."
                        )
                    )
                }
                if (totalRead <= 0L) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.DownloadInterrupted("Downloaded APK file was empty.")
                    )
                }

                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha256.equals(release.expectedSha256, ignoreCase = true)) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.ChecksumMismatch(
                            expectedSha256 = release.expectedSha256,
                            actualSha256 = actualSha256,
                            message = "APK SHA-256 verification failed. The downloaded file was discarded."
                        )
                    )
                }

                if (targetFile.exists()) {
                    targetFile.delete()
                }
                if (!tempFile.renameTo(targetFile)) {
                    return@withContext ApkDownloadResult.Failed(
                        AppUpdateFailure.DownloadInterrupted("Failed to finalize downloaded APK file.")
                    )
                }
                onProgress(totalRead, totalRead)
                succeeded = true
                ApkDownloadResult.Verified(
                    apkFilePath = targetFile.absolutePath,
                    sha256Hex = actualSha256,
                    bytesDownloaded = totalRead
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            val failure = if (!connectivityMonitor.isCurrentlyOnline() || ioe is UnknownHostException) {
                AppUpdateFailure.NetworkUnavailable("APK download interrupted while offline.")
            } else {
                AppUpdateFailure.DownloadInterrupted("APK download interrupted: ${ioe.message ?: "network error"}")
            }
            ApkDownloadResult.Failed(failure)
        } finally {
            if (!succeeded) {
                tempFile.delete()
                targetFile.delete()
            }
        }
    }

    fun cleanupObsoleteApks(currentVersionCode: Int) {
        if (!updatesDir.isDirectory) return
        updatesDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) {
                file.delete()
                return@forEach
            }
            val prefixVersion = file.name.substringBefore('_').toIntOrNull()
            if (prefixVersion != null && prefixVersion <= currentVersionCode) {
                file.delete()
            }
        }
    }

    fun deleteFileQuietly(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    private fun cleanupStalePartFiles(except: File) {
        updatesDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part") && file != except) {
                file.delete()
            }
        }
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private const val PROGRESS_STEP_BYTES = 64L * 1024L
    }
}
