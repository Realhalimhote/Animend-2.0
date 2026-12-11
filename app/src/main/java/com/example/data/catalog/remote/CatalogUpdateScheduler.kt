package com.example.data.catalog.remote

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.preferences.UserPreferencesManager
import com.example.data.repository.AnimeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

sealed interface CatalogScheduleOutcome {
    data object BaselineNotReady : CatalogScheduleOutcome
    data object AlreadyScheduled : CatalogScheduleOutcome
    data class Scheduled(
        val enqueuedFirstLaunch: Boolean,
        val scheduledPeriodic: Boolean
    ) : CatalogScheduleOutcome
}

/**
 * Coordinates one-time first-launch and 24-hour periodic WorkManager scheduling strictly
 * after the offline baseline catalogue is verified complete.
 *
 * Persists device-local scheduling markers in [UserPreferencesManager] so normal restarts never
 * repeatedly re-enqueue work while WorkManager enforces unique work policies as a second guard.
 */
class CatalogUpdateScheduler(
    private val context: Context,
    private val repository: AnimeRepository,
    private val preferencesManager: UserPreferencesManager,
    private val workManagerProvider: () -> WorkManager = { WorkManager.getInstance(context.applicationContext) }
) {
    private val scheduleMutex = Mutex()

    suspend fun onBaselineReady(): CatalogScheduleOutcome = withContext(Dispatchers.IO) {
        scheduleMutex.withLock {
            if (!repository.isBaselineVerifiedComplete()) {
                return@withLock CatalogScheduleOutcome.BaselineNotReady
            }

            val prefs = preferencesManager.getSnapshot()
            val needsFirstLaunch = !prefs.firstLaunchCatalogUpdateEnqueued
            val needsPeriodic = !prefs.periodicCatalogUpdateScheduled
            if (!needsFirstLaunch && !needsPeriodic) {
                return@withLock CatalogScheduleOutcome.AlreadyScheduled
            }

            val workManager = workManagerProvider()
            if (needsPeriodic) {
                workManager.enqueueUniquePeriodicWork(
                    PERIODIC_UPDATE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    buildPeriodicWorkRequest()
                )
            }
            if (needsFirstLaunch) {
                workManager.enqueueUniqueWork(
                    FIRST_LAUNCH_UPDATE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    buildFirstLaunchWorkRequest()
                )
            }

            preferencesManager.recordCatalogUpdateScheduled(
                markFirstLaunch = needsFirstLaunch,
                markPeriodic = needsPeriodic
            )
            CatalogScheduleOutcome.Scheduled(
                enqueuedFirstLaunch = needsFirstLaunch,
                scheduledPeriodic = needsPeriodic
            )
        }
    }

    internal fun buildPeriodicWorkRequest(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<CatalogUpdateWorker>(
            PERIODIC_INTERVAL_HOURS,
            TimeUnit.HOURS
        )
            .setConstraints(buildPeriodicConstraints())
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MINUTES,
                TimeUnit.MINUTES
            )
            .addTag(WORK_TAG_CATALOG_UPDATE)
            .addTag(WORK_TAG_PERIODIC_UPDATE)
            .build()

    internal fun buildFirstLaunchWorkRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<CatalogUpdateWorker>()
            .setConstraints(buildOneTimeConstraints())
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MINUTES,
                TimeUnit.MINUTES
            )
            .addTag(WORK_TAG_CATALOG_UPDATE)
            .addTag(WORK_TAG_FIRST_LAUNCH_UPDATE)
            .build()

    internal fun buildPeriodicConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true)
        .build()

    internal fun buildOneTimeConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    companion object {
        const val PERIODIC_UPDATE_WORK_NAME = "animend_catalog_periodic_update"
        const val FIRST_LAUNCH_UPDATE_WORK_NAME = "animend_catalog_first_launch_update"
        const val WORK_TAG_CATALOG_UPDATE = "animend_catalog_update"
        const val WORK_TAG_PERIODIC_UPDATE = "animend_catalog_periodic"
        const val WORK_TAG_FIRST_LAUNCH_UPDATE = "animend_catalog_first_launch"
        const val PERIODIC_INTERVAL_HOURS = 24L
        const val BACKOFF_DELAY_MINUTES = 5L
    }
}
