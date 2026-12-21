package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.backup.UserPreferencesStore
import com.example.domain.model.DroppedResurfaceHistory
import com.example.domain.model.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "animend_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class UserPreferencesManager internal constructor(
    private val dataStore: DataStore<Preferences>
) : UserPreferencesStore {

    constructor(context: Context) : this(context.dataStore)

    private val droppedResurfaceMutex: Mutex = mutexForDataStore(dataStore)

    private object Keys {
        val IMPORT_VERSION = intPreferencesKey("import_version")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val PREFERRED_GENRES = stringSetPreferencesKey("preferred_genres")
        val PREFERRED_THEMES = stringSetPreferencesKey("preferred_themes")
        val INCLUDE_EXPLICIT_CONTENT = booleanPreferencesKey("include_explicit_content")
        val LAST_BACKUP_AT_MS = longPreferencesKey("last_backup_at_ms")
        val LAST_BACKUP_FILENAME = stringPreferencesKey("last_backup_filename")
        val LAST_DROPPED_SURFACED_IDS = stringPreferencesKey("last_dropped_surfaced_ids")
        val LAST_DROPPED_WINDOW = longPreferencesKey("last_dropped_window")
        val FIRST_LAUNCH_CATALOG_UPDATE_ENQUEUED = booleanPreferencesKey("first_launch_catalog_update_enqueued")
        val PERIODIC_CATALOG_UPDATE_SCHEDULED = booleanPreferencesKey("periodic_catalog_update_scheduled")
        val LAST_APP_UPDATE_CHECK_AT_MS = longPreferencesKey("last_app_update_check_at_ms")
        val LAST_SEEN_PATCH_NOTES_VERSION_CODE = intPreferencesKey("last_seen_patch_notes_version_code")
        val CACHED_RELEASE_NOTES_VERSION_CODE = intPreferencesKey("cached_release_notes_version_code")
        val CACHED_RELEASE_NOTES_MARKDOWN = stringPreferencesKey("cached_release_notes_markdown")
    }

    private val safeDataFlow: Flow<Preferences> = dataStore.data.catch { exception ->
        if (exception is IOException) {
            emit(emptyPreferences())
        } else {
            throw exception
        }
    }

    val preferencesFlow: Flow<UserPreferences> = safeDataFlow.map { prefs ->
        UserPreferences(
            importCompletedVersion = prefs[Keys.IMPORT_VERSION] ?: 0,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            preferredGenres = prefs[Keys.PREFERRED_GENRES]?.sorted().orEmpty(),
            preferredThemes = prefs[Keys.PREFERRED_THEMES]?.sorted().orEmpty(),
            includeExplicitContent = prefs[Keys.INCLUDE_EXPLICIT_CONTENT],
            lastBackupAtMs = prefs[Keys.LAST_BACKUP_AT_MS],
            lastBackupFileName = prefs[Keys.LAST_BACKUP_FILENAME],
            firstLaunchCatalogUpdateEnqueued = prefs[Keys.FIRST_LAUNCH_CATALOG_UPDATE_ENQUEUED] ?: false,
            periodicCatalogUpdateScheduled = prefs[Keys.PERIODIC_CATALOG_UPDATE_SCHEDULED] ?: false,
            lastAppUpdateCheckAtMs = prefs[Keys.LAST_APP_UPDATE_CHECK_AT_MS] ?: 0L,
            lastSeenPatchNotesVersionCode = prefs[Keys.LAST_SEEN_PATCH_NOTES_VERSION_CODE] ?: 0,
            cachedReleaseNotesVersionCode = prefs[Keys.CACHED_RELEASE_NOTES_VERSION_CODE] ?: 0,
            cachedReleaseNotesMarkdown = prefs[Keys.CACHED_RELEASE_NOTES_MARKDOWN]
        )
    }

    val droppedResurfaceHistoryFlow: Flow<DroppedResurfaceHistory> = safeDataFlow.map { prefs ->
        DroppedResurfaceHistory(
            lastDroppedSurfacedIds = parseOrderedIdList(prefs[Keys.LAST_DROPPED_SURFACED_IDS]),
            lastDroppedWindow = prefs[Keys.LAST_DROPPED_WINDOW]
        )
    }

    override suspend fun getSnapshot(): UserPreferences = preferencesFlow.first()

    suspend fun <T> withDroppedResurfaceLock(block: suspend () -> T): T =
        droppedResurfaceMutex.withLock {
            block()
        }

    suspend fun getDroppedResurfaceHistory(): DroppedResurfaceHistory =
        droppedResurfaceHistoryFlow.first()

    suspend fun recordDroppedResurface(animeId: Int, window: Long) {
        if (animeId <= 0) return
        dataStore.edit { prefs ->
            val persistedWindow = prefs[Keys.LAST_DROPPED_WINDOW]
            if (persistedWindow != null && window <= persistedWindow) {
                return@edit
            }
            val current = parseOrderedIdList(prefs[Keys.LAST_DROPPED_SURFACED_IDS])
            val updated = (current.filterNot { it == animeId } + animeId)
                .takeLast(MAX_DROPPED_HISTORY_ENTRIES)
            prefs[Keys.LAST_DROPPED_SURFACED_IDS] = updated.joinToString(",")
            prefs[Keys.LAST_DROPPED_WINDOW] = window
        }
    }

    suspend fun setImportCompleted(version: Int) {
        dataStore.edit { prefs ->
            prefs[Keys.IMPORT_VERSION] = version
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun saveOnboardingPreferences(genres: Set<String>, themes: Set<String>) {
        dataStore.edit { prefs ->
            prefs[Keys.PREFERRED_GENRES] = genres
            prefs[Keys.PREFERRED_THEMES] = themes
            prefs[Keys.ONBOARDING_COMPLETED] = true
        }
    }

    suspend fun setIncludeExplicitContent(includeExplicit: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.INCLUDE_EXPLICIT_CONTENT] = includeExplicit
        }
    }

    suspend fun togglePreferredGenre(genre: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.PREFERRED_GENRES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(genre)) {
                current.remove(genre)
            }
            prefs[Keys.PREFERRED_GENRES] = current
        }
    }

    suspend fun togglePreferredTheme(theme: String) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.PREFERRED_THEMES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(theme)) {
                current.remove(theme)
            }
            prefs[Keys.PREFERRED_THEMES] = current
        }
    }

    suspend fun setLastBackupMetadata(timestampMs: Long, fileName: String) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_BACKUP_AT_MS] = timestampMs
            prefs[Keys.LAST_BACKUP_FILENAME] = fileName
        }
    }

    suspend fun recordCatalogUpdateScheduled(
        markFirstLaunch: Boolean,
        markPeriodic: Boolean
    ) {
        if (!markFirstLaunch && !markPeriodic) return
        dataStore.edit { prefs ->
            if (markFirstLaunch) {
                prefs[Keys.FIRST_LAUNCH_CATALOG_UPDATE_ENQUEUED] = true
            }
            if (markPeriodic) {
                prefs[Keys.PERIODIC_CATALOG_UPDATE_SCHEDULED] = true
            }
        }
    }

    suspend fun recordAppUpdateCheckedAt(timestampMs: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_APP_UPDATE_CHECK_AT_MS] = timestampMs
        }
    }

    suspend fun setLastSeenPatchNotesVersionCode(versionCode: Int) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_SEEN_PATCH_NOTES_VERSION_CODE] = versionCode
        }
    }

    suspend fun cacheRemoteReleaseNotes(versionCode: Int, rawMarkdown: String) {
        if (versionCode <= 0 || rawMarkdown.isBlank()) return
        dataStore.edit { prefs ->
            prefs[Keys.CACHED_RELEASE_NOTES_VERSION_CODE] = versionCode
            prefs[Keys.CACHED_RELEASE_NOTES_MARKDOWN] = rawMarkdown
        }
    }

    /**
     * Replace user taste preferences without ever modifying [Keys.IMPORT_VERSION], catalog state,
     * or the restoring device's own [Keys.INCLUDE_EXPLICIT_CONTENT] choice.
     */
    override suspend fun applyReplace(
        genres: Set<String>,
        themes: Set<String>,
        onboardingCompleted: Boolean,
        includeExplicitContent: Boolean?
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.PREFERRED_GENRES] = genres
            prefs[Keys.PREFERRED_THEMES] = themes
            val currentOnboarding = prefs[Keys.ONBOARDING_COMPLETED] ?: false
            prefs[Keys.ONBOARDING_COMPLETED] = currentOnboarding || onboardingCompleted
            // Intentionally keep the restoring device's own includeExplicitContent value
            // so restoring a backup can never silently opt a device into adult content.
        }
    }

    /**
     * Merge user taste preferences via sorted union (`local ∪ backup`) without ever modifying
     * [Keys.IMPORT_VERSION], catalog state, or the restoring device's own
     * [Keys.INCLUDE_EXPLICIT_CONTENT] choice.
     */
    override suspend fun applyMerge(
        genres: Set<String>,
        themes: Set<String>,
        onboardingCompleted: Boolean,
        includeExplicitContent: Boolean?
    ) {
        dataStore.edit { prefs ->
            val mergedGenres = (prefs[Keys.PREFERRED_GENRES].orEmpty() + genres).toSet()
            val mergedThemes = (prefs[Keys.PREFERRED_THEMES].orEmpty() + themes).toSet()
            val currentOnboarding = prefs[Keys.ONBOARDING_COMPLETED] ?: false

            prefs[Keys.PREFERRED_GENRES] = mergedGenres
            prefs[Keys.PREFERRED_THEMES] = mergedThemes
            prefs[Keys.ONBOARDING_COMPLETED] = currentOnboarding || onboardingCompleted
            // Intentionally keep the restoring device's own includeExplicitContent value
            // so restoring a backup can never silently opt a device into adult content.
        }
    }

    companion object {
        private const val MAX_DROPPED_HISTORY_ENTRIES = 24
        private val droppedResurfaceMutexes: MutableMap<DataStore<Preferences>, Mutex> =
            Collections.synchronizedMap(WeakHashMap())

        private fun mutexForDataStore(dataStore: DataStore<Preferences>): Mutex =
            synchronized(droppedResurfaceMutexes) {
                droppedResurfaceMutexes.getOrPut(dataStore) { Mutex() }
            }

        internal fun createResilientDataStore(
            produceFile: () -> File,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            scope = scope,
            produceFile = produceFile
        )

        private fun parseOrderedIdList(raw: String?): List<Int> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',')
                .mapNotNull { token -> token.trim().toIntOrNull()?.takeIf { it > 0 } }
                .distinct()
                .takeLast(MAX_DROPPED_HISTORY_ENTRIES)
        }
    }
}
