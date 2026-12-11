package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.DeltaApplyResult
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.remote.CatalogPackageDownloadResult
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogUpdateCheckResult
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.ManifestParseResult
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteCatalogManifestParser
import com.example.data.catalog.remote.RemoteDeltaPackageDescriptor
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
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
import org.robolectric.annotation.Config
import java.io.BufferedReader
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
class RemoteCatalogUpdateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openServers = mutableListOf<LocalHttpTestServer>()

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @After
    fun tearDown() {
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private fun startServer(
        handler: (requestPath: String, attempt: Int) -> LocalHttpResponse
    ): LocalHttpTestServer {
        return LocalHttpTestServer(handler).also { openServers += it }
    }

    private suspend fun createEnv(
        serverBaseUrl: String,
        online: Boolean = true,
        maxPackageBytes: Long = 1024L * 1024L,
        maxManifestBytes: Long = 256L * 1024L,
        currentCatalogVersion: Int = 1
    ): TestEnv {
        val dbFile = tempFolder.newFile("remote_update_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("remote_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_002)
        rows.add(sampleEntity(id = 4001, title = "Promo Entry 4001", type = "Music", year = 2021))
        var id = 50_000
        while (rows.size < 28_002) {
            rows.add(sampleEntity(id = id, title = "Archive Entry $id"))
            id++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = 1_790_000_000_000L
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action"), emptySet())
        prefs.setIncludeExplicitContent(false)

        db.catalogSyncDao().upsertSyncState(
            CatalogSyncStateEntity(
                id = CatalogSyncStateEntity.SINGLETON_ID,
                baseCatalogVersion = 1,
                currentCatalogVersion = currentCatalogVersion,
                baselineInitialized = true,
                lastPatchId = null,
                baselineInitializedAtMs = nowMs - 10_000L,
                lastUpdatedAtMs = nowMs - 10_000L
            )
        )

        val updatesDir = tempFolder.newFolder("updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(online)
        val config = CatalogReleaseConfig(
            owner = "Realhalimhote",
            repository = "Animend-2.0",
            apiBaseUrl = serverBaseUrl,
            manifestAssetName = "animend-catalog-manifest.json",
            maxManifestBytes = maxManifestBytes,
            maxPackageBytes = maxPackageBytes,
            connectTimeoutMs = 3_000L,
            readTimeoutMs = 3_000L,
            writeTimeoutMs = 3_000L,
            allowLoopbackHttpForTesting = true
        )
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            jikanApiService = dummyJikan,
            connectivityMonitor = connectivity,
            clock = Clock.fixed(Instant.ofEpochMilli(nowMs), ZoneOffset.UTC),
            catalogReleaseConfig = config,
            catalogUpdatesDir = updatesDir
        )
        return TestEnv(db, prefs, repo, connectivity, updatesDir)
    }

    private data class TestEnv(
        val db: AniMendDatabase,
        val prefs: UserPreferencesManager,
        val repository: AnimeRepository,
        val connectivity: MutableConnectivityMonitor,
        val updatesDir: File
    )

    @Test
    fun manifestParser_validatesValidManifest_andRejectsUnsupportedInvalidChecksumsAndUrls() {
        val validManifest = RemoteCatalogManifest(
            latestCatalogSequence = 2,
            publishedAt = "2026-12-11T15:00:00Z",
            releaseTag = "catalog-seq-2",
            notes = "Verified sequence 2 delta",
            packages = listOf(
                RemoteDeltaPackageDescriptor(
                    packageId = "delta_1_to_2",
                    packageVersion = 1,
                    requiredBaseSequence = 1,
                    targetSequence = 2,
                    minAppVersionCode = 3,
                    maxAppVersionCode = 10,
                    assetName = "animend-delta-1-to-2.json",
                    downloadUrl = "https://github.com/Realhalimhote/Animend-2.0/releases/download/catalog-seq-2/animend-delta-1-to-2.json",
                    sizeBytes = 2048L,
                    sha256 = "A".repeat(64)
                )
            )
        )
        val validJson = RemoteCatalogManifestCodec.encode(validManifest)
        val validResult = RemoteCatalogManifestParser.parseJsonString(validJson)
        assertTrue(validResult is ManifestParseResult.Valid)
        val parsed = (validResult as ManifestParseResult.Valid).manifest
        assertEquals(2, parsed.latestCatalogSequence)
        assertEquals("a".repeat(64), parsed.packages.single().sha256)

        // Unsupported manifest version
        val unsupportedVersionJson = validJson.replace("\"manifestVersion\": 1", "\"manifestVersion\": 99")
        val unsupportedVersion = RemoteCatalogManifestParser.parseJsonString(unsupportedVersionJson)
        assertTrue(unsupportedVersion is ManifestParseResult.Invalid)
        assertTrue((unsupportedVersion as ManifestParseResult.Invalid).failure is CatalogUpdateFailure.UnsupportedManifest)

        // Unsupported format
        val unsupportedFormatJson = validJson.replace("animend-catalog-manifest", "unknown-format")
        val unsupportedFormat = RemoteCatalogManifestParser.parseJsonString(unsupportedFormatJson)
        assertTrue((unsupportedFormat as ManifestParseResult.Invalid).failure is CatalogUpdateFailure.UnsupportedManifest)

        // Unsupported deltaFormatVersion
        val unsupportedDeltaVerJson = validJson.replace("\"deltaFormatVersion\": 1", "\"deltaFormatVersion\": 2")
        val unsupportedDeltaVer = RemoteCatalogManifestParser.parseJsonString(unsupportedDeltaVerJson)
        assertTrue((unsupportedDeltaVer as ManifestParseResult.Invalid).failure is CatalogUpdateFailure.UnsupportedManifest)

        // Missing required packages field
        val missingPackages = """{"format":"animend-catalog-manifest","manifestVersion":1,"latestCatalogSequence":2}"""
        val missingPackagesRes = RemoteCatalogManifestParser.parseJsonString(missingPackages)
        assertTrue((missingPackagesRes as ManifestParseResult.Invalid).failure is CatalogUpdateFailure.InvalidPackageMetadata)

        // Invalid checksum
        val badShaJson = validJson.replace("A".repeat(64), "not-a-sha256")
        val badShaRes = RemoteCatalogManifestParser.parseJsonString(badShaJson)
        assertTrue((badShaRes as ManifestParseResult.Invalid).failure is CatalogUpdateFailure.InvalidPackageMetadata)

        // Invalid URLs (cleartext http in production mode, javascript:, private IP, path traversal assetName)
        val httpUrlJson = validJson.replace("https://github.com/", "http://github.com/")
        assertTrue(
            (RemoteCatalogManifestParser.parseJsonString(httpUrlJson) as ManifestParseResult.Invalid).failure
                is CatalogUpdateFailure.InvalidPackageMetadata
        )
        val privateHostJson = validJson.replace("https://github.com/", "https://192.168.1.50/")
        assertTrue(
            (RemoteCatalogManifestParser.parseJsonString(privateHostJson) as ManifestParseResult.Invalid).failure
                is CatalogUpdateFailure.InvalidPackageMetadata
        )
        val traversalAssetJson = validJson.replace("animend-delta-1-to-2.json", "../evil.json")
        assertTrue(
            (RemoteCatalogManifestParser.parseJsonString(traversalAssetJson) as ManifestParseResult.Invalid).failure
                is CatalogUpdateFailure.InvalidPackageMetadata
        )

        // Invalid sequence order
        val badSeqJson = validJson.replace("\"requiredBaseSequence\": 1", "\"requiredBaseSequence\": 3")
        assertTrue(
            (RemoteCatalogManifestParser.parseJsonString(badSeqJson) as ManifestParseResult.Invalid).failure
                is CatalogUpdateFailure.InvalidPackageMetadata
        )
    }

    @Test
    fun endToEndUpdate_discoversDynamicRelease_streamsVerifiesSha256AndAppliesViaDeltaApplier() = runBlocking {
        val deltaBytes = buildValidDeltaBytes(
            packageId = "r1_delta_pkg",
            requiredBase = 1,
            targetSeq = 2,
            minAppVersionCode = BuildConfig.VERSION_CODE
        )
        val deltaSha = sha256Hex(deltaBytes)

        var serverRef: LocalHttpTestServer? = null
        val server = startServer { path, _ ->
            val base = serverRef!!.baseUrl.trimEnd('/')
            val manifestJson = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    releaseTag = "catalog-dynamic-2026-12",
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "r1_delta_pkg",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = BuildConfig.VERSION_CODE,
                            maxAppVersionCode = BuildConfig.VERSION_CODE + 10,
                            assetName = "custom-seq2-payload.json",
                            downloadUrl = "$base/assets/custom-seq2-payload.json",
                            sizeBytes = deltaBytes.size.toLong(),
                            sha256 = deltaSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)

            when {
                path.startsWith("/repos/Realhalimhote/Animend-2.0/releases") -> {
                    val releasesJson = """
                        [
                          {
                            "tag_name": "app-v2.1.1",
                            "draft": false,
                            "prerelease": false,
                            "assets": [
                              {"name": "app-release.apk", "browser_download_url": "$base/assets/app-release.apk", "size": 100}
                            ]
                          },
                          {
                            "tag_name": "catalog-dynamic-2026-12",
                            "draft": false,
                            "prerelease": false,
                            "published_at": "2026-12-11T15:00:00Z",
                            "assets": [
                              {"name": "animend-catalog-manifest.json", "browser_download_url": "$base/assets/manifest.json", "size": ${manifestJson.size}},
                              {"name": "custom-seq2-payload.json", "browser_download_url": "$base/assets/custom-seq2-payload.json", "size": ${deltaBytes.size}}
                            ]
                          }
                        ]
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    LocalHttpResponse(200, releasesJson)
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestJson)
                path == "/assets/custom-seq2-payload.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, "not found".toByteArray())
            }
        }
        serverRef = server

        val env = createEnv(server.baseUrl)
        // Seed an obsolete cached delta file to confirm cleanup after verified promotion.
        val obsoleteFile = File(env.updatesDir, "old_v1_seq1.delta.json").apply { writeText("{}") }

        val checkResult = env.repository.checkForCatalogUpdate()
        assertTrue("Expected UpdateAvailable, got $checkResult", checkResult is CatalogUpdateCheckResult.UpdateAvailable)
        val available = checkResult as CatalogUpdateCheckResult.UpdateAvailable
        assertEquals("catalog-dynamic-2026-12", available.releaseTag)
        assertEquals("custom-seq2-payload.json", available.packageDescriptor.assetName)

        val downloadResult = env.repository.downloadCatalogUpdate(available)
        assertTrue("Expected Verified download, got $downloadResult", downloadResult is CatalogPackageDownloadResult.Verified)
        val verified = downloadResult as CatalogPackageDownloadResult.Verified
        assertEquals(deltaSha, verified.fileSha256)
        assertEquals(deltaBytes.size.toLong(), verified.downloadedBytes)
        assertTrue(verified.packageFile.isFile)
        assertFalse("Obsolete package file should be pruned", obsoleteFile.exists())
        assertTrue(
            "No leftover .tmp files allowed",
            env.updatesDir.listFiles()?.none { it.name.endsWith(".tmp") } == true
        )

        // Apply through existing CatalogDeltaApplier
        val applyResult = env.repository.applyVerifiedCatalogUpdate(verified)
        assertTrue("Expected Applied result, got $applyResult", applyResult is DeltaApplyResult.Applied)
        val applied = applyResult as DeltaApplyResult.Applied
        assertEquals(2, applied.newCatalogVersion)
        assertEquals(1, applied.insertedCount)
        assertEquals(1, applied.deactivatedCount)

        // Verify Room state mutated only after verified apply
        val inserted = env.db.animeDao().getAnimeById(910_001)
        assertNotNull(inserted)
        assertEquals("Remote Synced Anime", inserted?.title)
        assertFalse(env.db.animeDao().getAnimeById(4001)!!.isActive)
        assertEquals(2, env.repository.getCatalogSyncState().currentCatalogVersion)
        assertEquals(1, env.repository.getAppliedCatalogPackages().size)

        // Subsequent check reports NoUpdateAvailable
        val secondCheck = env.repository.checkForCatalogUpdate()
        assertTrue(secondCheck is CatalogUpdateCheckResult.NoUpdateAvailable)
    }

    @Test
    fun appVersionIncompatibility_missingReleaseAssets_andNetworkUnavailable_returnClearFailures() = runBlocking {
        val deltaBytes = buildValidDeltaBytes("r1_pkg", 1, 2, minAppVersionCode = BuildConfig.VERSION_CODE + 100)
        val deltaSha = sha256Hex(deltaBytes)

        var scenario = "incompatible_app"
        var serverRef: LocalHttpTestServer? = null
        val server = startServer { path, _ ->
            val base = serverRef!!.baseUrl.trimEnd('/')
            when (scenario) {
                "incompatible_app" -> {
                    val manifestBytes = RemoteCatalogManifestCodec.encode(
                        RemoteCatalogManifest(
                            latestCatalogSequence = 2,
                            packages = listOf(
                                RemoteDeltaPackageDescriptor(
                                    packageId = "r1_pkg",
                                    packageVersion = 1,
                                    requiredBaseSequence = 1,
                                    targetSequence = 2,
                                    minAppVersionCode = BuildConfig.VERSION_CODE + 100,
                                    assetName = "delta.json",
                                    downloadUrl = "$base/assets/delta.json",
                                    sizeBytes = deltaBytes.size.toLong(),
                                    sha256 = deltaSha
                                )
                            )
                        )
                    ).toByteArray(Charsets.UTF_8)
                    when {
                        path.startsWith("/repos/") -> LocalHttpResponse(
                            200,
                            """[{"tag_name":"r2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                        )
                        path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                        else -> LocalHttpResponse(404, ByteArray(0))
                    }
                }
                "missing_delta_asset" -> {
                    val manifestBytes = RemoteCatalogManifestCodec.encode(
                        RemoteCatalogManifest(
                            latestCatalogSequence = 2,
                            packages = listOf(
                                RemoteDeltaPackageDescriptor(
                                    packageId = "r1_pkg",
                                    packageVersion = 1,
                                    requiredBaseSequence = 1,
                                    targetSequence = 2,
                                    minAppVersionCode = BuildConfig.VERSION_CODE,
                                    assetName = "missing-delta.json",
                                    downloadUrl = "$base/assets/missing-delta.json",
                                    sizeBytes = deltaBytes.size.toLong(),
                                    sha256 = deltaSha
                                )
                            )
                        )
                    ).toByteArray(Charsets.UTF_8)
                    when {
                        path.startsWith("/repos/") -> LocalHttpResponse(
                            200,
                            """[{"tag_name":"r2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}}]}]""".toByteArray()
                        )
                        path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                        else -> LocalHttpResponse(404, ByteArray(0))
                    }
                }
                else -> LocalHttpResponse(200, """[{"tag_name":"r2","draft":false,"prerelease":false,"assets":[]}]""".toByteArray())
            }
        }
        serverRef = server

        val env = createEnv(server.baseUrl)

        val incompatible = env.repository.checkForCatalogUpdate()
        assertTrue(incompatible is CatalogUpdateCheckResult.Failed)
        assertTrue((incompatible as CatalogUpdateCheckResult.Failed).failure is CatalogUpdateFailure.IncompatibleAppVersion)

        scenario = "missing_delta_asset"
        val missingDelta = env.repository.checkForCatalogUpdate()
        assertTrue((missingDelta as CatalogUpdateCheckResult.Failed).failure is CatalogUpdateFailure.InvalidPackageMetadata)

        scenario = "missing_manifest_asset"
        val missingManifest = env.repository.checkForCatalogUpdate()
        assertTrue((missingManifest as CatalogUpdateCheckResult.Failed).failure is CatalogUpdateFailure.InvalidPackageMetadata)

        // Network unavailable must report NetworkUnavailable and leave catalog intact (never empty)
        env.connectivity.setOnline(false)
        val offlineRes = env.repository.checkForCatalogUpdate()
        assertTrue((offlineRes as CatalogUpdateCheckResult.Failed).failure is CatalogUpdateFailure.NetworkUnavailable)
        assertTrue(env.db.animeDao().getAnimeCount() >= 28_002)
    }

    @Test
    fun failedDownloads_checksumOversizeTruncatedHttpErrorInvalidDeltaAndSequenceMismatch_cleanTempFilesAndNeverTouchApplier() = runBlocking {
        val validDelta = buildValidDeltaBytes("r1_pkg", 1, 2, BuildConfig.VERSION_CODE)
        val validSha = sha256Hex(validDelta)

        val maxBytes = validDelta.size.toLong() + 128L
        val bigPayload = ByteArray(maxBytes.toInt() + 512) { 'x'.code.toByte() }
        var mode = "wrong_checksum"
        var serverRef: LocalHttpTestServer? = null
        val server = startServer { path, _ ->
            val base = serverRef!!.baseUrl.trimEnd('/')
            val manifestBytes = when (mode) {
                "sequence_mismatch" -> RemoteCatalogManifestCodec.encode(
                    RemoteCatalogManifest(
                        latestCatalogSequence = 3,
                        packages = listOf(
                            RemoteDeltaPackageDescriptor(
                                packageId = "r2_pkg",
                                packageVersion = 1,
                                requiredBaseSequence = 2,
                                targetSequence = 3,
                                minAppVersionCode = BuildConfig.VERSION_CODE,
                                assetName = "delta.json",
                                downloadUrl = "$base/assets/delta.json",
                                sizeBytes = validDelta.size.toLong(),
                                sha256 = validSha
                            )
                        )
                    )
                ).toByteArray(Charsets.UTF_8)
                "invalid_delta_payload" -> {
                    val corruptPayload = "{\"not\":\"animend-delta\"}".toByteArray(Charsets.UTF_8)
                    RemoteCatalogManifestCodec.encode(
                        RemoteCatalogManifest(
                            latestCatalogSequence = 2,
                            packages = listOf(
                                RemoteDeltaPackageDescriptor(
                                    packageId = "r1_pkg",
                                    packageVersion = 1,
                                    requiredBaseSequence = 1,
                                    targetSequence = 2,
                                    minAppVersionCode = BuildConfig.VERSION_CODE,
                                    assetName = "delta.json",
                                    downloadUrl = "$base/assets/delta.json",
                                    sizeBytes = corruptPayload.size.toLong(),
                                    sha256 = sha256Hex(corruptPayload)
                                )
                            )
                        )
                    ).toByteArray(Charsets.UTF_8)
                }
                "oversized_declared" -> {
                    RemoteCatalogManifestCodec.encode(
                        RemoteCatalogManifest(
                            latestCatalogSequence = 2,
                            packages = listOf(
                                RemoteDeltaPackageDescriptor(
                                    packageId = "r1_pkg",
                                    packageVersion = 1,
                                    requiredBaseSequence = 1,
                                    targetSequence = 2,
                                    minAppVersionCode = BuildConfig.VERSION_CODE,
                                    assetName = "delta.json",
                                    downloadUrl = "$base/assets/delta.json",
                                    sizeBytes = bigPayload.size.toLong(),
                                    sha256 = sha256Hex(bigPayload)
                                )
                            )
                        )
                    ).toByteArray(Charsets.UTF_8)
                }
                "oversized_stream" -> {
                    RemoteCatalogManifestCodec.encode(
                        RemoteCatalogManifest(
                            latestCatalogSequence = 2,
                            packages = listOf(
                                RemoteDeltaPackageDescriptor(
                                    packageId = "r1_pkg",
                                    packageVersion = 1,
                                    requiredBaseSequence = 1,
                                    targetSequence = 2,
                                    minAppVersionCode = BuildConfig.VERSION_CODE,
                                    assetName = "delta.json",
                                    downloadUrl = "$base/assets/delta.json",
                                    sizeBytes = validDelta.size.toLong(),
                                    sha256 = sha256Hex(bigPayload)
                                )
                            )
                        )
                    ).toByteArray(Charsets.UTF_8)
                }
                else -> RemoteCatalogManifestCodec.encode(
                    RemoteCatalogManifest(
                        latestCatalogSequence = 2,
                        packages = listOf(
                            RemoteDeltaPackageDescriptor(
                                packageId = "r1_pkg",
                                packageVersion = 1,
                                requiredBaseSequence = 1,
                                targetSequence = 2,
                                minAppVersionCode = BuildConfig.VERSION_CODE,
                                assetName = "delta.json",
                                downloadUrl = "$base/assets/delta.json",
                                sizeBytes = validDelta.size.toLong(),
                                sha256 = validSha
                            )
                        )
                    )
                ).toByteArray(Charsets.UTF_8)
            }

            when {
                path.startsWith("/repos/") -> {
                    val assetSize = when (mode) {
                        "oversized_declared" -> bigPayload.size
                        "invalid_delta_payload" -> "{\"not\":\"animend-delta\"}".toByteArray().size
                        else -> validDelta.size
                    }
                    LocalHttpResponse(
                        200,
                        """[{"tag_name":"r2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta.json","browser_download_url":"$base/assets/delta.json","size":$assetSize}]}]""".toByteArray()
                    )
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> when (mode) {
                    "wrong_checksum" -> {
                        val tampered = validDelta.copyOf().also { it[0] = ' '.code.toByte() }
                        LocalHttpResponse(200, tampered)
                    }
                    "truncated" -> LocalHttpResponse(
                        statusCode = 200,
                        body = validDelta,
                        declaredContentLength = validDelta.size.toLong(),
                        truncateAfterBytes = validDelta.size / 2
                    )
                    "http_503" -> LocalHttpResponse(503, "Service Unavailable".toByteArray())
                    "oversized_declared" -> LocalHttpResponse(200, bigPayload)
                    "oversized_stream" -> LocalHttpResponse(200, bigPayload, declaredContentLength = null)
                    "invalid_delta_payload" -> LocalHttpResponse(200, "{\"not\":\"animend-delta\"}".toByteArray(Charsets.UTF_8))
                    else -> LocalHttpResponse(200, validDelta)
                }
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        // Cap maxPackageBytes just above validDelta.size to test PackageTooLarge cleanly without large fixtures.
        val env = createEnv(server.baseUrl, maxPackageBytes = maxBytes)

        // 1. Wrong checksum
        mode = "wrong_checksum"
        val badChecksum = env.repository.syncCatalogUpdateOnce()
        assertTrue(badChecksum is CatalogUpdateSyncResult.Failed)
        assertTrue((badChecksum as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.ChecksumMismatch)

        // 2. Truncated / interrupted download
        mode = "truncated"
        val truncated = env.repository.syncCatalogUpdateOnce()
        assertTrue((truncated as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.DownloadInterrupted)

        // 3. HTTP 503 error
        mode = "http_503"
        val httpError = env.repository.syncCatalogUpdateOnce()
        val failure3 = (httpError as CatalogUpdateSyncResult.Failed).failure
        assertTrue(failure3 is CatalogUpdateFailure.HttpFailure)
        assertEquals(503, (failure3 as CatalogUpdateFailure.HttpFailure).httpCode)

        // 4a. Oversized package (declared in manifest)
        mode = "oversized_declared"
        val oversizedDeclared = env.repository.syncCatalogUpdateOnce()
        assertTrue((oversizedDeclared as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.PackageTooLarge)

        // 4b. Oversized package (stream exceeds maxPackageBytes without Content-Length)
        mode = "oversized_stream"
        val oversizedStream = env.repository.syncCatalogUpdateOnce()
        assertTrue((oversizedStream as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.PackageTooLarge)

        // 5. Invalid delta payload (passes raw byte SHA-256, rejected by CatalogDeltaStreamParser)
        mode = "invalid_delta_payload"
        val invalidDelta = env.repository.syncCatalogUpdateOnce()
        assertTrue((invalidDelta as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.InvalidDeltaPackage)

        // 6. Sequence mismatch
        mode = "sequence_mismatch"
        val seqMismatch = env.repository.syncCatalogUpdateOnce()
        assertTrue((seqMismatch as CatalogUpdateSyncResult.Failed).failure is CatalogUpdateFailure.SequenceMismatch)

        // Verify zero temp/final artifacts leaked and applier/database remained completely untouched!
        assertTrue(env.updatesDir.listFiles().orEmpty().isEmpty())
        assertEquals(1, env.repository.getCatalogSyncState().currentCatalogVersion)
        assertTrue(env.repository.getAppliedCatalogPackages().isEmpty())
        assertNull(env.db.animeDao().getAnimeById(910_001))
        assertTrue(env.db.animeDao().getAnimeById(4001)!!.isActive)
    }

    @Test
    fun repeatedDownloadAttempts_recoverCleanlyAfterFailure_andStayIdempotent() = runBlocking {
        val validDelta = buildValidDeltaBytes("r1_retry_pkg", 1, 2, BuildConfig.VERSION_CODE)
        val validSha = sha256Hex(validDelta)
        val deltaHits = AtomicInteger(0)

        var serverRef: LocalHttpTestServer? = null
        val server = startServer { path, _ ->
            val base = serverRef!!.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "r1_retry_pkg",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = BuildConfig.VERSION_CODE,
                            assetName = "delta.json",
                            downloadUrl = "$base/assets/delta.json",
                            sizeBytes = validDelta.size.toLong(),
                            sha256 = validSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)

            when {
                path.startsWith("/repos/") -> LocalHttpResponse(
                    200,
                    """[{"tag_name":"r2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta.json","browser_download_url":"$base/assets/delta.json","size":${validDelta.size}}]}]""".toByteArray()
                )
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> {
                    val hit = deltaHits.incrementAndGet()
                    if (hit == 1) {
                        // First attempt truncates mid-stream
                        LocalHttpResponse(200, validDelta, declaredContentLength = validDelta.size.toLong(), truncateAfterBytes = 100)
                    } else {
                        LocalHttpResponse(200, validDelta)
                    }
                }
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(server.baseUrl)
        val update = env.repository.checkForCatalogUpdate() as CatalogUpdateCheckResult.UpdateAvailable

        // Attempt 1 fails mid-stream -> temp file cleaned up
        val attempt1 = env.repository.downloadCatalogUpdate(update)
        assertTrue((attempt1 as CatalogPackageDownloadResult.Failed).failure is CatalogUpdateFailure.DownloadInterrupted)
        assertTrue(env.updatesDir.listFiles().orEmpty().isEmpty())

        // Attempt 2 succeeds cleanly
        val attempt2 = env.repository.downloadCatalogUpdate(update)
        assertTrue(attempt2 is CatalogPackageDownloadResult.Verified)

        // Attempt 3 (repeated download before applying) succeeds cleanly without leaving duplicate files
        val attempt3 = env.repository.downloadCatalogUpdate(update)
        assertTrue(attempt3 is CatalogPackageDownloadResult.Verified)
        assertEquals(1, env.updatesDir.listFiles()?.size)

        // Applying verified package transitions to sequence 2, then repeated sync reports NoUpdateAvailable
        val applyResult = env.repository.applyVerifiedCatalogUpdate(attempt3 as CatalogPackageDownloadResult.Verified)
        assertTrue(applyResult is DeltaApplyResult.Applied)

        val postApplySync = env.repository.syncCatalogUpdateOnce()
        assertTrue(postApplySync is CatalogUpdateSyncResult.NoUpdateAvailable)
    }

    private fun buildValidDeltaBytes(
        packageId: String,
        requiredBase: Int,
        targetSeq: Int,
        minAppVersionCode: Int
    ): ByteArray {
        val json = CatalogDeltaCodec.encode(
            packageId = packageId,
            packageVersion = 1,
            requiredBaseCatalogVersion = requiredBase,
            targetCatalogVersion = targetSeq,
            minCompatibleAppVersionCode = minAppVersionCode,
            releaseNotes = "Synthetic Phase C delta",
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = 910_001,
                        title = "Remote Synced Anime",
                        type = "TV",
                        year = 2026,
                        score = 8.2,
                        genres = listOf("Sci-Fi"),
                        metadataSource = "synthetic_test_v1",
                        metadataUpdatedAt = 1_790_000_000_000L
                    )
                ),
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 4001,
                        metadataSource = FieldPatch.Set("synthetic_test_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_790_000_000_000L)
                    )
                )
            )
        )
        return json.toByteArray(Charsets.UTF_8)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.ROOT, b) }

    private fun sampleEntity(
        id: Int,
        title: String,
        type: String = "TV",
        year: Int = 2022
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = "Synopsis for $title",
        type = type,
        source = "Original",
        episodes = 12,
        status = "Finished Airing",
        duration = "24 min",
        rating = "PG-13",
        year = year,
        season = "Spring",
        score = 7.5,
        scoredBy = 10_000,
        members = 40_000,
        favorites = 800,
        rank = 500,
        popularity = 500,
        genresCsv = "Action",
        themesCsv = "",
        demographicsCsv = "",
        studiosCsv = "Sunrise",
        genresToken = "|Action|",
        themesToken = "",
        demographicsToken = "",
        studiosToken = "|Sunrise|",
        coverUrl = null,
        searchNormalized = title.lowercase(Locale.ROOT)
    )

    private data class LocalHttpResponse(
        val statusCode: Int,
        val body: ByteArray,
        val declaredContentLength: Long? = body.size.toLong(),
        val truncateAfterBytes: Int? = null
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
                val out = client.getOutputStream()
                val headerBuilder = StringBuilder()
                    .append("HTTP/1.1 ${resp.statusCode} ${statusText(resp.statusCode)}\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Connection: close\r\n")
                if (resp.declaredContentLength != null) {
                    headerBuilder.append("Content-Length: ${resp.declaredContentLength}\r\n")
                }
                headerBuilder.append("\r\n")
                out.write(headerBuilder.toString().toByteArray(Charsets.US_ASCII))
                val bytesToWrite = resp.truncateAfterBytes?.coerceIn(0, resp.body.size) ?: resp.body.size
                if (bytesToWrite > 0) {
                    out.write(resp.body, 0, bytesToWrite)
                }
                out.flush()
            }
        }

        private fun statusText(code: Int): String = when (code) {
            200 -> "OK"
            404 -> "Not Found"
            503 -> "Service Unavailable"
            else -> "Status $code"
        }

        override fun close() {
            closed = true
            runCatching { serverSocket.close() }
            runCatching { acceptThread.join(500) }
            workerThreads.forEach { runCatching { it.join(200) } }
        }
    }
}
