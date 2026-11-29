// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PredictiveBackNavDisplayTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var navigator: Navigator
    private lateinit var backDispatcher: OnBackPressedDispatcher
    private lateinit var motion: PredictiveBackMotion

    @Before
    fun setDisplayContent() {
        composeTestRule.setContent {
            AnkiDroidTheme {
                backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                val navigationState =
                    rememberNavigationState(startRoute = DeckPickerScreen, topLevelRoutes = setOf(DeckPickerScreen))
                navigator = remember(navigationState) { Navigator(navigationState) }
                val provider =
                    entryProvider {
                        entry<DeckPickerScreen>(clazzContentKey = { ROOT }) { Screen(ROOT) }
                        entry<HelpScreen>(clazzContentKey = { HELP }) { Screen(HELP) }
                        entry<CongratsScreen>(clazzContentKey = { CONGRATS }) { Screen(CONGRATS) }
                    }
                val motionScheme = MaterialTheme.motionScheme
                PredictiveBackNavDisplay(
                    entries = navigationState.toEntries(provider),
                    onBack = { navigator.goBack() },
                    transitionSpec = {
                        fadeIn(motionScheme.fastEffectsSpec()) togetherWith ExitTransition.KeepUntilTransitionsFinished
                    },
                    popTransitionSpec = { EnterTransition.None togetherWith fadeOut(motionScheme.fastEffectsSpec()) },
                )
            }
        }
    }

    @Composable
    private fun Screen(label: String) {
        motion = checkNotNull(LocalPredictiveBackMotion.current)
        Text(label)
    }

    @Test
    fun cancelKeepsScreenAndCommitPopsIt() {
        navigate(HelpScreen)

        composeTestRule.runOnIdle { swipeBack(progress = 0.5f) }
        composeTestRule.runOnIdle { backDispatcher.dispatchOnBackCancelled() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(HELP).assertIsDisplayed()

        composeTestRule.runOnIdle { swipeBack(progress = 0.5f) }
        composeTestRule.runOnIdle { backDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(HELP).assertDoesNotExist()
        assertEquals(DeckPickerScreen, navigator.currentRoute)
    }

    @Test
    fun fullDragReleaseAnimatesLeavingScreenOut() {
        navigate(HelpScreen)

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { swipeBack(progress = 1f) }
        composeTestRule.mainClock.advanceTimeBy(200)
        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        // NavDisplay alone would drop the screen on the first frame after a full drag.
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithText(HELP).assertExists()

        composeTestRule.mainClock.advanceTimeBy(500)
        composeTestRule.onNodeWithText(HELP).assertDoesNotExist()
    }

    @Test
    fun gestureDuringReleasePopsOncePerGesture() {
        navigate(HelpScreen)
        navigate(CongratsScreen(deckId = 1))

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { swipeBack(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.runOnUiThread {
            swipeBack(progress = 0.5f)
            backDispatcher.onBackPressed()
        }
        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()

        assertEquals(listOf<NavKey>(DeckPickerScreen), navigator.state.backStacks[DeckPickerScreen]?.toList())
    }

    @Test
    fun swipeDuringPushNeverHidesScreenBeneath() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread {
            navigator.navigate(CongratsScreen(deckId = 1))
            Snapshot.sendApplyNotifications()
        }
        composeTestRule.mainClock.advanceTimeBy(32)
        composeTestRule.runOnUiThread { swipeBack(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(setOf(CONGRATS), motion.leavingKeys)
        assertEquals(setOf(ROOT), motion.revealedKeys)

        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeTestRule.mainClock.advanceTimeBy(500)
        assertEquals(setOf(CONGRATS), motion.poppedKeys)
        composeTestRule.onNodeWithText(ROOT).assertIsDisplayed()
    }

    @Test
    fun reopeningPoppedScreenShowsIt() {
        navigate(HelpScreen)
        composeTestRule.runOnIdle { swipeBack(progress = 0.6f) }
        composeTestRule.runOnIdle { backDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()

        navigate(HelpScreen)
        assertTrue(motion.poppedKeys.isEmpty())
        composeTestRule.onNodeWithText(HELP).assertIsDisplayed()
    }

    @Test
    fun navigationDuringReleaseAbandonsGesture() {
        navigate(HelpScreen)

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { swipeBack(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeBy(16)
        composeTestRule.runOnUiThread { backDispatcher.dispatchOnBackCancelled() }
        composeTestRule.mainClock.advanceTimeBy(32)
        composeTestRule.runOnUiThread {
            navigator.goBack()
            Snapshot.sendApplyNotifications()
        }
        composeTestRule.mainClock.advanceTimeBy(32)
        assertTrue(motion.leavingKeys.isEmpty())
        assertEquals(0f, motion.progress)

        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.onNodeWithText(ROOT).assertIsDisplayed()
    }

    private fun navigate(route: NavKey) {
        composeTestRule.runOnIdle { navigator.navigate(route) }
        composeTestRule.waitForIdle()
    }

    private fun swipeBack(progress: Float) {
        backDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
        backDispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 0f, progress, BackEventCompat.EDGE_LEFT))
    }

    private companion object {
        const val ROOT = "root"
        const val HELP = "help"
        const val CONGRATS = "congrats"
    }
}
