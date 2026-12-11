package com.example.data.catalog.remote

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.AniMendApplication
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.CancellationException

/**
 * WorkManager worker executing automated background incremental catalogue updates.
 *
 * Delegates discovery, verification, and application to [AnimeRepository.syncCatalogUpdateOnce]
 * (serialized end-to-end inside [CatalogUpdateCoordinator]), distinguishing retryable network/HTTP
 * errors from permanent manifest, compatibility, checksum, or delta rejections.
 */
class CatalogUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val repositoryOverride: AnimeRepository?
) : CoroutineWorker(appContext, workerParams) {

    constructor(appContext: Context, workerParams: WorkerParameters) : this(
        appContext = appContext,
        workerParams = workerParams,
        repositoryOverride = null
    )

    override suspend fun doWork(): Result {
        val repository = repositoryOverride
            ?: (applicationContext as? AniMendApplication)?.appContainer?.repository
            ?: return Result.failure(
                workDataOf(
                    KEY_OUTCOME to OUTCOME_FAILURE,
                    KEY_ERROR_MESSAGE to "AnimeRepository is unavailable in CatalogUpdateWorker."
                )
            )

        return try {
            if (!repository.isBaselineVerifiedComplete()) {
                return Result.failure(
                    workDataOf(
                        KEY_OUTCOME to OUTCOME_BASELINE_NOT_READY,
                        KEY_ERROR_MESSAGE to "Catalogue baseline is not yet verified complete."
                    )
                )
            }
            val syncResult = repository.syncCatalogUpdateOnce()
            classifySyncResult(syncResult = syncResult, runAttemptCount = runAttemptCount)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (runAttemptCount < MAX_BACKGROUND_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure(
                    workDataOf(
                        KEY_OUTCOME to OUTCOME_FAILURE,
                        KEY_FAILURE_TYPE to t.javaClass.simpleName,
                        KEY_ERROR_MESSAGE to (t.message ?: "Unexpected background catalogue update error.")
                    )
                )
            }
        }
    }

    class Factory(
        private val repositoryProvider: () -> AnimeRepository
    ) : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): androidx.work.ListenableWorker? {
            return if (workerClassName == CatalogUpdateWorker::class.java.name) {
                CatalogUpdateWorker(
                    appContext = appContext,
                    workerParams = workerParameters,
                    repositoryOverride = repositoryProvider()
                )
            } else {
                null
            }
        }
    }

    companion object {
        const val MAX_BACKGROUND_RETRY_ATTEMPTS = 3

        const val KEY_OUTCOME = "outcome"
        const val KEY_CATALOG_VERSION = "catalog_version"
        const val KEY_PACKAGE_ID = "package_id"
        const val KEY_FAILURE_TYPE = "failure_type"
        const val KEY_ERROR_MESSAGE = "error_message"

        const val OUTCOME_NO_UPDATE = "no_update"
        const val OUTCOME_APPLIED = "applied"
        const val OUTCOME_ALREADY_APPLIED = "already_applied"
        const val OUTCOME_BASELINE_NOT_READY = "baseline_not_ready"
        const val OUTCOME_FAILURE = "failure"

        internal fun classifySyncResult(
            syncResult: CatalogUpdateSyncResult,
            runAttemptCount: Int
        ): Result {
            return when (syncResult) {
                is CatalogUpdateSyncResult.NoUpdateAvailable -> Result.success(
                    workDataOf(
                        KEY_OUTCOME to OUTCOME_NO_UPDATE,
                        KEY_CATALOG_VERSION to syncResult.currentCatalogVersion
                    )
                )
                is CatalogUpdateSyncResult.Applied -> Result.success(
                    workDataOf(
                        KEY_OUTCOME to OUTCOME_APPLIED,
                        KEY_CATALOG_VERSION to syncResult.applyResult.newCatalogVersion,
                        KEY_PACKAGE_ID to syncResult.applyResult.packageId
                    )
                )
                is CatalogUpdateSyncResult.AlreadyApplied -> Result.success(
                    workDataOf(
                        KEY_OUTCOME to OUTCOME_ALREADY_APPLIED,
                        KEY_CATALOG_VERSION to syncResult.applyResult.currentCatalogVersion,
                        KEY_PACKAGE_ID to syncResult.applyResult.packageId
                    )
                )
                is CatalogUpdateSyncResult.Failed -> {
                    if (isRetryableFailure(syncResult.failure) && runAttemptCount < MAX_BACKGROUND_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure(failureData(syncResult.failure))
                    }
                }
            }
        }

        internal fun isRetryableFailure(failure: CatalogUpdateFailure): Boolean = when (failure) {
            is CatalogUpdateFailure.NetworkUnavailable,
            is CatalogUpdateFailure.DownloadInterrupted -> true
            is CatalogUpdateFailure.HttpFailure ->
                failure.httpCode == 408 || failure.httpCode == 429 || failure.httpCode in 500..599
            is CatalogUpdateFailure.UnsupportedManifest,
            is CatalogUpdateFailure.IncompatibleAppVersion,
            is CatalogUpdateFailure.InvalidPackageMetadata,
            is CatalogUpdateFailure.PackageTooLarge,
            is CatalogUpdateFailure.ChecksumMismatch,
            is CatalogUpdateFailure.InvalidDeltaPackage,
            is CatalogUpdateFailure.SequenceMismatch -> false
        }

        private fun failureData(failure: CatalogUpdateFailure): Data = workDataOf(
            KEY_OUTCOME to OUTCOME_FAILURE,
            KEY_FAILURE_TYPE to failure::class.simpleName.orEmpty(),
            KEY_ERROR_MESSAGE to failure.message
        )
    }
}
