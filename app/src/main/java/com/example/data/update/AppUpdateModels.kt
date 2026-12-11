package com.example.data.update

import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUrlValidator

data class AppUpdateConfig(
    val owner: String = CatalogReleaseConfig.DEFAULT_OWNER,
    val repository: String = CatalogReleaseConfig.DEFAULT_REPOSITORY,
    val apiBaseUrl: String = CatalogReleaseConfig.DEFAULT_GITHUB_API_BASE_URL,
    val expectedPackageName: String = "com.drxgon.animend",
    val checkIntervalMs: Long = DEFAULT_CHECK_INTERVAL_MS,
    val maxReleasesToInspect: Int = 15,
    val maxChecksumAssetBytes: Long = 4L * 1024L,
    val maxApkBytes: Long = DEFAULT_MAX_APK_BYTES,
    val connectTimeoutMs: Long = 10_000L,
    val readTimeoutMs: Long = 30_000L,
    val writeTimeoutMs: Long = 20_000L,
    val allowLoopbackHttpForTesting: Boolean = false
) {
    init {
        require(owner.isNotBlank()) { "owner must not be blank" }
        require(repository.isNotBlank()) { "repository must not be blank" }
        require(apiBaseUrl.isNotBlank()) { "apiBaseUrl must not be blank" }
        require(expectedPackageName.isNotBlank()) { "expectedPackageName must not be blank" }
        require(checkIntervalMs >= 0L) { "checkIntervalMs must be non-negative" }
        require(maxReleasesToInspect in 1..50) { "maxReleasesToInspect must be between 1 and 50" }
        require(maxApkBytes > 0L) { "maxApkBytes must be positive" }
    }

    fun toNetworkConfig(): CatalogReleaseConfig = CatalogReleaseConfig(
        owner = owner,
        repository = repository,
        apiBaseUrl = apiBaseUrl,
        includePrereleases = false,
        maxReleasesToInspect = maxReleasesToInspect,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        writeTimeoutMs = writeTimeoutMs,
        allowLoopbackHttpForTesting = allowLoopbackHttpForTesting
    )

    companion object {
        const val DEFAULT_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L // 24 hours
        const val DEFAULT_MAX_APK_BYTES = 256L * 1024L * 1024L // 256 MiB safety ceiling
    }
}

data class AppReleaseNotes(
    val versionName: String,
    val versionCode: Int,
    val publishedAt: String? = null,
    val added: List<String> = emptyList(),
    val changed: List<String> = emptyList(),
    val fixed: List<String> = emptyList(),
    val summaryBody: String = "",
    val rawMarkdown: String = ""
) {
    val hasStructuredSections: Boolean
        get() = added.isNotEmpty() || changed.isNotEmpty() || fixed.isNotEmpty()
}

data class RemoteAppRelease(
    val versionCode: Int,
    val versionName: String,
    val tagName: String,
    val publishedAt: String?,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256: String,
    val releaseNotes: AppReleaseNotes
) {
    init {
        require(versionCode > 0) { "versionCode must be positive" }
        require(versionName.isNotBlank()) { "versionName must not be blank" }
        require(CatalogUrlValidator.isSafeAssetName(apkAssetName)) { "Invalid APK asset name" }
    }
}

sealed interface AppUpdateFailure {
    val message: String

    data class NetworkUnavailable(override val message: String) : AppUpdateFailure
    data class RateLimited(override val message: String) : AppUpdateFailure
    data class HttpFailure(val httpCode: Int, override val message: String) : AppUpdateFailure
    data class DownloadInterrupted(override val message: String) : AppUpdateFailure
    data class PackageTooLarge(override val message: String) : AppUpdateFailure
    data class ChecksumMismatch(
        val expectedSha256: String,
        val actualSha256: String,
        override val message: String
    ) : AppUpdateFailure
    data class VerificationFailed(override val message: String) : AppUpdateFailure
    data class InvalidMetadata(override val message: String) : AppUpdateFailure
    data class InstallPermissionRequired(override val message: String) : AppUpdateFailure
}

sealed interface AppUpdateDiscoveryResult {
    data class UpdateAvailable(
        val release: RemoteAppRelease,
        val checkedAtMs: Long
    ) : AppUpdateDiscoveryResult

    data class UpToDate(
        val currentVersionCode: Int,
        val currentVersionName: String,
        val checkedAtMs: Long
    ) : AppUpdateDiscoveryResult

    data object Throttled : AppUpdateDiscoveryResult

    data class Failed(val failure: AppUpdateFailure) : AppUpdateDiscoveryResult
}

sealed interface ApkDownloadResult {
    data class Verified(
        val apkFilePath: String,
        val sha256Hex: String,
        val bytesDownloaded: Long
    ) : ApkDownloadResult

    data class Failed(val failure: AppUpdateFailure) : ApkDownloadResult
}

sealed interface AppUpdateStatus {
    data object Idle : AppUpdateStatus
    data object Checking : AppUpdateStatus
    data class UpToDate(val checkedAtMs: Long) : AppUpdateStatus
    data class Available(val release: RemoteAppRelease) : AppUpdateStatus
    data class Downloading(
        val release: RemoteAppRelease,
        val bytesDownloaded: Long,
        val totalBytes: Long
    ) : AppUpdateStatus
    data class Verifying(val release: RemoteAppRelease) : AppUpdateStatus
    data class ReadyToInstall(
        val release: RemoteAppRelease,
        val apkFilePath: String
    ) : AppUpdateStatus
    data class PermissionRequired(
        val release: RemoteAppRelease,
        val apkFilePath: String,
        val message: String
    ) : AppUpdateStatus
    data class Error(
        val message: String,
        val isCritical: Boolean = false,
        val release: RemoteAppRelease? = null
    ) : AppUpdateStatus
}

data class AppUpdateUiState(
    val currentVersionCode: Int = 0,
    val currentVersionName: String = "",
    val lastCheckedAtMs: Long = 0L,
    val status: AppUpdateStatus = AppUpdateStatus.Idle,
    val currentVersionNotes: AppReleaseNotes? = null,
    val showWhatsNewDialog: Boolean = false,
    val whatsNewNotes: AppReleaseNotes? = null
)
