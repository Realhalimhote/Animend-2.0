package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.backup.UserPreferencesStore
import com.example.domain.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "animend_prefs")

class UserPreferencesManager internal constructor(
    private val dataStore: DataStore<Preferences>
) : UserPreferencesStore {

    constructor(context: Context) : this(context.dataStore)

    private object Keys {
        val IMPORT_VERSION = intPreferencesKey("import_version")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val PREFERRED_GENRES = stringSetPreferencesKey("preferred_genres")
        val PREFERRED_THEMES = stringSetPreferencesKey("preferred_themes")
        val INCLUDE_EXPLICIT_CONTENT = booleanPreferencesKey("include_explicit_content")
        val LAST_BACKUP_AT_MS = longPreferencesKey("last_backup_at_ms")
        val LAST_BACKUP_FILENAME = stringPreferencesKey("last_backup_filename")
    }

    val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        UserPreferences(
            importCompletedVersion = prefs[Keys.IMPORT_VERSION] ?: 0,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            preferredGenres = prefs[Keys.PREFERRED_GENRES]?.sorted().orEmpty(),
            preferredThemes = prefs[Keys.PREFERRED_THEMES]?.sorted().orEmpty(),
            includeExplicitContent = prefs[Keys.INCLUDE_EXPLICIT_CONTENT],
            lastBackupAtMs = prefs[Keys.LAST_BACKUP_AT_MS],
            lastBackupFileName = prefs[Keys.LAST_BACKUP_FILENAME]
        )
    }

    override suspend fun getSnapshot(): UserPreferences = preferencesFlow.first()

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

    /**
     * Replace user taste preferences without ever modifying [Keys.IMPORT_VERSION] or catalog state.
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
            if (includeExplicitContent != null) {
                prefs[Keys.INCLUDE_EXPLICIT_CONTENT] = includeExplicitContent
            }
        }
    }

    /**
     * Merge user taste preferences via sorted union (`local ∪ backup`) without ever modifying
     * [Keys.IMPORT_VERSION] or catalog state.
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
            if (prefs[Keys.INCLUDE_EXPLICIT_CONTENT] == null && includeExplicitContent != null) {
                prefs[Keys.INCLUDE_EXPLICIT_CONTENT] = includeExplicitContent
            }
        }
    }
}
