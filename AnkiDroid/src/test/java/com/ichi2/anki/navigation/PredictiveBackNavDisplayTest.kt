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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.entryProvider
import androidx.navigationevent.NavigationEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PredictiveBackNavDisplayTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    private class Harness(
        val navigator: Navigator,
        val backDispatcher: () -> OnBackPressedDispatcher,
        val motion: () -> PredictiveBackMotion,
        val contentKeyOf: (Any) -> Any,
    ) {
        fun startSwipe(
            progress: Float,
            edge: Int = BackEventCompat.EDGE_RIGHT,
            touchY: Float = 0f,
        ) {
            val dispatcher = backDispatcher()
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, touchY, 0f, edge))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, touchY, progress, edge))
        }

        fun commitBack() {
            backDispatcher().onBackPressed()
        }

        fun cancelBack() {
            backDispatcher().dispatchOnBackCancelled()
        }
    }

    private fun setDisplayContent(): Harness {
        lateinit var navigator: Navigator
        var dispatcher: OnBackPressedDispatcher? = null
        var capturedMotion: PredictiveBackMotion? = null

        composeTestRule.setContent {
            AnkiDroidTheme {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                val navigationState =
                    rememberNavigationState(
                        startRoute = DeckPickerScreen,
                        topLevelRoutes = setOf(DeckPickerScreen),
                    )
                navigator = remember(navigationState) { Navigator(navigationState) }

                val provider =
                    entryProvider {
                        entry<DeckPickerScreen> {
                            capturedMotion = LocalPredictiveBackMotion.current
                            ScreenPlaceholder("Root")
                        }
                        entry<CongratsScreen> {
                            capturedMotion = LocalPredictiveBackMotion.current
                            ScreenPlaceholder("Congrats")
                        }
                        entry<HelpScreen> {
                            capturedMotion = LocalPredictiveBackMotion.current
                            ScreenPlaceholder("Help")
                        }
                    }

                val motionScheme = MaterialTheme.motionScheme
                val entries = navigator.state.toEntries(provider)
                PredictiveBackNavDisplay(
                    entries = entries,
                    onBack = { navigator.goBack() },
                    transitionSpec = {
                        fadeIn(motionScheme.fastEffectsSpec()) togetherWith ExitTransition.KeepUntilTransitionsFinished
                    },
                    popTransitionSpec = {
                        EnterTransition.None togetherWith fadeOut(motionScheme.fastEffectsSpec())
                    },
                )
            }
        }

        return Harness(
            navigator = navigator,
            backDispatcher = { checkNotNull(dispatcher) },
            motion = { checkNotNull(capturedMotion) },
            contentKeyOf = { key -> "$key:${key::class}" },
        )
    }

    @Composable
    private fun ScreenPlaceholder(label: String) {
        Box(modifier = Modifier.fillMaxSize()) {
            Text(label)
        }
    }

    @Test
    fun midPushBackNeverClassifiesRootAsLeavingOrPopped() {
        val harness = setDisplayContent()
        composeTestRule.waitForIdle()
        val congratsKey = CongratsScreen(deckId = 42L)

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread {
            harness.navigator.navigate(congratsKey)
            Snapshot.sendApplyNotifications()
        }
        // Advance two frames (~32ms) so Congrats has composed and its push fade is mid-flight.
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.mainClock.advanceTimeBy(16)
        composeTestRule.onNodeWithText("Congrats").assertExists()

        composeTestRule.runOnUiThread { harness.startSwipe(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeByFrame()

        val motion = harness.motion()
        val congratsContentKey = harness.contentKeyOf(congratsKey)
        val rootContentKey = harness.contentKeyOf(DeckPickerScreen)
        assertEquals(setOf(congratsContentKey), motion.leavingKeys)
        assertEquals(setOf(rootContentKey), motion.revealedKeys)
        assertFalse("Root screen must never be marked leaving", rootContentKey in motion.leavingKeys)
        assertFalse("Root screen must never be marked popped", rootContentKey in motion.poppedKeys)

        composeTestRule.runOnUiThread { harness.commitBack() }
        // Mid-release: congrats is fading out, root stays revealed (never hidden).
        composeTestRule.mainClock.advanceTimeBy(64)
        assertEquals(setOf(congratsContentKey), motion.leavingKeys)
        assertEquals(setOf(rootContentKey), motion.revealedKeys)
        assertTrue("Expected commit spring to have started", motion.commitEffects > 0f && motion.commitSpatial > 0f)

        // Finish release and settle NavDisplay.
        composeTestRule.mainClock.advanceTimeBy(500)
        assertTrue(motion.leavingKeys.isEmpty())
        assertTrue(motion.revealedKeys.isEmpty())
        assertFalse("Root screen must never be hidden after commit", rootContentKey in motion.poppedKeys)
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        composeTestRule.onNodeWithText("Root").assertIsDisplayed()
        composeTestRule.onNodeWithText("Congrats").assertDoesNotExist()
    }

    @Test
    fun reEnteringPoppedRouteClearsPoppedState() {
        val harness = setDisplayContent()
        composeTestRule.runOnIdle { harness.navigator.navigate(HelpScreen) }
        composeTestRule.waitForIdle()

        composeTestRule.runOnIdle { harness.startSwipe(progress = 0.6f) }
        composeTestRule.runOnIdle { harness.commitBack() }
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        assertTrue(harness.motion().poppedKeys.isEmpty())

        composeTestRule.runOnIdle { harness.navigator.navigate(HelpScreen) }
        composeTestRule.waitForIdle()
        assertFalse(harness.contentKeyOf(HelpScreen) in harness.motion().poppedKeys)
        composeTestRule.onNodeWithText("Help").assertIsDisplayed()
    }

    @Test
    fun programmaticNavigationDuringReleaseAbortsGestureCleanly() {
        val harness = setDisplayContent()
        composeTestRule.runOnIdle { harness.navigator.navigate(HelpScreen) }
        composeTestRule.waitForIdle()

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnUiThread { harness.startSwipe(progress = 0.5f) }
        composeTestRule.mainClock.advanceTimeBy(16)
        composeTestRule.runOnUiThread { harness.cancelBack() }
        composeTestRule.mainClock.advanceTimeBy(32)
        // Simulate tapping a toolbar Back button while the cancel spring is still running.
        composeTestRule.runOnUiThread {
            harness.navigator.goBack()
            Snapshot.sendApplyNotifications()
        }
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.mainClock.advanceTimeBy(16)

        val motion = harness.motion()
        assertTrue("Expected leavingKeys cleared on external navigation", motion.leavingKeys.isEmpty())
        assertTrue("Expected revealedKeys cleared on external navigation", motion.revealedKeys.isEmpty())
        assertEquals(0f, motion.progress, 0.001f)

        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.waitForIdle()
        assertEquals(DeckPickerScreen, harness.navigator.currentRoute)
        composeTestRule.onNodeWithText("Root").assertIsDisplayed()
    }

    @Test
    fun commitTransformRecedesInPlaceWithoutSidewaysSlideOff() {
        val size = Size(width = 1000f, height = 2000f)
        val held =
            computeLeavingCardTransform(
                size = size,
                swipeEdge = NavigationEvent.EDGE_RIGHT,
                progress = 0.6f,
                verticalDeltaPx = 0f,
                commitSpatial = 0f,
                commitEffects = 0f,
                cornerRadiusPx = 80f,
                edgeMarginPx = 20f,
                maxVerticalShiftPx = 60f,
            )
        val committedMid =
            computeLeavingCardTransform(
                size = size,
                swipeEdge = NavigationEvent.EDGE_RIGHT,
                progress = 0.6f,
                verticalDeltaPx = 0f,
                commitSpatial = 0.5f,
                commitEffects = 0.5f,
                cornerRadiusPx = 80f,
                edgeMarginPx = 20f,
                maxVerticalShiftPx = 60f,
            )
        val committedEnd =
            computeLeavingCardTransform(
                size = size,
                swipeEdge = NavigationEvent.EDGE_RIGHT,
                progress = 0.6f,
                verticalDeltaPx = 0f,
                commitSpatial = 1f,
                commitEffects = 1f,
                cornerRadiusPx = 80f,
                edgeMarginPx = 20f,
                maxVerticalShiftPx = 60f,
            )

        // Held card shifts gently away from the right edge (negative X) within maxShiftX (1000 * 0.05 - 20 = 30px).
        assertTrue(held.translationX < 0f)
        assertTrue(held.translationX >= -30.01f)
        // Commit must NOT shove the card further sideways off the edge.
        assertEquals(held.translationX, committedMid.translationX, 0.001f)
        assertEquals(held.translationX, committedEnd.translationX, 0.001f)
        // Instead, commit gently scales down in place and fades cleanly.
        assertTrue(committedMid.scale < held.scale)
        assertEquals(COMMIT_TARGET_SCALE, committedEnd.scale, 0.001f)
        assertEquals(1f, held.alpha, 0.001f)
        assertEquals(0.5f, committedMid.alpha, 0.001f)
        assertEquals(0f, committedEnd.alpha, 0.001f)
    }

    @Test
    fun edgelessPreviewShrinksInPlaceWithZeroHorizontalShift() {
        val transform =
            computeLeavingCardTransform(
                size = Size(width = 1000f, height = 2000f),
                swipeEdge = NavigationEvent.EDGE_NONE,
                progress = 1f,
                verticalDeltaPx = 0f,
                commitSpatial = 0f,
                commitEffects = 0f,
                cornerRadiusPx = 80f,
                edgeMarginPx = 20f,
                maxVerticalShiftPx = 60f,
            )

        assertEquals(MIN_DRAG_SCALE, transform.scale, 0.001f)
        assertEquals(0f, transform.translationX, 0.001f)
        assertEquals(80f, transform.cornerRadiusPx, 0.001f)
    }
}
