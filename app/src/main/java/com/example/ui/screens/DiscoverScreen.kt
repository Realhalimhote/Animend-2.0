package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.SortOption
import com.example.ui.components.AnimePosterItem
import com.example.ui.components.EditorialEmptyState
import com.example.ui.components.EditorialOutlinedButton
import com.example.ui.components.EditorialPrimaryButton
import com.example.ui.components.EditorialSelectableTag
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.viewmodel.CatalogRefreshFeedback
import com.example.ui.viewmodel.CatalogRefreshStatusKind
import com.example.ui.viewmodel.DiscoverUiState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    uiState: DiscoverUiState,
    onQueryChange: (String) -> Unit,
    onToggleGenre: (String) -> Unit,
    onToggleTheme: (String) -> Unit,
    onToggleDemographic: (String) -> Unit,
    onSelectStudio: (String?) -> Unit,
    onSelectType: (String?) -> Unit,
    onSelectYear: (Int?) -> Unit,
    onSelectSort: (SortOption) -> Unit,
    onClearFilters: () -> Unit,
    onResetEverything: () -> Unit,
    onLoadNextPage: () -> Unit,
    onAnimeClick: (Int) -> Unit,
    onRequestCover: (Int) -> Unit,
    onRefreshCatalog: () -> Unit = {},
    onDismissRefreshFeedback: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showFilterSheet by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val pullRefreshState = rememberPullToRefreshState()
    val connectivity = LocalArtworkConnectivity.current

    val shouldLoadMore by remember(uiState.results.size, uiState.hasMore, uiState.isLoadingMore) {
        derivedStateOf {
            val layoutInfo = gridState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 8 && uiState.hasMore && !uiState.isLoadingMore
        }
    }

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            onLoadNextPage()
        }
    }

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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.discover_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                val filterCount = uiState.criteria.activeFilterCount
                Surface(
                    onClick = { showFilterSheet = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("discover_filters_button"),
                    shape = MaterialTheme.shapes.extraSmall,
                    color = if (filterCount > 0) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        1.dp,
                        if (filterCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = "Open filters",
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (filterCount > 0) {
                                "${stringResource(R.string.discover_filters)} ($filterCount)"
                            } else {
                                stringResource(R.string.discover_filters)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                }
            }

            // Minimal Search Box
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outline)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (uiState.criteria.query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.discover_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = uiState.criteria.query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("discover_search_input")
                    )
                }
                if (uiState.criteria.query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.testTag("discover_clear_query_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Clear search",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // Sort options & clear filters
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(SortOption.entries) { option ->
                    EditorialSelectableTag(
                        label = option.label,
                        selected = uiState.criteria.sortBy == option,
                        onClick = { onSelectSort(option) },
                        modifier = Modifier.testTag("discover_sort_${option.name.lowercase()}")
                    )
                }
                if (uiState.criteria.activeFilterCount > 0) {
                    item {
                        EditorialSelectableTag(
                            label = stringResource(R.string.discover_clear_filters),
                            selected = false,
                            onClick = onClearFilters,
                            modifier = Modifier.testTag("discover_clear_filters_chip")
                        )
                    }
                }
            }
        }

        HairlineDivider()

        uiState.refreshFeedback?.let { feedback ->
            CatalogRefreshFeedbackBanner(
                feedback = feedback,
                onDismiss = onDismissRefreshFeedback
            )
        }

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
                        .testTag("discover_pull_refresh_indicator")
                )
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("discover_pull_refresh_box")
        ) {
            if (uiState.isLoading && uiState.results.isEmpty()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.outline
                    )
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.discover_searching_catalog),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (uiState.results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    EditorialEmptyState(
                        icon = Icons.Outlined.Search,
                        title = stringResource(R.string.discover_empty_title),
                        subtitle = stringResource(R.string.discover_empty_subtitle),
                        actionLabel = stringResource(R.string.discover_reset_search_filters),
                        onActionClick = onResetEverything,
                        modifier = Modifier.testTag("discover_empty_state")
                    )
                }
            } else {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 112.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("discover_results_grid")
                ) {
                    itemsIndexed(
                        items = uiState.results,
                        key = { _, item -> item.animeId }
                    ) { _, anime ->
                        if (anime.coverUrl.isNullOrBlank()) {
                            LaunchedEffect(anime.animeId, connectivity.reconnectEpoch) {
                                onRequestCover(anime.animeId)
                            }
                        }
                        AnimePosterItem(
                            anime = anime,
                            onClick = { onAnimeClick(anime.animeId) },
                            width = null,
                            modifier = Modifier.testTag("discover_card_${anime.animeId}")
                        )
                    }
                    if (uiState.isLoadingMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp)
                                    .height(2.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }
        }
    }

    if (showFilterSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = sheetState,
            shape = MaterialTheme.shapes.extraSmall,
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Catalog Filters",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    EditorialOutlinedButton(
                        text = stringResource(R.string.discover_clear_filters),
                        onClick = onClearFilters,
                        modifier = Modifier.testTag("sheet_clear_filters_button")
                    )
                }
                HairlineDivider()
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    FilterFacetGroup(
                        title = "Type",
                        options = uiState.facets.types,
                        isSelected = { it == uiState.criteria.type },
                        onSelect = { selected ->
                            onSelectType(if (uiState.criteria.type == selected) null else selected)
                        }
                    )
                    FilterFacetGroup(
                        title = "Genres",
                        options = uiState.facets.genres,
                        isSelected = { it in uiState.criteria.genres },
                        onSelect = onToggleGenre
                    )
                    FilterFacetGroup(
                        title = "Themes",
                        options = uiState.facets.themes,
                        isSelected = { it in uiState.criteria.themes },
                        onSelect = onToggleTheme
                    )
                    FilterFacetGroup(
                        title = "Demographics",
                        options = uiState.facets.demographics,
                        isSelected = { it in uiState.criteria.demographics },
                        onSelect = onToggleDemographic
                    )
                    FilterFacetGroup(
                        title = "Studios",
                        options = uiState.facets.studios,
                        isSelected = { it == uiState.criteria.studio },
                        onSelect = { selected ->
                            onSelectStudio(if (uiState.criteria.studio == selected) null else selected)
                        }
                    )
                    if (uiState.facets.years.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Release Year",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(uiState.facets.years, key = { it }) { year ->
                                    EditorialSelectableTag(
                                        label = year.toString(),
                                        selected = uiState.criteria.year == year,
                                        onClick = {
                                            onSelectYear(if (uiState.criteria.year == year) null else year)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                HairlineDivider()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    EditorialPrimaryButton(
                        text = "Apply (${uiState.results.size} shown)",
                        onClick = { showFilterSheet = false },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sheet_apply_filters_button")
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterFacetGroup(
    title: String,
    options: List<String>,
    isSelected: (String) -> Boolean,
    onSelect: (String) -> Unit
) {
    if (options.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                EditorialSelectableTag(
                    label = option,
                    selected = isSelected(option),
                    onClick = { onSelect(option) }
                )
            }
        }
    }
}

@Composable
private fun CatalogRefreshFeedbackBanner(
    feedback: CatalogRefreshFeedback,
    onDismiss: () -> Unit
) {
    val (containerColor, borderColor, contentColor) = when (feedback.kind) {
        CatalogRefreshStatusKind.UPDATED -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onBackground
        )
        CatalogRefreshStatusKind.ALREADY_CURRENT -> Triple(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        CatalogRefreshStatusKind.ERROR -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.onErrorContainer
        )
    }
    Surface(
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        shape = MaterialTheme.shapes.extraSmall,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("discover_refresh_feedback_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = feedback.message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
                    .testTag("discover_refresh_feedback_text")
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("discover_refresh_feedback_dismiss")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.discover_refresh_dismiss_cd),
                    tint = contentColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
