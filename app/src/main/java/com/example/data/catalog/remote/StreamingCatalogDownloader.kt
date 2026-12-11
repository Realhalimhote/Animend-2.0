package com.example.data.catalog.remote

import com.example.data.catalog.CatalogDeltaManifest
import com.example.data.catalog.CatalogDeltaStreamParser
import com.example.data.catalog.DeltaRejectedException
import com.example.data.catalog.DeltaRejectionReason
import com.example.data.remote.ConnectivityMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/**
 * Memory-efficient streaming HTTP delta downloader (Phase C).
 *
 * Guarantees for 2 GB RAM devices:
 * - Streams HTTP response directly to a confined temporary file using an 8 KiB buffer.
 * - Computes SHA-256 on the fly without materializing package payloads in memory.
 * - Enforces Content-Length, expected sizeBytes, and maxPackageBytes bounds.
 * - Deletes incomplete, oversized, checksum-mismatched, or invalid temp files on any failure.
 * - Validates the downloaded file via [CatalogDeltaStreamParser.validateStream] and checks
 *   sequence compatibility before atomically promoting it and pruning obsolete packages.
 */
class StreamingCatalogDownloader(
    private val updatesDir: File,
    private val config: CatalogReleaseConfig,
    private val httpClient: OkHttpClient,
    private val connectivityMonitor: ConnectivityMonitor,
    private val appVersionCode: Int
) {

    suspend fun downloadAndVerify(
        manifest: RemoteCatalogManifest,
        packageDescriptor: RemoteDeltaPackageDescriptor,
        expectedCurrentCatalogVersion: Int,
        releaseAssetSizeBytes: Long? = null
    ): CatalogPackageDownloadResult = withContext(Dispatchers.IO) {
        if (!connectivityMonitor.isCurrentlyOnline()) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.NetworkUnavailable(
                    "Cannot download catalogue package '${packageDescriptor.packageId}' while offline."
                )
            )
        }

        if (appVersionCode < packageDescriptor.minAppVersionCode ||
            (packageDescriptor.maxAppVersionCode != null && appVersionCode > packageDescriptor.maxAppVersionCode)
        ) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.IncompatibleAppVersion(
                    packageId = packageDescriptor.packageId,
                    minAppVersionCode = packageDescriptor.minAppVersionCode,
                    maxAppVersionCode = packageDescriptor.maxAppVersionCode,
                    currentAppVersionCode = appVersionCode,
                    message = "Package '${packageDescriptor.packageId}' requires appVersionCode in " +
                        "${packageDescriptor.minAppVersionCode}..${packageDescriptor.maxAppVersionCode ?: "∞"}, " +
                        "current is $appVersionCode."
                )
            )
        }

        if (packageDescriptor.requiredBaseSequence != expectedCurrentCatalogVersion ||
            packageDescriptor.targetSequence <= expectedCurrentCatalogVersion
        ) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = expectedCurrentCatalogVersion,
                    requiredBaseSequence = packageDescriptor.requiredBaseSequence,
                    targetSequence = packageDescriptor.targetSequence,
                    message = "Package '${packageDescriptor.packageId}' expects sequence " +
                        "${packageDescriptor.requiredBaseSequence} -> ${packageDescriptor.targetSequence}, " +
                        "but local catalogue is at sequence $expectedCurrentCatalogVersion."
                )
            )
        }

        if (packageDescriptor.sizeBytes > config.maxPackageBytes) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.PackageTooLarge(
                    reportedOrReadBytes = packageDescriptor.sizeBytes,
                    maxAllowedBytes = config.maxPackageBytes,
                    message = "Package '${packageDescriptor.packageId}' size (${packageDescriptor.sizeBytes} bytes) " +
                        "exceeds maxPackageBytes (${config.maxPackageBytes} bytes)."
                )
            )
        }

        if (releaseAssetSizeBytes != null &&
            releaseAssetSizeBytes > 0L &&
            releaseAssetSizeBytes != packageDescriptor.sizeBytes
        ) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "GitHub asset size ($releaseAssetSizeBytes bytes) does not match manifest sizeBytes " +
                        "(${packageDescriptor.sizeBytes} bytes)."
                )
            )
        }

        val urlValidation = CatalogUrlValidator.validateDownloadUrl(
            rawUrl = packageDescriptor.downloadUrl,
            allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
        )
        if (urlValidation.isFailure) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    urlValidation.exceptionOrNull()?.message ?: "Invalid package download URL."
                )
            )
        }
        val validatedUrl = urlValidation.getOrThrow().toString()

        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return@withContext CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.DownloadInterrupted(
                    "Unable to create catalogue updates directory: ${updatesDir.absolutePath}"
                )
            )
        }

        val canonicalBaseDir = updatesDir.canonicalFile
        val baseFileName = "${CatalogUrlValidator.sanitizeFileComponent(packageDescriptor.packageId)}" +
            "_v${packageDescriptor.packageVersion}_seq${packageDescriptor.targetSequence}"
        val tempFile = resolveConfinedFile(canonicalBaseDir, "$baseFileName.delta.tmp")
        val finalFile = resolveConfinedFile(canonicalBaseDir, "$baseFileName.delta.json")

        // Ensure clean restart if a prior download attempt left a partial temporary file.
        if (tempFile.exists()) {
            tempFile.delete()
        }

        var downloadSucceeded = false
        try {
            val streamOutcome = streamToTempFile(
                url = validatedUrl,
                expectedSizeBytes = packageDescriptor.sizeBytes,
                tempFile = tempFile
            )
            val (downloadedBytes, actualSha256) = when (streamOutcome) {
                is StreamResult.Error -> return@withContext CatalogPackageDownloadResult.Failed(streamOutcome.failure)
                is StreamResult.Ok -> streamOutcome.bytesRead to streamOutcome.sha256Hex
            }

            if (!actualSha256.equals(packageDescriptor.sha256, ignoreCase = true)) {
                return@withContext CatalogPackageDownloadResult.Failed(
                    CatalogUpdateFailure.ChecksumMismatch(
                        expectedSha256 = packageDescriptor.sha256,
                        actualSha256 = actualSha256,
                        message = "Downloaded file SHA-256 mismatch: expected ${packageDescriptor.sha256}, " +
                            "computed $actualSha256."
                    )
                )
            }

            val deltaManifest = when (
                val deltaValidation = validateDownloadedDeltaFile(
                    file = tempFile,
                    descriptor = packageDescriptor,
                    expectedCurrentCatalogVersion = expectedCurrentCatalogVersion
                )
            ) {
                is DeltaValidationResult.Error -> {
                    return@withContext CatalogPackageDownloadResult.Failed(deltaValidation.failure)
                }
                is DeltaValidationResult.Ok -> deltaValidation.deltaManifest
            }

            promoteTempFileAtomically(tempFile, finalFile)
            pruneObsoleteFiles(canonicalBaseDir, keepFile = finalFile)
            downloadSucceeded = true

            CatalogPackageDownloadResult.Verified(
                packageFile = finalFile,
                manifest = manifest,
                packageDescriptor = packageDescriptor,
                deltaManifest = deltaManifest,
                downloadedBytes = downloadedBytes,
                fileSha256 = actualSha256
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.DownloadInterrupted(
                    "Unexpected download failure: ${e.message ?: e.javaClass.simpleName}"
                )
            )
        } finally {
            if (!downloadSucceeded && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun streamToTempFile(
        url: String,
        expectedSizeBytes: Long,
        tempFile: File
    ): StreamResult {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, application/octet-stream")
            .header("Accept-Encoding", "identity")
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.HttpFailure(
                            httpCode = response.code,
                            url = url,
                            message = "Delta package download returned HTTP ${response.code}."
                        )
                    )
                }

                val finalUrlCheck = CatalogUrlValidator.validateDownloadUrl(
                    rawUrl = response.request.url.toString(),
                    allowLoopbackHttpForTesting = config.allowLoopbackHttpForTesting
                )
                if (finalUrlCheck.isFailure) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            finalUrlCheck.exceptionOrNull()?.message ?: "Unsafe redirect target URL."
                        )
                    )
                }

                val body = response.body ?: return StreamResult.Error(
                    CatalogUpdateFailure.DownloadInterrupted("Delta download response body was empty.")
                )

                val contentLength = body.contentLength()
                if (contentLength > config.maxPackageBytes) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.PackageTooLarge(
                            reportedOrReadBytes = contentLength,
                            maxAllowedBytes = config.maxPackageBytes,
                            message = "Server Content-Length ($contentLength bytes) exceeds maximum allowed size " +
                                "(${config.maxPackageBytes} bytes)."
                        )
                    )
                }
                if (contentLength in 0L until expectedSizeBytes) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.DownloadInterrupted(
                            "Server Content-Length ($contentLength bytes) is smaller than expected package size " +
                                "($expectedSizeBytes bytes)."
                        )
                    )
                }
                if (contentLength > expectedSizeBytes) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.InvalidPackageMetadata(
                            "Server Content-Length ($contentLength bytes) does not match manifest sizeBytes " +
                                "($expectedSizeBytes bytes)."
                        )
                    )
                }

                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var totalBytesRead = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            totalBytesRead += read
                            if (totalBytesRead > config.maxPackageBytes) {
                                return StreamResult.Error(
                                    CatalogUpdateFailure.PackageTooLarge(
                                        reportedOrReadBytes = totalBytesRead,
                                        maxAllowedBytes = config.maxPackageBytes,
                                        message = "Streamed download exceeded maximum allowed size " +
                                            "(${config.maxPackageBytes} bytes)."
                                    )
                                )
                            }
                            if (totalBytesRead > expectedSizeBytes) {
                                return StreamResult.Error(
                                    CatalogUpdateFailure.InvalidPackageMetadata(
                                        "Streamed download ($totalBytesRead bytes) exceeded manifest sizeBytes " +
                                            "($expectedSizeBytes bytes)."
                                    )
                                )
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                }

                if (contentLength >= 0L && totalBytesRead != contentLength) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.DownloadInterrupted(
                            "Download truncated: expected $contentLength bytes, received $totalBytesRead bytes."
                        )
                    )
                }
                if (totalBytesRead != expectedSizeBytes) {
                    return StreamResult.Error(
                        CatalogUpdateFailure.DownloadInterrupted(
                            "Download truncated: manifest expects $expectedSizeBytes bytes, received $totalBytesRead bytes."
                        )
                    )
                }

                val hexSha = digest.digest().joinToString("") { b -> "%02x".format(Locale.ROOT, b) }
                StreamResult.Ok(bytesRead = totalBytesRead, sha256Hex = hexSha)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            val failure = if (!connectivityMonitor.isCurrentlyOnline() || ioe is UnknownHostException) {
                CatalogUpdateFailure.NetworkUnavailable(
                    "Download aborted because network is unavailable (${ioe.message ?: "offline"})."
                )
            } else {
                CatalogUpdateFailure.DownloadInterrupted(
                    "Download interrupted: ${ioe.message ?: ioe.javaClass.simpleName}"
                )
            }
            StreamResult.Error(failure)
        }
    }

    private fun validateDownloadedDeltaFile(
        file: File,
        descriptor: RemoteDeltaPackageDescriptor,
        expectedCurrentCatalogVersion: Int
    ): DeltaValidationResult {
        val deltaManifest = try {
            file.inputStream().buffered().use { stream ->
                CatalogDeltaStreamParser.validateStream(stream) { parsedManifest ->
                    if (appVersionCode < parsedManifest.minCompatibleAppVersionCode) {
                        throw DeltaRejectedException(
                            DeltaRejectionReason.INCOMPATIBLE_APP_VERSION,
                            "Delta package '${parsedManifest.packageId}' requires appVersionCode >= " +
                                "${parsedManifest.minCompatibleAppVersionCode}, current is $appVersionCode."
                        )
                    }
                }
            }
        } catch (e: DeltaRejectedException) {
            val failure = when (e.reason) {
                DeltaRejectionReason.INCOMPATIBLE_APP_VERSION ->
                    CatalogUpdateFailure.IncompatibleAppVersion(
                        packageId = descriptor.packageId,
                        minAppVersionCode = descriptor.minAppVersionCode,
                        maxAppVersionCode = descriptor.maxAppVersionCode,
                        currentAppVersionCode = appVersionCode,
                        message = e.message
                    )
                DeltaRejectionReason.INVALID_CHECKSUM ->
                    CatalogUpdateFailure.ChecksumMismatch(
                        expectedSha256 = descriptor.sha256,
                        actualSha256 = "",
                        message = e.message
                    )
                else -> CatalogUpdateFailure.InvalidDeltaPackage(
                    rejectionReason = e.reason,
                    message = e.message
                )
            }
            return DeltaValidationResult.Error(failure)
        } catch (ioe: IOException) {
            return DeltaValidationResult.Error(
                CatalogUpdateFailure.DownloadInterrupted(
                    "Unable to read downloaded package for validation: ${ioe.message ?: ioe.javaClass.simpleName}"
                )
            )
        }

        if (deltaManifest.packageId != descriptor.packageId ||
            deltaManifest.packageVersion != descriptor.packageVersion ||
            deltaManifest.requiredBaseCatalogVersion != descriptor.requiredBaseSequence ||
            deltaManifest.targetCatalogVersion != descriptor.targetSequence
        ) {
            return DeltaValidationResult.Error(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "Downloaded delta metadata (${deltaManifest.packageId} v${deltaManifest.packageVersion}, " +
                        "seq ${deltaManifest.requiredBaseCatalogVersion}->${deltaManifest.targetCatalogVersion}) " +
                        "does not match remote manifest (${descriptor.packageId} v${descriptor.packageVersion}, " +
                        "seq ${descriptor.requiredBaseSequence}->${descriptor.targetSequence})."
                )
            )
        }

        if (deltaManifest.requiredBaseCatalogVersion != expectedCurrentCatalogVersion ||
            deltaManifest.targetCatalogVersion <= expectedCurrentCatalogVersion
        ) {
            return DeltaValidationResult.Error(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = expectedCurrentCatalogVersion,
                    requiredBaseSequence = deltaManifest.requiredBaseCatalogVersion,
                    targetSequence = deltaManifest.targetCatalogVersion,
                    message = "Downloaded delta sequence ${deltaManifest.requiredBaseCatalogVersion} -> " +
                        "${deltaManifest.targetCatalogVersion} is incompatible with local sequence $expectedCurrentCatalogVersion."
                )
            )
        }

        return DeltaValidationResult.Ok(deltaManifest)
    }

    private fun resolveConfinedFile(canonicalBaseDir: File, fileName: String): File {
        val candidate = File(canonicalBaseDir, fileName).canonicalFile
        val expectedPrefix = canonicalBaseDir.path + File.separator
        require(candidate.path.startsWith(expectedPrefix)) {
            "Resolved update path escaped updates directory."
        }
        return candidate
    }

    private fun promoteTempFileAtomically(tempFile: File, finalFile: File) {
        if (finalFile.exists()) {
            finalFile.delete()
        }
        try {
            Files.move(
                tempFile.toPath(),
                finalFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Throwable) {
            try {
                Files.move(
                    tempFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Throwable) {
                if (!tempFile.renameTo(finalFile)) {
                    throw IOException("Failed to promote verified delta package to ${finalFile.name}.")
                }
            }
        }
    }

    private fun pruneObsoleteFiles(canonicalBaseDir: File, keepFile: File) {
        val children = canonicalBaseDir.listFiles() ?: return
        val keepPath = keepFile.canonicalPath
        for (child in children) {
            if (child.isFile && child.canonicalPath != keepPath) {
                child.delete()
            }
        }
    }

    private sealed interface StreamResult {
        data class Ok(val bytesRead: Long, val sha256Hex: String) : StreamResult
        data class Error(val failure: CatalogUpdateFailure) : StreamResult
    }

    private sealed interface DeltaValidationResult {
        data class Ok(val deltaManifest: CatalogDeltaManifest) : DeltaValidationResult
        data class Error(val failure: CatalogUpdateFailure) : DeltaValidationResult
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 8192
    }
}
