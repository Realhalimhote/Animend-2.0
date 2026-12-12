package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.CatalogDeltaApplier
import com.example.data.catalog.CatalogDeltaStreamParser
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateCoordinator
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.GitHubCatalogReleaseClient
import com.example.data.catalog.remote.ReleaseDiscoveryResult
import com.example.data.catalog.remote.StreamingCatalogDownloader
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import com.example.data.catalog.DeltaRejectionReason
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteCatalogManifestParser
import com.example.ui.viewmodel.CatalogRefreshFeedbackMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogPublishingAndCompatibilityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openServers = mutableListOf<LocalHttpServer>()

    @After
    fun tearDown() {
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private fun projectRootDir(): File {
        val candidates = listOf(
            File("."),
            File(".."),
            File("../..")
        ).map { it.canonicalFile }
        return candidates.firstOrNull { File(it, "tools/catalog_publisher.py").isFile }
            ?: error("Could not locate project root containing tools/catalog_publisher.py from ${File(".").canonicalPath}")
    }

    private fun runPythonPublisher(
        previousFiles: List<File>,
        currentFile: File,
        outputDir: File,
        packageId: String,
        packageVersion: Int = 1,
        minAppVersionCode: Int = 3,
        maxAppVersionCode: Int? = null,
        releaseChannel: String = "production",
        releaseTag: String = "",
        downloadBaseUrl: String
    ) {
        val root = projectRootDir()
        val script = File(root, "tools/catalog_publisher.py")
        val cmd = mutableListOf(
            "python3",
            script.absolutePath,
            "generate",
            "--current", currentFile.absolutePath,
            "--output-dir", outputDir.absolutePath,
            "--package-id", packageId,
            "--package-version", packageVersion.toString(),
            "--min-app-version-code", minAppVersionCode.toString(),
            "--release-channel", releaseChannel,
            "--download-base-url", downloadBaseUrl,
            "--notes", "Automated integration test package"
        )
        previousFiles.forEach { prev ->
            cmd += listOf("--previous", prev.absolutePath)
        }
        if (maxAppVersionCode != null) {
            cmd += listOf("--max-app-version-code", maxAppVersionCode.toString())
        }
        if (releaseTag.isNotBlank()) {
            cmd += listOf("--release-tag", releaseTag)
        }

        val proc = ProcessBuilder(cmd)
            .directory(root)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText()
        assertTrue("Python process timed out", proc.waitFor(30, TimeUnit.SECONDS))
        assertEquals("catalog_publisher.py failed:\n$output", 0, proc.exitValue())
    }

    private suspend fun createCoordinatorEnv(
        serverBaseUrl: String,
        appVersionCode: Int,
        includePrereleases: Boolean = false,
        maxPackageBytes: Long = CatalogReleaseConfig.DEFAULT_MAX_PACKAGE_BYTES
    ): TestCoordEnv {
        val dbFile = tempFolder.newFile("compat_${appVersionCode}_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("compat_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        // Seed baseline rows matching synthetic seq1 entries (990001 active, 990002 active)
        val initialRows = listOf(
            sampleEntity(
                id = 990_001,
                title = "Synthetic Horizon",
                episodes = 12,
                status = "Currently Airing",
                score = 8.1,
                coverUrl = "https://cached.local/custom_990001.jpg"
            ),
            sampleEntity(
                id = 990_002,
                title = "Legacy Promo Placeholder",
                episodes = 1,
                status = "Finished Airing",
                score = 5.5,
                coverUrl = "https://cached.local/custom_990002.jpg"
            )
        )
        db.animeDao().insertBatchRaw(initialRows)

        val nowMs = 1_790_000_000_000L
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action", "Sci-Fi"), setOf("Space"))
        prefs.setIncludeExplicitContent(false)

        db.catalogSyncDao().upsertSyncState(
            CatalogSyncStateEntity(
                id = CatalogSyncStateEntity.SINGLETON_ID,
                baseCatalogVersion = 1,
                currentCatalogVersion = 1,
                baselineInitialized = true,
                lastPatchId = null,
                baselineInitializedAtMs = nowMs - 10_000L,
                lastUpdatedAtMs = nowMs - 10_000L
            )
        )

        val updatesDir = tempFolder.newFolder("compat_updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(true)
        val config = CatalogReleaseConfig(
            owner = "Realhalimhote",
            repository = "Animend-2.0",
            apiBaseUrl = serverBaseUrl,
            manifestAssetName = CatalogReleaseConfig.DEFAULT_MANIFEST_ASSET_NAME,
            includePrereleases = includePrereleases,
            maxPackageBytes = maxPackageBytes,
            connectTimeoutMs = 3_000L,
            readTimeoutMs = 3_000L,
            writeTimeoutMs = 3_000L,
            allowLoopbackHttpForTesting = true
        )
        val httpClient = CatalogReleaseConfig.createHttpClient(config)
        val releaseClient = GitHubCatalogReleaseClient(config, httpClient, connectivity)
        val downloader = StreamingCatalogDownloader(
            updatesDir = updatesDir,
            config = config,
            httpClient = httpClient,
            connectivityMonitor = connectivity,
            appVersionCode = appVersionCode
        )
        val applier = CatalogDeltaApplier(
            database = db,
            preferencesManager = prefs,
            appVersionCode = appVersionCode,
            clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC)
        )
        val coordinator = CatalogUpdateCoordinator(
            catalogSyncDao = db.catalogSyncDao(),
            preferencesManager = prefs,
            releaseClient = releaseClient,
            downloader = downloader,
            catalogDeltaApplier = applier,
            appVersionCode = appVersionCode
        )
        return TestCoordEnv(db, prefs, releaseClient, coordinator, updatesDir)
    }

    private data class TestCoordEnv(
        val db: AniMendDatabase,
        val prefs: UserPreferencesManager,
        val releaseClient: GitHubCatalogReleaseClient,
        val coordinator: CatalogUpdateCoordinator,
        val updatesDir: File
    )

    @Test
    fun pythonCliGeneratedMultiStepUpdates_applyConsecutivelyForOlderVersionCode3_preservingWatchlistAndCovers() =
        runBlocking {
            val root = projectRootDir()
            val seq1 = File(root, "tools/fixtures/snapshot_seq1.json")
            val seq2 = File(root, "tools/fixtures/snapshot_seq2.json")
            val seq3 = File(root, "tools/fixtures/snapshot_seq3.json")

            val outSeq2 = tempFolder.newFolder("cli_out_seq2")
            val outSeq3 = tempFolder.newFolder("cli_out_seq3")

            var activePhase = 2
            lateinit var server: LocalHttpServer
            server = LocalHttpServer { path ->
                val activeDir = if (activePhase == 2) outSeq2 else outSeq3
                val activeTag = if (activePhase == 2) "catalog-seq-2" else "catalog-seq-3"
                when {
                    path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                        val assets = activeDir.listFiles().orEmpty().sortedBy { it.name }.joinToString(",") { f ->
                            """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/assets/${activeTag}/${f.name}","size":${f.length()}}"""
                        }
                        val releasesJson = """[{"tag_name":"$activeTag","draft":false,"prerelease":false,"published_at":"2026-12-12T00:00:00Z","assets":[$assets]}]"""
                        HttpResp(200, releasesJson.toByteArray())
                    }
                    path.startsWith("/assets/$activeTag/") -> {
                        val fileName = path.removePrefix("/assets/$activeTag/")
                        val target = File(activeDir, fileName)
                        if (target.isFile) HttpResp(200, target.readBytes()) else HttpResp(404, ByteArray(0))
                    }
                    else -> HttpResp(404, ByteArray(0))
                }
            }.also { openServers += it }

            runPythonPublisher(
                previousFiles = listOf(seq1),
                currentFile = seq2,
                outputDir = outSeq2,
                packageId = "synthetic-step",
                minAppVersionCode = 3,
                releaseChannel = "production",
                downloadBaseUrl = "${server.baseUrl}/assets/catalog-seq-2"
            )
            runPythonPublisher(
                previousFiles = listOf(seq1, seq2),
                currentFile = seq3,
                outputDir = outSeq3,
                packageId = "synthetic-step",
                minAppVersionCode = 3,
                releaseChannel = "production",
                downloadBaseUrl = "${server.baseUrl}/assets/catalog-seq-3"
            )

            // Cross-verify Android stream parser validates Python output directly
            val deltaFile2 = File(outSeq2, "synthetic-step-v1-delta.json")
            val parsedDelta2 = deltaFile2.inputStream().use { CatalogDeltaStreamParser.validateStream(it) }
            assertEquals(1, parsedDelta2.requiredBaseCatalogVersion)
            assertEquals(2, parsedDelta2.targetCatalogVersion)

            // Simulate an unchanged older supported client: AniMend 2.1.1 (versionCode = 3)
            val env = createCoordinatorEnv(serverBaseUrl = server.baseUrl, appVersionCode = 3)
            env.db.watchlistDao().upsertEntry(
                WatchlistEntryEntity(
                    animeId = 990_001,
                    status = WatchStatus.WATCHING.name,
                    isFavourite = true,
                    userRating = 9,
                    updatedAt = 1_790_000_000_123L
                )
            )
            env.db.watchlistDao().upsertEntry(
                WatchlistEntryEntity(
                    animeId = 990_002,
                    status = WatchStatus.WATCHED.name,
                    isFavourite = false,
                    userRating = 6,
                    updatedAt = 1_790_000_000_124L
                )
            )

            // Step 1 -> 2 on versionCode 3
            val res1 = env.coordinator.syncCatalogUpdateOnce()
            assertTrue("Expected Applied for 1->2, got $res1", res1 is CatalogUpdateSyncResult.Applied)
            assertEquals(2, (res1 as CatalogUpdateSyncResult.Applied).applyResult.newCatalogVersion)

            // Re-sync while at seq 2 -> NoUpdateAvailable
            val noop = env.coordinator.syncCatalogUpdateOnce()
            assertTrue(noop is CatalogUpdateSyncResult.NoUpdateAvailable)

            // Step 2 -> 3 on same unchanged versionCode 3
            activePhase = 3
            val res2 = env.coordinator.syncCatalogUpdateOnce()
            assertTrue("Expected Applied for 2->3, got $res2", res2 is CatalogUpdateSyncResult.Applied)
            assertEquals(3, (res2 as CatalogUpdateSyncResult.Applied).applyResult.newCatalogVersion)

            // Verify DB state, exclusions, relations, receipts, personal data & cached cover preservation
            val syncState = env.db.catalogSyncDao().getSyncState()!!
            assertEquals(3, syncState.currentCatalogVersion)
            assertEquals(1, syncState.baseCatalogVersion)

            val patched = env.db.animeDao().getAnimeById(990_001)!!
            assertEquals(24, patched.episodes)
            assertEquals("Finished Airing", patched.status)
            assertEquals("https://cached.local/custom_990001.jpg", patched.coverUrl)

            val deactivated = env.db.animeDao().getAnimeById(990_002)!!
            assertFalse(deactivated.isActive)

            assertNotNull(env.db.animeDao().getAnimeById(990_003))
            assertNull("Music entry must stay excluded", env.db.animeDao().getAnimeById(990_004))
            assertNotNull(env.db.animeDao().getAnimeById(990_005))

            val relations = env.db.catalogSyncDao().getRelationsForAnime(990_001)
            assertEquals(2, relations.size)

            val watch990001 = env.db.watchlistDao().getEntry(990_001)!!
            assertEquals(WatchStatus.WATCHING.name, watch990001.status)
            assertTrue(watch990001.isFavourite)
            assertEquals(9, watch990001.userRating)
            assertNotNull("Personal watchlist entry survives deactivation", env.db.watchlistDao().getEntry(990_002))

            val prefs = env.prefs.preferencesFlow.first()
            assertEquals(setOf("Action", "Sci-Fi"), prefs.preferredGenres.toSet())
        }

    @Test
    fun clientAtBaselineSeq1_upgradesDirectlyToSeq3ViaMultiBaseManifest() = runBlocking {
        val root = projectRootDir()
        val seq1 = File(root, "tools/fixtures/snapshot_seq1.json")
        val seq2 = File(root, "tools/fixtures/snapshot_seq2.json")
        val seq3 = File(root, "tools/fixtures/snapshot_seq3.json")
        val outSeq3 = tempFolder.newFolder("cli_multibase_seq3")

        lateinit var server: LocalHttpServer
        server = LocalHttpServer { path ->
            when {
                path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                    val assets = outSeq3.listFiles().orEmpty().sortedBy { it.name }.joinToString(",") { f ->
                        """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/assets/${f.name}","size":${f.length()}}"""
                    }
                    HttpResp(200, """[{"tag_name":"catalog-seq-3","draft":false,"prerelease":false,"assets":[$assets]}]""".toByteArray())
                }
                path.startsWith("/assets/") -> {
                    val target = File(outSeq3, path.removePrefix("/assets/"))
                    if (target.isFile) HttpResp(200, target.readBytes()) else HttpResp(404, ByteArray(0))
                }
                else -> HttpResp(404, ByteArray(0))
            }
        }.also { openServers += it }

        runPythonPublisher(
            previousFiles = listOf(seq1, seq2),
            currentFile = seq3,
            outputDir = outSeq3,
            packageId = "cumulative-delta",
            minAppVersionCode = 3,
            releaseChannel = "production",
            downloadBaseUrl = "${server.baseUrl}/assets"
        )

        val env = createCoordinatorEnv(serverBaseUrl = server.baseUrl, appVersionCode = 4)
        val result = env.coordinator.syncCatalogUpdateOnce()
        assertTrue("Expected direct 1->3 upgrade, got $result", result is CatalogUpdateSyncResult.Applied)
        assertEquals(3, env.db.catalogSyncDao().getSyncState()!!.currentCatalogVersion)
        assertNotNull(env.db.animeDao().getAnimeById(990_005))
    }

    @Test
    fun versionCompatibility_rejectsFutureSchemaRequiringHigherMinAppVersionOrLowerMaxAppVersion() = runBlocking {
        val root = projectRootDir()
        val seq1 = File(root, "tools/fixtures/snapshot_seq1.json")
        val seq2 = File(root, "tools/fixtures/snapshot_seq2.json")
        val outDir = tempFolder.newFolder("future_schema_pkg")

        lateinit var server: LocalHttpServer
        server = LocalHttpServer { path ->
            when {
                path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                    val assets = outDir.listFiles().orEmpty().sortedBy { it.name }.joinToString(",") { f ->
                        """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/assets/${f.name}","size":${f.length()}}"""
                    }
                    HttpResp(200, """[{"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[$assets]}]""".toByteArray())
                }
                path.startsWith("/assets/") -> {
                    val target = File(outDir, path.removePrefix("/assets/"))
                    if (target.isFile) HttpResp(200, target.readBytes()) else HttpResp(404, ByteArray(0))
                }
                else -> HttpResp(404, ByteArray(0))
            }
        }.also { openServers += it }

        // Require future appVersionCode >= 5 (e.g., future Room v4 schema update)
        runPythonPublisher(
            previousFiles = listOf(seq1),
            currentFile = seq2,
            outputDir = outDir,
            packageId = "future-schema-delta",
            minAppVersionCode = 5,
            releaseChannel = "production",
            downloadBaseUrl = "${server.baseUrl}/assets"
        )

        val envV4 = createCoordinatorEnv(serverBaseUrl = server.baseUrl, appVersionCode = 4)
        val failFuture = envV4.coordinator.syncCatalogUpdateOnce()
        assertTrue(failFuture is CatalogUpdateSyncResult.Failed)
        assertTrue((failFuture as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.IncompatibleAppVersion)
        assertEquals(1, envV4.db.catalogSyncDao().getSyncState()!!.currentCatalogVersion)
        assertNull(envV4.db.animeDao().getAnimeById(990_003))

        // Enforce maxAppVersionCode = 3: appVersionCode=4 rejects safely while appVersionCode=3 accepts
        val outMax3 = tempFolder.newFolder("capped_max3_pkg")
        lateinit var maxServer: LocalHttpServer
        maxServer = LocalHttpServer { path ->
            when {
                path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                    val assets = outMax3.listFiles().orEmpty().sortedBy { it.name }.joinToString(",") { f ->
                        """{"name":"${f.name}","browser_download_url":"${maxServer.baseUrl}/assets/${f.name}","size":${f.length()}}"""
                    }
                    HttpResp(200, """[{"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[$assets]}]""".toByteArray())
                }
                path.startsWith("/assets/") -> {
                    val target = File(outMax3, path.removePrefix("/assets/"))
                    if (target.isFile) HttpResp(200, target.readBytes()) else HttpResp(404, ByteArray(0))
                }
                else -> HttpResp(404, ByteArray(0))
            }
        }.also { openServers += it }

        runPythonPublisher(
            previousFiles = listOf(seq1),
            currentFile = seq2,
            outputDir = outMax3,
            packageId = "legacy-only-delta",
            minAppVersionCode = 3,
            maxAppVersionCode = 3,
            releaseChannel = "production",
            downloadBaseUrl = "${maxServer.baseUrl}/assets"
        )

        val envCapV4 = createCoordinatorEnv(serverBaseUrl = maxServer.baseUrl, appVersionCode = 4)
        val capFail = envCapV4.coordinator.syncCatalogUpdateOnce()
        assertTrue((capFail as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.IncompatibleAppVersion)

        val envCapV3 = createCoordinatorEnv(serverBaseUrl = maxServer.baseUrl, appVersionCode = 3)
        val capPass = envCapV3.coordinator.syncCatalogUpdateOnce()
        assertTrue("Expected Applied for appVersionCode=3 within 3..3, got $capPass", capPass is CatalogUpdateSyncResult.Applied)
    }

    @Test
    fun releaseDiscovery_ignoresTestTaggedAndPrereleaseCatalogsInProductionMode() = runBlocking {
        val root = projectRootDir()
        val seq1 = File(root, "tools/fixtures/snapshot_seq1.json")
        val seq2 = File(root, "tools/fixtures/snapshot_seq2.json")
        val seq3 = File(root, "tools/fixtures/snapshot_seq3.json")

        val testOut = tempFolder.newFolder("test_channel_out")
        val prodOut = tempFolder.newFolder("prod_channel_out")

        lateinit var server: LocalHttpServer
        server = LocalHttpServer { path ->
            when {
                path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                    val testAssets = testOut.listFiles().orEmpty().joinToString(",") { f ->
                        """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/test/${f.name}","size":${f.length()}}"""
                    }
                    val prodAssets = prodOut.listFiles().orEmpty().joinToString(",") { f ->
                        """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/prod/${f.name}","size":${f.length()}}"""
                    }
                    // Simulate BOTH a properly flagged prerelease AND an accidentally unflagged catalog-test-* tag
                    val body = """
                        [
                          {"tag_name":"catalog-test-seq-99","draft":false,"prerelease":false,"assets":[$testAssets]},
                          {"tag_name":"catalog-test-seq-3","draft":false,"prerelease":true,"assets":[$testAssets]},
                          {"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[$prodAssets]}
                        ]
                    """.trimIndent()
                    HttpResp(200, body.toByteArray())
                }
                path.startsWith("/test/") -> {
                    val f = File(testOut, path.removePrefix("/test/"))
                    if (f.isFile) HttpResp(200, f.readBytes()) else HttpResp(404, ByteArray(0))
                }
                path.startsWith("/prod/") -> {
                    val f = File(prodOut, path.removePrefix("/prod/"))
                    if (f.isFile) HttpResp(200, f.readBytes()) else HttpResp(404, ByteArray(0))
                }
                else -> HttpResp(404, ByteArray(0))
            }
        }.also { openServers += it }

        runPythonPublisher(
            previousFiles = listOf(seq1),
            currentFile = seq3,
            outputDir = testOut,
            packageId = "test-only",
            minAppVersionCode = 3,
            releaseChannel = "test",
            releaseTag = "catalog-test-seq-3",
            downloadBaseUrl = "${server.baseUrl}/test"
        )
        runPythonPublisher(
            previousFiles = listOf(seq1),
            currentFile = seq2,
            outputDir = prodOut,
            packageId = "prod-only",
            minAppVersionCode = 3,
            releaseChannel = "production",
            downloadBaseUrl = "${server.baseUrl}/prod"
        )

        // Production config ignores both catalog-test-* releases and selects catalog-seq-2
        val prodEnv = createCoordinatorEnv(
            serverBaseUrl = server.baseUrl,
            appVersionCode = 4,
            includePrereleases = false
        )
        val prodDiscovery = prodEnv.releaseClient.discoverLatestManifest()
        assertTrue(prodDiscovery is ReleaseDiscoveryResult.Found)
        val discovered = (prodDiscovery as ReleaseDiscoveryResult.Found).discovered
        assertEquals("catalog-seq-2", discovered.release.tagName)
        assertEquals(2, discovered.manifest.latestCatalogSequence)

        // Prerelease/staging config sees the test release
        val stagingEnv = createCoordinatorEnv(
            serverBaseUrl = server.baseUrl,
            appVersionCode = 4,
            includePrereleases = true
        )
        val stagingDiscovery = stagingEnv.releaseClient.discoverLatestManifest()
        assertTrue(stagingDiscovery is ReleaseDiscoveryResult.Found)
        assertEquals("catalog-test-seq-99", (stagingDiscovery as ReleaseDiscoveryResult.Found).discovered.release.tagName)
    }

    @Test
    fun pythonPublisher_hashContractAndDoubleFormattingMatchAndroidVerifier_andSwappedHashIsRejectedIntact() =
        runBlocking {
            val prevFile = tempFolder.newFile("edge_prev_seq1.json")
            val currFile = tempFolder.newFile("edge_curr_seq2.json")
            prevFile.writeText(
                """
                {
                  "catalogSequence": 1,
                  "entries": [
                    {
                      "animeId": 990001,
                      "title": "Edge Score Baseline",
                      "score": 8.0,
                      "isActive": true,
                      "metadataSource": "synthetic",
                      "metadataUpdatedAt": 1790000000000
                    }
                  ]
                }
                """.trimIndent(),
                Charsets.UTF_8
            )
            currFile.writeText(
                """
                {
                  "catalogSequence": 2,
                  "entries": [
                    {
                      "animeId": 990001,
                      "title": "Edge Score Baseline",
                      "score": 0.0005,
                      "isActive": true,
                      "metadataSource": "synthetic",
                      "metadataUpdatedAt": 1790000050000
                    },
                    {
                      "animeId": 990006,
                      "title": "Scientific Double Entry",
                      "type": "TV",
                      "score": 0.00001,
                      "isActive": true,
                      "metadataSource": "synthetic",
                      "metadataUpdatedAt": 1790000050000
                    }
                  ]
                }
                """.trimIndent(),
                Charsets.UTF_8
            )

            val outDir = tempFolder.newFolder("hash_contract_out")
            var serveSwappedManifest = false
            lateinit var server: LocalHttpServer
            server = LocalHttpServer { path ->
                when {
                    path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                        val assets = outDir.listFiles().orEmpty().sortedBy { it.name }.joinToString(",") { f ->
                            val size = if (f.name == "animend-catalog-manifest.json" && serveSwappedManifest) {
                                File(outDir, "swapped-manifest.json").length()
                            } else {
                                f.length()
                            }
                            """{"name":"${f.name}","browser_download_url":"${server.baseUrl}/assets/${f.name}","size":$size}"""
                        }
                        HttpResp(200, """[{"tag_name":"catalog-seq-2","draft":false,"prerelease":false,"assets":[$assets]}]""".toByteArray())
                    }
                    path == "/assets/animend-catalog-manifest.json" -> {
                        val target = if (serveSwappedManifest) {
                            File(outDir, "swapped-manifest.json")
                        } else {
                            File(outDir, "animend-catalog-manifest.json")
                        }
                        HttpResp(200, target.readBytes())
                    }
                    path.startsWith("/assets/") -> {
                        val target = File(outDir, path.removePrefix("/assets/"))
                        if (target.isFile) HttpResp(200, target.readBytes()) else HttpResp(404, ByteArray(0))
                    }
                    else -> HttpResp(404, ByteArray(0))
                }
            }.also { openServers += it }

            runPythonPublisher(
                previousFiles = listOf(prevFile),
                currentFile = currFile,
                outputDir = outDir,
                packageId = "edge-hash-pkg",
                minAppVersionCode = 3,
                releaseChannel = "production",
                downloadBaseUrl = "${server.baseUrl}/assets"
            )

            val manifestBytes = File(outDir, "animend-catalog-manifest.json").readBytes()
            val parsedManifest = (RemoteCatalogManifestParser.parse(
                manifestBytes.inputStream(),
                allowLoopbackHttpForTesting = true
            ) as com.example.data.catalog.remote.ManifestParseResult.Valid).manifest
            val descriptor = parsedManifest.packages.single()
            val deltaFile = File(outDir, descriptor.assetName)
            val deltaManifest = deltaFile.inputStream().use { CatalogDeltaStreamParser.validateStream(it) }

            val actualFileSha = java.security.MessageDigest.getInstance("SHA-256")
                .digest(deltaFile.readBytes())
                .joinToString("") { "%02x".format(it) }

            assertEquals(actualFileSha, descriptor.sha256)
            assertNotEquals(
                "Descriptor sha256 (raw file) must differ from delta payloadSha256 (canonical ops)",
                descriptor.sha256,
                deltaManifest.payloadSha256
            )

            // Craft a broken manifest where descriptor.sha256 erroneously uses payloadSha256
            val swappedManifest = parsedManifest.copy(
                packages = listOf(descriptor.copy(sha256 = deltaManifest.payloadSha256))
            )
            File(outDir, "swapped-manifest.json").writeText(
                RemoteCatalogManifestCodec.encode(swappedManifest),
                Charsets.UTF_8
            )

            serveSwappedManifest = true
            val rejectedEnv = createCoordinatorEnv(serverBaseUrl = server.baseUrl, appVersionCode = 4)
            rejectedEnv.db.watchlistDao().upsertEntry(
                WatchlistEntryEntity(
                    animeId = 990_001,
                    status = WatchStatus.WATCHING.name,
                    isFavourite = true,
                    userRating = 8,
                    updatedAt = 1_790_000_000_200L
                )
            )
            val swappedFailure = rejectedEnv.coordinator.syncCatalogUpdateOnce()
            assertTrue("Swapped hash manifest must fail verification", swappedFailure is CatalogUpdateSyncResult.Failed)
            assertTrue((swappedFailure as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.ChecksumMismatch)
            assertEquals(1, rejectedEnv.db.catalogSyncDao().getSyncState()!!.currentCatalogVersion)
            assertNull(rejectedEnv.db.animeDao().getAnimeById(990_006))
            assertNotNull(rejectedEnv.db.watchlistDao().getEntry(990_001))

            // Valid manifest succeeds and validates edge Double scores + inserts cleanly
            serveSwappedManifest = false
            val validResult = rejectedEnv.coordinator.syncCatalogUpdateOnce()
            assertTrue("Expected Applied after fixing swapped hash, got $validResult", validResult is CatalogUpdateSyncResult.Applied)
            assertEquals(2, rejectedEnv.db.catalogSyncDao().getSyncState()!!.currentCatalogVersion)
            assertEquals(0.0005, rejectedEnv.db.animeDao().getAnimeById(990_001)!!.score!!, 1e-9)
            assertEquals(0.00001, rejectedEnv.db.animeDao().getAnimeById(990_006)!!.score!!, 1e-9)
        }

    @Test
    fun refreshFailureMapper_distinguishesVerificationCategories_andSanitizesDiagnostics() {
        val verificationFailures = listOf(
            CatalogUpdateFailure.UnsupportedManifest("Unsupported format v9"),
            CatalogUpdateFailure.InvalidPackageMetadata("Missing manifest asset"),
            CatalogUpdateFailure.PackageTooLarge(25_000_000L, 16_000_000L, "Too big"),
            CatalogUpdateFailure.ChecksumMismatch("aaaa1111bbbb2222", "cccc3333dddd4444", "Hash mismatch"),
            CatalogUpdateFailure.InvalidDeltaPackage(DeltaRejectionReason.COUNT_MISMATCH, "Counts differ"),
            CatalogUpdateFailure.SequenceMismatch(1, 2, 3, "Seq mismatch")
        )

        val mapped = verificationFailures.map {
            CatalogRefreshFeedbackMapper.fromSyncResult(CatalogUpdateSyncResult.Failed(it))
        }
        val messages = mapped.map { it.message }
        assertEquals(
            "Each failure category must surface a distinct concise message",
            verificationFailures.size,
            messages.toSet().size
        )
        assertTrue(mapped.all { !it.autoDismissible })
        assertEquals(
            listOf(
                "UnsupportedManifest",
                "InvalidPackageMetadata",
                "PackageTooLarge",
                "ChecksumMismatch",
                "InvalidDeltaPackage",
                "SequenceMismatch"
            ),
            mapped.map { it.failureCategory }
        )

        // Secret/credential redaction in diagnostic summary
        val withUrlSecret = CatalogUpdateFailure.InvalidPackageMetadata(
            "Failed fetching https://user:secretpass@example.test/path?token=supersecret123"
        )
        val sanitized = CatalogRefreshFeedbackMapper.fromSyncResult(CatalogUpdateSyncResult.Failed(withUrlSecret))
        assertFalse(sanitized.diagnosticSummary!!.contains("secretpass"))
        assertFalse(sanitized.diagnosticSummary!!.contains("supersecret123"))
        assertTrue(sanitized.diagnosticSummary!!.contains("[redacted]"))
    }

    private fun sampleEntity(
        id: Int,
        title: String,
        episodes: Int,
        status: String,
        score: Double,
        coverUrl: String?
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Controlled test series baseline entry.",
        type = "TV",
        source = "Original",
        episodes = episodes,
        status = status,
        duration = "24 min",
        rating = "PG-13",
        year = 2026,
        season = "Spring",
        score = score,
        scoredBy = 1000,
        members = 5000,
        favorites = 120,
        rank = 400,
        popularity = 350,
        genresCsv = "Action|Sci-Fi",
        themesCsv = "Space",
        demographicsCsv = "Shounen",
        studiosCsv = "TestWorks",
        genresToken = "|Action|Sci-Fi|",
        themesToken = "|Space|",
        demographicsToken = "|Shounen|",
        studiosToken = "|TestWorks|",
        coverUrl = coverUrl,
        searchNormalized = title.lowercase(),
        isActive = true,
        metadataSource = "synthetic-fixture",
        metadataUpdatedAt = 1_790_000_000_000L
    )

    private data class HttpResp(val code: Int, val body: ByteArray)

    private class LocalHttpServer(
        private val handler: (path: String) -> HttpResp
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        @Volatile
        private var running = true
        val requestedPaths = CopyOnWriteArrayList<String>()
        val baseUrl: String = "http://127.0.0.1:${socket.localPort}"

        private val thread = Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                Thread { handleClient(client) }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handleClient(client: Socket) {
            client.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                requestedPaths.add(path)
                val resp = handler(path)
                val out = s.getOutputStream()
                val header = "HTTP/1.1 ${resp.code} OK\r\n" +
                    "Content-Length: ${resp.body.size}\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray())
                out.write(resp.body)
                out.flush()
            }
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
            thread.interrupt()
        }
    }
}
