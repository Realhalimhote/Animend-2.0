package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "animend_prefs")

class UserPreferencesManager(private val context: Context) {

    private object Keys {
        val IMPORT_VERSION = intPreferencesKey("import_version")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val PREFERRED_GENRES = stringSetPreferencesKey("preferred_genres")
        val PREFERRED_THEMES = stringSetPreferencesKey("preferred_themes")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        UserPreferences(
            importCompletedVersion = prefs[Keys.IMPORT_VERSION] ?: 0,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            preferredGenres = prefs[Keys.PREFERRED_GENRES]?.sorted().orEmpty(),
            preferredThemes = prefs[Keys.PREFERRED_THEMES]?.sorted().orEmpty()
        )
    }

    suspend fun setImportCompleted(version: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.IMPORT_VERSION] = version
        }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun saveOnboardingPreferences(genres: Set<String>, themes: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PREFERRED_GENRES] = genres
            prefs[Keys.PREFERRED_THEMES] = themes
            prefs[Keys.ONBOARDING_COMPLETED] = true
        }
    }

    suspend fun togglePreferredGenre(genre: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PREFERRED_GENRES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(genre)) {
                current.remove(genre)
            }
            prefs[Keys.PREFERRED_GENRES] = current
        }
    }

    suspend fun togglePreferredTheme(theme: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PREFERRED_THEMES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(theme)) {
                current.remove(theme)
            }
            prefs[Keys.PREFERRED_THEMES] = current
        }
    }
}
