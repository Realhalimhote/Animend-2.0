package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.domain.model.AnimeSummary
import com.example.domain.model.SortOption
import com.example.ui.components.AnimePosterArtwork
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.CatalogRefreshFloatingBannerOverlay
import com.example.ui.components.EditorialEmptyState
import com.example.ui.components.EditorialOutlinedButton
import com.example.ui.components.EditorialSectionHeader
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.components.MetadataPill
import com.example.ui.viewmodel.HomeUiState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    uiState: HomeUiState,
    onAnimeClick: (Int) -> Unit,
    onSelectGenre: (String) -> Unit,
    onExploreDiscover: (genre: String?, sortBy: SortOption?) -> Unit,
    onRequestCover: (Int) -> Unit,
    onSearchClick: () -> Unit = {},
    onActivateSearch: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onClearSearchQuery: () -> Unit = {},
    onExitSearch: () -> Unit = {},
    onLoadNextSearchPage: () -> Unit = {},
    onRefreshCatalog: () -> Unit = {},
    onDismissRefreshFeedback: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val connectivity = LocalArtworkConnectivity.current
    val leadAnime = uiState.featured
    val listState = rememberLazyListState()
    val pullRefreshState = rememberPullToRefreshState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    BackHandler(enabled = uiState.isSearchActive) {
        keyboardController?.hide()
        onExitSearch()
    }

    LaunchedEffect(uiState.isSearchActive) {
        if (uiState.isSearchActive) {
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    val showingSearchResults = uiState.isSearchActive && uiState.searchQuery.isNotBlank()

    val shouldLoadMoreSearch by remember(
        showingSearchResults,
        uiState.searchResults.size,
        uiState.hasMoreSearchResults,
        uiState.isLoadingMoreSearch
    ) {
        derivedStateOf {
            if (!showingSearchResults) return@derivedStateOf false
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 3 && uiState.hasMoreSearchResults && !uiState.isLoadingMoreSearch
        }
    }

    LaunchedEffect(shouldLoadMoreSearch) {
        if (shouldLoadMoreSearch) {
            onLoadNextSearchPage()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshing,
            onRefresh = onRefreshCatalog,
            state = pullRefreshState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = uiState.isRefreshing,
                    containerColor = MaterialTheme.colorScheme.surface,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .testTag("home_pull_refresh_indicator")
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("home_pull_refresh_box")
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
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

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .border(
                                    1.dp,
                                    if (uiState.isSearchActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    }
                                )
                                .clickable(enabled = !uiState.isSearchActive) {
                                    onSearchClick()
                                    onActivateSearch()
                                }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("home_search_entry"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (uiState.isSearchActive) {
                                IconButton(
                                    onClick = {
                                        keyboardController?.hide()
                                        onExitSearch()
                                    },
                                    modifier = Modifier.testTag("home_search_exit")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = stringResource(R.string.home_search_exit_cd),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = stringResource(R.string.home_search_cd),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(start = 4.dp, end = 6.dp)
                                        .size(20.dp)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 6.dp, vertical = 10.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (uiState.searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.home_search_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = uiState.searchQuery,
                                    onValueChange = onSearchQueryChange,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onBackground
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(
                                        onSearch = { keyboardController?.hide() }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(focusRequester)
                                        .onFocusChanged { focusState ->
                                            if (focusState.isFocused && !uiState.isSearchActive) {
                                                onActivateSearch()
                                            }
                                        }
                                        .testTag("home_search_input")
                                )
                            }

                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = onClearSearchQuery,
                                    modifier = Modifier.testTag("home_search_clear")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.home_search_clear_cd),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (showingSearchResults) {
                    item(key = "home_search_header") {
                        HairlineDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                                .testTag("home_search_results"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (uiState.isSearching) {
                                    stringResource(R.string.discover_searching_catalog)
                                } else {
                                    "SEARCH RESULTS (${uiState.searchResults.size}${if (uiState.hasMoreSearchResults) "+" else ""})"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = stringResource(R.string.home_search_close),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable {
                                        keyboardController?.hide()
                                        onExitSearch()
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp)
                                    .testTag("home_search_close_action")
                            )
                        }
                        if (uiState.isSearching) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outline
                            )
                        }
                    }

                    if (!uiState.isSearching && uiState.searchResults.isEmpty()) {
                        item(key = "home_search_empty") {
                            EditorialEmptyState(
                                icon = Icons.Outlined.Search,
                                title = stringResource(R.string.discover_empty_title),
                                subtitle = stringResource(R.string.home_search_empty_subtitle),
                                actionLabel = stringResource(R.string.home_search_clear_action),
                                onActionClick = onClearSearchQuery,
                                modifier = Modifier.testTag("home_search_empty_state")
                            )
                        }
                    } else {
                        val searchRows = uiState.searchResults.chunked(2)
                        items(searchRows.size, key = { idx ->
                            val first = searchRows[idx].first().animeId
                            "search_row_${idx}_$first"
                        }) { rowIndex ->
                            val pair = searchRows[rowIndex]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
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
                                            .testTag("home_search_card_${anime.animeId}")
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                        if (uiState.isLoadingMoreSearch) {
                            item(key = "home_search_loading_more") {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 12.dp)
                                        .height(2.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                } else {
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
                                            leadAnime.score?.takeIf { it > 0.0 }?.let { add(String.format(Locale.US, "★ %.2f", it)) }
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
                                kicker = "POPULARITY",
                                title = stringResource(R.string.section_top_rated),
                                items = uiState.topRated,
                                actionLabel = "See all",
                                onActionClick = { onExploreDiscover(null, SortOption.POPULARITY) },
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

                    if (uiState.genreSpotlightAnime.isNotEmpty()) {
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
                                onActionClick = { onExploreDiscover(null, SortOption.POPULARITY) },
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
        }

        CatalogRefreshFloatingBannerOverlay(
            feedback = uiState.refreshFeedback,
            onDismiss = onDismissRefreshFeedback,
            testTagPrefix = "home_refresh",
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(10f)
                .testTag("home_refresh_feedback_overlay")
        )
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
