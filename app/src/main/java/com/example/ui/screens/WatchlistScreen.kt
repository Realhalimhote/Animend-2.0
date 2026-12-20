package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.WatchStatus
import com.example.domain.model.WatchlistItem
import com.example.ui.components.AnimePosterArtwork
import com.example.ui.components.EditorialEmptyState
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.EditorialSurfaceCard
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.viewmodel.WatchlistFilterTab
import com.example.ui.viewmodel.WatchlistUiState
import java.util.Locale

@Composable
fun WatchlistScreen(
    uiState: WatchlistUiState,
    onSelectTab: (WatchlistFilterTab) -> Unit,
    onAnimeClick: (Int) -> Unit,
    onUpdateStatus: (Int, WatchStatus) -> Unit,
    onToggleFavourite: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onBrowseCatalog: () -> Unit,
    onRequestCover: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val connectivity = LocalArtworkConnectivity.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = stringResource(R.string.watchlist_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "${uiState.allItems.size} SAVED",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.testTag("watchlist_tabs_row")
            ) {
                items(WatchlistFilterTab.entries) { tab ->
                    val count = uiState.tabCounts[tab] ?: 0
                    EditorialSelectableTag(
                        label = "${tab.label} ($count)",
                        selected = uiState.selectedTab == tab,
                        onClick = { onSelectTab(tab) },
                        modifier = Modifier.testTag("watchlist_tab_${tab.name.lowercase()}")
                    )
                }
            }
        }

        HairlineDivider()

        if (uiState.filteredItems.isEmpty()) {
            EditorialEmptyState(
                icon = Icons.Outlined.BookmarkBorder,
                title = stringResource(R.string.watchlist_empty_title),
                subtitle = stringResource(R.string.watchlist_empty_subtitle),
                actionLabel = "Browse Catalog",
                onActionClick = onBrowseCatalog,
                modifier = Modifier.testTag("watchlist_empty_state")
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(uiState.filteredItems, key = { it.anime.animeId }) { item ->
                    if (item.anime.coverUrl.isNullOrBlank()) {
                        LaunchedEffect(item.anime.animeId, connectivity.reconnectEpoch) {
                            onRequestCover(item.anime.animeId)
                        }
                    }
                    WatchlistRowCard(
                        item = item,
                        onOpenDetails = { onAnimeClick(item.anime.animeId) },
                        onUpdateStatus = { status -> onUpdateStatus(item.anime.animeId, status) },
                        onToggleFavourite = { onToggleFavourite(item.anime.animeId) },
                        onRemove = { onRemove(item.anime.animeId) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchlistRowCard(
    item: WatchlistItem,
    onOpenDetails: () -> Unit,
    onUpdateStatus: (WatchStatus) -> Unit,
    onToggleFavourite: () -> Unit,
    onRemove: () -> Unit
) {
    EditorialSurfaceCard(
        onClick = onOpenDetails,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("watchlist_card_${item.anime.animeId}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                AnimePosterArtwork(
                    animeId = item.anime.animeId,
                    title = item.anime.displayTitle,
                    japaneseTitle = item.anime.japaneseTitle,
                    type = item.anime.type,
                    year = item.anime.year,
                    score = item.anime.score,
                    coverUrl = item.anime.coverUrl,
                    modifier = Modifier.width(72.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.anime.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildList {
                        item.anime.type?.let { add(it) }
                        item.anime.year?.let { add(it.toString()) }
                        item.anime.score?.takeIf { it > 0.0 }?.let { add(String.format(Locale.US, "Catalog %.2f", it)) }
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (item.status != WatchStatus.NONE) {
                            Text(
                                text = item.status.label.uppercase(Locale.ROOT),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        item.userRating?.let { rating ->
                            Text(
                                text = "YOUR RATING: $rating/10",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    IconButton(
                        onClick = onToggleFavourite,
                        modifier = Modifier.testTag("watchlist_fav_${item.anime.animeId}")
                    ) {
                        Icon(
                            imageVector = if (item.isFavourite) {
                                Icons.Filled.Favorite
                            } else {
                                Icons.Outlined.FavoriteBorder
                            },
                            contentDescription = "Toggle favourite",
                            tint = if (item.isFavourite) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag("watchlist_remove_${item.anime.animeId}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Remove from watchlist",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WatchStatus.trackedStatuses.forEach { status ->
                    EditorialSelectableTag(
                        label = status.label,
                        selected = item.status == status,
                        onClick = { onUpdateStatus(status) },
                        modifier = Modifier.testTag(
                            "watchlist_card_status_${item.anime.animeId}_${status.name.lowercase()}"
                        )
                    )
                }
            }
        }
    }
}
