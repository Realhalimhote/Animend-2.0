package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AniMendDatabase
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.WatchlistEntryEntity
import com.example.data.preferences.UserPreferencesManager
import com.example.data.remote.MutableConnectivityMonitor
import com.example.data.repository.AnimeRepository
import com.example.data.repository.ImportStatus
import com.example.domain.model.FilterCriteria
import com.example.domain.model.ProfileStats
import com.example.domain.model.WatchStatus
import com.example.ui.screens.ExplicitContentPromptScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.theme.AniMendTheme
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import com.example.ui.viewmodel.AppGateUiState
import com.example.ui.viewmodel.DetailsViewModel
import com.example.ui.viewmodel.DiscoverViewModel
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MainGateViewModel
import com.example.ui.viewmodel.ProfileUiState
import com.example.ui.viewmodel.ProfileViewModel
import com.example.ui.viewmodel.WatchlistViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExplicitContentPreferenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private val openDatabases = mutableListOf<AniMendDatabase>()
    private val viewModelStore = ViewModelStore()


    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(50)
        openDatabases.forEach { it.close() }
        openDatabases.clear()
    }

    private inline fun <reified T : ViewModel> managedViewModel(
        key: String,
        crossinline creator: () -> T
    ): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    private fun createInMemoryDb(): AniMendDatabase {
        return Room.inMemoryDatabaseBuilder(context, AniMendDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { openDatabases.add(it) }
    }

    private fun createRepository(
        db: AniMendDatabase,
        prefsFile: File
    ): Pair<AnimeRepository, UserPreferencesManager> {
        val prefs = UserPreferencesManager(
            PreferenceDataStoreFactory.create(produceFile = { prefsFile })
        )
        val repo = AnimeRepository(
            context = context,
            database = db,
            preferencesManager = prefs,
            connectivityMonitor = MutableConnectivityMonitor(false)
        )
        return repo to prefs
    }

    private suspend fun <T> awaitUiState(
        stateFlow: StateFlow<T>,
        timeoutMs: Long = 10_000L,
        predicate: (T) -> Boolean
    ): T {
        val collectorJob = CoroutineScope(Dispatchers.Default).launch {
            stateFlow.collect { }
        }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                val current = stateFlow.value
                if (predicate(current)) return current
                delay(20)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            val finalVal = stateFlow.value
            if (predicate(finalVal)) return finalVal
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for StateFlow; last value = $finalVal")
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun nullablePreference_distinguishesUnansweredFromNoAndYes_andPersistsAcrossReopen() = runBlocking {
        val prefsFile = tempFolder.newFile("nullable_explicit.preferences_pb")
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager1 = UserPreferencesManager(
            PreferenceDataStoreFactory.create(scope = scope1, produceFile = { prefsFile })
        )

        // Fresh state is strictly null (unanswered), distinct from false
        val initial = manager1.getSnapshot()
        assertNull(initial.includeExplicitContent)
        assertFalse(initial.onboardingCompleted)

        // Answering No stores explicit false (distinct from null)
        manager1.setIncludeExplicitContent(false)
        assertEquals(false, manager1.getSnapshot().includeExplicitContent)

        // Answering Yes updates to true and persists across reopen
        manager1.setIncludeExplicitContent(true)
        assertEquals(true, manager1.getSnapshot().includeExplicitContent)

        // Close first DataStore instance before reopening the same file
        scope1.cancel()
        delay(100)

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager2 = UserPreferencesManager(
                PreferenceDataStoreFactory.create(scope = scope2, produceFile = { prefsFile })
            )
            assertEquals(true, manager2.getSnapshot().includeExplicitContent)
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun freshInstall_neverPromptsDuringImport_promptsOnceAfterOnboarding_andNeverRepeats() = runBlocking {
        val db = createInMemoryDb()
        val prefsFile = tempFolder.newFile("fresh_install.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)

        val gateVm = managedViewModel("fresh_1") { MainGateViewModel(repo) }

        // Wait until the real bundled catalog finishes importing (>= 5,000) and genre onboarding appears.
        val onboardingState = awaitUiState(gateVm.uiState, timeoutMs = 45_000L) {
            it is AppGateUiState.Onboarding
        } as AppGateUiState.Onboarding

        // Must NOT have jumped to ExplicitContentPrompt before genre onboarding
        assertEquals(ImportStatus.Ready, repo.importStatus.value)
        assertFalse("Explicit Hentai genre must not appear in onboarding facets", "Hentai" in onboardingState.availableGenres)
        assertFalse("Explicit Erotica genre must not appear in onboarding facets", "Erotica" in onboardingState.availableGenres)
        assertTrue(db.animeDao().getAnimeCount() >= 5000)

        // Complete genre/theme onboarding -> explicit-content prompt appears immediately
        gateVm.toggleGenre("Action")
        gateVm.completeOnboarding()
        val promptState = awaitUiState(gateVm.uiState) { it is AppGateUiState.ExplicitContentPrompt }
        assertEquals(AppGateUiState.ExplicitContentPrompt, promptState)

        // User answers No -> stored as false and gate transitions to Ready
        gateVm.setIncludeExplicitContent(false)
        val readyState = awaitUiState(gateVm.uiState) { it == AppGateUiState.Ready }
        assertEquals(AppGateUiState.Ready, readyState)
        assertEquals(false, prefs.getSnapshot().includeExplicitContent)

        // Subsequent MainGateViewModel launch goes straight to Ready without re-asking
        val secondGateVm = managedViewModel("fresh_2") { MainGateViewModel(repo) }
        val secondReady = awaitUiState(secondGateVm.uiState) { it == AppGateUiState.Ready }
        assertEquals(AppGateUiState.Ready, secondReady)
    }

    @Test
    fun existingUpgradeUser_promptsOnceAfterDbLoads_withoutWipingWatchlistOrCachedCovers() = runBlocking {
        val db = createInMemoryDb()
        // Seed 5,005 catalog rows + user watchlist + cached coverUrl simulating an existing install
        val seededCatalog = buildCatalogBatch(5_005)
        seededCatalog.chunked(2000).forEach { chunk ->
            db.animeDao().insertBatchRaw(chunk)
        }
        db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(
                animeId = 1,
                status = WatchStatus.WATCHED.name,
                isFavourite = true,
                userRating = 10,
                updatedAt = 1_764_880_000_000L
            )
        )

        val prefsFile = tempFolder.newFile("upgrade_user.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Action", "Drama"), setOf("Space"))
        assertNull(prefs.getSnapshot().includeExplicitContent)

        // Gate loads existing DB cleanly (no re-import) and prompts once for explicit preference
        val gateVm = managedViewModel("upgrade_1") { MainGateViewModel(repo) }
        val promptState = awaitUiState(gateVm.uiState) { it is AppGateUiState.ExplicitContentPrompt }
        assertEquals(AppGateUiState.ExplicitContentPrompt, promptState)
        assertEquals(ImportStatus.Ready, repo.importStatus.value)

        // User answers Yes -> Ready, and existing catalog + watchlist + coverUrl stay completely intact
        gateVm.setIncludeExplicitContent(true)
        awaitUiState(gateVm.uiState) { it == AppGateUiState.Ready }
        assertEquals(true, prefs.getSnapshot().includeExplicitContent)
        assertTrue(prefs.getSnapshot().onboardingCompleted)
        assertEquals(5_005, db.animeDao().getAnimeCount())
        val savedEntry = db.watchlistDao().getAllEntriesSnapshot().single()
        assertEquals(1, savedEntry.animeId)
        assertEquals(WatchStatus.WATCHED.name, savedEntry.status)
        assertEquals(10, savedEntry.userRating)
        assertTrue(savedEntry.isFavourite)
        assertEquals("https://cdn.example.com/cover_1.jpg", db.animeDao().getAnimeById(1)?.coverUrl)

        // Relaunch does NOT re-prompt
        val relaunchGate = managedViewModel("upgrade_2") { MainGateViewModel(repo) }
        awaitUiState(relaunchGate.uiState) { it == AppGateUiState.Ready }
        Unit
    }

    @Test
    fun filteringRules_enforceExplicitNoVsYes_whilePreservingRAndRMildNudity() = runBlocking {
        val db = createInMemoryDb()
        db.animeDao().insertBatch(buildExplicitFilteringCatalog())
        db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(100, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 1000L)
        )

        val prefsFile = tempFolder.newFile("filtering_prefs.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Sports", "Action"), emptySet())
        prefs.setIncludeExplicitContent(false)

        // 1. includeExplicit = false:
        //    - Excludes Rx - Hentai even when genre is only "Sports" (7155 Beat Shot!! case, plus lowercase/whitespace variant 7156)
        //    - Excludes genres Hentai (9101) and Erotica (9102) even without Rx rating
        //    - Preserves R - 17+ (2001) and R+ - Mild Nudity (2002)
        val nonExplicitBrowse = repo.discoverAnimePaged(FilterCriteria(includeExplicitContent = false), page = 0, pageSize = 40)
        val nonExplicitIds = nonExplicitBrowse.map { it.animeId }.toSet()
        assertFalse("Rx - Hentai + Sports must be excluded when false", 7155 in nonExplicitIds)
        assertFalse("Lowercase/padded rx - hentai must be excluded when false", 7156 in nonExplicitIds)
        assertFalse("Hentai genre must be excluded when false", 9101 in nonExplicitIds)
        assertFalse("Erotica genre must be excluded when false", 9102 in nonExplicitIds)
        assertTrue("R - 17+ must remain available when false", 2001 in nonExplicitIds)
        assertTrue("R+ - Mild Nudity without explicit genre must remain available when false", 2002 in nonExplicitIds)

        // FTS search when includeExplicit = false
        val nonExplicitSearch = repo.discoverAnimePaged(
            FilterCriteria(query = "Beat Shot", includeExplicitContent = false),
            page = 0,
            pageSize = 40
        )
        assertFalse(nonExplicitSearch.any { it.animeId == 7155 || it.animeId == 7156 })

        // Facets hide Hentai and Erotica when includeExplicit = false
        val hiddenFacets = repo.getCatalogFacets(includeExplicit = false)
        assertFalse("Hentai" in hiddenFacets.genres)
        assertFalse("Erotica" in hiddenFacets.genres)

        // Home rails exclude explicit when false
        assertTrue(repo.observePopularAnime(20, includeExplicit = false).first().none { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeTopRatedAnime(20, includeExplicit = false).first().none { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeRecentAnime(20, includeExplicit = false).first().none { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeByGenre("Sports", 20, includeExplicit = false).first().none { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeContinueExploring(20, includeExplicit = false).first().none { it.animeId in EXPLICIT_IDS })

        // Personalized & Similar exclude explicit when false
        val prefsSnapshotNo = prefs.getSnapshot()
        val watchlist = repo.observeWatchlistItems().first()
        val personalizedNo = repo.getPersonalizedHomeAnime(prefsSnapshotNo, watchlist)
        assertTrue(personalizedNo.none { it.animeId in EXPLICIT_IDS })
        val source100 = repo.observeAnimeDetail(100).first()!!
        val similarNo = repo.getSimilarAnime(source100, includeExplicit = false)
        assertTrue(similarNo.none { it.animeId in EXPLICIT_IDS })

        // 2. includeExplicit = true: permits Rx - Hentai, Hentai, and Erotica across all surfaces
        prefs.setIncludeExplicitContent(true)

        val explicitBrowse = repo.discoverAnimePaged(FilterCriteria(includeExplicitContent = true), page = 0, pageSize = 40)
        val explicitIds = explicitBrowse.map { it.animeId }.toSet()
        assertTrue(7155 in explicitIds)
        assertTrue(7156 in explicitIds)
        assertTrue(9101 in explicitIds)
        assertTrue(9102 in explicitIds)
        assertTrue(2001 in explicitIds)
        assertTrue(2002 in explicitIds)

        val explicitSearch = repo.discoverAnimePaged(
            FilterCriteria(query = "Beat Shot", includeExplicitContent = true),
            page = 0,
            pageSize = 40
        )
        assertTrue(explicitSearch.any { it.animeId == 7155 })

        val shownFacets = repo.getCatalogFacets(includeExplicit = true)
        assertTrue("Hentai" in shownFacets.genres)
        assertTrue("Erotica" in shownFacets.genres)

        assertTrue(repo.observePopularAnime(20, includeExplicit = true).first().any { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeTopRatedAnime(20, includeExplicit = true).first().any { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeRecentAnime(20, includeExplicit = true).first().any { it.animeId in EXPLICIT_IDS })
        assertTrue(repo.observeByGenre("Sports", 20, includeExplicit = true).first().any { it.animeId == 7155 })
        assertTrue(repo.observeContinueExploring(20, includeExplicit = true).first().any { it.animeId in EXPLICIT_IDS })

        val prefsSnapshotYes = prefs.getSnapshot()
        val personalizedYes = repo.getPersonalizedHomeAnime(prefsSnapshotYes, watchlist)
        assertTrue(personalizedYes.any { it.animeId in EXPLICIT_IDS })
        val similarYes = repo.getSimilarAnime(source100, includeExplicit = true)
        assertTrue(similarYes.any { it.animeId in EXPLICIT_IDS })
    }

    @Test
    fun profileSettingsToggle_reactivelyUpdatesHomeDiscoverAndDetails_withoutReaskingPrompt() = runBlocking {
        val db = createInMemoryDb()
        db.animeDao().insertBatch(buildExplicitFilteringCatalog())
        db.watchlistDao().upsertEntry(
            WatchlistEntryEntity(100, WatchStatus.WATCHED.name, isFavourite = true, userRating = 10, updatedAt = 1000L)
        )

        val prefsFile = tempFolder.newFile("reactive_vms.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.saveOnboardingPreferences(setOf("Sports"), emptySet())
        prefs.setIncludeExplicitContent(false)

        val profileVm = managedViewModel("reactive_profile") { ProfileViewModel(repo) }
        val homeVm = managedViewModel("reactive_home") { HomeViewModel(repo) }
        val discoverVm = managedViewModel("reactive_discover") { DiscoverViewModel(repo) }
        val detailsVm = managedViewModel("reactive_details") { DetailsViewModel(100, repo) }

        // Wait for initial non-explicit loads
        val initialProfile = awaitUiState(profileVm.uiState) {
            it.availableGenres.isNotEmpty() && !it.includeExplicitContent
        }
        assertFalse("Hentai" in initialProfile.availableGenres)

        val initialHome = awaitUiState(homeVm.uiState) {
            it.popular.isNotEmpty() && it.recommended.isNotEmpty()
        }
        assertTrue(initialHome.popular.none { it.animeId in EXPLICIT_IDS })
        assertTrue(initialHome.recommended.none { it.animeId in EXPLICIT_IDS })

        val initialDiscover = awaitUiState(discoverVm.uiState) {
            !it.isLoading && it.results.isNotEmpty()
        }
        assertTrue(initialDiscover.results.none { it.animeId in EXPLICIT_IDS })

        val initialDetails = awaitUiState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.isNotEmpty()
        }
        assertTrue(initialDetails.similarAnime.none { it.animeId in EXPLICIT_IDS })

        // Toggle ON from Profile Settings
        profileVm.setIncludeExplicitContent(true)

        val updatedProfile = awaitUiState(profileVm.uiState) {
            it.includeExplicitContent && "Hentai" in it.availableGenres
        }
        assertTrue(updatedProfile.includeExplicitContent)

        val updatedHome = awaitUiState(homeVm.uiState) { state ->
            state.popular.any { it.animeId in EXPLICIT_IDS } &&
                state.recommended.any { it.animeId in EXPLICIT_IDS }
        }
        assertTrue(updatedHome.popular.any { it.animeId in EXPLICIT_IDS })

        val updatedDiscover = awaitUiState(discoverVm.uiState) {
            !it.isLoading && it.results.any { item -> item.animeId in EXPLICIT_IDS }
        }
        assertTrue(updatedDiscover.criteria.includeExplicitContent)

        val updatedDetails = awaitUiState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.any { item -> item.animeId in EXPLICIT_IDS }
        }
        assertTrue(updatedDetails.similarAnime.any { it.animeId in EXPLICIT_IDS })

        // Onboarding and explicit answer remain persisted (never resets or re-asks prompt)
        val prefsAfterToggle = prefs.getSnapshot()
        assertTrue(prefsAfterToggle.onboardingCompleted)
        assertEquals(true, prefsAfterToggle.includeExplicitContent)

        // Select Hentai genre in Discover, then toggle OFF in Profile -> Discover clears explicit genre & excludes explicit titles
        discoverVm.toggleGenre("Hentai")
        awaitUiState(discoverVm.uiState) {
            !it.isLoading && "Hentai" in it.criteria.genres && it.results.any { r -> r.animeId == 9101 }
        }

        profileVm.setIncludeExplicitContent(false)
        val revertedDiscover = awaitUiState(discoverVm.uiState) {
            !it.isLoading &&
                !it.criteria.includeExplicitContent &&
                "Hentai" !in it.criteria.genres &&
                it.results.none { r -> r.animeId in EXPLICIT_IDS }
        }
        assertFalse(revertedDiscover.criteria.includeExplicitContent)

        val revertedDetails = awaitUiState(detailsVm.uiState) {
            !it.isLoadingSimilar && it.similarAnime.none { r -> r.animeId in EXPLICIT_IDS }
        }
        assertTrue(revertedDetails.similarAnime.none { it.animeId in EXPLICIT_IDS })
    }

    @Test
    fun composeScreens_explicitPromptAndProfileSwitch_renderAndRequireConfirmDialog() {
        var selectedExplicitChoice by mutableStateOf<Boolean?>(null)
        val recordedChoices = mutableListOf<Boolean>()

        composeRule.setContent {
            AniMendTheme {
                if (selectedExplicitChoice == null) {
                    ExplicitContentPromptScreen(
                        onSelectIncludeExplicit = { choice ->
                            recordedChoices.add(choice)
                            selectedExplicitChoice = choice
                        }
                    )
                } else {
                    ProfileScreen(
                        uiState = ProfileUiState(
                            stats = ProfileStats(totalWatched = 2),
                            includeExplicitContent = selectedExplicitChoice == true
                        ),
                        onToggleExplicitContent = { choice ->
                            recordedChoices.add(choice)
                            selectedExplicitChoice = choice
                        },
                        onToggleGenre = {},
                        onToggleTheme = {},
                        onAnimeClick = {},
                        onOpenBackupRestore = {}
                    )
                }
            }
        }

        // Exact calm copy and both buttons are visible
        composeRule.onNodeWithTag("explicit_content_prompt").assertIsDisplayed()
        composeRule.onNodeWithText("Adult content").assertIsDisplayed()
        composeRule.onNodeWithText("Keep hidden").assertIsDisplayed()
        composeRule.onNodeWithText("I'm 18+, show adult titles").assertIsDisplayed()

        // Tapping "I'm 18+, show adult titles" opens confirm dialog without enabling
        composeRule.onNodeWithTag("explicit_prompt_yes_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Are you sure? You confirm you are 18 or older.").assertIsDisplayed()
        assertNull(selectedExplicitChoice)
        assertTrue(recordedChoices.isEmpty())

        // Cancelling the confirm dialog does NOT turn explicit content on
        composeRule.onNodeWithTag("explicit_confirm_cancel_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_dialog").assertDoesNotExist()
        assertNull(selectedExplicitChoice)
        assertTrue(recordedChoices.isEmpty())

        // Selecting "Keep hidden" sets false and moves to Profile screen
        composeRule.onNodeWithTag("explicit_prompt_no_button").performClick()
        composeRule.waitForIdle()
        assertEquals(false, selectedExplicitChoice)

        // Profile screen displays short description line and switch OFF
        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("profile_explicit_content_switch"))
        composeRule.onNodeWithText("Shows titles meant for adults, 18+.").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_explicit_content_switch").assertIsOff()

        // Turning switch ON requires the confirm dialog (cancel keeps OFF)
        composeRule.onNodeWithTag("profile_explicit_content_switch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_dialog").assertIsDisplayed()
        assertEquals(false, selectedExplicitChoice)

        composeRule.onNodeWithTag("explicit_confirm_cancel_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_explicit_content_switch").assertIsOff()
        assertEquals(false, selectedExplicitChoice)

        // Turning switch ON + Confirm enables it
        composeRule.onNodeWithTag("profile_explicit_content_switch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_accept_button").performClick()
        composeRule.waitForIdle()
        assertEquals(true, selectedExplicitChoice)
        composeRule.onNodeWithTag("profile_explicit_content_switch").assertIsOn()

        // Turning switch OFF applies immediately with NO dialog
        composeRule.onNodeWithTag("profile_explicit_content_switch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_dialog").assertDoesNotExist()
        assertEquals(false, selectedExplicitChoice)
        composeRule.onNodeWithTag("profile_explicit_content_switch").assertIsOff()
    }

    @Test
    fun disclaimer_backAndOutsideTap_countAsKeepHidden_andConfirmEnables() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            AniMendTheme {
                ExplicitContentPromptScreen(
                    onSelectIncludeExplicit = { choices.add(it) }
                )
            }
        }

        // System Back counts as "Keep hidden"
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals(listOf(false), choices)

        // Outside-tap on backdrop counts as "Keep hidden"
        composeRule.onNodeWithTag("explicit_prompt_backdrop").performTouchInput {
            click(Offset(x = 4f, y = 4f))
        }
        composeRule.waitForIdle()
        assertEquals(listOf(false, false), choices)

        // "I'm 18+" + Confirm dispatches true
        composeRule.onNodeWithTag("explicit_prompt_yes_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("explicit_confirm_accept_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(false, false, true), choices)
    }

    @Test
    fun skipOnboarding_stillShowsDisclaimer_andNeverTurnsExplicitOn() = runBlocking {
        val db = createInMemoryDb()
        val catalog = buildCatalogBatch(5_005) + listOf(
            animeEntity(
                id = 9801,
                title = "Explicit Probe",
                genres = listOf("Hentai"),
                rating = "Rx - Hentai",
                popularity = 1,
                score = 8.0,
                scoredBy = 1000,
                year = 2024
            )
        )
        catalog.chunked(2000).forEach { chunk -> db.animeDao().insertBatchRaw(chunk) }

        val prefsFile = tempFolder.newFile("skip_onboarding_explicit.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)

        val gateVm = managedViewModel("skip_1") { MainGateViewModel(repo) }
        val onboarding = awaitUiState(gateVm.uiState) { it is AppGateUiState.Onboarding } as AppGateUiState.Onboarding
        assertFalse("Hentai" in onboarding.availableGenres)
        assertFalse("Erotica" in onboarding.availableGenres)

        // Skip onboarding must leave includeExplicitContent null and land on disclaimer
        gateVm.skipOnboarding()
        val prompt = awaitUiState(gateVm.uiState) { it is AppGateUiState.ExplicitContentPrompt }
        assertEquals(AppGateUiState.ExplicitContentPrompt, prompt)
        assertNull(prefs.getSnapshot().includeExplicitContent)
        assertFalse(repo.getCurrentIncludeExplicitContent())

        // Keeping hidden persists false and never reappears on next launch
        gateVm.setIncludeExplicitContent(false)
        assertEquals(AppGateUiState.Ready, awaitUiState(gateVm.uiState) { it == AppGateUiState.Ready })
        assertEquals(false, prefs.getSnapshot().includeExplicitContent)

        val relaunched = managedViewModel("skip_2") { MainGateViewModel(repo) }
        assertEquals(AppGateUiState.Ready, awaitUiState(relaunched.uiState) { it == AppGateUiState.Ready })
    }

    @Test
    fun watchlistAndProfile_hideAdultItemsWhenOff_withoutDeletingThem() = runBlocking {
        val db = createInMemoryDb()
        db.animeDao().insertBatch(buildExplicitFilteringCatalog())
        db.watchlistDao().upsertEntries(
            listOf(
                WatchlistEntryEntity(100, WatchStatus.WATCHED.name, isFavourite = true, userRating = 9, updatedAt = 1000L),
                WatchlistEntryEntity(9101, WatchStatus.WATCHING.name, isFavourite = true, userRating = 8, updatedAt = 2000L),
                WatchlistEntryEntity(9102, WatchStatus.PLANNED.name, isFavourite = false, userRating = 7, updatedAt = 3000L)
            )
        )

        val prefsFile = tempFolder.newFile("watchlist_hide_explicit.preferences_pb")
        val (repo, prefs) = createRepository(db, prefsFile)
        prefs.setImportCompleted(AnimeRepository.CURRENT_IMPORT_VERSION)
        prefs.setIncludeExplicitContent(false)

        val watchlistVm = managedViewModel("wl_hide") { WatchlistViewModel(repo) }
        val profileVm = managedViewModel("pf_hide") { ProfileViewModel(repo) }

        val hiddenWl = awaitUiState(watchlistVm.uiState) { it.allItems.isNotEmpty() }
        assertEquals(listOf(100), hiddenWl.allItems.map { it.anime.animeId })
        assertEquals(1, hiddenWl.tabCounts[com.example.ui.viewmodel.WatchlistFilterTab.ALL])

        val hiddenPf = awaitUiState(profileVm.uiState) { it.stats.totalWatchlist > 0 }
        assertEquals(1, hiddenPf.stats.totalWatchlist)
        assertEquals(listOf(100), hiddenPf.favouriteAnime.map { it.anime.animeId })
        assertEquals(listOf(100), hiddenPf.ratedAnime.map { it.anime.animeId })

        // Entries remain intact in Room storage
        assertEquals(3, db.watchlistDao().getAllEntriesSnapshot().size)

        // Turning explicit ON reveals them again
        prefs.setIncludeExplicitContent(true)
        val shownWl = awaitUiState(watchlistVm.uiState) { it.allItems.size == 3 }
        assertEquals(setOf(100, 9101, 9102), shownWl.allItems.map { it.anime.animeId }.toSet())
        val shownPf = awaitUiState(profileVm.uiState) { it.stats.totalWatchlist == 3 }
        assertEquals(2, shownPf.favouriteAnime.size)
        assertEquals(3, shownPf.ratedAnime.size)
    }

    private fun buildCatalogBatch(count: Int): List<AnimeEntity> {
        val list = ArrayList<AnimeEntity>(count)
        for (id in 1..count) {
            list.add(
                animeEntity(
                    id = id,
                    title = "Archive Title $id",
                    genres = if (id % 2 == 0) listOf("Action") else listOf("Drama"),
                    rating = "PG-13",
                    popularity = id,
                    score = 7.8,
                    scoredBy = 15000,
                    year = 2020,
                    coverUrl = "https://cdn.example.com/cover_$id.jpg"
                )
            )
        }
        return list
    }

    private fun buildExplicitFilteringCatalog(): List<AnimeEntity> = listOf(
        // Seed entry & non-explicit Sports/Action peers
        animeEntity(
            id = 100,
            title = "Cross Court Ace",
            genres = listOf("Sports", "Action"),
            rating = "PG-13",
            popularity = 20,
            score = 8.4,
            scoredBy = 45000,
            year = 2022,
            synopsis = "High stakes championship sports action."
        ),
        animeEntity(
            id = 2001,
            title = "Crimson Arena R17",
            genres = listOf("Sports", "Action"),
            rating = "R - 17+ (violence & profanity)",
            popularity = 35,
            score = 8.1,
            scoredBy = 30000,
            year = 2023,
            synopsis = "Gritty R-17 sports drama."
        ),
        animeEntity(
            id = 2002,
            title = "Moonlit Dojo Mild",
            genres = listOf("Sports", "Drama"),
            rating = "R+ - Mild Nudity",
            popularity = 40,
            score = 7.9,
            scoredBy = 22000,
            year = 2024,
            synopsis = "Mature R+ mild nudity martial arts club."
        ),
        // Explicit Rx - Hentai WITH only "Sports" genre (Beat Shot!! 7155 pattern)
        animeEntity(
            id = 7155,
            title = "Beat Shot!!",
            genres = listOf("Sports"),
            rating = "Rx - Hentai",
            popularity = 5,
            score = 8.9,
            scoredBy = 60000,
            year = 2025,
            synopsis = "High stakes championship sports action."
        ),
        // Whitespace & lowercase variant of Rx - Hentai
        animeEntity(
            id = 7156,
            title = "Beat Shot Encore",
            genres = listOf("Sports", "Action"),
            rating = "  rx - hentai ",
            popularity = 8,
            score = 8.7,
            scoredBy = 50000,
            year = 2025,
            synopsis = "Championship sports action sequel."
        ),
        // Hentai genre without Rx rating
        animeEntity(
            id = 9101,
            title = "Midnight Club Hentai",
            genres = listOf("Sports", "Hentai"),
            rating = "R+ - Mild Nudity",
            popularity = 9,
            score = 8.6,
            scoredBy = 52000,
            year = 2025,
            synopsis = "High stakes championship sports."
        ),
        // Erotica genre without Rx rating; rank 350 puts it inside Continue Exploring (150..2500)
        animeEntity(
            id = 9102,
            title = "Velvet Court Erotica",
            genres = listOf("Sports", "Erotica"),
            rating = "R+",
            popularity = 10,
            score = 8.5,
            scoredBy = 51000,
            year = 2025,
            rank = 350,
            synopsis = "High stakes championship sports."
        )
    )

    private fun animeEntity(
        id: Int,
        title: String,
        genres: List<String>,
        rating: String?,
        popularity: Int,
        score: Double,
        scoredBy: Int,
        year: Int,
        rank: Int = popularity,
        synopsis: String = "Synopsis for $title.",
        coverUrl: String? = null
    ): AnimeEntity = AnimeEntity(
        animeId = id,
        title = title,
        englishTitle = title,
        japaneseTitle = null,
        synopsis = synopsis,
        type = "TV",
        source = "Manga",
        episodes = 12,
        status = "Finished Airing",
        duration = "24 min",
        rating = rating,
        year = year,
        season = "Spring",
        score = score,
        scoredBy = scoredBy,
        members = 120000,
        favorites = 4000,
        rank = rank,
        popularity = popularity,
        genresCsv = genres.joinToString("|"),
        themesCsv = "",
        demographicsCsv = "",
        studiosCsv = "Test Studio",
        genresToken = if (genres.isEmpty()) "" else genres.joinToString("|", "|", "|"),
        themesToken = "",
        demographicsToken = "",
        studiosToken = "|Test Studio|",
        coverUrl = coverUrl
    )

    companion object {
        private val EXPLICIT_IDS = setOf(7155, 7156, 9101, 9102)
    }
}
