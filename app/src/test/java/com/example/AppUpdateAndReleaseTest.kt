package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.update.ApkDownloadResult
import com.example.data.update.ApkInstallLauncher
import com.example.data.update.ApkSignatureVerifier
import com.example.data.update.ApkUpdateDownloader
import com.example.data.update.ApkVerificationResult
import com.example.data.update.AppUpdateConfig
import com.example.data.update.AppUpdateCoordinator
import com.example.data.update.AppUpdateDiscoveryResult
import com.example.data.update.AppUpdateFailure
import com.example.data.update.AppUpdateStatus
import com.example.data.update.AppUpdateUiState
import com.example.data.update.ArchivePackageInspector
import com.example.data.update.ArchivePackageMetadata
import com.example.data.update.GitHubAppReleaseClient
import com.example.data.update.InstalledSigningCertProvider
import com.example.data.update.PatchNotesParser
import com.example.ui.components.ArtworkConnectivityState
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.components.WhatsNewDialog
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.AniMendTheme
import com.example.ui.viewmodel.ProfileUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateAndReleaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openServers = mutableListOf<LocalHttpTestServer>()

    @After
    fun tearDown() {
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private fun startServer(
        handler: (path: String, attempt: Int) -> LocalHttpResponse
    ): LocalHttpTestServer = LocalHttpTestServer(handler).also { openServers += it }

    private fun newPrefs(): UserPreferencesManager {
        val prefsFile = tempFolder.newFile("app_update_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        return UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )
    }

    private fun testConfig(baseUrl: String, maxApkBytes: Long = 1024L * 1024L): AppUpdateConfig = AppUpdateConfig(
        owner = "Realhalimhote",
        repository = "Animend-2.0",
        apiBaseUrl = baseUrl,
        expectedPackageName = "com.drxgon.animend",
        checkIntervalMs = 24L * 60L * 60L * 1000L,
        maxApkBytes = maxApkBytes,
        connectTimeoutMs = 3_000L,
        readTimeoutMs = 3_000L,
        writeTimeoutMs = 3_000L,
        allowLoopbackHttpForTesting = true
    )

    @Test
    fun gitHubAppReleaseClient_selectsNewestOfficialApkRelease_skipsDraftsPrereleasesAndCatalogTags(): Unit = runBlocking {
        val fakeApkBytes = ByteArray(18_432) { (it % 127).toByte() }
        val apkSha = sha256Hex(fakeApkBytes)

        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            when {
                path.startsWith("/repos/") -> LocalHttpResponse(
                    statusCode = 200,
                    contentType = "application/json",
                    body = """
                        [
                          {
                            "tag_name": "v2.4-rc1",
                            "draft": false,
                            "prerelease": true,
                            "published_at": "2026-12-20T10:00:00Z",
                            "body": "### Added\n- RC item\n<!-- animend-release: versionCode=99 versionName=2.4-rc1 sha256=$apkSha -->",
                            "assets": [
                              {"name": "AniMend-v2.4-rc1.apk", "browser_download_url": "$base/assets/rc.apk", "size": ${fakeApkBytes.size}},
                              {"name": "AniMend-v2.4-rc1.apk.sha256", "browser_download_url": "$base/assets/rc.apk.sha256", "size": 90}
                            ]
                          },
                          {
                            "tag_name": "v2.5",
                            "draft": true,
                            "prerelease": false,
                            "published_at": "2026-12-21T10:00:00Z",
                            "body": "<!-- animend-release: versionCode=105 versionName=2.5 sha256=$apkSha -->",
                            "assets": [
                              {"name": "AniMend-v2.5.apk", "browser_download_url": "$base/assets/draft.apk", "size": ${fakeApkBytes.size}}
                            ]
                          },
                          {
                            "tag_name": "catalog-seq-10",
                            "draft": false,
                            "prerelease": false,
                            "published_at": "2026-12-19T10:00:00Z",
                            "body": "Catalog delta release only",
                            "assets": [
                              {"name": "animend-catalog-manifest.json", "browser_download_url": "$base/assets/manifest.json", "size": 512},
                              {"name": "AniMend-ci.apk.zip", "browser_download_url": "$base/assets/ci.zip", "size": 1000}
                            ]
                          },
                          {
                            "tag_name": "v2.3",
                            "draft": false,
                            "prerelease": false,
                            "published_at": "2026-12-18T12:00:00Z",
                            "body": "## What's New in AniMend 2.3\n\n### Added\n- Faster seasonal sync\n\n### Changed\n- Refined home layout\n\n### Fixed\n- Minor bug fix\n\n<!-- animend-release: versionCode=5 versionName=2.3 sha256=$apkSha -->",
                            "assets": [
                              {"name": "AniMend-v2.3.apk", "browser_download_url": "$base/assets/AniMend-v2.3.apk", "size": ${fakeApkBytes.size}},
                              {"name": "AniMend-v2.3.apk.sha256", "browser_download_url": "$base/assets/AniMend-v2.3.apk.sha256", "size": 84}
                            ]
                          }
                        ]
                    """.trimIndent().toByteArray()
                )
                path == "/assets/AniMend-v2.3.apk.sha256" -> LocalHttpResponse(
                    statusCode = 200,
                    contentType = "text/plain",
                    body = "$apkSha  AniMend-v2.3.apk\n".toByteArray()
                )
                else -> LocalHttpResponse(404, "application/json", ByteArray(0))
            }
        }
        serverRef = server

        val cfg = testConfig(server.baseUrl)
        val client = GitHubAppReleaseClient(
            config = cfg,
            httpClient = CatalogReleaseConfig.createHttpClient(cfg.toNetworkConfig()),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true)
        )

        // Installed versionCode = 4 -> detects v2.3 (versionCode 5)
        val found = client.findLatestCompatibleRelease(currentVersionCode = 4, currentVersionName = "2.2", nowMs = 1_796_000_000_000L)
        assertTrue(found is AppUpdateDiscoveryResult.UpdateAvailable)
        val release = (found as AppUpdateDiscoveryResult.UpdateAvailable).release
        assertEquals(5, release.versionCode)
        assertEquals("2.3", release.versionName)
        assertEquals(apkSha, release.expectedSha256)
        assertEquals(listOf("Faster seasonal sync"), release.releaseNotes.added)
        assertEquals(listOf("Refined home layout"), release.releaseNotes.changed)
        assertEquals(listOf("Minor bug fix"), release.releaseNotes.fixed)

        // Installed versionCode = 5 -> UpToDate (ignores v2.4-rc1 and draft v2.5)
        val upToDate = client.findLatestCompatibleRelease(currentVersionCode = 5, currentVersionName = "2.3", nowMs = 1_796_000_000_000L)
        assertTrue(upToDate is AppUpdateDiscoveryResult.UpToDate)
        Unit
    }

    @Test
    fun gitHubAppReleaseClient_handlesOfflineRateLimit404AndMalformedJson(): Unit = runBlocking {
        val statusToServe = AtomicInteger(403)
        val rateRemainingHeader = AtomicInteger(0)
        val rawBody = java.util.concurrent.atomic.AtomicReference("""{"message":"API rate limit exceeded"}""")

        val server = startServer { _, _ ->
            LocalHttpResponse(
                statusCode = statusToServe.get(),
                contentType = "application/json",
                body = rawBody.get().toByteArray(),
                extraHeaders = mapOf("X-RateLimit-Remaining" to rateRemainingHeader.get().toString())
            )
        }
        val connectivity = MutableConnectivityMonitor(initialOnline = false)
        val cfg = testConfig(server.baseUrl)
        val client = GitHubAppReleaseClient(
            config = cfg,
            httpClient = CatalogReleaseConfig.createHttpClient(cfg.toNetworkConfig()),
            connectivityMonitor = connectivity
        )

        val offline = client.findLatestCompatibleRelease(4, "2.2", 1000L)
        assertTrue((offline as AppUpdateDiscoveryResult.Failed).failure is AppUpdateFailure.NetworkUnavailable)

        connectivity.setOnline(true)
        val rateLimited = client.findLatestCompatibleRelease(4, "2.2", 2000L)
        assertTrue((rateLimited as AppUpdateDiscoveryResult.Failed).failure is AppUpdateFailure.RateLimited)

        statusToServe.set(404)
        val notFound = client.findLatestCompatibleRelease(4, "2.2", 3000L)
        assertEquals(404, ((notFound as AppUpdateDiscoveryResult.Failed).failure as AppUpdateFailure.HttpFailure).httpCode)

        statusToServe.set(200)
        rawBody.set("{not-valid-array")
        val malformed = client.findLatestCompatibleRelease(4, "2.2", 4000L)
        assertTrue((malformed as AppUpdateDiscoveryResult.Failed).failure is AppUpdateFailure.InvalidMetadata)
        Unit
    }

    @Test
    fun apkUpdateDownloader_streamsVerifiesSha256_andCleansUpMismatchedOrOversizedFiles(): Unit = runBlocking {
        // Larger than 8 KiB buffer to exercise multi-chunk streaming + progress reporting
        val apkBytes = ByteArray(140_000) { ((it * 31) % 251).toByte() }
        val goodSha = sha256Hex(apkBytes)
        val badSha = "0".repeat(64)

        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            when (path) {
                "/assets/good.apk" -> LocalHttpResponse(200, "application/vnd.android.package-archive", apkBytes)
                else -> LocalHttpResponse(404, "text/plain", ByteArray(0))
            }
        }
        serverRef = server

        val updatesDir = tempFolder.newFolder("apk_dl_dir_${System.nanoTime()}")
        // Plant an obsolete build 3 APK and a stale .part file to verify cleanup
        File(updatesDir, "3_AniMend-v2.1.1.apk").writeText("old")
        File(updatesDir, "4_stale.apk.part").writeText("partial")

        val cfg = testConfig(server.baseUrl, maxApkBytes = 500_000L)
        val downloader = ApkUpdateDownloader(
            updatesDir = updatesDir,
            config = cfg,
            httpClient = CatalogReleaseConfig.createHttpClient(cfg.toNetworkConfig()),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true)
        )

        downloader.cleanupObsoleteApks(currentVersionCode = 4)
        assertFalse(File(updatesDir, "3_AniMend-v2.1.1.apk").exists())
        assertFalse(File(updatesDir, "4_stale.apk.part").exists())

        val goodRelease = com.example.data.update.RemoteAppRelease(
            versionCode = 5,
            versionName = "2.3",
            tagName = "v2.3",
            publishedAt = null,
            apkAssetName = "AniMend-v2.3.apk",
            apkDownloadUrl = "${serverRef.baseUrl}assets/good.apk",
            apkSizeBytes = apkBytes.size.toLong(),
            expectedSha256 = goodSha,
            releaseNotes = PatchNotesParser.parseReleaseBody("### Added\n- Item", "2.3", 5)
        )

        val progressCalls = mutableListOf<Pair<Long, Long>>()
        val verified = downloader.downloadAndVerifyApk(goodRelease) { read, total ->
            progressCalls.add(read to total)
        }
        assertTrue(verified is ApkDownloadResult.Verified)
        val verifiedOk = verified as ApkDownloadResult.Verified
        assertEquals(goodSha, verifiedOk.sha256Hex)
        assertTrue(File(verifiedOk.apkFilePath).isFile)
        assertTrue("Expected at least two progress callbacks", progressCalls.size >= 2)
        assertEquals(apkBytes.size.toLong(), progressCalls.last().first)

        // Checksum mismatch must fail AND delete the file
        val badHashRelease = goodRelease.copy(versionCode = 6, expectedSha256 = badSha)
        val mismatch = downloader.downloadAndVerifyApk(badHashRelease)
        assertTrue((mismatch as ApkDownloadResult.Failed).failure is AppUpdateFailure.ChecksumMismatch)
        assertFalse(File(updatesDir, "6_AniMend-v2.3.apk").exists())
        assertFalse(File(updatesDir, "6_AniMend-v2.3.apk.part").exists())

        // Enforce maxApkBytes ceiling
        val tightCfg = testConfig(server.baseUrl, maxApkBytes = 32_000L)
        val tightDownloader = ApkUpdateDownloader(
            updatesDir = updatesDir,
            config = tightCfg,
            httpClient = CatalogReleaseConfig.createHttpClient(tightCfg.toNetworkConfig()),
            connectivityMonitor = MutableConnectivityMonitor(initialOnline = true)
        )
        val tooLarge = tightDownloader.downloadAndVerifyApk(goodRelease.copy(versionCode = 7))
        assertTrue((tooLarge as ApkDownloadResult.Failed).failure is AppUpdateFailure.PackageTooLarge)
        Unit
    }

    @Test
    fun apkSignatureVerifier_validatesPackageIdVersionCodeAndSigningCertificate() {
        val dummyApk = tempFolder.newFile("candidate.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val installedCert = "a1b2c3d4".repeat(8)
        val rogueCert = "f0e1d2c3".repeat(8)

        var metadataToReturn: ArchivePackageMetadata? = ArchivePackageMetadata(
            packageName = "com.drxgon.animend",
            versionCode = 5L,
            versionName = "2.3",
            signingCertSha256Digests = setOf(installedCert)
        )
        val verifier = ApkSignatureVerifier(
            expectedPackageName = "com.drxgon.animend",
            archiveInspector = object : ArchivePackageInspector {
                override fun inspectArchive(apkFile: File): ArchivePackageMetadata? = metadataToReturn
            },
            installedCertProvider = object : InstalledSigningCertProvider {
                override fun getInstalledSigningCertSha256(): Set<String> = setOf(installedCert)
            }
        )

        val valid = verifier.verify(dummyApk, expectedMinVersionCode = 5, currentInstalledVersionCode = 4)
        assertTrue(valid is ApkVerificationResult.Valid)

        metadataToReturn = metadataToReturn?.copy(packageName = "com.other.clone")
        assertTrue(verifier.verify(dummyApk, 5, 4) is ApkVerificationResult.Invalid)

        metadataToReturn = metadataToReturn?.copy(packageName = "com.drxgon.animend", versionCode = 4L)
        assertTrue(verifier.verify(dummyApk, 4, 4) is ApkVerificationResult.Invalid)

        metadataToReturn = metadataToReturn?.copy(versionCode = 5L, signingCertSha256Digests = setOf(rogueCert))
        assertTrue(verifier.verify(dummyApk, 5, 4) is ApkVerificationResult.Invalid)
    }

    @Test
    fun appUpdateCoordinator_throttles24hChecks_parsesBundledPatchNotes_andShowsWhatsNewOnce(): Unit = runBlocking {
        val fakeApkBytes = ByteArray(10_240) { 42 }
        val apkSha = sha256Hex(fakeApkBytes)
        val releaseApiHits = AtomicInteger(0)

        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            when {
                path.startsWith("/repos/") -> {
                    releaseApiHits.incrementAndGet()
                    LocalHttpResponse(
                        200,
                        "application/json",
                        """
                            [
                              {
                                "tag_name": "v2.3",
                                "draft": false,
                                "prerelease": false,
                                "published_at": "2026-12-20T10:00:00Z",
                                "body": "### Added\n- Cloud update flow\n\n<!-- animend-release: versionCode=5 versionName=2.3 sha256=$apkSha -->",
                                "assets": [
                                  {"name": "AniMend-v2.3.apk", "browser_download_url": "$base/assets/AniMend-v2.3.apk", "size": ${fakeApkBytes.size}},
                                  {"name": "AniMend-v2.3.apk.sha256", "browser_download_url": "$base/assets/AniMend-v2.3.apk.sha256", "size": 64}
                                ]
                              }
                            ]
                        """.trimIndent().toByteArray()
                    )
                }
                path == "/assets/AniMend-v2.3.apk.sha256" -> LocalHttpResponse(200, "text/plain", apkSha.toByteArray())
                else -> LocalHttpResponse(404, "text/plain", ByteArray(0))
            }
        }
        serverRef = server

        val prefs = newPrefs()
        val nowMs = 1_800_000_000_000L
        val clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
        val cfg = testConfig(server.baseUrl)
        val http = CatalogReleaseConfig.createHttpClient(cfg.toNetworkConfig())
        val updatesDir = tempFolder.newFolder("coord_updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(initialOnline = true)

        val bundledNotesMarkdown = context.assets.open("release_notes.md").bufferedReader().use { it.readText() }
        val parsed22 = PatchNotesParser.parseChangelogSection(bundledNotesMarkdown, "2.2", 4)
        assertNotNull("Bundled release_notes.md must contain section [2.2]", parsed22)
        assertTrue(parsed22!!.added.isNotEmpty())
        assertTrue(parsed22.changed.isNotEmpty())
        assertTrue(parsed22.fixed.isNotEmpty())

        val coordinator = AppUpdateCoordinator(
            context = context,
            preferencesManager = prefs,
            releaseClient = GitHubAppReleaseClient(cfg, http, connectivity),
            downloader = ApkUpdateDownloader(updatesDir, cfg, http, connectivity),
            signatureVerifier = ApkSignatureVerifier(
                expectedPackageName = "com.drxgon.animend",
                archiveInspector = object : ArchivePackageInspector {
                    override fun inspectArchive(apkFile: File): ArchivePackageMetadata? = null
                },
                installedCertProvider = object : InstalledSigningCertProvider {
                    override fun getInstalledSigningCertSha256(): Set<String> = emptySet()
                }
            ),
            installLauncher = ApkInstallLauncher(context),
            connectivityMonitor = connectivity,
            currentVersionCode = 4,
            currentVersionName = "2.2",
            clock = clock,
            config = cfg
        )

        // Fresh install / upgrade from build 3 -> triggers What's New dialog once + background update check
        coordinator.initializeOnAppReady(triggerBackgroundCheck = true)
        assertEquals(1, releaseApiHits.get())
        assertTrue(coordinator.uiState.value.showWhatsNewDialog)
        assertEquals("2.2", coordinator.uiState.value.whatsNewNotes?.versionName)
        assertTrue(coordinator.uiState.value.status is AppUpdateStatus.Available)

        // Within 24h window -> passive launch check is throttled
        val passiveAgain = coordinator.checkForUpdates(force = false)
        assertEquals(AppUpdateDiscoveryResult.Throttled, passiveAgain)
        assertEquals(1, releaseApiHits.get())

        // Manual check bypasses throttle
        val forced = coordinator.checkForUpdates(force = true)
        assertTrue(forced is AppUpdateDiscoveryResult.UpdateAvailable)
        assertEquals(2, releaseApiHits.get())

        // Render WhatsNewDialog and dismiss it; ensure DataStore persists lastSeenPatchNotesVersionCode = 4
        composeRule.setContent {
            AniMendTheme {
                val state = coordinator.uiState.collectAsStateWithLifecycle().value
                CompositionLocalProvider(LocalArtworkConnectivity provides ArtworkConnectivityState(isOnline = false)) {
                    ProfileScreen(
                        uiState = ProfileUiState(appUpdate = state),
                        onToggleExplicitContent = {},
                        onToggleGenre = {},
                        onToggleTheme = {},
                        onAnimeClick = {},
                        onOpenBackupRestore = {},
                        onCheckForUpdates = {},
                        onDownloadUpdate = {},
                        onInstallUpdate = {},
                        onCancelDownload = {},
                        onOpenInstallPermissionSettings = {},
                        onOpenPatchNotes = { coordinator.openWhatsNew(it) }
                    )
                    val notes = state.whatsNewNotes
                    if (state.showWhatsNewDialog && notes != null) {
                        WhatsNewDialog(
                            notes = notes,
                            onDismiss = { coordinator.dismissWhatsNew() }
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("whats_new_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("AniMend v2.2").assertIsDisplayed()
        composeRule.onNodeWithTag("whats_new_dismiss_button").performClick()
        composeRule.waitForIdle()
        assertFalse(coordinator.uiState.value.showWhatsNewDialog)

        var seenCode = prefs.preferencesFlow.first().lastSeenPatchNotesVersionCode
        val deadline = System.currentTimeMillis() + 3_000L
        while (seenCode < 4 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, java.util.concurrent.TimeUnit.MILLISECONDS)
            kotlinx.coroutines.delay(25)
            seenCode = prefs.preferencesFlow.first().lastSeenPatchNotesVersionCode
        }
        assertEquals(4, seenCode)
        assertFalse(coordinator.uiState.value.showWhatsNewDialog)

        // Second initialization on same versionCode must NOT auto-open What's New
        val secondCoordinator = AppUpdateCoordinator(
            context = context,
            preferencesManager = prefs,
            releaseClient = GitHubAppReleaseClient(cfg, http, connectivity),
            downloader = ApkUpdateDownloader(updatesDir, cfg, http, connectivity),
            signatureVerifier = ApkSignatureVerifier(
                expectedPackageName = "com.drxgon.animend",
                archiveInspector = object : ArchivePackageInspector {
                    override fun inspectArchive(apkFile: File): ArchivePackageMetadata? = null
                },
                installedCertProvider = object : InstalledSigningCertProvider {
                    override fun getInstalledSigningCertSha256(): Set<String> = emptySet()
                }
            ),
            installLauncher = ApkInstallLauncher(context),
            connectivityMonitor = connectivity,
            currentVersionCode = 4,
            currentVersionName = "2.2",
            clock = clock,
            config = cfg
        )
        secondCoordinator.initializeOnAppReady(triggerBackgroundCheck = false)
        assertFalse(secondCoordinator.uiState.value.showWhatsNewDialog)
        assertNull(
            (secondCoordinator.uiState.value.status as? AppUpdateStatus.Error)?.message
        )
        Unit
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.ROOT, b) }

    private data class LocalHttpResponse(
        val statusCode: Int,
        val contentType: String,
        val body: ByteArray,
        val extraHeaders: Map<String, String> = emptyMap()
    )

    private class LocalHttpTestServer(
        private val handler: (String, Int) -> LocalHttpResponse
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val attempts = AtomicInteger(0)
        private val workerThreads = CopyOnWriteArrayList<Thread>()
        @Volatile
        private var closed = false

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}/"

        private val acceptThread = Thread {
            while (!closed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                val worker = Thread { handleClient(client) }.apply { isDaemon = true }
                workerThreads.add(worker)
                worker.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handleClient(socket: Socket) {
            socket.use { client ->
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                val resp = handler(path, attempts.incrementAndGet())
                val out = ByteArrayOutputStream()
                val headers = StringBuilder()
                    .append("HTTP/1.1 ${resp.statusCode} Status\r\n")
                    .append("Content-Type: ${resp.contentType}\r\n")
                    .append("Connection: close\r\n")
                    .append("Content-Length: ${resp.body.size}\r\n")
                resp.extraHeaders.forEach { (k, v) ->
                    headers.append("$k: $v\r\n")
                }
                headers.append("\r\n")
                out.write(headers.toString().toByteArray(Charsets.US_ASCII))
                if (resp.body.isNotEmpty()) {
                    out.write(resp.body)
                }
                client.getOutputStream().write(out.toByteArray())
                client.getOutputStream().flush()
            }
        }

        override fun close() {
            closed = true
            runCatching { serverSocket.close() }
            runCatching { acceptThread.join(500) }
            workerThreads.forEach { runCatching { it.join(200) } }
        }
    }
}
