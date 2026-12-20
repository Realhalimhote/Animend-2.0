package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.AnimeDetail
import com.example.domain.model.SynopsisClassifier
import com.example.domain.model.WatchStatus
import com.example.ui.components.AnimePosterArtwork
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.EditorialSectionHeader
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.HairlineDivider
import com.example.ui.components.MetadataPill
import com.example.ui.components.titleCardPaletteForGenre
import com.example.ui.viewmodel.DetailsUiState
import java.util.Locale

@Composable
fun AnimeDetailsScreen(
    uiState: DetailsUiState,
    onBack: () -> Unit,
    onSetWatchStatus: (WatchStatus) -> Unit,
    onToggleFavourite: () -> Unit,
    onSetUserRating: (Int?) -> Unit,
    onAnimeClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Minimal editorial top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("details_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Navigate back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }

            Text(
                text = uiState.anime?.let { "CATALOG NO. ${it.animeId}" } ?: "DOSSIER",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            IconButton(
                onClick = onToggleFavourite,
                enabled = uiState.anime != null,
                modifier = Modifier.testTag("details_favourite_button")
            ) {
                val isFav = uiState.anime?.isFavourite == true
                Icon(
                    imageVector = if (isFav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = if (isFav) "Remove from favourites" else "Add to favourites",
                    tint = if (isFav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HairlineDivider()

        val anime = uiState.anime
        if (anime == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .width(160.dp)
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWide = maxWidth >= 720.dp
                if (isWide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .width(320.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            PosterAndLibraryActions(
                                anime = anime,
                                onSetWatchStatus = onSetWatchStatus,
                                onToggleFavourite = onToggleFavourite,
                                onSetUserRating = onSetUserRating
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.outline)
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            DetailsBodyContent(
                                anime = anime,
                                uiState = uiState,
                                onAnimeClick = onAnimeClick
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        DetailsCompactHeader(anime = anime)
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            WatchlistControlSection(
                                anime = anime,
                                onSetWatchStatus = onSetWatchStatus,
                                onToggleFavourite = onToggleFavourite,
                                onSetUserRating = onSetUserRating
                            )
                        }
                        DetailsBodyContent(
                            anime = anime,
                            uiState = uiState,
                            onAnimeClick = onAnimeClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsCompactHeader(anime: AnimeDetail) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            AnimePosterArtwork(
                title = anime.displayTitle,
                type = anime.type,
                year = anime.year,
                primaryGenre = anime.genres.firstOrNull(),
                modifier = Modifier.width(132.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                anime.type?.let { typeLabel ->
                    Text(
                        text = listOfNotNull(typeLabel, anime.year?.toString(), anime.season).joinToString(" · ")
                            .uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = anime.displayTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                anime.alternativeTitles.forEach { alt ->
                    Text(
                        text = alt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        MetricsStrip(anime = anime)
    }
    HairlineDivider()
}

@Composable
private fun PosterAndLibraryActions(
    anime: AnimeDetail,
    onSetWatchStatus: (WatchStatus) -> Unit,
    onToggleFavourite: () -> Unit,
    onSetUserRating: (Int?) -> Unit
) {
    AnimePosterArtwork(
        title = anime.displayTitle,
        type = anime.type,
        year = anime.year,
        primaryGenre = anime.genres.firstOrNull(),
        modifier = Modifier.fillMaxWidth()
    )
    MetricsStrip(anime = anime)
    WatchlistControlSection(
        anime = anime,
        onSetWatchStatus = onSetWatchStatus,
        onToggleFavourite = onToggleFavourite,
        onSetUserRating = onSetUserRating
    )
}

@Composable
private fun MetricsStrip(anime: AnimeDetail) {
    val metrics = buildList {
        anime.score?.takeIf { it > 0.0 }?.let { add("SCORE" to String.format(Locale.US, "%.2f", it)) }
        anime.rank?.takeIf { it > 0 }?.let { add("RANK" to "#$it") }
        anime.popularity?.takeIf { it > 0 }?.let { add("POPULARITY" to "#$it") }
        anime.episodes?.takeIf { it > 0 }?.let { add("EPISODES" to it.toString()) }
    }
    if (metrics.isEmpty()) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(vertical = 10.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        metrics.forEach { (label, value) ->
            Column(horizontalAlignment = Alignment.Start) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WatchlistControlSection(
    anime: AnimeDetail,
    onSetWatchStatus: (WatchStatus) -> Unit,
    onToggleFavourite: () -> Unit,
    onSetUserRating: (Int?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LIBRARY STATUS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                onClick = onToggleFavourite,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("details_favourite_pill"),
                shape = MaterialTheme.shapes.extraSmall,
                color = if (anime.isFavourite) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
                border = BorderStroke(
                    1.dp,
                    if (anime.isFavourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (anime.isFavourite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        tint = if (anime.isFavourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (anime.isFavourite) {
                            stringResource(R.string.details_favourited)
                        } else {
                            stringResource(R.string.details_add_favourite)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WatchStatus.trackedStatuses.forEach { status ->
                val selected = anime.watchStatus == status
                EditorialSelectableTag(
                    label = status.label,
                    selected = selected,
                    onClick = {
                        onSetWatchStatus(if (selected) WatchStatus.NONE else status)
                    },
                    modifier = Modifier.testTag("details_status_${status.name.lowercase()}")
                )
            }
            if (anime.watchStatus != WatchStatus.NONE) {
                Surface(
                    onClick = { onSetWatchStatus(WatchStatus.NONE) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("details_status_remove"),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (anime.watchStatus == WatchStatus.NONE) {
                                Icons.Outlined.BookmarkBorder
                            } else {
                                Icons.Filled.Bookmark
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Remove",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Personal 1-10 Rating selector
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.details_your_rating).uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = anime.userRating?.let { "$it / 10" } ?: "Unrated",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (anime.userRating != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items((1..10).toList()) { scoreValue ->
                    val selected = anime.userRating == scoreValue
                    EditorialSelectableTag(
                        label = scoreValue.toString(),
                        selected = selected,
                        onClick = {
                            onSetUserRating(if (selected) null else scoreValue)
                        },
                        modifier = Modifier.testTag("details_rate_$scoreValue")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsBodyContent(
    anime: AnimeDetail,
    uiState: DetailsUiState,
    onAnimeClick: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        val hasEditorialSynopsis = !anime.synopsis.isNullOrBlank() &&
            !SynopsisClassifier.isGeneratedSynopsis(anime.synopsis)
        if (hasEditorialSynopsis) {
            HairlineDivider()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.details_synopsis),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = anime.synopsis.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.9f)
                )
            }
        } else {
            CompactFactsSummarySection(anime = anime)
        }

        if (anime.genres.isNotEmpty() || anime.themes.isNotEmpty() || anime.demographics.isNotEmpty()) {
            HairlineDivider()
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (anime.genres.isNotEmpty()) {
                    TagSection(label = "GENRES", tags = anime.genres, highlight = true)
                }
                if (anime.themes.isNotEmpty()) {
                    TagSection(label = "THEMES", tags = anime.themes, highlight = false)
                }
                if (anime.demographics.isNotEmpty()) {
                    TagSection(label = "DEMOGRAPHICS", tags = anime.demographics, highlight = false)
                }
            }
        }

        val infoRows = buildList {
            if (anime.studios.isNotEmpty()) add("Studio" to anime.studios.joinToString(", "))
            anime.type?.let { add("Format" to it) }
            anime.episodes?.let { add("Episodes" to it.toString()) }
            anime.status?.let { add("Status" to it) }
            anime.duration?.let { add("Duration" to it) }
            val release = listOfNotNull(anime.season, anime.year?.toString()).joinToString(" ")
            if (release.isNotBlank()) add("Release" to release)
            anime.source?.let { add("Source" to it) }
            anime.rating?.let { add("Classification" to it) }
            anime.scoredBy?.takeIf { it > 0 }?.let { add("Scored By" to String.format(Locale.US, "%,d", it)) }
        }

        if (infoRows.isNotEmpty()) {
            HairlineDivider()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.details_information),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                infoRows.forEach { (key, value) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = key,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(120.dp)
                        )
                        Text(
                            text = value,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    if (uiState.similarAnime.isNotEmpty()) {
        HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EditorialSectionHeader(
                kicker = "CONTENT MATCH",
                title = stringResource(R.string.details_similar),
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(uiState.similarAnime, key = { "sim_${it.animeId}" }) { rec ->
                    AnimePosterItem(
                        anime = rec,
                        onClick = { onAnimeClick(rec.animeId) },
                        showMatchReason = true,
                        modifier = Modifier.testTag("similar_anime_card_${rec.animeId}")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagSection(
    label: String,
    tags: List<String>,
    highlight: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            tags.forEach { tag ->
                MetadataPill(label = tag, highlighted = highlight)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactFactsSummarySection(anime: AnimeDetail) {
    val facts = buildList {
        anime.type?.takeIf { it.isNotBlank() }?.let { add("Format" to it) }
        val release = listOfNotNull(anime.season, anime.year?.toString()).joinToString(" ")
        if (release.isNotBlank()) add("Release" to release)
        anime.episodes?.takeIf { it > 0 }?.let { count ->
            add("Episodes" to if (count == 1) "1 ep" else "$count eps")
        }
        anime.duration?.takeIf { it.isNotBlank() }?.let { add("Duration" to it) }
        anime.status?.takeIf { it.isNotBlank() }?.let { add("Status" to it) }
        anime.studios.firstOrNull()?.takeIf { it.isNotBlank() }?.let { add("Studio" to it) }
        anime.genres.firstOrNull()?.takeIf { it.isNotBlank() }?.let { add("Genre" to it) }
    }
    if (facts.isEmpty()) return

    val palette = titleCardPaletteForGenre(anime.genres.firstOrNull())

    HairlineDivider()
    Column(
        modifier = Modifier.testTag("details_facts_summary"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.details_facts_summary),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(palette.accentColor)
                )
                FlowRow(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    facts.forEach { (label, value) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = label.uppercase(Locale.ROOT),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = value,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            }
        }
    }
}

