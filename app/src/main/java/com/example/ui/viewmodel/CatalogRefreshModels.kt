package com.example.ui.viewmodel

import android.util.Log
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import java.util.concurrent.atomic.AtomicLong

enum class CatalogRefreshStatusKind {
    UPDATED,
    ALREADY_CURRENT,
    ERROR
}

data class CatalogRefreshFeedback(
    val kind: CatalogRefreshStatusKind,
    val message: String,
    val autoDismissible: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val id: Long = nextFeedbackId(),
    val failureCategory: String? = null,
    val diagnosticSummary: String? = null
) {
    companion object {
        private val feedbackIdSequence = AtomicLong(1L)

        internal fun nextFeedbackId(): Long = feedbackIdSequence.getAndIncrement()
    }
}

internal object CatalogRefreshFeedbackMapper {
    private const val LOG_TAG = "AniMendCatalogSync"
    private val CREDENTIAL_URL_REGEX = Regex("https?://[^\\s/@]+@")
    private val QUERY_SECRET_REGEX = Regex("([?&](?:token|key|sig|signature|auth|secret|password)=)[^&\\s]+", RegexOption.IGNORE_CASE)

    fun fromSyncResult(result: CatalogUpdateSyncResult): CatalogRefreshFeedback = when (result) {
        is CatalogUpdateSyncResult.Applied -> {
            val changedCount = result.applyResult.insertedCount + result.applyResult.updatedCount
            val message = if (changedCount > 0) {
                "Catalogue updated ($changedCount items refreshed)."
            } else {
                "Catalogue updated to sequence ${result.applyResult.newCatalogVersion}."
            }
            CatalogRefreshFeedback(
                kind = CatalogRefreshStatusKind.UPDATED,
                message = message,
                autoDismissible = true
            )
        }

        is CatalogUpdateSyncResult.AlreadyApplied,
        is CatalogUpdateSyncResult.NoUpdateAvailable -> {
            CatalogRefreshFeedback(
                kind = CatalogRefreshStatusKind.ALREADY_CURRENT,
                message = "Catalogue is already up to date.",
                autoDismissible = true
            )
        }

        is CatalogUpdateSyncResult.Failed -> {
            val category = failureCategoryName(result.failure)
            val summary = buildSafeDiagnosticSummary(result.failure)
            logDiagnostic(category, summary)
            CatalogRefreshFeedback(
                kind = CatalogRefreshStatusKind.ERROR,
                message = formatConciseFailureMessage(result.failure),
                autoDismissible = isAutoDismissibleFailure(result.failure),
                failureCategory = category,
                diagnosticSummary = summary
            )
        }
    }

    fun unexpectedError(causeName: String? = null): CatalogRefreshFeedback {
        val safeCause = causeName?.trim()?.takeIf { it.isNotEmpty() } ?: "UnexpectedException"
        val summary = "Unhandled refresh error ($safeCause)."
        logDiagnostic("UnexpectedError", summary)
        return CatalogRefreshFeedback(
            kind = CatalogRefreshStatusKind.ERROR,
            message = "Unable to refresh catalogue right now.",
            autoDismissible = true,
            failureCategory = "UnexpectedError",
            diagnosticSummary = summary
        )
    }

    fun isAutoDismissibleFailure(failure: CatalogUpdateFailure): Boolean = when (failure) {
        is CatalogUpdateFailure.NetworkUnavailable,
        is CatalogUpdateFailure.HttpFailure,
        is CatalogUpdateFailure.DownloadInterrupted -> true

        is CatalogUpdateFailure.IncompatibleAppVersion,
        is CatalogUpdateFailure.UnsupportedManifest,
        is CatalogUpdateFailure.InvalidPackageMetadata,
        is CatalogUpdateFailure.PackageTooLarge,
        is CatalogUpdateFailure.ChecksumMismatch,
        is CatalogUpdateFailure.InvalidDeltaPackage,
        is CatalogUpdateFailure.SequenceMismatch -> false
    }

    fun failureCategoryName(failure: CatalogUpdateFailure): String = when (failure) {
        is CatalogUpdateFailure.NetworkUnavailable -> "NetworkUnavailable"
        is CatalogUpdateFailure.HttpFailure -> "HttpFailure"
        is CatalogUpdateFailure.DownloadInterrupted -> "DownloadInterrupted"
        is CatalogUpdateFailure.IncompatibleAppVersion -> "IncompatibleAppVersion"
        is CatalogUpdateFailure.UnsupportedManifest -> "UnsupportedManifest"
        is CatalogUpdateFailure.InvalidPackageMetadata -> "InvalidPackageMetadata"
        is CatalogUpdateFailure.PackageTooLarge -> "PackageTooLarge"
        is CatalogUpdateFailure.ChecksumMismatch -> "ChecksumMismatch"
        is CatalogUpdateFailure.InvalidDeltaPackage -> "InvalidDeltaPackage"
        is CatalogUpdateFailure.SequenceMismatch -> "SequenceMismatch"
    }

    fun formatConciseFailureMessage(failure: CatalogUpdateFailure): String = when (failure) {
        is CatalogUpdateFailure.NetworkUnavailable ->
            "Offline. Connect to the internet to check for catalogue updates."
        is CatalogUpdateFailure.HttpFailure ->
            "Catalogue server returned HTTP ${failure.httpCode}. Try again later."
        is CatalogUpdateFailure.DownloadInterrupted ->
            "Update download interrupted. Pull to refresh to try again."
        is CatalogUpdateFailure.IncompatibleAppVersion ->
            "A newer AniMend app version is needed for this catalogue update."
        is CatalogUpdateFailure.UnsupportedManifest ->
            "Catalogue update format is not supported by this app version."
        is CatalogUpdateFailure.InvalidPackageMetadata ->
            "Catalogue update metadata is missing or invalid."
        is CatalogUpdateFailure.PackageTooLarge ->
            "Catalogue update exceeds the permitted download size limit."
        is CatalogUpdateFailure.ChecksumMismatch ->
            "Catalogue update failed integrity checksum verification. Existing catalogue kept intact."
        is CatalogUpdateFailure.InvalidDeltaPackage ->
            "Catalogue update package is malformed or invalid. Existing catalogue kept intact."
        is CatalogUpdateFailure.SequenceMismatch ->
            "Catalogue update does not match your current catalogue version."
    }

    internal fun buildSafeDiagnosticSummary(failure: CatalogUpdateFailure): String {
        val raw = when (failure) {
            is CatalogUpdateFailure.HttpFailure ->
                "httpCode=${failure.httpCode}: ${failure.message}"
            is CatalogUpdateFailure.IncompatibleAppVersion ->
                "package=${failure.packageId ?: "unknown"}, required=${failure.minAppVersionCode}..${failure.maxAppVersionCode ?: "*"}, app=${failure.currentAppVersionCode}"
            is CatalogUpdateFailure.PackageTooLarge ->
                "bytes=${failure.reportedOrReadBytes}, max=${failure.maxAllowedBytes}"
            is CatalogUpdateFailure.ChecksumMismatch ->
                "expected=${failure.expectedSha256.take(12)}, actual=${failure.actualSha256.take(12).ifEmpty { "payload_mismatch" }}"
            is CatalogUpdateFailure.InvalidDeltaPackage ->
                "reason=${failure.rejectionReason.name}: ${failure.message}"
            is CatalogUpdateFailure.SequenceMismatch ->
                "current=${failure.currentCatalogVersion ?: "none"}, requiredBase=${failure.requiredBaseSequence ?: "none"}, target=${failure.targetSequence ?: "none"}"
            is CatalogUpdateFailure.NetworkUnavailable,
            is CatalogUpdateFailure.DownloadInterrupted,
            is CatalogUpdateFailure.UnsupportedManifest,
            is CatalogUpdateFailure.InvalidPackageMetadata ->
                failure.message
        }
        return sanitizeDiagnosticText(raw)
    }

    private fun sanitizeDiagnosticText(input: String): String {
        val noCreds = CREDENTIAL_URL_REGEX.replace(input, "https://[redacted]@")
        val noSecrets = QUERY_SECRET_REGEX.replace(noCreds, "$1[redacted]")
        return noSecrets
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(220)
    }

    private fun logDiagnostic(category: String, summary: String) {
        runCatching {
            Log.w(LOG_TAG, "[$category] $summary")
        }
    }
}
