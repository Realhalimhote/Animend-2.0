package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.update.AppReleaseNotes
import com.example.data.update.AppUpdateStatus
import com.example.data.update.RemoteAppRelease
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.EditorialOutlinedButton
import com.example.ui.components.EditorialPrimaryButton
import com.example.ui.components.EditorialSectionHeader
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.EditorialSurfaceCard
import com.example.ui.components.HairlineDivider
import com.example.ui.components.PatchNotesBulletGroup
import com.example.ui.viewmodel.ProfileUiState
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    uiState: ProfileUiState,
    onToggleExplicitContent: (Boolean) -> Unit,
    onToggleGenre: (String) -> Unit,
    onToggleTheme: (String) -> Unit,
    onAnimeClick: (Int) -> Unit,
    onOpenBackupRestore: () -> Unit,
    onCheckForUpdates: () -> Unit = {},
    onDownloadUpdate: (RemoteAppRelease) -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onCancelDownload: () -> Unit = {},
    onOpenInstallPermissionSettings: () -> Unit = {},
    onOpenPatchNotes: (AppReleaseNotes?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showExplicitConfirmDialog by remember { mutableStateOf(false) }

    val handleExplicitToggle: (Boolean) -> Unit = { enable ->
        if (enable && !uiState.includeExplicitContent) {
            showExplicitConfirmDialog = true
        } else if (!enable && uiState.includeExplicitContent) {
            onToggleExplicitContent(false)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                        text = "PERSONAL ARCHIVE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(R.string.profile_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            HairlineDivider()
        }

        item(key = "stats") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.profile_stats),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatCell(
                        label = "WATCHED",
                        value = uiState.stats.totalWatched.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_watched")
                    )
                    StatCell(
                        label = "IN LIBRARY",
                        value = uiState.stats.totalWatchlist.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_in_library")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatCell(
                        label = "WATCHING",
                        value = uiState.stats.totalWatching.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_watching")
                    )
                    StatCell(
                        label = "PLANNED",
                        value = uiState.stats.totalPlanned.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_planned")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatCell(
                        label = "ON HOLD",
                        value = uiState.stats.totalOnHold.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_on_hold")
                    )
                    StatCell(
                        label = "DROPPED",
                        value = uiState.stats.totalDropped.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_dropped")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    StatCell(
                        label = "FAVOURITES",
                        value = uiState.stats.totalFavourites.toString(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_favourites")
                    )
                    StatCell(
                        label = "AVG RATING",
                        value = uiState.stats.averagePersonalRating?.let {
                            String.format(Locale.US, "%.1f", it)
                        } ?: "—",
                        highlight = uiState.stats.averagePersonalRating != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("profile_stat_avg_rating")
                    )
                }
            }
            HairlineDivider()
        }

        item(key = "content_settings") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                EditorialSectionHeader(
                    kicker = "SETTINGS",
                    title = stringResource(R.string.profile_settings_title)
                )
                EditorialSurfaceCard(
                    onClick = { handleExplicitToggle(!uiState.includeExplicitContent) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("profile_explicit_content_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.profile_explicit_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = stringResource(R.string.profile_explicit_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.includeExplicitContent,
                            onCheckedChange = handleExplicitToggle,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                                uncheckedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier.testTag("profile_explicit_content_switch")
                        )
                    }
                }
            }
            HairlineDivider()
        }

        item(key = "backup_restore_entry") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                EditorialSectionHeader(
                    kicker = stringResource(R.string.backup_kicker),
                    title = stringResource(R.string.profile_backup_title)
                )
                EditorialSurfaceCard(
                    onClick = onOpenBackupRestore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("profile_backup_restore_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.profile_backup_subtitle),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            val backupMeta = if (uiState.lastBackupAtMs != null) {
                                val dateStr = DateFormat.getDateTimeInstance(
                                    DateFormat.MEDIUM,
                                    DateFormat.SHORT
                                ).format(Date(uiState.lastBackupAtMs))
                                "Last exported: $dateStr"
                            } else {
                                "Offline JSON archive via Storage Access Framework"
                            }
                            Text(
                                text = backupMeta,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.profile_backup_title),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            HairlineDivider()
        }

        item(key = "app_updates_section") {
            AppUpdatesSection(
                uiState = uiState,
                onCheckForUpdates = onCheckForUpdates,
                onDownloadUpdate = onDownloadUpdate,
                onInstallUpdate = onInstallUpdate,
                onCancelDownload = onCancelDownload,
                onOpenInstallPermissionSettings = onOpenInstallPermissionSettings,
                onOpenPatchNotes = onOpenPatchNotes
            )
            HairlineDivider()
        }

        if (uiState.favouriteAnime.isNotEmpty()) {
            item(key = "favourites_rail") {
                Spacer(modifier = Modifier.height(20.dp))
                EditorialSectionHeader(
                    kicker = "SAVED HIGHLIGHTS",
                    title = stringResource(R.string.profile_favourites),
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(uiState.favouriteAnime, key = { "fav_${it.anime.animeId}" }) { item ->
                        AnimePosterItem(
                            anime = item.anime,
                            onClick = { onAnimeClick(item.anime.animeId) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
                HairlineDivider()
            }
        }

        item(key = "preferred_genres") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.profile_genres),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Tap genres to tune your Home recommendations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    uiState.availableGenres.forEach { genre ->
                        EditorialSelectableTag(
                            label = genre,
                            selected = genre in uiState.preferredGenres,
                            onClick = { onToggleGenre(genre) },
                            modifier = Modifier.testTag("profile_genre_$genre")
                        )
                    }
                }
            }
            HairlineDivider()
        }

        if (uiState.availableThemes.isNotEmpty()) {
            item(key = "preferred_themes") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.profile_themes),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        uiState.availableThemes.forEach { theme ->
                            EditorialSelectableTag(
                                label = theme,
                                selected = theme in uiState.preferredThemes,
                                onClick = { onToggleTheme(theme) },
                                modifier = Modifier.testTag("profile_theme_$theme")
                            )
                        }
                    }
                }
                HairlineDivider()
            }
        }

        if (uiState.ratedAnime.isNotEmpty()) {
            item(key = "ratings_header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp)
                ) {
                    Text(
                        text = stringResource(R.string.profile_ratings),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            items(uiState.ratedAnime, key = { "rated_${it.anime.animeId}" }) { item ->
                EditorialSurfaceCard(
                    onClick = { onAnimeClick(item.anime.animeId) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.anime.displayTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.status.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "${item.userRating}/10",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }

    if (showExplicitConfirmDialog) {
        ExplicitContentConfirmDialog(
            onConfirm = {
                showExplicitConfirmDialog = false
                onToggleExplicitContent(true)
            },
            onDismiss = {
                showExplicitConfirmDialog = false
            }
        )
    }
}

@Composable
private fun AppUpdatesSection(
    uiState: ProfileUiState,
    onCheckForUpdates: () -> Unit,
    onDownloadUpdate: (RemoteAppRelease) -> Unit,
    onInstallUpdate: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInstallPermissionSettings: () -> Unit,
    onOpenPatchNotes: (AppReleaseNotes?) -> Unit
) {
    val appUpdate = uiState.appUpdate
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        EditorialSectionHeader(
            kicker = stringResource(R.string.profile_updates_kicker),
            title = stringResource(R.string.profile_updates_title)
        )
        EditorialSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("profile_app_updates_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Installed: v${appUpdate.currentVersionName}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.testTag("profile_installed_version_text")
                        )
                        Text(
                            text = "Build ${appUpdate.currentVersionCode}" +
                                if (appUpdate.lastCheckedAtMs > 0L) {
                                    val checkedStr = DateFormat.getDateTimeInstance(
                                        DateFormat.MEDIUM,
                                        DateFormat.SHORT
                                    ).format(Date(appUpdate.lastCheckedAtMs))
                                    " · Checked $checkedStr"
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    EditorialOutlinedButton(
                        text = stringResource(R.string.profile_view_patch_notes),
                        onClick = { onOpenPatchNotes(null) },
                        modifier = Modifier.testTag("profile_whats_new_button")
                    )
                }

                when (val status = appUpdate.status) {
                    AppUpdateStatus.Idle -> {
                        EditorialPrimaryButton(
                            text = stringResource(R.string.profile_check_updates),
                            onClick = onCheckForUpdates,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_check_updates_button")
                        )
                    }

                    AppUpdateStatus.Checking -> {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = "Checking GitHub Releases for a signed APK update…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    is AppUpdateStatus.UpToDate -> {
                        Text(
                            text = "AniMend v${appUpdate.currentVersionName} is up to date.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("profile_up_to_date_text")
                        )
                        EditorialOutlinedButton(
                            text = stringResource(R.string.profile_check_updates),
                            onClick = onCheckForUpdates,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_check_updates_button")
                        )
                    }

                    is AppUpdateStatus.Available -> {
                        AvailableReleaseNotesBlock(release = status.release)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EditorialPrimaryButton(
                                text = stringResource(R.string.profile_download_update),
                                onClick = { onDownloadUpdate(status.release) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("profile_download_update_button")
                            )
                            EditorialOutlinedButton(
                                text = "Release Notes",
                                onClick = { onOpenPatchNotes(status.release.releaseNotes) },
                                modifier = Modifier.testTag("profile_remote_notes_button")
                            )
                        }
                    }

                    is AppUpdateStatus.Downloading -> {
                        val total = status.totalBytes
                        Text(
                            text = "Downloading AniMend v${status.release.versionName} " +
                                "(${formatMegabytes(status.bytesDownloaded)}" +
                                (if (total > 0L) " / ${formatMegabytes(total)}" else "") + ")",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.testTag("profile_download_progress_text")
                        )
                        if (total > 0L) {
                            val fraction = (status.bytesDownloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outline
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outline
                            )
                        }
                        EditorialOutlinedButton(
                            text = stringResource(R.string.profile_cancel_download),
                            onClick = onCancelDownload,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_cancel_download_button")
                        )
                    }

                    is AppUpdateStatus.Verifying -> {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = "Verifying SHA-256 checksum and signing certificate…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    is AppUpdateStatus.ReadyToInstall -> {
                        Text(
                            text = "Verified AniMend v${status.release.versionName} (Build ${status.release.versionCode}) ready to install.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("profile_ready_install_text")
                        )
                        EditorialPrimaryButton(
                            text = stringResource(R.string.profile_install_update),
                            onClick = onInstallUpdate,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_install_update_button")
                        )
                    }

                    is AppUpdateStatus.PermissionRequired -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("profile_install_permission_text")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EditorialPrimaryButton(
                                text = stringResource(R.string.profile_allow_installs),
                                onClick = onOpenInstallPermissionSettings,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("profile_allow_installs_button")
                            )
                            EditorialOutlinedButton(
                                text = stringResource(R.string.profile_install_update),
                                onClick = onInstallUpdate,
                                accentBorder = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("profile_install_update_button")
                            )
                        }
                    }

                    is AppUpdateStatus.Error -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("profile_update_error_text")
                        )
                        val pendingRelease = status.release
                        if (pendingRelease != null) {
                            EditorialPrimaryButton(
                                text = "Retry Download",
                                onClick = { onDownloadUpdate(pendingRelease) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_retry_update_button")
                            )
                        } else {
                            EditorialOutlinedButton(
                                text = stringResource(R.string.profile_check_updates),
                                onClick = onCheckForUpdates,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("profile_check_updates_button")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AvailableReleaseNotesBlock(release: RemoteAppRelease) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Update available: v${release.versionName} (Build ${release.versionCode})" +
                (release.publishedAt?.take(10)?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("profile_available_version_text")
        )
        val notes = release.releaseNotes
        if (notes.added.isNotEmpty()) {
            PatchNotesBulletGroup(label = "ADDED", items = notes.added.take(3))
        }
        if (notes.changed.isNotEmpty()) {
            PatchNotesBulletGroup(label = "CHANGED", items = notes.changed.take(2))
        }
        if (notes.fixed.isNotEmpty()) {
            PatchNotesBulletGroup(label = "FIXED", items = notes.fixed.take(2))
        }
    }
}

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}

@Composable
private fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false
) {
    EditorialSurfaceCard(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                color = if (highlight) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onBackground
                }
            )
        }
    }
}
