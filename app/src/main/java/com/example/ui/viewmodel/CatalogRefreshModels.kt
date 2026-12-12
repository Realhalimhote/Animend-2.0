package com.example.ui.viewmodel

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
    val id: Long = nextFeedbackId()
) {
    companion object {
        private val feedbackIdSequence = AtomicLong(1L)

        internal fun nextFeedbackId(): Long = feedbackIdSequence.getAndIncrement()
    }
}

internal object CatalogRefreshFeedbackMapper {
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
            CatalogRefreshFeedback(
                kind = CatalogRefreshStatusKind.ERROR,
                message = formatConciseFailureMessage(result.failure),
                autoDismissible = isAutoDismissibleFailure(result.failure)
            )
        }
    }

    fun unexpectedError(): CatalogRefreshFeedback = CatalogRefreshFeedback(
        kind = CatalogRefreshStatusKind.ERROR,
        message = "Unable to refresh catalogue right now.",
        autoDismissible = true
    )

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

    fun formatConciseFailureMessage(failure: CatalogUpdateFailure): String = when (failure) {
        is CatalogUpdateFailure.NetworkUnavailable ->
            "Offline. Connect to the internet to check for catalogue updates."
        is CatalogUpdateFailure.HttpFailure ->
            "Catalogue server returned HTTP ${failure.httpCode}. Try again later."
        is CatalogUpdateFailure.DownloadInterrupted ->
            "Update download interrupted. Pull to refresh to try again."
        is CatalogUpdateFailure.IncompatibleAppVersion ->
            "A newer AniMend app version is needed for this catalogue update."
        is CatalogUpdateFailure.UnsupportedManifest,
        is CatalogUpdateFailure.InvalidPackageMetadata,
        is CatalogUpdateFailure.PackageTooLarge,
        is CatalogUpdateFailure.ChecksumMismatch,
        is CatalogUpdateFailure.InvalidDeltaPackage,
        is CatalogUpdateFailure.SequenceMismatch ->
            "Unable to verify catalogue update. Existing catalogue kept intact."
    }
}
