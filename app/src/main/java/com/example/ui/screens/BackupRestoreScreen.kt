package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.backup.RestoreMode
import com.example.ui.components.EditorialOutlinedButton
import com.example.ui.components.EditorialPrimaryButton
import com.example.ui.components.EditorialSurfaceCard
import com.example.ui.components.HairlineDivider
import com.example.ui.viewmodel.BackupOperationState
import com.example.ui.viewmodel.BackupRestoreUiState
import java.text.DateFormat
import java.util.Date

@Composable
fun BackupRestoreScreen(
    uiState: BackupRestoreUiState,
    suggestedExportFileName: () -> String,
    onExportToUri: (android.net.Uri) -> Unit,
    onInspectBackupUri: (android.net.Uri) -> Unit,
    onSelectRestoreMode: (RestoreMode) -> Unit,
    onConfirmRestore: () -> Unit,
    onClearStatus: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            onExportToUri(uri)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onInspectBackupUri(uri)
        }
    }

    val opState = uiState.operationState
    val isBusy = opState is BackupOperationState.Exporting ||
        opState is BackupOperationState.Inspecting ||
        opState is BackupOperationState.Restoring

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = 36.dp)
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("backup_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.backup_back_cd),
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Text(
                                text = stringResource(R.string.backup_kicker),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = stringResource(R.string.backup_title),
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }
            HairlineDivider()
        }

        item(key = "archive_snapshot") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Local Archive Snapshot",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                EditorialSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SnapshotMetric(
                                label = "LIBRARY ENTRIES",
                                value = uiState.currentLibraryCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            SnapshotMetric(
                                label = "FAVOURITES",
                                value = uiState.currentFavouritesCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            SnapshotMetric(
                                label = "RATINGS",
                                value = uiState.currentRatedCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        HairlineDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SnapshotMetric(
                                label = "PREFERRED GENRES",
                                value = uiState.currentGenresCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            SnapshotMetric(
                                label = "PREFERRED THEMES",
                                value = uiState.currentThemesCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        HairlineDivider()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Offline-first protection: the 28,820-title bundled catalog and cached artwork links are never modified during export or restore.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (uiState.lastBackupAtMs != null) {
                            val formattedDate = DateFormat.getDateTimeInstance(
                                DateFormat.MEDIUM,
                                DateFormat.SHORT
                            ).format(Date(uiState.lastBackupAtMs))
                            Text(
                                text = "Last exported: $formattedDate${uiState.lastBackupFileName?.let { " ($it)" } ?: ""}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
            HairlineDivider()
        }

        if (opState !is BackupOperationState.Idle) {
            item(key = "status_feedback") {
                Spacer(modifier = Modifier.height(16.dp))
                BackupOperationBanner(
                    state = opState,
                    onSelectRestoreMode = onSelectRestoreMode,
                    onConfirmRestore = onConfirmRestore,
                    onClearStatus = onClearStatus,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }
        }

        item(key = "export_section") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Export Library & Preferences",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                EditorialSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Save to your chosen folder",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                        Text(
                            text = "Creates a SHA-256 verified JSON backup of your watchlist statuses, favourites, personal ratings, and preferred genres/themes using Android's file picker—no storage permissions required.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        EditorialPrimaryButton(
                            text = if (opState is BackupOperationState.Exporting) {
                                "Exporting…"
                            } else {
                                stringResource(R.string.backup_export_action)
                            },
                            enabled = !isBusy,
                            onClick = {
                                exportLauncher.launch(suggestedExportFileName())
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_backup_button")
                        )
                    }
                }
            }
            HairlineDivider()
        }

        item(key = "import_section") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Import & Restore",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                EditorialSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.UploadFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Validate before restoring",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                        Text(
                            text = "Every backup is checked for schema compatibility, application match, SHA-256 integrity, valid ratings, and catalog IDs before any data is modified. Room changes roll back automatically if preferences restoration fails.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        EditorialOutlinedButton(
                            text = if (opState is BackupOperationState.Inspecting) {
                                "Validating File…"
                            } else {
                                stringResource(R.string.backup_import_action)
                            },
                            accentBorder = true,
                            enabled = !isBusy,
                            onClick = {
                                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_backup_button")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}

@Composable
private fun BackupOperationBanner(
    state: BackupOperationState,
    onSelectRestoreMode: (RestoreMode) -> Unit,
    onConfirmRestore: () -> Unit,
    onClearStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        BackupOperationState.Idle -> Unit

        BackupOperationState.Exporting,
        BackupOperationState.Inspecting,
        BackupOperationState.Restoring -> {
            EditorialSurfaceCard(modifier = modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = when (state) {
                            BackupOperationState.Exporting -> "Writing verified backup file…"
                            BackupOperationState.Inspecting -> "Validating JSON structure and SHA-256 checksum…"
                            BackupOperationState.Restoring -> "Applying transactional restore…"
                            else -> ""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }

        is BackupOperationState.ExportSuccess -> {
            val res = state.result
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("export_success_banner"),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Backup Exported Safely",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = "Saved as ${res.fileName} (${res.exportedEntriesCount} library entries, ${res.favouritesCount} favourites, ${res.ratedCount} ratings, ${res.genresCount} genres, ${res.themesCount} themes).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "SHA-256: ${res.checksumSha256.take(16)}…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    EditorialOutlinedButton(
                        text = "Dismiss",
                        onClick = onClearStatus,
                        modifier = Modifier.testTag("dismiss_status_button")
                    )
                }
            }
        }

        is BackupOperationState.PreviewReady -> {
            val summary = state.summary
            val env = summary.envelope
            val exportedDate = DateFormat.getDateTimeInstance(
                DateFormat.MEDIUM,
                DateFormat.SHORT
            ).format(Date(env.exportedAtEpochMs))

            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("backup_preview_panel"),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Backup Verified — Ready to Restore",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Exported $exportedDate · AniMend v${env.appVersionName} (schema v${env.schemaVersion})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${summary.validEntries.size} entries (${summary.totalWatchlistCount} tracked, ${summary.favouritesCount} favourites, ${summary.ratedCount} ratings) · ${summary.normalizedPreferences.preferredGenres.size} genres · ${summary.normalizedPreferences.preferredThemes.size} themes",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (summary.skippedUnknownAnimeIds.isNotEmpty()) {
                        Text(
                            text = "Note: ${summary.skippedUnknownAnimeIds.size} ID(s) not present in the bundled catalog will be safely skipped.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    HairlineDivider()
                    Text(
                        text = "CHOOSE RESTORE MODE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    RestoreMode.entries.forEach { mode ->
                        val selected = state.selectedMode == mode
                        val modeTag = if (mode == RestoreMode.REPLACE) {
                            "restore_mode_replace"
                        } else {
                            "restore_mode_merge"
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clickable { onSelectRestoreMode(mode) }
                                .testTag(modeTag),
                            shape = MaterialTheme.shapes.extraSmall,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(
                                1.dp,
                                if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { onSelectRestoreMode(mode) },
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = MaterialTheme.colorScheme.primary,
                                        unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                    Text(
                                        text = mode.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        EditorialOutlinedButton(
                            text = stringResource(R.string.backup_cancel),
                            onClick = onClearStatus,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cancel_restore_button")
                        )
                        EditorialPrimaryButton(
                            text = stringResource(R.string.backup_confirm_restore),
                            onClick = onConfirmRestore,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("confirm_restore_button")
                        )
                    }
                }
            }
        }

        is BackupOperationState.RestoreSuccess -> {
            val res = state.result
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("restore_success_banner"),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Restore Completed (${res.mode.label})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = "Applied ${res.restoredEntriesCount} library entries, ${res.genresCount} genres, and ${res.themesCount} themes. Bundled catalog preserved.${if (res.skippedUnknownIdsCount > 0) " (${res.skippedUnknownIdsCount} unknown IDs skipped.)" else ""}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    EditorialOutlinedButton(
                        text = "Done",
                        onClick = onClearStatus,
                        modifier = Modifier.testTag("dismiss_status_button")
                    )
                }
            }
        }

        is BackupOperationState.Error -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("backup_error_banner"),
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "Backup Validation / Restore Issue",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    EditorialOutlinedButton(
                        text = "Dismiss",
                        onClick = onClearStatus,
                        modifier = Modifier.testTag("dismiss_status_button")
                    )
                }
            }
        }
    }
}
