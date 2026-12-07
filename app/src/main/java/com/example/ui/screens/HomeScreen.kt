package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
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
import com.example.domain.model.AnimeSummary
import com.example.domain.model.SortOption
import com.example.ui.components.AnimePosterArtwork
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.EditorialOutlinedButton
import com.example.ui.components.EditorialSectionHeader
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.EditorialSurfaceCard
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.components.MetadataPill
import com.example.ui.viewmodel.HomeUiState
import java.util.Locale

@Composable
fun HomeScreen(
    uiState: HomeUiState,
    onAnimeClick: (Int) -> Unit,
    onSearchClick: () -> Unit,
    onSelectGenre: (String) -> Unit,
    onExploreDiscover: (genre: String?, sortBy: SortOption?) -> Unit,
    onRequestCover: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val connectivity = LocalArtworkConnectivity.current
    val leadAnime = uiState.featured

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item(key = "masthead") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp)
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
                        text = stringResource(R.string.home_kicker),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(16.dp))
                EditorialSurfaceCard(
                    onClick = onSearchClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_search_entry")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = "Search catalog",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.home_search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (leadAnime != null) {
            item(key = "editorial_lead") {
                if (leadAnime.coverUrl.isNullOrBlank()) {
                    LaunchedEffect(leadAnime.animeId, connectivity.reconnectEpoch) {
                        onRequestCover(leadAnime.animeId)
                    }
                }
                HairlineDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 20.dp)
                        .testTag("home_featured_section")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        AnimePosterArtwork(
                            animeId = leadAnime.animeId,
                            title = leadAnime.displayTitle,
                            japaneseTitle = leadAnime.japaneseTitle,
                            type = leadAnime.type,
                            year = leadAnime.year,
                            score = leadAnime.score,
                            coverUrl = leadAnime.coverUrl,
                            modifier = Modifier.width(124.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (uiState.hasTasteSignals) "SELECTED FOR YOU" else "CURATED FEATURE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = leadAnime.displayTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!leadAnime.japaneseTitle.isNullOrBlank()) {
                                Text(
                                    text = leadAnime.japaneseTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val metrics = buildList {
                                leadAnime.type?.let { add(it) }
                                leadAnime.year?.let { add(it.toString()) }
                                leadAnime.score?.let { add(String.format(Locale.US, "★ %.2f", it)) }
                            }.joinToString(" · ")
                            if (metrics.isNotEmpty()) {
                                Text(
                                    text = metrics,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (leadAnime.genres.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    leadAnime.genres.take(2).forEach { genre ->
                                        MetadataPill(label = genre)
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            EditorialOutlinedButton(
                                text = "Read Dossier",
                                onClick = { onAnimeClick(leadAnime.animeId) },
                                accentBorder = true,
                                modifier = Modifier.testTag("home_featured_button")
                            )
                        }
                    }
                }
                HairlineDivider()
            }
        }

        if (uiState.recommended.isNotEmpty()) {
            item(key = "recommended_section") {
                PosterRailSection(
                    kicker = if (uiState.hasTasteSignals) "PERSONALIZED" else "CURATED",
                    title = stringResource(R.string.section_recommended),
                    items = uiState.recommended,
                    actionLabel = "Discover",
                    onActionClick = { onExploreDiscover(null, null) },
                    onAnimeClick = onAnimeClick,
                    onRequestCover = onRequestCover,
                    showMatchReason = uiState.hasTasteSignals,
                    modifier = Modifier.testTag("home_recommended_section")
                )
            }
        }

        if (uiState.popular.isNotEmpty()) {
            item(key = "popular_section") {
                PosterRailSection(
                    kicker = "CATALOG LEADERS",
                    title = stringResource(R.string.section_popular),
                    items = uiState.popular,
                    actionLabel = "See all",
                    onActionClick = { onExploreDiscover(null, SortOption.POPULARITY) },
                    onAnimeClick = onAnimeClick,
                    onRequestCover = onRequestCover
                )
            }
        }

        if (uiState.topRated.isNotEmpty()) {
            item(key = "top_rated_section") {
                PosterRailSection(
                    kicker = "ARCHIVE SCORE",
                    title = stringResource(R.string.section_top_rated),
                    items = uiState.topRated,
                    actionLabel = "See all",
                    onActionClick = { onExploreDiscover(null, SortOption.RATING) },
                    onAnimeClick = onAnimeClick,
                    onRequestCover = onRequestCover
                )
            }
        }

        if (uiState.recent.isNotEmpty()) {
            item(key = "recent_section") {
                PosterRailSection(
                    kicker = "CHRONOLOGY",
                    title = stringResource(R.string.section_recent),
                    items = uiState.recent,
                    actionLabel = null,
                    onActionClick = null,
                    onAnimeClick = onAnimeClick,
                    onRequestCover = onRequestCover
                )
            }
        }

        item(key = "genre_spotlight_section") {
            Spacer(modifier = Modifier.height(24.dp))
            EditorialSectionHeader(
                kicker = "BY GENRE",
                title = stringResource(R.string.section_genre_spotlight),
                actionLabel = "Browse ${uiState.selectedGenre}",
                onActionClick = { onExploreDiscover(uiState.selectedGenre, SortOption.POPULARITY) },
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(uiState.spotlightGenres, key = { it }) { genre ->
                    EditorialSelectableTag(
                        label = genre,
                        selected = genre == uiState.selectedGenre,
                        onClick = { onSelectGenre(genre) },
                        modifier = Modifier.testTag("home_genre_chip_$genre")
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(uiState.genreSpotlightAnime, key = { "genre_${it.animeId}" }) { anime ->
                    if (anime.coverUrl.isNullOrBlank()) {
                        LaunchedEffect(anime.animeId, connectivity.reconnectEpoch) {
                            onRequestCover(anime.animeId)
                        }
                    }
                    AnimePosterItem(
                        anime = anime,
                        onClick = { onAnimeClick(anime.animeId) },
                        modifier = Modifier.testTag("anime_card_${anime.animeId}")
                    )
                }
            }
        }

        if (uiState.continueExploring.isNotEmpty()) {
            item(key = "continue_exploring_header") {
                Spacer(modifier = Modifier.height(28.dp))
                HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
                Spacer(modifier = Modifier.height(20.dp))
                EditorialSectionHeader(
                    kicker = "DEEP CATALOG",
                    title = stringResource(R.string.section_continue),
                    actionLabel = "Open Index",
                    onActionClick = { onExploreDiscover(null, SortOption.RANKING) },
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(14.dp))
            }

            val rows = uiState.continueExploring.take(8).chunked(2)
            items(rows.size, key = { "explore_row_$it" }) { rowIndex ->
                val pair = rows[rowIndex]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    pair.forEach { anime ->
                        if (anime.coverUrl.isNullOrBlank()) {
                            LaunchedEffect(anime.animeId, connectivity.reconnectEpoch) {
                                onRequestCover(anime.animeId)
                            }
                        }
                        AnimePosterItem(
                            anime = anime,
                            onClick = { onAnimeClick(anime.animeId) },
                            width = null,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("anime_card_${anime.animeId}")
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterRailSection(
    kicker: String,
    title: String,
    items: List<AnimeSummary>,
    actionLabel: String?,
    onActionClick: (() -> Unit)?,
    onAnimeClick: (Int) -> Unit,
    onRequestCover: (Int) -> Unit,
    showMatchReason: Boolean = false,
    modifier: Modifier = Modifier
) {
    val connectivity = LocalArtworkConnectivity.current
    Column(modifier = modifier.fillMaxWidth()) {
        Spacer(modifier = Modifier.height(24.dp))
        EditorialSectionHeader(
            kicker = kicker,
            title = title,
            actionLabel = actionLabel,
            onActionClick = onActionClick,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(items, key = { "${title}_${it.animeId}" }) { anime ->
                if (anime.coverUrl.isNullOrBlank()) {
                    LaunchedEffect(anime.animeId, connectivity.reconnectEpoch) {
                        onRequestCover(anime.animeId)
                    }
                }
                AnimePosterItem(
                    anime = anime,
                    onClick = { onAnimeClick(anime.animeId) },
                    showMatchReason = showMatchReason,
                    modifier = Modifier.testTag("anime_card_${anime.animeId}")
                )
            }
        }
    }
}
