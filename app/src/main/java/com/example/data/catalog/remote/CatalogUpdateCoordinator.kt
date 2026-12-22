package com.example.data.catalog.remote

import com.example.data.catalog.CatalogDeltaApplier
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.DeltaRejectionReason
import com.example.data.local.dao.CatalogSyncDao
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates Phase C/D remote manifest discovery, app/sequence compatibility checks,
 * verified streaming download, and handoff into the existing [CatalogDeltaApplier].
 *
 * All public check/download/apply/sync operations serialize end-to-end under [updateMutex]
 * so background WorkManager runs and manual pull-to-refresh requests never race or double-apply.
 */
class CatalogUpdateCoordinator(
    private val catalogSyncDao: CatalogSyncDao,
    private val preferencesManager: UserPreferencesManager,
    private val releaseClient: GitHubCatalogReleaseClient,
    private val downloader: StreamingCatalogDownloader,
    private val catalogDeltaApplier: CatalogDeltaApplier,
    private val appVersionCode: Int,
    private val onFallbackToBaseSnapshot: (suspend () -> Boolean)? = null
) {
    private val updateMutex = Mutex()
    private val _isSyncInProgress = MutableStateFlow(false)
    val isSyncInProgress: StateFlow<Boolean> = _isSyncInProgress.asStateFlow()

    suspend fun checkForUpdate(): CatalogUpdateCheckResult = updateMutex.withLock {
        checkForUpdateLocked()
    }

    suspend fun downloadAndVerifyUpdate(
        update: CatalogUpdateCheckResult.UpdateAvailable
    ): CatalogPackageDownloadResult = updateMutex.withLock {
        _isSyncInProgress.value = true
        try {
            downloadAndVerifyUpdateLocked(update)
        } finally {
            _isSyncInProgress.value = false
        }
    }

    suspend fun checkAndDownloadUpdate(): CatalogUpdateFetchResult = updateMutex.withLock {
        _isSyncInProgress.value = true
        try {
            checkAndDownloadUpdateLocked()
        } finally {
            _isSyncInProgress.value = false
        }
    }

    suspend fun applyVerifiedUpdate(
        verified: CatalogPackageDownloadResult.Verified
    ): DeltaApplyResult = updateMutex.withLock {
        _isSyncInProgress.value = true
        try {
            applyVerifiedUpdateLocked(verified)
        } finally {
            _isSyncInProgress.value = false
        }
    }

    suspend fun syncCatalogUpdateOnce(): CatalogUpdateSyncResult = updateMutex.withLock {
        _isSyncInProgress.value = true
        try {
            when (val fetchResult = checkAndDownloadUpdateLocked()) {
                is CatalogUpdateFetchResult.NoUpdateAvailable ->
                    CatalogUpdateSyncResult.NoUpdateAvailable(
                        currentCatalogVersion = fetchResult.currentCatalogVersion,
                        latestCatalogSequence = fetchResult.latestCatalogSequence,
                        reason = fetchResult.reason
                    )
                is CatalogUpdateFetchResult.Failed ->
                    CatalogUpdateSyncResult.Failed(fetchResult.failure)
                is CatalogUpdateFetchResult.Verified -> {
                    val verified = fetchResult.download
                    when (val applyResult = applyVerifiedUpdateLocked(verified)) {
                        is DeltaApplyResult.Applied ->
                            CatalogUpdateSyncResult.Applied(verified = verified, applyResult = applyResult)
                        is DeltaApplyResult.AlreadyApplied ->
                            CatalogUpdateSyncResult.AlreadyApplied(verified = verified, applyResult = applyResult)
                        is DeltaApplyResult.Rejected -> {
                            if (shouldFallbackToBaseSnapshot(applyResult.reason)) {
                                onFallbackToBaseSnapshot?.invoke()
                            }
                            CatalogUpdateSyncResult.Failed(mapDeltaRejection(verified, applyResult))
                        }
                    }
                }
            }
        } finally {
            _isSyncInProgress.value = false
        }
    }

    private suspend fun checkForUpdateLocked(): CatalogUpdateCheckResult {
        val syncState = readValidatedSyncState()
            ?: return CatalogUpdateCheckResult.Failed(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = null,
                    requiredBaseSequence = null,
                    targetSequence = null,
                    message = "Cannot check for catalogue updates before baseline initialization completes."
                )
            )

        val discovered = when (val result = releaseClient.discoverLatestManifest()) {
            is ReleaseDiscoveryResult.Failed -> return CatalogUpdateCheckResult.Failed(result.failure)
            is ReleaseDiscoveryResult.Found -> result.discovered
        }

        val manifest = discovered.manifest
        val currentVersion = syncState.currentCatalogVersion
        if (currentVersion >= manifest.latestCatalogSequence) {
            return CatalogUpdateCheckResult.NoUpdateAvailable(
                currentCatalogVersion = currentVersion,
                latestCatalogSequence = manifest.latestCatalogSequence,
                reason = "Local catalogue sequence $currentVersion is already up to date with latest " +
                    "sequence ${manifest.latestCatalogSequence}."
            )
        }

        val matchingPackage = manifest.packages.firstOrNull { pkg ->
            pkg.requiredBaseSequence == currentVersion
        } ?: return CatalogUpdateCheckResult.Failed(
            CatalogUpdateFailure.SequenceMismatch(
                currentCatalogVersion = currentVersion,
                requiredBaseSequence = null,
                targetSequence = manifest.latestCatalogSequence,
                message = "No compatible delta package upgrades from local sequence $currentVersion to " +
                    "latest sequence ${manifest.latestCatalogSequence}."
            )
        )

        if (appVersionCode < matchingPackage.minAppVersionCode ||
            (matchingPackage.maxAppVersionCode != null && appVersionCode > matchingPackage.maxAppVersionCode)
        ) {
            return CatalogUpdateCheckResult.Failed(
                CatalogUpdateFailure.IncompatibleAppVersion(
                    packageId = matchingPackage.packageId,
                    minAppVersionCode = matchingPackage.minAppVersionCode,
                    maxAppVersionCode = matchingPackage.maxAppVersionCode,
                    currentAppVersionCode = appVersionCode,
                    message = "Package '${matchingPackage.packageId}' requires appVersionCode in " +
                        "${matchingPackage.minAppVersionCode}..${matchingPackage.maxAppVersionCode ?: "∞"}, " +
                        "current is $appVersionCode."
                )
            )
        }

        val releaseAsset = discovered.release.assets.firstOrNull { asset ->
            asset.name == matchingPackage.assetName
        } ?: return CatalogUpdateCheckResult.Failed(
            CatalogUpdateFailure.InvalidPackageMetadata(
                "GitHub release '${discovered.release.tagName}' is missing declared delta asset " +
                    "'${matchingPackage.assetName}'."
            )
        )

        if (releaseAsset.size > 0L && releaseAsset.size != matchingPackage.sizeBytes) {
            return CatalogUpdateCheckResult.Failed(
                CatalogUpdateFailure.InvalidPackageMetadata(
                    "GitHub release asset '${releaseAsset.name}' size (${releaseAsset.size} bytes) does not match " +
                        "manifest sizeBytes (${matchingPackage.sizeBytes} bytes)."
                )
            )
        }

        return CatalogUpdateCheckResult.UpdateAvailable(
            manifest = manifest,
            packageDescriptor = matchingPackage,
            releaseTag = discovered.release.tagName,
            releaseAssetSizeBytes = releaseAsset.size,
            currentCatalogVersion = currentVersion
        )
    }

    private suspend fun downloadAndVerifyUpdateLocked(
        update: CatalogUpdateCheckResult.UpdateAvailable
    ): CatalogPackageDownloadResult {
        val syncState = readValidatedSyncState()
            ?: return CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = null,
                    requiredBaseSequence = update.packageDescriptor.requiredBaseSequence,
                    targetSequence = update.packageDescriptor.targetSequence,
                    message = "Cannot download delta package before baseline initialization completes."
                )
            )

        val pkg = update.packageDescriptor
        if (syncState.currentCatalogVersion != pkg.requiredBaseSequence ||
            pkg.targetSequence <= syncState.currentCatalogVersion
        ) {
            return CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = syncState.currentCatalogVersion,
                    requiredBaseSequence = pkg.requiredBaseSequence,
                    targetSequence = pkg.targetSequence,
                    message = "Local sequence ${syncState.currentCatalogVersion} does not match package " +
                        "requirement (${pkg.requiredBaseSequence} -> ${pkg.targetSequence})."
                )
            )
        }

        val existingReceipt = withContext(Dispatchers.IO) {
            catalogSyncDao.getAppliedPackage(pkg.packageId, pkg.packageVersion)
        }
        if (existingReceipt != null) {
            return CatalogPackageDownloadResult.Failed(
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = syncState.currentCatalogVersion,
                    requiredBaseSequence = pkg.requiredBaseSequence,
                    targetSequence = pkg.targetSequence,
                    message = "Package (${pkg.packageId}, v${pkg.packageVersion}) already has a recorded receipt."
                )
            )
        }

        return downloader.downloadAndVerify(
            manifest = update.manifest,
            packageDescriptor = pkg,
            expectedCurrentCatalogVersion = syncState.currentCatalogVersion,
            releaseAssetSizeBytes = update.releaseAssetSizeBytes
        )
    }

    private suspend fun checkAndDownloadUpdateLocked(): CatalogUpdateFetchResult {
        return when (val checkResult = checkForUpdateLocked()) {
            is CatalogUpdateCheckResult.NoUpdateAvailable ->
                CatalogUpdateFetchResult.NoUpdateAvailable(
                    currentCatalogVersion = checkResult.currentCatalogVersion,
                    latestCatalogSequence = checkResult.latestCatalogSequence,
                    reason = checkResult.reason
                )
            is CatalogUpdateCheckResult.Failed ->
                CatalogUpdateFetchResult.Failed(checkResult.failure)
            is CatalogUpdateCheckResult.UpdateAvailable -> {
                when (val downloadResult = downloadAndVerifyUpdateLocked(checkResult)) {
                    is CatalogPackageDownloadResult.Verified ->
                        CatalogUpdateFetchResult.Verified(downloadResult)
                    is CatalogPackageDownloadResult.Failed ->
                        CatalogUpdateFetchResult.Failed(downloadResult.failure)
                }
            }
        }
    }

    private suspend fun applyVerifiedUpdateLocked(
        verified: CatalogPackageDownloadResult.Verified
    ): DeltaApplyResult {
        return try {
            catalogDeltaApplier.applyFromFile(verified.packageFile)
        } finally {
            withContext(Dispatchers.IO) {
                deleteDownloadedPackageFiles(verified.packageFile)
            }
        }
    }

    private fun deleteDownloadedPackageFiles(packageFile: java.io.File) {
        if (packageFile.exists()) {
            packageFile.delete()
        }
        val parent = packageFile.parentFile ?: return
        val siblings = parent.listFiles() ?: return
        for (child in siblings) {
            if (!child.isFile) continue
            val name = child.name.lowercase()
            if (name.endsWith(".delta.json") ||
                name.endsWith(".delta.tmp") ||
                name.endsWith(".snapshot.json") ||
                name.endsWith(".snapshot.tmp")
            ) {
                child.delete()
            }
        }
    }

    private fun shouldFallbackToBaseSnapshot(reason: DeltaRejectionReason): Boolean =
        when (reason) {
            DeltaRejectionReason.INVALID_FORMAT,
            DeltaRejectionReason.INVALID_CHECKSUM,
            DeltaRejectionReason.TARGET_NOT_FOUND,
            DeltaRejectionReason.BASELINE_NOT_INITIALIZED,
            DeltaRejectionReason.WRONG_BASE_VERSION,
            DeltaRejectionReason.CONFLICTING_PACKAGE_RECEIPT -> true
            else -> false
        }

    private suspend fun readValidatedSyncState(): CatalogSyncStateEntity? {
        val prefs = preferencesManager.preferencesFlow.first()
        if (prefs.importCompletedVersion < AnimeRepository.CURRENT_IMPORT_VERSION) {
            return null
        }
        return withContext(Dispatchers.IO) {
            val state = catalogSyncDao.getSyncState()
            if (state != null &&
                state.baselineInitialized &&
                state.currentCatalogVersion >= AnimeRepository.BASELINE_CATALOG_VERSION
            ) {
                state
            } else {
                null
            }
        }
    }

    private fun mapDeltaRejection(
        verified: CatalogPackageDownloadResult.Verified,
        rejected: DeltaApplyResult.Rejected
    ): CatalogUpdateFailure {
        val pkg = verified.packageDescriptor
        return when (rejected.reason) {
            DeltaRejectionReason.BASELINE_NOT_INITIALIZED,
            DeltaRejectionReason.WRONG_BASE_VERSION,
            DeltaRejectionReason.STALE_PACKAGE,
            DeltaRejectionReason.CONFLICTING_PACKAGE_RECEIPT ->
                CatalogUpdateFailure.SequenceMismatch(
                    currentCatalogVersion = null,
                    requiredBaseSequence = pkg.requiredBaseSequence,
                    targetSequence = pkg.targetSequence,
                    message = rejected.message
                )
            DeltaRejectionReason.INCOMPATIBLE_APP_VERSION ->
                CatalogUpdateFailure.IncompatibleAppVersion(
                    packageId = pkg.packageId,
                    minAppVersionCode = pkg.minAppVersionCode,
                    maxAppVersionCode = pkg.maxAppVersionCode,
                    currentAppVersionCode = appVersionCode,
                    message = rejected.message
                )
            DeltaRejectionReason.INVALID_CHECKSUM ->
                CatalogUpdateFailure.ChecksumMismatch(
                    expectedSha256 = pkg.sha256,
                    actualSha256 = "",
                    message = rejected.message
                )
            else ->
                CatalogUpdateFailure.InvalidDeltaPackage(
                    rejectionReason = rejected.reason,
                    message = rejected.message
                )
        }
    }
}
