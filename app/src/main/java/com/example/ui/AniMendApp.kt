package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.R
import com.example.di.AppContainer
import com.example.di.RepositoryViewModelFactory
import com.example.ui.components.ArtworkConnectivityState
import com.example.ui.components.HairlineDivider
import com.example.ui.components.LocalArtworkConnectivity
import com.example.ui.components.LocalArtworkFailureHandler
import com.example.ui.components.WhatsNewDialog
import com.example.ui.screens.AnimeDetailsScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.DiscoverScreen
import com.example.ui.screens.ExplicitContentPromptScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ImportProgressScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.WatchlistScreen
import com.example.ui.viewmodel.AppGateUiState
import com.example.ui.viewmodel.BackupRestoreViewModel
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MainGateViewModel
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.WatchlistViewModel
import kotlinx.coroutines.launch

object AniMendRoutes {
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val WATCHLIST = "watchlist"
    const val PROFILE = "profile"
    const val BACKUP_RESTORE = "backup_restore"
    const val DETAILS_PATTERN = "details/{animeId}"

    fun details(animeId: Int): String = "details/$animeId"
}

private enum class TopLevelDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    HOME(
        route = AniMendRoutes.HOME,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Filled.Home,
        unselectedIcon = Icons.Outlined.Home,
        testTag = "nav_home"
    ),
    DISCOVER(
        route = AniMendRoutes.DISCOVER,
        labelRes = R.string.nav_discover,
        selectedIcon = Icons.Filled.Explore,
        unselectedIcon = Icons.Outlined.Explore,
        testTag = "nav_discover"
    ),
    WATCHLIST(
        route = AniMendRoutes.WATCHLIST,
        labelRes = R.string.nav_watchlist,
        selectedIcon = Icons.Filled.Bookmarks,
        unselectedIcon = Icons.Outlined.Bookmarks,
        testTag = "nav_watchlist"
    ),
    PROFILE(
        route = AniMendRoutes.PROFILE,
        labelRes = R.string.nav_profile,
        selectedIcon = Icons.Filled.Person,
        unselectedIcon = Icons.Outlined.Person,
        testTag = "nav_profile"
    )
}

@Composable
fun AniMendApp(appContainer: AppContainer) {
    val gateViewModel: MainGateViewModel = viewModel(
        factory = RepositoryViewModelFactory {
            MainGateViewModel(
                repository = appContainer.repository,
                catalogUpdateScheduler = appContainer.catalogUpdateScheduler
            )
        }
    )
    val gateState by gateViewModel.uiState.collectAsStateWithLifecycle()

    when (val state = gateState) {
        AppGateUiState.Loading -> {
            ImportProgressScreen(
                importedCount = 0,
                totalEstimated = 28820,
                errorMessage = null,
                onRetry = {}
            )
        }

        is AppGateUiState.Importing -> {
            ImportProgressScreen(
                importedCount = state.importedCount,
                totalEstimated = state.totalEstimated,
                errorMessage = null,
                onRetry = {}
            )
        }

        is AppGateUiState.ImportError -> {
            ImportProgressScreen(
                importedCount = 0,
                totalEstimated = 28820,
                errorMessage = state.message,
                onRetry = gateViewModel::startImport
            )
        }

        is AppGateUiState.Onboarding -> {
            OnboardingScreen(
                availableGenres = state.availableGenres,
                availableThemes = state.availableThemes,
                selectedGenres = state.selectedGenres,
                selectedThemes = state.selectedThemes,
                onToggleGenre = gateViewModel::toggleGenre,
                onToggleTheme = gateViewModel::toggleTheme,
                onContinue = gateViewModel::completeOnboarding,
                onSkip = gateViewModel::skipOnboarding
            )
        }

        AppGateUiState.ExplicitContentPrompt -> {
            ExplicitContentPromptScreen(
                onSelectIncludeExplicit = gateViewModel::setIncludeExplicitContent
            )
        }

        AppGateUiState.Ready -> {
            MainScaffold(appContainer = appContainer)
        }
    }
}

@Composable
private fun MainScaffold(appContainer: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isTopLevel = currentDestination?.route in TopLevelDestination.entries.map { it.route }

    val homeViewModel: HomeViewModel = viewModel(
        factory = RepositoryViewModelFactory { HomeViewModel(appContainer.repository) }
    )
    val discoverViewModel: DiscoverViewModel = viewModel(
        factory = RepositoryViewModelFactory { DiscoverViewModel(appContainer.repository) }
    )
    val watchlistViewModel: WatchlistViewModel = viewModel(
        factory = RepositoryViewModelFactory { WatchlistViewModel(appContainer.repository) }
    )
    val profileViewModel: ProfileViewModel = viewModel(
        factory = RepositoryViewModelFactory {
            ProfileViewModel(
                repository = appContainer.repository,
                appUpdateCoordinator = appContainer.appUpdateCoordinator
            )
        }
    )

    val appUpdateState by appContainer.appUpdateCoordinator.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(appContainer) {
        appContainer.appUpdateCoordinator.initializeOnAppReady(triggerBackgroundCheck = true)
    }

    val navigateToTopLevel: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val isOnline by appContainer.connectivityMonitor.isOnline.collectAsStateWithLifecycle()
    var reconnectEpoch by remember { mutableIntStateOf(0) }
    var wasOnline by remember { mutableStateOf(isOnline) }
    val appScope = rememberCoroutineScope()

    LaunchedEffect(isOnline) {
        if (isOnline && !wasOnline) {
            reconnectEpoch++
        }
        wasOnline = isOnline
    }

    val artworkConnectivity = remember(isOnline, reconnectEpoch) {
        ArtworkConnectivityState(isOnline = isOnline, reconnectEpoch = reconnectEpoch)
    }

    val artworkFailureHandler: (Int, String, Boolean) -> Unit = remember(appContainer) {
        { animeId, failedUrl, isPermanent ->
            appScope.launch {
                appContainer.repository.reportCoverLoadFailed(
                    animeId = animeId,
                    failedUrl = failedUrl,
                    isPermanentHttpOrDecodeFailure = isPermanent
                )
            }
        }
    }

    CompositionLocalProvider(
        LocalArtworkConnectivity provides artworkConnectivity,
        LocalArtworkFailureHandler provides artworkFailureHandler
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail && isTopLevel) {
                    Column {
                        HairlineDivider()
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            TopLevelDestination.entries.forEach { dest ->
                                val selected = currentDestination?.hierarchy?.any {
                                    it.route == dest.route
                                } == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTopLevel(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = stringResource(dest.labelRes),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag(dest.testTag)
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                if (useRail && isTopLevel) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        TopLevelDestination.entries.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any {
                                it.route == dest.route
                            } == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.onBackground,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.outline)
                    )
                }

                NavHost(
                    navController = navController,
                    startDestination = AniMendRoutes.HOME,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(AniMendRoutes.HOME) {
                        val homeState by homeViewModel.uiState.collectAsStateWithLifecycle()
                        HomeScreen(
                            uiState = homeState,
                            onAnimeClick = { animeId ->
                                navController.navigate(AniMendRoutes.details(animeId))
                            },
                            onSelectGenre = homeViewModel::selectGenre,
                            onExploreDiscover = { genre, sortBy ->
                                discoverViewModel.applyPreset(genre = genre, sortBy = sortBy)
                                navigateToTopLevel(AniMendRoutes.DISCOVER)
                            },
                            onRequestCover = homeViewModel::requestCoverIfVisible,
                            onActivateSearch = homeViewModel::activateSearch,
                            onSearchQueryChange = homeViewModel::updateSearchQuery,
                            onClearSearchQuery = homeViewModel::clearSearchQuery,
                            onExitSearch = homeViewModel::exitSearch,
                            onLoadNextSearchPage = homeViewModel::loadNextSearchPage,
                            onRefreshCatalog = homeViewModel::refreshCatalog,
                            onDismissRefreshFeedback = homeViewModel::dismissRefreshFeedback
                        )
                    }

                    composable(AniMendRoutes.DISCOVER) {
                        val discoverState by discoverViewModel.uiState.collectAsStateWithLifecycle()
                        DiscoverScreen(
                            uiState = discoverState,
                            onQueryChange = discoverViewModel::updateQuery,
                            onToggleGenre = discoverViewModel::toggleGenre,
                            onToggleTheme = discoverViewModel::toggleTheme,
                            onToggleDemographic = discoverViewModel::toggleDemographic,
                            onSelectStudio = discoverViewModel::setStudio,
                            onSelectType = discoverViewModel::setType,
                            onSelectYear = discoverViewModel::setYear,
                            onSelectSort = discoverViewModel::setSortBy,
                            onClearFilters = discoverViewModel::clearAllFilters,
                            onResetEverything = discoverViewModel::resetEverything,
                            onLoadNextPage = discoverViewModel::loadNextPage,
                            onAnimeClick = { animeId ->
                                navController.navigate(AniMendRoutes.details(animeId))
                            },
                            onRequestCover = discoverViewModel::requestCoverIfVisible,
                            onRefreshCatalog = discoverViewModel::refreshCatalog,
                            onDismissRefreshFeedback = discoverViewModel::dismissRefreshFeedback
                        )
                    }

                    composable(AniMendRoutes.WATCHLIST) {
                        val watchlistState by watchlistViewModel.uiState.collectAsStateWithLifecycle()
                        WatchlistScreen(
                            uiState = watchlistState,
                            onSelectTab = watchlistViewModel::selectTab,
                            onAnimeClick = { animeId ->
                                navController.navigate(AniMendRoutes.details(animeId))
                            },
                            onUpdateStatus = watchlistViewModel::updateStatus,
                            onToggleFavourite = watchlistViewModel::toggleFavourite,
                            onRemove = watchlistViewModel::remove,
                            onBrowseCatalog = { navigateToTopLevel(AniMendRoutes.DISCOVER) },
                            onRequestCover = watchlistViewModel::requestCoverIfVisible
                        )
                    }

                    composable(AniMendRoutes.PROFILE) {
                        val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
                        ProfileScreen(
                            uiState = profileState,
                            onToggleExplicitContent = profileViewModel::setIncludeExplicitContent,
                            onToggleGenre = profileViewModel::toggleGenre,
                            onToggleTheme = profileViewModel::toggleTheme,
                            onAnimeClick = { animeId ->
                                navController.navigate(AniMendRoutes.details(animeId))
                            },
                            onOpenBackupRestore = {
                                navController.navigate(AniMendRoutes.BACKUP_RESTORE)
                            },
                            onRequestCover = profileViewModel::requestCoverIfVisible,
                            onCheckForUpdates = profileViewModel::checkForAppUpdates,
                            onDownloadUpdate = profileViewModel::downloadAppUpdate,
                            onInstallUpdate = profileViewModel::installReadyAppUpdate,
                            onCancelDownload = profileViewModel::cancelAppUpdateDownload,
                            onOpenInstallPermissionSettings = profileViewModel::openInstallPermissionSettings,
                            onOpenPatchNotes = profileViewModel::openPatchNotes
                        )
                    }

                    composable(AniMendRoutes.BACKUP_RESTORE) {
                        val backupViewModel: BackupRestoreViewModel = viewModel(
                            factory = RepositoryViewModelFactory {
                                BackupRestoreViewModel(appContainer.repository)
                            }
                        )
                        val backupState by backupViewModel.uiState.collectAsStateWithLifecycle()
                        BackupRestoreScreen(
                            uiState = backupState,
                            suggestedExportFileName = backupViewModel::suggestedExportFileName,
                            onExportToUri = backupViewModel::exportToUri,
                            onInspectBackupUri = backupViewModel::inspectBackupUri,
                            onSelectRestoreMode = backupViewModel::selectRestoreMode,
                            onConfirmRestore = backupViewModel::confirmRestore,
                            onClearStatus = backupViewModel::clearStatus,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(
                        route = AniMendRoutes.DETAILS_PATTERN,
                        arguments = listOf(navArgument("animeId") { type = NavType.IntType })
                    ) { entry ->
                        val animeId = entry.arguments?.getInt("animeId") ?: return@composable
                        val detailsViewModel: DetailsViewModel = viewModel(
                            key = "details_$animeId",
                            factory = RepositoryViewModelFactory {
                                DetailsViewModel(animeId, appContainer.repository)
                            }
                        )
                        val detailsState by detailsViewModel.uiState.collectAsStateWithLifecycle()
                        AnimeDetailsScreen(
                            uiState = detailsState,
                            onBack = { navController.popBackStack() },
                            onSetWatchStatus = detailsViewModel::setWatchStatus,
                            onToggleFavourite = detailsViewModel::toggleFavourite,
                            onSetUserRating = detailsViewModel::setUserRating,
                            onAnimeClick = { nextId ->
                                navController.navigate(AniMendRoutes.details(nextId))
                            },
                            onRequestCover = detailsViewModel::requestCoverIfVisible
                        )
                    }
                }
            }
        }
        val whatsNewNotes = appUpdateState.whatsNewNotes
        if (appUpdateState.showWhatsNewDialog && whatsNewNotes != null) {
            WhatsNewDialog(
                notes = whatsNewNotes,
                onDismiss = appContainer.appUpdateCoordinator::dismissWhatsNew
            )
        }
    }
    }
}
