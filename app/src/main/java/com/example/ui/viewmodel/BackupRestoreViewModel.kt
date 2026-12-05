package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.backup.BackupExportResult
import com.example.data.backup.BackupInspectSummary
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.RestoreMode
import com.example.data.repository.AnimeRepository
import com.example.domain.model.WatchStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface BackupOperationState {
    data object Idle : BackupOperationState
    data object Exporting : BackupOperationState
    data class ExportSuccess(val result: BackupExportResult) : BackupOperationState
    data object Inspecting : BackupOperationState
    data class PreviewReady(
        val summary: BackupInspectSummary,
        val selectedMode: RestoreMode = RestoreMode.REPLACE
    ) : BackupOperationState
    data object Restoring : BackupOperationState
    data class RestoreSuccess(val result: BackupRestoreResult) : BackupOperationState
    data class Error(val message: String) : BackupOperationState
}

data class BackupRestoreUiState(
    val currentLibraryCount: Int = 0,
    val currentFavouritesCount: Int = 0,
    val currentRatedCount: Int = 0,
    val currentGenresCount: Int = 0,
    val currentThemesCount: Int = 0,
    val lastBackupAtMs: Long? = null,
    val lastBackupFileName: String? = null,
    val operationState: BackupOperationState = BackupOperationState.Idle
)

class BackupRestoreViewModel(
    private val repository: AnimeRepository
) : ViewModel() {

    private val operationState = MutableStateFlow<BackupOperationState>(BackupOperationState.Idle)

    val uiState: StateFlow<BackupRestoreUiState> = combine(
        repository.observeWatchlistItems(),
        repository.userPreferences,
        operationState
    ) { items, prefs, opState ->
        BackupRestoreUiState(
            currentLibraryCount = items.count { it.status != WatchStatus.NONE || it.isFavourite || it.userRating != null },
            currentFavouritesCount = items.count { it.isFavourite },
            currentRatedCount = items.count { it.userRating != null },
            currentGenresCount = prefs.preferredGenres.size,
            currentThemesCount = prefs.preferredThemes.size,
            lastBackupAtMs = prefs.lastBackupAtMs,
            lastBackupFileName = prefs.lastBackupFileName,
            operationState = opState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = BackupRestoreUiState()
    )

    fun suggestedExportFileName(): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US)
        return "animend-backup-${formatter.format(Date())}.json"
    }

    fun exportToUri(uri: Uri) {
        viewModelScope.launch {
            operationState.value = BackupOperationState.Exporting
            val result = repository.exportBackupToUri(uri)
            operationState.value = result.fold(
                onSuccess = { BackupOperationState.ExportSuccess(it) },
                onFailure = {
                    BackupOperationState.Error(
                        it.message ?: "Failed to export backup file."
                    )
                }
            )
        }
    }

    fun inspectBackupUri(uri: Uri) {
        viewModelScope.launch {
            operationState.value = BackupOperationState.Inspecting
            val result = repository.inspectBackupFromUri(uri)
            operationState.value = result.fold(
                onSuccess = { summary ->
                    BackupOperationState.PreviewReady(
                        summary = summary,
                        selectedMode = RestoreMode.REPLACE
                    )
                },
                onFailure = {
                    BackupOperationState.Error(
                        it.message ?: "Backup validation failed."
                    )
                }
            )
        }
    }

    fun selectRestoreMode(mode: RestoreMode) {
        val current = operationState.value
        if (current is BackupOperationState.PreviewReady) {
            operationState.value = current.copy(selectedMode = mode)
        }
    }

    fun confirmRestore() {
        val current = operationState.value as? BackupOperationState.PreviewReady ?: return
        viewModelScope.launch {
            operationState.value = BackupOperationState.Restoring
            val result = repository.restoreBackup(current.summary, current.selectedMode)
            operationState.value = result.fold(
                onSuccess = { BackupOperationState.RestoreSuccess(it) },
                onFailure = {
                    BackupOperationState.Error(
                        it.message ?: "Restore failed cleanly without corrupting your library."
                    )
                }
            )
        }
    }

    fun clearStatus() {
        operationState.value = BackupOperationState.Idle
    }
}
