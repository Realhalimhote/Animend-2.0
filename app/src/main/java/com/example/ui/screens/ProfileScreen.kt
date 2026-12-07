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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.EditorialSectionHeader
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.EditorialSurfaceCard
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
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
    onRequestCover: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val connectivity = LocalArtworkConnectivity.current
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
                    onClick = { onToggleExplicitContent(!uiState.includeExplicitContent) },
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
                            onCheckedChange = onToggleExplicitContent,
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
                        if (item.anime.coverUrl.isNullOrBlank()) {
                            LaunchedEffect(item.anime.animeId, connectivity.reconnectEpoch) {
                                onRequestCover(item.anime.animeId)
                            }
                        }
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
