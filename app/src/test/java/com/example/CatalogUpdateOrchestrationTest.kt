package com.example

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.catalog.AnimeDeactivationRecord
import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.AnimePatchRecord
import com.example.data.catalog.CatalogDeltaCodec
import com.example.data.catalog.CatalogDeltaOperations
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.remote.CatalogReleaseConfig
import com.example.data.catalog.remote.CatalogScheduleOutcome
import com.example.data.catalog.remote.CatalogUpdateFailure
import com.example.data.catalog.remote.CatalogUpdateScheduler
import com.example.data.catalog.remote.CatalogUpdateSyncResult
import com.example.data.catalog.remote.CatalogUpdateWorker
import com.example.data.catalog.remote.RemoteCatalogManifest
import com.example.data.catalog.remote.RemoteCatalogManifestCodec
import com.example.data.catalog.remote.RemoteDeltaPackageDescriptor
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.JikanAnimeResponse
import com.example.data.remote.JikanApiService
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import com.example.ui.viewmodel.AppGateUiState
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MainGateViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogUpdateOrchestrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val openDbs = mutableListOf<AniMendDatabase>()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openServers = mutableListOf<LocalHttpTestServer>()
    private val viewModelStore = ViewModelStore()

    private val dummyJikan = object : JikanApiService {
        override suspend fun getAnimeById(animeId: Int): JikanAnimeResponse = JikanAnimeResponse(null)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        openServers.forEach { runCatching { it.close() } }
        openServers.clear()
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
    }

    private inline fun <reified T : ViewModel> managedViewModel(
        key: String,
        crossinline creator: () -> T
    ): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    private fun startServer(
        handler: (requestPath: String, attempt: Int) -> LocalHttpResponse
    ): LocalHttpTestServer = LocalHttpTestServer(handler).also { openServers += it }

    private suspend fun createEnv(
        serverBaseUrl: String,
        online: Boolean = true,
        baselineVerified: Boolean = true,
        includeExplicitContent: Boolean? = false,
        extraEntities: List<AnimeEntity> = emptyList()
    ): TestEnv {
        val dbFile = tempFolder.newFile("phase_d_${System.nanoTime()}.db")
        dbFile.delete()
        val db = Room.databaseBuilder(context, AniMendDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*AniMendDatabase.ALL_MIGRATIONS)
            .addCallback(AniMendDatabase.BASELINE_INIT_CALLBACK)
            .allowMainThreadQueries()
            .build()
            .also { openDbs += it }

        val prefsFile = tempFolder.newFile("phase_d_prefs_${System.nanoTime()}.preferences_pb")
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()).also { openScopes += it }
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile })
        )

        val rows = ArrayList<AnimeEntity>(28_010 + extraEntities.size)
        rows.addAll(extraEntities)
        val existingIds = extraEntities.map { it.animeId }.toHashSet()
        var id = 50_000
        while (rows.size < 28_002 + extraEntities.size) {
            if (id !in existingIds) {
                rows.add(sampleEntity(id = id, title = "Archive Entry $id"))
            }
            id++
        }
        rows.chunked(2000).forEach { db.animeDao().insertBatchRaw(it) }

        val nowMs = 1_791_000_000_000L
        if (baselineVerified) {
            prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        }
        prefs.saveOnboardingPreferences(setOf("Action"), emptySet())
        if (includeExplicitContent != null) {
            prefs.setIncludeExplicitContent(includeExplicitContent)
        }

        if (baselineVerified) {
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
        }

        val updatesDir = tempFolder.newFolder("phase_d_updates_${System.nanoTime()}")
        val connectivity = MutableConnectivityMonitor(online)
        val config = CatalogReleaseConfig(
            owner = "Realhalimhote",
            repository = "Animend-2.0",
            apiBaseUrl = serverBaseUrl,
            manifestAssetName = "animend-catalog-manifest.json",
            maxManifestBytes = 256L * 1024L,
            maxPackageBytes = 1024L * 1024L,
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
    fun worker_mapsSuccessRetryableAndPermanentFailuresCorrectly() = runBlocking {
        // 1. Classify retryable vs permanent failures including bounded attempt cap
        assertEquals(
            ListenableWorker.Result.retry(),
            CatalogUpdateWorker.classifySyncResult(
                CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.NetworkUnavailable("offline")),
                runAttemptCount = 0
            )
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            CatalogUpdateWorker.classifySyncResult(
                CatalogUpdateSyncResult.Failed(
                    CatalogUpdateFailure.HttpFailure(503, "http://127.0.0.1/manifest", "Service unavailable")
                ),
                runAttemptCount = CatalogUpdateWorker.MAX_BACKGROUND_RETRY_ATTEMPTS - 1
            )
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            CatalogUpdateWorker.classifySyncResult(
                CatalogUpdateSyncResult.Failed(
                    CatalogUpdateFailure.HttpFailure(429, "http://127.0.0.1/manifest", "Rate limited")
                ),
                runAttemptCount = 1
            )
        )
        val cappedRetry = CatalogUpdateWorker.classifySyncResult(
            CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.DownloadInterrupted("EOF")),
            runAttemptCount = CatalogUpdateWorker.MAX_BACKGROUND_RETRY_ATTEMPTS
        )
        assertTrue(cappedRetry is ListenableWorker.Result.Failure)

        val permanent404 = CatalogUpdateWorker.classifySyncResult(
            CatalogUpdateSyncResult.Failed(
                CatalogUpdateFailure.HttpFailure(404, "http://127.0.0.1/manifest", "Not Found")
            ),
            runAttemptCount = 0
        )
        assertTrue(permanent404 is ListenableWorker.Result.Failure)

        val permanentChecksum = CatalogUpdateWorker.classifySyncResult(
            CatalogUpdateSyncResult.Failed(
                CatalogUpdateFailure.ChecksumMismatch("exp", "act", "SHA-256 mismatch")
            ),
            runAttemptCount = 0
        )
        assertTrue(permanentChecksum is ListenableWorker.Result.Failure)

        val permanentUnsupported = CatalogUpdateWorker.classifySyncResult(
            CatalogUpdateSyncResult.Failed(CatalogUpdateFailure.UnsupportedManifest("bad version")),
            runAttemptCount = 0
        )
        assertTrue(permanentUnsupported is ListenableWorker.Result.Failure)

        // 2. End-to-end worker execution without verified baseline -> permanent failure
        val unverifiedEnv = createEnv(serverBaseUrl = "http://127.0.0.1:1/", baselineVerified = false)
        val unverifiedWorker = TestListenableWorkerBuilder<CatalogUpdateWorker>(context)
            .setWorkerFactory(CatalogUpdateWorker.Factory { unverifiedEnv.repository })
            .build()
        val unverifiedResult = unverifiedWorker.doWork()
        assertTrue(unverifiedResult is ListenableWorker.Result.Failure)
        assertEquals(
            CatalogUpdateWorker.OUTCOME_BASELINE_NOT_READY,
            unverifiedResult.outputData.getString(CatalogUpdateWorker.KEY_OUTCOME)
        )

        // 3. End-to-end worker execution applying delta -> success, then re-running -> no update success
        val deltaBytes = buildSimpleDeltaBytes(packageId = "worker_delta_1_2", targetSeq = 2, insertedId = 920_001)
        val deltaSha = sha256Hex(deltaBytes)
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "worker_delta_1_2",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "delta-1-2.json",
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
                    """[{"tag_name":"seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                )
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(serverBaseUrl = server.baseUrl, online = true, baselineVerified = true)
        val workerFactory = CatalogUpdateWorker.Factory { env.repository }

        val applyWorker = TestListenableWorkerBuilder<CatalogUpdateWorker>(context)
            .setWorkerFactory(workerFactory)
            .build()
        val applyResult = applyWorker.doWork()
        assertTrue(applyResult is ListenableWorker.Result.Success)
        assertEquals(
            CatalogUpdateWorker.OUTCOME_APPLIED,
            applyResult.outputData.getString(CatalogUpdateWorker.KEY_OUTCOME)
        )
        assertEquals(2, applyResult.outputData.getInt(CatalogUpdateWorker.KEY_CATALOG_VERSION, -1))
        assertNotNull(env.db.animeDao().getAnimeById(920_001))

        val secondWorker = TestListenableWorkerBuilder<CatalogUpdateWorker>(context)
            .setWorkerFactory(workerFactory)
            .build()
        val secondResult = secondWorker.doWork()
        assertTrue(secondResult is ListenableWorker.Result.Success)
        assertEquals(
            CatalogUpdateWorker.OUTCOME_NO_UPDATE,
            secondResult.outputData.getString(CatalogUpdateWorker.KEY_OUTCOME)
        )
    }

    @Test
    fun scheduler_enforcesBaselineGate_constraints_offlineWait_andNoDuplicateRescheduling(): Unit = runBlocking {
        // 1. Refuses scheduling before baseline is verified complete
        val unreadyEnv = createEnv(serverBaseUrl = "http://127.0.0.1:1/", baselineVerified = false)
        val repoRef = AtomicReference(unreadyEnv.repository)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setWorkerFactory(CatalogUpdateWorker.Factory { repoRef.get() })
                .build()
        )
        val workManager = WorkManager.getInstance(context)
        val unreadyScheduler = CatalogUpdateScheduler(context, unreadyEnv.repository, unreadyEnv.prefs)
        assertEquals(CatalogScheduleOutcome.BaselineNotReady, unreadyScheduler.onBaselineReady())
        assertTrue(
            awaitFuture(workManager.getWorkInfosByTag(CatalogUpdateScheduler.WORK_TAG_CATALOG_UPDATE)).isEmpty()
        )

        // 2. Ready environment starting OFFLINE schedules 24h periodic + first-launch one-time work
        val deltaBytes = buildSimpleDeltaBytes(packageId = "sched_delta_1_2", targetSeq = 2, insertedId = 920_002)
        val deltaSha = sha256Hex(deltaBytes)
        val serverHits = AtomicInteger(0)
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            serverHits.incrementAndGet()
            val base = serverRef.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "sched_delta_1_2",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "delta-1-2.json",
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
                    """[{"tag_name":"seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                )
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(serverBaseUrl = server.baseUrl, online = false, baselineVerified = true)
        repoRef.set(env.repository)
        val testDriver = WorkManagerTestInitHelper.getTestDriver(context)!!
        val scheduler = CatalogUpdateScheduler(context, env.repository, env.prefs)

        // Verify periodic and one-time work request specs
        val periodicReq = scheduler.buildPeriodicWorkRequest()
        assertEquals(NetworkType.CONNECTED, periodicReq.workSpec.constraints.requiredNetworkType)
        assertTrue(periodicReq.workSpec.constraints.requiresBatteryNotLow())
        assertEquals(BackoffPolicy.EXPONENTIAL, periodicReq.workSpec.backoffPolicy)
        assertEquals(TimeUnit.HOURS.toMillis(24), periodicReq.workSpec.intervalDuration)

        // Run MainGateViewModel while offline -> gate stays Ready immediately (non-blocking) & schedules once
        val gateVm = managedViewModel("gate_ready") {
            MainGateViewModel(env.repository, scheduler)
        }
        val readyState = awaitUiState(gateVm.uiState) { it == AppGateUiState.Ready }
        assertEquals(AppGateUiState.Ready, readyState)

        // Wait for WorkManager jobs and DataStore scheduling flags to commit
        awaitCondition {
            val future = workManager.getWorkInfosForUniqueWork(CatalogUpdateScheduler.FIRST_LAUNCH_UPDATE_WORK_NAME)
            val snapshot = runBlocking { env.prefs.getSnapshot() }
            future.isDone && future.get().isNotEmpty() &&
                snapshot.firstLaunchCatalogUpdateEnqueued &&
                snapshot.periodicCatalogUpdateScheduled
        }

        val periodicInfos = awaitFuture(
            workManager.getWorkInfosForUniqueWork(CatalogUpdateScheduler.PERIODIC_UPDATE_WORK_NAME)
        )
        val firstLaunchInfos = awaitFuture(
            workManager.getWorkInfosForUniqueWork(CatalogUpdateScheduler.FIRST_LAUNCH_UPDATE_WORK_NAME)
        )
        assertEquals(1, periodicInfos.size)
        assertEquals(1, firstLaunchInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, firstLaunchInfos.single().state)
        assertEquals(0, serverHits.get()) // Waits for network constraints instead of failing/polling

        // Subsequent restarts call onBaselineReady() -> AlreadyScheduled, no duplicate work
        assertEquals(CatalogScheduleOutcome.AlreadyScheduled, scheduler.onBaselineReady())
        val firstLaunchAfterRestart = awaitFuture(
            workManager.getWorkInfosForUniqueWork(CatalogUpdateScheduler.FIRST_LAUNCH_UPDATE_WORK_NAME)
        )
        assertEquals(firstLaunchInfos.single().id, firstLaunchAfterRestart.single().id)

        // Device comes online & constraints are satisfied -> WorkManager runs first-launch worker
        env.connectivity.setOnline(true)
        testDriver.setAllConstraintsMet(firstLaunchInfos.single().id)
        awaitCondition(timeoutMs = 10_000L) {
            val infoFuture = workManager.getWorkInfoById(firstLaunchInfos.single().id)
            infoFuture.isDone && infoFuture.get()?.state == WorkInfo.State.SUCCEEDED
        }
        assertNotNull(env.db.animeDao().getAnimeById(920_002))
        assertEquals(2, env.db.catalogSyncDao().getSyncState()?.currentCatalogVersion)
        Unit
    }

    @Test
    fun coordinator_serializesConcurrentBackgroundAndManualRefreshWithoutCorruption() = runBlocking {
        val deltaBytes = buildSimpleDeltaBytes(packageId = "race_delta_1_2", targetSeq = 2, insertedId = 920_003)
        val deltaSha = sha256Hex(deltaBytes)
        val manifestRequests = AtomicInteger(0)
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "race_delta_1_2",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "delta-1-2.json",
                            downloadUrl = "$base/assets/delta.json",
                            sizeBytes = deltaBytes.size.toLong(),
                            sha256 = deltaSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)
            when {
                path.startsWith("/repos/") -> {
                    manifestRequests.incrementAndGet()
                    Thread.sleep(60)
                    LocalHttpResponse(
                        200,
                        """[{"tag_name":"seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                    )
                }
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> {
                    Thread.sleep(60)
                    LocalHttpResponse(200, deltaBytes)
                }
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(serverBaseUrl = server.baseUrl, online = true, baselineVerified = true)

        val results = coroutineScope {
            val workerJob = async(Dispatchers.IO) { env.repository.syncCatalogUpdateOnce() }
            val manualJob = async(Dispatchers.IO) { env.repository.syncCatalogUpdateOnce() }
            awaitAll(workerJob, manualJob)
        }

        assertEquals(1, results.count { it is CatalogUpdateSyncResult.Applied })
        assertEquals(1, results.count { it is CatalogUpdateSyncResult.NoUpdateAvailable || it is CatalogUpdateSyncResult.AlreadyApplied })
        assertEquals(2, env.db.catalogSyncDao().getSyncState()?.currentCatalogVersion)
        assertEquals(1, env.db.catalogSyncDao().getAppliedPackages().size)
        assertNotNull(env.db.animeDao().getAnimeById(920_003))
    }

    @Test
    fun deltaReclassificationAndSparsePatches_propagateReactivelyToAllScreensAndPreserveUserData(): Unit = runBlocking {
        // Seed titles: 101 will be patched to "Rx - Hentai", 102 patched to "Rx", 103 ("R - 17+") gets score patch,
        // 104 stays safe anchor for DetailsViewModel similar list, 105 will be deactivated.
        val anchor = sampleEntity(id = 104, title = "Anchor Saga", rating = "PG-13", score = 9.0, genres = "Action, Fantasy")
        val reclassifiedHentai = sampleEntity(id = 101, title = "Patchable Saga One", rating = "PG-13", score = 8.9, genres = "Action, Fantasy")
        val reclassifiedRx = sampleEntity(id = 102, title = "Patchable Saga Two", rating = "PG-13", score = 8.8, genres = "Action, Fantasy")
        val updatedMature = sampleEntity(id = 103, title = "Mature Chronicle", rating = "R - 17+", score = 7.4, genres = "Action")
        val deactivatedSafe = sampleEntity(id = 105, title = "Retired Promo Special", rating = "PG-13", score = 8.6, genres = "Action, Fantasy")

        val deltaJson = CatalogDeltaCodec.encode(
            packageId = "classification_and_patch_1_2",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 1,
            releaseNotes = "Reclassify explicit entries and update scores",
            operations = CatalogDeltaOperations(
                patches = listOf(
                    AnimePatchRecord(
                        animeId = 101,
                        rating = FieldPatch.Set("Rx - Hentai"),
                        metadataSource = FieldPatch.Set("provider_audit_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_791_000_050_000L)
                    ),
                    AnimePatchRecord(
                        animeId = 102,
                        rating = FieldPatch.Set("Rx"),
                        metadataSource = FieldPatch.Set("provider_audit_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_791_000_050_000L)
                    ),
                    AnimePatchRecord(
                        animeId = 103,
                        score = FieldPatch.Set(9.35),
                        scoredBy = FieldPatch.Set(95_000),
                        rank = FieldPatch.Set(12),
                        popularity = FieldPatch.Set(9),
                        genres = FieldPatch.Set(listOf("Action", "Drama")),
                        metadataSource = FieldPatch.Set("provider_audit_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_791_000_050_000L)
                    )
                ),
                deactivations = listOf(
                    AnimeDeactivationRecord(
                        animeId = 105,
                        metadataSource = FieldPatch.Set("provider_audit_v1"),
                        metadataUpdatedAt = FieldPatch.Set(1_791_000_050_000L)
                    )
                )
            )
        )
        val deltaBytes = deltaJson.toByteArray(Charsets.UTF_8)
        val deltaSha = sha256Hex(deltaBytes)

        var serveCorruptSha = false
        lateinit var serverRef: LocalHttpTestServer
        val server = startServer { path, _ ->
            val base = serverRef.baseUrl.trimEnd('/')
            val reportedSha = if (serveCorruptSha) "0".repeat(64) else deltaSha
            val manifestBytes = RemoteCatalogManifestCodec.encode(
                RemoteCatalogManifest(
                    latestCatalogSequence = 2,
                    packages = listOf(
                        RemoteDeltaPackageDescriptor(
                            packageId = "classification_and_patch_1_2",
                            packageVersion = 1,
                            requiredBaseSequence = 1,
                            targetSequence = 2,
                            minAppVersionCode = 1,
                            assetName = "delta-1-2.json",
                            downloadUrl = "$base/assets/delta.json",
                            sizeBytes = deltaBytes.size.toLong(),
                            sha256 = reportedSha
                        )
                    )
                )
            ).toByteArray(Charsets.UTF_8)
            when {
                path.startsWith("/repos/") -> LocalHttpResponse(
                    200,
                    """[{"tag_name":"seq-2","draft":false,"prerelease":false,"assets":[{"name":"animend-catalog-manifest.json","browser_download_url":"$base/assets/manifest.json","size":${manifestBytes.size}},{"name":"delta-1-2.json","browser_download_url":"$base/assets/delta.json","size":${deltaBytes.size}}]}]""".toByteArray()
                )
                path == "/assets/manifest.json" -> LocalHttpResponse(200, manifestBytes)
                path == "/assets/delta.json" -> LocalHttpResponse(200, deltaBytes)
                else -> LocalHttpResponse(404, ByteArray(0))
            }
        }
        serverRef = server

        val env = createEnv(
            serverBaseUrl = server.baseUrl,
            online = true,
            baselineVerified = true,
            includeExplicitContent = null, // unanswered -> must behave as safe (exclude explicit)
            extraEntities = listOf(anchor, reclassifiedHentai, reclassifiedRx, updatedMature, deactivatedSafe)
        )
        env.db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(
                animeId = 101,
                status = WatchStatus.WATCHING.name,
                isFavourite = true,
                userRating = 9,
                updatedAt = 1_790_999_000_000L
            )
        )
        env.db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(
                animeId = 103,
                status = WatchStatus.PLANNED.name,
                isFavourite = false,
                userRating = 8,
                updatedAt = 1_790_999_000_000L
            )
        )

        val homeVm = managedViewModel("reactive_home") { HomeViewModel(env.repository) }
        val discoverVm = managedViewModel("reactive_discover") { DiscoverViewModel(env.repository) }
        val detailsVm = managedViewModel("reactive_details") { DetailsViewModel(104, env.repository) }

        // Initially 101 and 102 are "PG-13", so they appear across Home and Discover (and 102, which is
        // unwatchlisted, appears in Similar Anime while 101 WATCHING is excluded by watchlist filtering).
        awaitUiState(homeVm.uiState) { it.topRated.any { a -> a.animeId == 101 } }
        awaitUiState(discoverVm.uiState) { it.results.any { a -> a.animeId == 101 } && !it.isLoading }
        awaitUiState(detailsVm.uiState) { it.similarAnime.any { a -> a.animeId == 102 } && !it.isLoadingSimilar }

        // Corrupt SHA failure leaves catalog & user state completely untouched
        serveCorruptSha = true
        val failedSync = env.repository.syncCatalogUpdateOnce()
        assertTrue(failedSync is CatalogUpdateSyncResult.Failed)
        assertEquals(1, env.db.catalogSyncDao().getSyncState()?.currentCatalogVersion)
        assertEquals("PG-13", env.db.animeDao().getAnimeById(101)?.rating)

        // Valid remote delta applies -> ViewModels react automatically without restart
        serveCorruptSha = false
        val appliedSync = env.repository.syncCatalogUpdateOnce()
        assertTrue(appliedSync is CatalogUpdateSyncResult.Applied)

        awaitUiState(homeVm.uiState) { state ->
            val allVisible = state.popular + state.topRated + state.recommended + state.genreSpotlightAnime
            allVisible.none { it.animeId == 101 || it.animeId == 102 || it.animeId == 105 }
        }
        val refreshedDiscover = awaitUiState(discoverVm.uiState) { state ->
            state.results.none { it.animeId == 101 || it.animeId == 102 || it.animeId == 105 } &&
                state.results.any { it.animeId == 103 && (it.score ?: 0.0) > 9.0 } &&
                "Drama" in state.facets.genres
        }
        assertTrue(refreshedDiscover.results.any { it.animeId == 103 })

        awaitUiState(detailsVm.uiState) { state ->
            !state.isLoadingSimilar &&
                state.similarAnime.none { it.animeId == 101 || it.animeId == 102 || it.animeId == 105 }
        }

        // Omitted rating on 103 stayed "R - 17+" (visible even when explicit is excluded)
        assertEquals("R - 17+", env.db.animeDao().getAnimeById(103)?.rating)

        // Personal watchlist entries, userRating, favourites, and UserPreferences preserved
        val watch101 = env.db.watchlistDao().getEntry(101)
        assertEquals(WatchStatus.WATCHING.name, watch101?.status)
        assertEquals(9, watch101?.userRating)
        assertEquals(true, watch101?.isFavourite)
        assertEquals(listOf("Action"), env.prefs.getSnapshot().preferredGenres)
        assertEquals(null, env.prefs.getSnapshot().includeExplicitContent)

        // Switching includeExplicitContent = true allows "Rx - Hentai" and "Rx" items again
        env.prefs.setIncludeExplicitContent(true)
        awaitUiState(discoverVm.uiState) { state ->
            state.results.any { it.animeId == 101 } && state.results.any { it.animeId == 102 }
        }
        Unit
    }

    private suspend fun <T> awaitFuture(
        future: com.google.common.util.concurrent.ListenableFuture<T>,
        timeoutMs: Long = 10_000L
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(15, TimeUnit.MILLISECONDS)
            delay(15)
        }
        assertTrue("ListenableFuture did not finish within ${timeoutMs}ms", future.isDone)
        return future.get()
    }

    private suspend fun awaitCondition(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
            if (predicate()) return
            delay(25)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        assertTrue("Timed out waiting for condition after ${timeoutMs}ms", predicate())
    }

    private suspend fun <T> awaitUiState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 10_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = CoroutineScope(Dispatchers.Default).launch { stateFlow.collect { } }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                val current = stateFlow.value
                if (predicate(current)) return current
                delay(20)
            }
            val finalVal = stateFlow.value
            if (predicate(finalVal)) return finalVal
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for StateFlow; last value = $finalVal")
        } finally {
            collectorJob.cancel()
        }
    }

    private fun buildSimpleDeltaBytes(
        packageId: String,
        targetSeq: Int,
        insertedId: Int
    ): ByteArray {
        val json = CatalogDeltaCodec.encode(
            packageId = packageId,
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = targetSeq,
            minCompatibleAppVersionCode = 1,
            releaseNotes = "Synthetic Phase D orchestration delta",
            operations = CatalogDeltaOperations(
                inserts = listOf(
                    AnimeInsertRecord(
                        animeId = insertedId,
                        title = "Scheduled Delta Title $insertedId",
                        type = "TV",
                        year = 2026,
                        score = 8.4,
                        genres = listOf("Action"),
                        metadataSource = "synthetic_phase_d_v1",
                        metadataUpdatedAt = 1_791_000_000_000L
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
        rating: String = "PG-13",
        score: Double = 7.5,
        genres: String = "Action"
    ): AnimeEntity {
        val tokenList = genres.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val genresToken = if (tokenList.isEmpty()) "" else "|${tokenList.joinToString("|")}|"
        return AnimeEntity(
            animeId = id,
            title = title,
            englishTitle = title,
            japaneseTitle = null,
            synopsis = "Synopsis for $title",
            type = "TV",
            source = "Original",
            episodes = 12,
            status = "Finished Airing",
            duration = "24 min",
            rating = rating,
            year = 2024,
            season = "Spring",
            score = score,
            scoredBy = 20_000,
            members = 60_000,
            favorites = 1_200,
            rank = 250,
            popularity = 250,
            genresCsv = genres,
            themesCsv = "",
            demographicsCsv = "",
            studiosCsv = "Sunrise",
            genresToken = genresToken,
            themesToken = "",
            demographicsToken = "",
            studiosToken = "|Sunrise|",
            coverUrl = null,
            searchNormalized = title.lowercase(Locale.ROOT)
        )
    }

    private data class LocalHttpResponse(
        val statusCode: Int,
        val body: ByteArray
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
                val headers = StringBuilder()
                    .append("HTTP/1.1 ${resp.statusCode} Status\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Connection: close\r\n")
                    .append("Content-Length: ${resp.body.size}\r\n")
                    .append("\r\n")
                    .toString()
                out.write(headers.toByteArray(Charsets.US_ASCII))
                if (resp.body.isNotEmpty()) {
                    out.write(resp.body)
                }
                out.flush()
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
