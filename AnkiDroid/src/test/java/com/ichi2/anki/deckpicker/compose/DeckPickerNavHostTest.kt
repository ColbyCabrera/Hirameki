// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.deckpicker.compose

import android.content.Intent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.browser.CardBrowserActionHandler
import com.ichi2.anki.browser.CardBrowserViewModel
import com.ichi2.anki.browser.SharedPreferencesLastDeckIdRepository
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.navigation.CardBrowserScreen
import com.ichi2.anki.navigation.CongratsScreen
import com.ichi2.anki.navigation.ContributeScreen
import com.ichi2.anki.navigation.DeckPickerScreen
import com.ichi2.anki.navigation.HelpScreen
import com.ichi2.anki.navigation.ManageNoteTypesDestination
import com.ichi2.anki.navigation.Navigator
import com.ichi2.anki.navigation.StatisticsDestination
import com.ichi2.anki.navigation.rememberNavigationState
import com.ichi2.anki.navigation.toEntries
import com.ichi2.anki.ui.compose.navigation.AppNavigationItem
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import com.ichi2.testutils.createTransientDirectory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.ichi2.anki.ui.compose.CongratsScreen as CongratsComposable

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class DeckPickerNavHostTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    private class NavHostHarness(
        val viewModel: DeckPickerViewModel,
        val cardBrowserViewModel: CardBrowserViewModel,
        private val navigatorProvider: () -> Navigator,
        private val backDispatcherProvider: () -> OnBackPressedDispatcher?,
    ) {
        val navigator: Navigator
            get() = navigatorProvider()

        fun backStack(route: NavKey): List<NavKey>? {
            val state = navigator.state
            return state.backStacks[route]?.toList()
        }

        fun pressBack() {
            checkNotNull(backDispatcherProvider()).onBackPressed()
        }
    }

    private fun string(resId: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(resId)

    private fun railItem(label: String) = composeTestRule.onNode(hasText(label) and isSelectable())

    private fun createMockBrowserViewModel(): CardBrowserViewModel =
        mockk(relaxed = true) {
            every { flowOfSnackbarMessage } returns MutableSharedFlow()
        }

    private fun createTabletBrowserViewModel(): CardBrowserViewModel =
        CardBrowserViewModel(
            lastDeckIdRepository = SharedPreferencesLastDeckIdRepository(),
            cacheDir = createTransientDirectory(),
            options = null,
            preferences = AnkiDroidApp.sharedPreferencesProvider,
            isFragmented = true,
            manualInit = true,
            savedStateHandle = SavedStateHandle(),
        )

    private fun setNavHostContent(
        fragmented: () -> Boolean = { false },
        topLevelRoutes: Set<NavKey> = setOf(DeckPickerScreen),
        viewModel: DeckPickerViewModel = DeckPickerViewModel(),
        cardBrowserViewModel: CardBrowserViewModel = createMockBrowserViewModel(),
        onLaunchIntent: (Intent) -> Unit = {},
        restorationTester: StateRestorationTester? = null,
    ): NavHostHarness {
        val actionHandler = mockk<CardBrowserActionHandler>(relaxed = true)
        var dispatcher: OnBackPressedDispatcher? = null
        lateinit var navigator: Navigator

        val content: @Composable () -> Unit = {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            AnkiDroidTheme {
                val navigationState =
                    rememberNavigationState(
                        startRoute = DeckPickerScreen,
                        topLevelRoutes = topLevelRoutes,
                    )
                navigator = remember(navigationState) { Navigator(navigationState) }

                DeckPickerNavHost(
                    navigator = navigator,
                    viewModel = viewModel,
                    cardBrowserViewModel = cardBrowserViewModel,
                    actionHandler = actionHandler,
                    fragmented = fragmented(),
                    onLaunchIntent = onLaunchIntent,
                    onAddNote = {},
                    onAddSharedDeck = {},
                    onAddFilteredDeck = {},
                    onShowDialogFragment = {},
                    onInvalidateOptionsMenu = {},
                    onLoginToAnkiWeb = {},
                    onLocalNetworkPermissionRequest = {},
                    onImport = {},
                    onExport = {},
                )
            }
        }

        if (restorationTester != null) {
            restorationTester.setContent(content)
        } else {
            composeTestRule.setContent(content)
        }

        return NavHostHarness(
            viewModel = viewModel,
            cardBrowserViewModel = cardBrowserViewModel,
            navigatorProvider = { navigator },
            backDispatcherProvider = { dispatcher },
        )
    }

    @Test
    fun congratsScreenDelegatesSystemBackToNavDisplay() {
        var navDisplayOnBackCount = 0
        var congratsOnNavigateUpCount = 0
        var dispatcher: OnBackPressedDispatcher? = null
        lateinit var navigator: Navigator

        composeTestRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            val navigationState =
                rememberNavigationState(
                    startRoute = DeckPickerScreen,
                    topLevelRoutes = setOf(DeckPickerScreen),
                )
            navigator = remember(navigationState) { Navigator(navigationState) }

            val provider =
                entryProvider {
                    entry<DeckPickerScreen> { Text("DeckPickerRoot") }
                    entry<CongratsScreen> {
                        CongratsComposable(
                            onNavigateUp = {
                                congratsOnNavigateUpCount++
                                navigator.goBack()
                            },
                            onDeckOptions = {},
                            onCustomStudy = {},
                            timeUntilNextDay = 10_000L,
                        )
                    }
                }

            NavDisplay(
                entries = navigator.state.toEntries(provider),
                onBack = {
                    navDisplayOnBackCount++
                    navigator.goBack()
                },
            )
        }

        composeTestRule.runOnIdle { navigator.navigate(CongratsScreen(deckId = 1L)) }
        composeTestRule.waitForIdle()
        assertEquals(CongratsScreen(deckId = 1L), navigator.currentRoute)

        composeTestRule.runOnIdle { checkNotNull(dispatcher).onBackPressed() }
        composeTestRule.waitForIdle()

        assertEquals(DeckPickerScreen, navigator.currentRoute)
        assertEquals(1, navDisplayOnBackCount)
        assertEquals(0, congratsOnNavigateUpCount)
    }

    @Test
    fun navHostNavigatesToHelpContributeAndCongratsAndPopsBack() {
        val backContentDescription = string(R.string.back)
        val harness = setNavHostContent()

        composeTestRule.runOnIdle { harness.navigator.navigate(HelpScreen) }
        composeTestRule.onNodeWithText(string(R.string.help_screen_title)).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(backContentDescription).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)

        composeTestRule.runOnIdle { harness.navigator.navigate(ContributeScreen) }
        composeTestRule.onNodeWithText(string(R.string.contribute_screen_title)).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(backContentDescription).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)

        composeTestRule.runOnIdle { harness.navigator.navigate(CongratsScreen(deckId = 1L)) }
        composeTestRule.onNodeWithText(string(R.string.studyoptions_congrats_finished)).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(backContentDescription).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun navHostUpdatesRenderedEntryWhenFragmentedChangesWithoutBackStackChange() {
        val openDrawerDescription = string(R.string.navigation_drawer_open)
        val searchDecksLabel = string(R.string.search_decks)
        var fragmented by mutableStateOf(false)
        setNavHostContent(
            fragmented = { fragmented },
            topLevelRoutes = setOf(DeckPickerScreen, CardBrowserScreen),
        )

        composeTestRule.onNodeWithContentDescription(openDrawerDescription).assertExists()
        // Populate remembered searchQuery inside DeckPickerMainContent before toggling fragmented.
        composeTestRule.onNodeWithContentDescription(searchDecksLabel).performClick()
        composeTestRule.onNodeWithText(searchDecksLabel).performTextInput("nihongo")
        composeTestRule.onNodeWithText("nihongo").assertIsDisplayed()

        composeTestRule.runOnIdle { fragmented = true }
        composeTestRule.waitForIdle()

        // In fragmented mode, the navigation rail appears and the drawer icon is hidden.
        composeTestRule.onNodeWithContentDescription(openDrawerDescription).assertDoesNotExist()
        railItem(string(R.string.browser)).assertIsDisplayed()
        // Re-opening search verifies DeckPickerMainContent preserved its searchQuery across the toggle.
        composeTestRule.onNodeWithContentDescription(searchDecksLabel).performClick()
        composeTestRule.onNodeWithText("nihongo").assertIsDisplayed()

        composeTestRule.runOnIdle { fragmented = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription(openDrawerDescription).assertExists()
    }

    @Test
    fun backPressClosesOpenModalNavigationDrawer() {
        val settingsLabel = string(R.string.settings)
        val harness = setNavHostContent()

        composeTestRule.onNodeWithContentDescription(string(R.string.navigation_drawer_open)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(settingsLabel).assertIsDisplayed()

        composeTestRule.runOnIdle { harness.pressBack() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(settingsLabel).assertIsNotDisplayed()
    }

    @Test
    fun openManageNoteTypesEffectNavigatesToInGraphRouteAndPopsBack() {
        val harness = setNavHostContent()

        composeTestRule.runOnIdle { harness.viewModel.openManageNoteTypes() }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            harness.navigator.currentRoute == ManageNoteTypesDestination
        }
        composeTestRule.onNodeWithText(string(R.string.model_browser_label)).assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription(string(R.string.back)).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
    }

    @Test
    fun selectedNavigationItemForRouteMapsAllRoutes() {
        assertEquals(AppNavigationItem.Decks, selectedNavigationItemForRoute(DeckPickerScreen, DeckPickerScreen))
        assertEquals(AppNavigationItem.CardBrowser, selectedNavigationItemForRoute(CardBrowserScreen, CardBrowserScreen))
        assertEquals(AppNavigationItem.Statistics, selectedNavigationItemForRoute(StatisticsDestination, DeckPickerScreen))
        assertEquals(AppNavigationItem.Help, selectedNavigationItemForRoute(HelpScreen, DeckPickerScreen))
        assertEquals(AppNavigationItem.Support, selectedNavigationItemForRoute(ContributeScreen, DeckPickerScreen))
        assertEquals(AppNavigationItem.Decks, selectedNavigationItemForRoute(CongratsScreen(1L), DeckPickerScreen))
        assertEquals(AppNavigationItem.Decks, selectedNavigationItemForRoute(ManageNoteTypesDestination, DeckPickerScreen))
        assertEquals(AppNavigationItem.CardBrowser, selectedNavigationItemForRoute(ManageNoteTypesDestination, CardBrowserScreen))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun tabletRailNavigatesAcrossStacksClearsSecondaryRoutesAndDoesNotStickOnSettings() {
        val decksLabel = string(R.string.decks)
        val browserLabel = string(R.string.browser)
        val helpLabel = string(R.string.help)
        val settingsLabel = string(R.string.settings)
        val launchedIntents = mutableListOf<Intent>()
        val harness =
            setNavHostContent(
                fragmented = { true },
                topLevelRoutes = setOf(DeckPickerScreen, CardBrowserScreen),
                cardBrowserViewModel = createTabletBrowserViewModel(),
                onLaunchIntent = { launchedIntents += it },
            )

        // Initial state: Decks selected on the rail
        railItem(decksLabel).assertIsSelected()

        // Navigate to CardBrowser via the rail and verify back returns to Decks through Nav3
        railItem(browserLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(CardBrowserScreen, harness.navigator.currentRoute)
        assertEquals(CardBrowserScreen, harness.navigator.state.topLevelRoute)
        railItem(browserLabel).assertIsSelected()

        composeTestRule.runOnIdle { harness.pressBack() }
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        assertEquals(DeckPickerScreen, harness.navigator.state.topLevelRoute)
        railItem(decksLabel).assertIsSelected()

        // Help stays inside the rail, highlights Help, and tapping Decks returns to root
        railItem(helpLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(HelpScreen, harness.navigator.currentRoute)
        composeTestRule.onNode(hasText(string(R.string.help_screen_title)) and isSelectable().not()).assertIsDisplayed()
        railItem(helpLabel).assertIsSelected()

        railItem(decksLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        railItem(decksLabel).assertIsSelected()

        // Help -> Browser -> Decks clears Help so Decks lands on root rather than stale Help
        railItem(helpLabel).performClick()
        railItem(browserLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(CardBrowserScreen, harness.navigator.currentRoute)
        assertEquals(listOf<NavKey>(DeckPickerScreen), harness.backStack(DeckPickerScreen))

        railItem(decksLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        railItem(decksLabel).assertIsSelected()

        // Help -> Browser -> Help -> Browser -> Back avoids duplicate Help entries across stacks
        railItem(helpLabel).performClick()
        railItem(browserLabel).performClick()
        railItem(helpLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf<NavKey>(DeckPickerScreen, HelpScreen), harness.backStack(DeckPickerScreen))
        assertEquals(listOf<NavKey>(CardBrowserScreen), harness.backStack(CardBrowserScreen))

        railItem(browserLabel).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { harness.pressBack() }
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)

        // Tapping Settings launches an intent without leaving Settings selected on the rail
        railItem(settingsLabel).performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, launchedIntents.size)
        railItem(settingsLabel).assertIsNotSelected()
        railItem(decksLabel).assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun restoringCardBrowserStackInCompactModeFallsBackToDeckPicker() {
        val restorationTester = StateRestorationTester(composeTestRule)
        var fragmented by mutableStateOf(true)
        val harness =
            setNavHostContent(
                fragmented = { fragmented },
                topLevelRoutes = setOf(DeckPickerScreen, CardBrowserScreen),
                cardBrowserViewModel = createTabletBrowserViewModel(),
                restorationTester = restorationTester,
            )

        composeTestRule.runOnIdle { harness.navigator.navigate(CardBrowserScreen) }
        composeTestRule.waitForIdle()
        assertEquals(CardBrowserScreen, harness.navigator.state.topLevelRoute)

        // Emulate activity recreation into compact (non-fragmented) layout
        composeTestRule.runOnIdle { fragmented = false }
        restorationTester.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()

        assertEquals(DeckPickerScreen, harness.navigator.state.topLevelRoute)
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun tabletBrowserBackClosesSearchBeforePoppingStack() {
        val harness =
            setNavHostContent(
                fragmented = { true },
                topLevelRoutes = setOf(DeckPickerScreen, CardBrowserScreen),
                cardBrowserViewModel = createTabletBrowserViewModel(),
            )

        composeTestRule.runOnIdle { harness.navigator.navigate(CardBrowserScreen) }
        composeTestRule.waitForIdle()
        assertEquals(CardBrowserScreen, harness.navigator.currentRoute)

        composeTestRule.runOnIdle { harness.cardBrowserViewModel.expandSearchQuery() }
        composeTestRule.waitForIdle()
        assertTrue(harness.cardBrowserViewModel.flowOfSearchQueryExpanded.value)

        // First back closes search while staying on CardBrowserScreen
        composeTestRule.runOnIdle { harness.pressBack() }
        composeTestRule.waitForIdle()
        assertFalse(harness.cardBrowserViewModel.flowOfSearchQueryExpanded.value)
        assertEquals(CardBrowserScreen, harness.navigator.currentRoute)

        // Second back pops CardBrowserScreen back to DeckPickerScreen via NavDisplay
        composeTestRule.runOnIdle { harness.pressBack() }
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
    }

    @Test
    fun deckPickerDialogsShowOverTabletCardBrowser() {
        val harness =
            setNavHostContent(
                fragmented = { true },
                topLevelRoutes = setOf(DeckPickerScreen, CardBrowserScreen),
                cardBrowserViewModel = createTabletBrowserViewModel(),
            )
        composeTestRule.runOnIdle { harness.navigator.navigate(CardBrowserScreen) }
        composeTestRule.waitForIdle()

        composeTestRule.runOnIdle { harness.viewModel.setShowNoSpaceLeftDialog(true) }
        composeTestRule.waitForIdle()

        assertEquals(CardBrowserScreen, harness.navigator.currentRoute)
        composeTestRule.onNodeWithText(string(R.string.storage_full_title)).assertIsDisplayed()
    }

    @Test
    fun predictiveBackFullDragCommitAnimatesLeavingScreenOut() =
        assertCommitAnimatesLeavingScreenOut(releaseProgress = 1f, heldMillis = 200)

    @Test
    fun predictiveBackFlickCommitAnimatesLeavingScreenOut() = assertCommitAnimatesLeavingScreenOut(releaseProgress = 0.05f, heldMillis = 0)

    private fun assertCommitAnimatesLeavingScreenOut(
        releaseProgress: Float,
        heldMillis: Long,
    ) {
        val harness = setNavHostContent()
        composeTestRule.runOnIdle { harness.navigator.navigate(HelpScreen) }
        composeTestRule.waitForIdle()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { harness.swipeBack(progress = releaseProgress) }
        composeTestRule.mainClock.advanceTimeBy(heldMillis)
        composeTestRule.runOnUiThread { harness.pressBack() }
        composeTestRule.mainClock.advanceTimeBy(100)
        helpTitle().assertExists()

        composeTestRule.mainClock.advanceTimeBy(500)
        helpTitle().assertDoesNotExist()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
    }

    @Test
    fun predictiveBackGestureDuringReleasePopsOncePerGesture() {
        val harness = setNavHostContent()
        composeTestRule.runOnIdle {
            harness.navigator.navigate(HelpScreen)
            harness.navigator.navigate(ContributeScreen)
        }
        composeTestRule.waitForIdle()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { harness.swipeBack(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.runOnUiThread { harness.pressBack() }
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.runOnUiThread {
            harness.swipeBack(progress = 0.5f)
            harness.pressBack()
        }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        assertEquals(listOf<NavKey>(DeckPickerScreen), harness.backStack(DeckPickerScreen))
    }

    @Test
    fun predictiveBackImmediatelyAfterCongratsPushKeepsDeckPickerVisible() {
        val harness = setNavHostContent()
        composeTestRule.waitForIdle()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread {
            harness.navigator.navigate(CongratsScreen(deckId = 1L))
            Snapshot.sendApplyNotifications()
        }
        // Advance just enough for CongratsScreen to compose while its push fade is still running.
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.mainClock.advanceTimeBy(16)
        composeTestRule.runOnUiThread { harness.swipeBack(progress = 0.4f) }
        composeTestRule.mainClock.advanceTimeBy(32)
        composeTestRule.runOnUiThread { harness.pressBack() }
        composeTestRule.mainClock.advanceTimeBy(500)

        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        assertEquals(listOf<NavKey>(DeckPickerScreen), harness.backStack(DeckPickerScreen))
    }
}
