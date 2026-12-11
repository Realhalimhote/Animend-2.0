package com.example.data.update

import android.content.Context
import com.example.BuildConfig
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.ConnectivityMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean

class AppUpdateCoordinator(
    private val context: Context,
    private val preferencesManager: UserPreferencesManager,
    private val releaseClient: GitHubAppReleaseClient,
    private val downloader: ApkUpdateDownloader,
    private val signatureVerifier: ApkSignatureVerifier,
    private val installLauncher: ApkInstallLauncher,
    private val connectivityMonitor: ConnectivityMonitor,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val clock: Clock = Clock.systemUTC(),
    private val config: AppUpdateConfig = AppUpdateConfig(),
    private val releaseNotesAssetLoader: () -> String? = {
        runCatching {
            context.assets.open("release_notes.md").bufferedReader().use { it.readText() }
        }.getOrNull()
    }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
    private val initialized = AtomicBoolean(false)
    @Volatile
    private var downloadJob: Job? = null

    private val _uiState = MutableStateFlow(
        AppUpdateUiState(
            currentVersionCode = currentVersionCode,
            currentVersionName = currentVersionName
        )
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    suspend fun initializeOnAppReady(triggerBackgroundCheck: Boolean = true) {
        if (initialized.compareAndSet(false, true)) {
            downloader.cleanupObsoleteApks(currentVersionCode)
        }
        val prefs = preferencesManager.preferencesFlow.first()
        val currentNotes = resolveCurrentVersionNotes(
            cachedVersionCode = prefs.cachedReleaseNotesVersionCode,
            cachedMarkdown = prefs.cachedReleaseNotesMarkdown
        )
        val shouldShowWhatsNew = currentNotes != null &&
            currentVersionCode > prefs.lastSeenPatchNotesVersionCode

        _uiState.update { state ->
            state.copy(
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName,
                lastCheckedAtMs = prefs.lastAppUpdateCheckAtMs,
                currentVersionNotes = currentNotes,
                showWhatsNewDialog = state.showWhatsNewDialog || shouldShowWhatsNew,
                whatsNewNotes = if (shouldShowWhatsNew) currentNotes else state.whatsNewNotes
            )
        }

        if (triggerBackgroundCheck) {
            checkForUpdates(force = false)
        }
    }

    suspend fun checkForUpdates(force: Boolean): AppUpdateDiscoveryResult {
        val currentStatus = _uiState.value.status
        if (currentStatus is AppUpdateStatus.Downloading || currentStatus is AppUpdateStatus.Verifying) {
            return AppUpdateDiscoveryResult.Throttled
        }

        return checkMutex.withLock {
            val prefs = preferencesManager.preferencesFlow.first()
            val now = clock.millis()
            if (!force) {
                val elapsed = now - prefs.lastAppUpdateCheckAtMs
                if (prefs.lastAppUpdateCheckAtMs > 0L && elapsed in 0 until config.checkIntervalMs) {
                    return@withLock AppUpdateDiscoveryResult.Throttled
                }
                if (!connectivityMonitor.isCurrentlyOnline()) {
                    return@withLock AppUpdateDiscoveryResult.Throttled
                }
            } else {
                _uiState.update { it.copy(status = AppUpdateStatus.Checking) }
            }

            when (val result = releaseClient.findLatestCompatibleRelease(currentVersionCode, currentVersionName, now)) {
                is AppUpdateDiscoveryResult.UpdateAvailable -> {
                    preferencesManager.recordAppUpdateCheckedAt(result.checkedAtMs)
                    if (result.release.releaseNotes.rawMarkdown.isNotBlank()) {
                        preferencesManager.cacheRemoteReleaseNotes(
                            versionCode = result.release.versionCode,
                            rawMarkdown = result.release.releaseNotes.rawMarkdown
                        )
                    }
                    _uiState.update {
                        it.copy(
                            lastCheckedAtMs = result.checkedAtMs,
                            status = AppUpdateStatus.Available(result.release)
                        )
                    }
                    result
                }

                is AppUpdateDiscoveryResult.UpToDate -> {
                    preferencesManager.recordAppUpdateCheckedAt(result.checkedAtMs)
                    _uiState.update {
                        it.copy(
                            lastCheckedAtMs = result.checkedAtMs,
                            status = if (force) {
                                AppUpdateStatus.UpToDate(result.checkedAtMs)
                            } else {
                                if (it.status is AppUpdateStatus.Checking) AppUpdateStatus.Idle else it.status
                            }
                        )
                    }
                    result
                }

                is AppUpdateDiscoveryResult.Failed -> {
                    if (force) {
                        _uiState.update {
                            it.copy(
                                status = AppUpdateStatus.Error(
                                    message = result.failure.message,
                                    isCritical = result.failure is AppUpdateFailure.InvalidMetadata,
                                    release = null
                                )
                            )
                        }
                    }
                    result
                }

                AppUpdateDiscoveryResult.Throttled -> AppUpdateDiscoveryResult.Throttled
            }
        }
    }

    fun startUpdateDownload(release: RemoteAppRelease) {
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            runDownloadAndVerifyFlow(release)
        }
    }

    internal suspend fun runDownloadAndVerifyFlow(release: RemoteAppRelease) {
        _uiState.update {
            it.copy(
                status = AppUpdateStatus.Downloading(
                    release = release,
                    bytesDownloaded = 0L,
                    totalBytes = release.apkSizeBytes
                )
            )
        }

        try {
            when (
                val downloadResult = downloader.downloadAndVerifyApk(release) { read, total ->
                    _uiState.update { current ->
                        if (current.status is AppUpdateStatus.Downloading) {
                            current.copy(
                                status = AppUpdateStatus.Downloading(
                                    release = release,
                                    bytesDownloaded = read,
                                    totalBytes = total
                                )
                            )
                        } else {
                            current
                        }
                    }
                }
            ) {
                is ApkDownloadResult.Failed -> {
                    val isCritical = downloadResult.failure is AppUpdateFailure.ChecksumMismatch ||
                        downloadResult.failure is AppUpdateFailure.PackageTooLarge
                    _uiState.update {
                        it.copy(
                            status = AppUpdateStatus.Error(
                                message = downloadResult.failure.message,
                                isCritical = isCritical,
                                release = release
                            )
                        )
                    }
                }

                is ApkDownloadResult.Verified -> {
                    _uiState.update { it.copy(status = AppUpdateStatus.Verifying(release)) }
                    val apkFile = File(downloadResult.apkFilePath)
                    when (
                        val verifyResult = signatureVerifier.verify(
                            apkFile = apkFile,
                            expectedMinVersionCode = release.versionCode,
                            currentInstalledVersionCode = currentVersionCode
                        )
                    ) {
                        is ApkVerificationResult.Invalid -> {
                            downloader.deleteFileQuietly(downloadResult.apkFilePath)
                            _uiState.update {
                                it.copy(
                                    status = AppUpdateStatus.Error(
                                        message = verifyResult.failure.message,
                                        isCritical = true,
                                        release = release
                                    )
                                )
                            }
                        }

                        is ApkVerificationResult.Valid -> {
                            attemptInstall(release, apkFile)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(status = AppUpdateStatus.Available(release)) }
            throw ce
        }
    }

    fun installReadyUpdate() {
        val status = _uiState.value.status
        val (release, path) = when (status) {
            is AppUpdateStatus.ReadyToInstall -> status.release to status.apkFilePath
            is AppUpdateStatus.PermissionRequired -> status.release to status.apkFilePath
            else -> return
        }
        attemptInstall(release, File(path))
    }

    fun openInstallPermissionSettings() {
        installLauncher.openUnknownSourcesSettings()
    }

    fun cancelDownload() {
        val current = _uiState.value.status
        downloadJob?.cancel()
        downloadJob = null
        val release = (current as? AppUpdateStatus.Downloading)?.release
        _uiState.update {
            it.copy(
                status = if (release != null) AppUpdateStatus.Available(release) else AppUpdateStatus.Idle
            )
        }
    }

    fun dismissWhatsNew() {
        scope.launch {
            preferencesManager.setLastSeenPatchNotesVersionCode(currentVersionCode)
        }
        _uiState.update { it.copy(showWhatsNewDialog = false) }
    }

    fun openWhatsNew(notes: AppReleaseNotes? = null) {
        val resolved = notes ?: _uiState.value.currentVersionNotes ?: AppReleaseNotes(
            versionName = currentVersionName,
            versionCode = currentVersionCode,
            summaryBody = "AniMend v$currentVersionName (Build $currentVersionCode)"
        )
        _uiState.update {
            it.copy(
                showWhatsNewDialog = true,
                whatsNewNotes = resolved
            )
        }
    }

    private fun attemptInstall(release: RemoteAppRelease, apkFile: File) {
        when (val launchResult = installLauncher.launchInstaller(apkFile)) {
            InstallLaunchResult.Launched -> {
                _uiState.update {
                    it.copy(
                        status = AppUpdateStatus.ReadyToInstall(
                            release = release,
                            apkFilePath = apkFile.absolutePath
                        )
                    )
                }
            }

            InstallLaunchResult.PermissionRequired -> {
                _uiState.update {
                    it.copy(
                        status = AppUpdateStatus.PermissionRequired(
                            release = release,
                            apkFilePath = apkFile.absolutePath,
                            message = "Allow AniMend to install app updates in Android Settings, then tap Install Update."
                        )
                    )
                }
            }

            is InstallLaunchResult.Failed -> {
                _uiState.update {
                    it.copy(
                        status = AppUpdateStatus.Error(
                            message = launchResult.message,
                            isCritical = true,
                            release = release
                        )
                    )
                }
            }
        }
    }

    private fun resolveCurrentVersionNotes(
        cachedVersionCode: Int,
        cachedMarkdown: String?
    ): AppReleaseNotes? {
        if (cachedVersionCode == currentVersionCode && !cachedMarkdown.isNullOrBlank()) {
            val parsed = PatchNotesParser.parseReleaseBody(
                markdown = cachedMarkdown,
                versionName = currentVersionName,
                versionCode = currentVersionCode
            )
            if (parsed.hasStructuredSections || parsed.summaryBody.isNotBlank()) {
                return parsed
            }
        }
        val bundled = releaseNotesAssetLoader() ?: return null
        return PatchNotesParser.parseChangelogSection(
            changelogMarkdown = bundled,
            targetVersionName = currentVersionName,
            targetVersionCode = currentVersionCode
        )
    }

    companion object {
        fun createDefault(
            context: Context,
            preferencesManager: UserPreferencesManager,
            connectivityMonitor: ConnectivityMonitor,
            config: AppUpdateConfig = AppUpdateConfig()
        ): AppUpdateCoordinator {
            val appContext = context.applicationContext
            val httpClient = CatalogReleaseConfig.createHttpClient(config.toNetworkConfig())
            return AppUpdateCoordinator(
                context = appContext,
                preferencesManager = preferencesManager,
                releaseClient = GitHubAppReleaseClient(
                    config = config,
                    httpClient = httpClient,
                    connectivityMonitor = connectivityMonitor
                ),
                downloader = ApkUpdateDownloader(
                    updatesDir = File(appContext.cacheDir, "app_updates"),
                    config = config,
                    httpClient = httpClient,
                    connectivityMonitor = connectivityMonitor
                ),
                signatureVerifier = ApkSignatureVerifier(
                    context = appContext,
                    expectedPackageName = config.expectedPackageName
                ),
                installLauncher = ApkInstallLauncher(appContext),
                connectivityMonitor = connectivityMonitor,
                config = config
            )
        }
    }
}
