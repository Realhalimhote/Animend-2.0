package com.example.data.catalog.remote

import com.example.data.catalog.CatalogDeltaManifest
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.DeltaRejectionReason
import java.io.File

/**
 * Versioned remote catalogue manifest describing the latest published catalogue sequence and
 * compatible incremental `animend-catalog-delta` packages hosted in a GitHub Release.
 */
data class RemoteCatalogManifest(
    val format: String = FORMAT_ID,
    val manifestVersion: Int = CURRENT_MANIFEST_VERSION,
    val latestCatalogSequence: Int,
    val publishedAt: String? = null,
    val releaseTag: String? = null,
    val notes: String = "",
    val packages: List<RemoteDeltaPackageDescriptor>
) {
    companion object {
        const val FORMAT_ID = "animend-catalog-manifest"
        const val CURRENT_MANIFEST_VERSION = 1
    }
}

data class RemoteDeltaPackageDescriptor(
    val packageId: String,
    val packageVersion: Int,
    val deltaFormat: String = CatalogDeltaManifest.FORMAT_ID,
    val deltaFormatVersion: Int = CatalogDeltaManifest.CURRENT_FORMAT_VERSION,
    val requiredBaseSequence: Int,
    val targetSequence: Int,
    val minAppVersionCode: Int,
    val maxAppVersionCode: Int? = null,
    val assetName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String
)

/**
 * Distinguishable failure categories across manifest discovery, app compatibility checks,
 * streaming HTTP download, checksum verification, and delta v1 validation.
 */
sealed interface CatalogUpdateFailure {
    val message: String

    data class UnsupportedManifest(
        override val message: String
    ) : CatalogUpdateFailure

    data class IncompatibleAppVersion(
        val packageId: String?,
        val minAppVersionCode: Int?,
        val maxAppVersionCode: Int?,
        val currentAppVersionCode: Int,
        override val message: String
    ) : CatalogUpdateFailure

    data class InvalidPackageMetadata(
        override val message: String
    ) : CatalogUpdateFailure

    data class NetworkUnavailable(
        override val message: String
    ) : CatalogUpdateFailure

    data class HttpFailure(
        val httpCode: Int,
        val url: String,
        override val message: String
    ) : CatalogUpdateFailure

    data class DownloadInterrupted(
        override val message: String
    ) : CatalogUpdateFailure

    data class PackageTooLarge(
        val reportedOrReadBytes: Long,
        val maxAllowedBytes: Long,
        override val message: String
    ) : CatalogUpdateFailure

    data class ChecksumMismatch(
        val expectedSha256: String,
        val actualSha256: String,
        override val message: String
    ) : CatalogUpdateFailure

    data class InvalidDeltaPackage(
        val rejectionReason: DeltaRejectionReason,
        override val message: String
    ) : CatalogUpdateFailure

    data class SequenceMismatch(
        val currentCatalogVersion: Int?,
        val requiredBaseSequence: Int?,
        val targetSequence: Int?,
        override val message: String
    ) : CatalogUpdateFailure
}

sealed interface CatalogUpdateCheckResult {
    data class UpdateAvailable(
        val manifest: RemoteCatalogManifest,
        val packageDescriptor: RemoteDeltaPackageDescriptor,
        val releaseTag: String,
        val releaseAssetSizeBytes: Long,
        val currentCatalogVersion: Int
    ) : CatalogUpdateCheckResult

    data class NoUpdateAvailable(
        val currentCatalogVersion: Int,
        val latestCatalogSequence: Int?,
        val reason: String
    ) : CatalogUpdateCheckResult

    data class Failed(
        val failure: CatalogUpdateFailure
    ) : CatalogUpdateCheckResult
}

sealed interface CatalogPackageDownloadResult {
    data class Verified(
        val packageFile: File,
        val manifest: RemoteCatalogManifest,
        val packageDescriptor: RemoteDeltaPackageDescriptor,
        val deltaManifest: CatalogDeltaManifest,
        val downloadedBytes: Long,
        val fileSha256: String
    ) : CatalogPackageDownloadResult

    data class Failed(
        val failure: CatalogUpdateFailure
    ) : CatalogPackageDownloadResult
}

sealed interface CatalogUpdateFetchResult {
    data class NoUpdateAvailable(
        val currentCatalogVersion: Int,
        val latestCatalogSequence: Int?,
        val reason: String
    ) : CatalogUpdateFetchResult

    data class Verified(
        val download: CatalogPackageDownloadResult.Verified
    ) : CatalogUpdateFetchResult

    data class Failed(
        val failure: CatalogUpdateFailure
    ) : CatalogUpdateFetchResult
}

sealed interface CatalogUpdateSyncResult {
    data class NoUpdateAvailable(
        val currentCatalogVersion: Int,
        val latestCatalogSequence: Int?,
        val reason: String
    ) : CatalogUpdateSyncResult

    data class Applied(
        val verified: CatalogPackageDownloadResult.Verified,
        val applyResult: DeltaApplyResult.Applied
    ) : CatalogUpdateSyncResult

    data class AlreadyApplied(
        val verified: CatalogPackageDownloadResult.Verified,
        val applyResult: DeltaApplyResult.AlreadyApplied
    ) : CatalogUpdateSyncResult

    data class Failed(
        val failure: CatalogUpdateFailure
    ) : CatalogUpdateSyncResult
}
