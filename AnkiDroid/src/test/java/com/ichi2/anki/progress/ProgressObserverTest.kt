// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.progress

import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.entryProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.ProgressContext
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.navigation.DeckPickerScreen
import com.ichi2.anki.navigation.HelpScreen
import com.ichi2.anki.navigation.LocalPredictiveBackMotion
import com.ichi2.anki.navigation.Navigator
import com.ichi2.anki.navigation.PredictiveBackMotion
import com.ichi2.anki.navigation.PredictiveBackNavDisplay
import com.ichi2.anki.navigation.rememberNavigationState
import com.ichi2.anki.navigation.toEntries
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@RunWith(AndroidJUnit4::class)
class ProgressObserverTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val activeJobs = mutableListOf<Job>()

    @After
    fun cancelActiveJobs() {
        activeJobs.forEach { it.cancel() }
        activeJobs.clear()
    }

    private fun isWindowTouchBlocked(): Boolean =
        composeTestRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0

    private fun observe(
        manager: ProgressManager<String>,
        lifecycleOwner: LifecycleOwner? = null,
    ) {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnkiDroidTheme {
                if (lifecycleOwner != null) {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        ObserveProgress(progressManager = manager, delayMillis = SHOW_DELAY) { it }
                    }
                } else {
                    ObserveProgress(progressManager = manager, delayMillis = SHOW_DELAY) { it }
                }
            }
        }
    }

    private fun startOp(
        manager: ProgressManager<String>,
        message: String? = null,
        onCancel: (() -> Unit)? = null,
        onScope: ((ProgressScope<String>) -> Unit)? = null,
    ): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        activeJobs +=
            CoroutineScope(Dispatchers.Unconfined).launch {
                manager.withProgress(message = message, onCancel = onCancel) {
                    onScope?.invoke(this)
                    gate.await()
                }
            }
        return gate
    }

    private class FakeLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
    ) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun `dialog appears after delay without Cancel when non-cancellable and dismisses on Idle`() {
        val manager = ProgressManager<String>()
        observe(manager)

        val gate = startOp(manager, message = "Loading cards")
        composeTestRule.mainClock.advanceTimeBy(300)
        assertTrue(isWindowTouchBlocked(), "Touches must be blocked immediately before dialog appears")
        composeTestRule.onNodeWithText("Loading cards").assertDoesNotExist()

        composeTestRule.mainClock.advanceTimeBy(350)
        composeTestRule.onNodeWithText("Loading cards").assertIsDisplayed()
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.dialog_cancel)).assertDoesNotExist()

        gate.complete(Unit)
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithText("Loading cards").assertDoesNotExist()
        assertFalse(isWindowTouchBlocked(), "Touches must unblock when operation completes")
    }

    @Test
    fun `quick operation within delay never flashes dialog`() {
        val manager = ProgressManager<String>()
        observe(manager)

        val gate = startOp(manager, message = "Quick op")
        composeTestRule.mainClock.advanceTimeBy(200)
        gate.complete(Unit)
        composeTestRule.mainClock.advanceTimeBy(800)

        composeTestRule.onNodeWithText("Quick op").assertDoesNotExist()
        assertFalse(isWindowTouchBlocked())
    }

    @Test
    fun `rapid Active updates do not restart anti-flash delay`() {
        val manager = ProgressManager<String>()
        observe(manager)

        lateinit var scopeRef: ProgressScope<String>
        val gate = startOp(manager, message = "Step 0", onScope = { scopeRef = it })

        composeTestRule.mainClock.advanceTimeBy(200)
        scopeRef.updateProgress(message = "Step 1")
        composeTestRule.mainClock.advanceTimeBy(200)
        scopeRef.updateProgress(message = "Step 2", amount = ProgressContext.Amount(2, 5))
        composeTestRule.mainClock.advanceTimeBy(250)

        // 650ms total elapsed: delay was NOT restarted by updates at 200ms and 400ms.
        composeTestRule.onNodeWithText("Step 2 2/5").assertIsDisplayed()
        gate.complete(Unit)
    }

    @Test
    fun `null message falls back to default processing string`() {
        val manager = ProgressManager<String>()
        observe(manager)

        val gate = startOp(manager, message = null)
        composeTestRule.mainClock.advanceTimeBy(650)
        composeTestRule.onNodeWithText(composeTestRule.activity.getString(R.string.dialog_processing)).assertIsDisplayed()
        gate.complete(Unit)
    }

    @Test
    fun `cancellable dialog shows Cancel button and invokes requestCancel`() {
        val manager = ProgressManager<String>()
        observe(manager)

        var cancelled = false
        lateinit var gate: CompletableDeferred<Unit>
        gate =
            startOp(
                manager,
                message = "Syncing",
                onCancel = {
                    cancelled = true
                    gate.complete(Unit)
                },
            )

        composeTestRule.mainClock.advanceTimeBy(650)
        composeTestRule
            .onNodeWithText(composeTestRule.activity.getString(R.string.dialog_cancel))
            .assertIsDisplayed()
            .performClick()
        composeTestRule.mainClock.advanceTimeBy(50)

        assertTrue(cancelled)
        composeTestRule.onNodeWithText("Syncing").assertDoesNotExist()
    }

    @Test
    fun `leaving composition releases touch block immediately`() {
        val manager = ProgressManager<String>()
        var mounted by mutableStateOf(true)
        composeTestRule.setContent {
            AnkiDroidTheme {
                if (mounted) {
                    ObserveProgress(progressManager = manager, delayMillis = SHOW_DELAY) { it }
                }
            }
        }

        val gate = startOp(manager, message = "Active")
        composeTestRule.waitForIdle()
        assertTrue(isWindowTouchBlocked())

        composeTestRule.runOnIdle { mounted = false }
        composeTestRule.waitForIdle()
        assertFalse(isWindowTouchBlocked(), "Disposing observer must release window touch block")
        gate.complete(Unit)
    }

    @Test
    fun `lifecycle stop releases touch block and completed op does not show dialog on restart`() {
        val manager = ProgressManager<String>()
        val lifecycleOwner = FakeLifecycleOwner()
        observe(manager, lifecycleOwner)

        val gate = startOp(manager, message = "Backgrounded op")
        composeTestRule.mainClock.advanceTimeBy(650)
        composeTestRule.onNodeWithText("Backgrounded op").assertIsDisplayed()
        assertTrue(isWindowTouchBlocked())

        composeTestRule.runOnUiThread { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        composeTestRule.mainClock.advanceTimeBy(50)
        assertFalse(isWindowTouchBlocked())
        composeTestRule.onNodeWithText("Backgrounded op").assertDoesNotExist()

        gate.complete(Unit)
        composeTestRule.runOnUiThread { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertFalse(isWindowTouchBlocked())
        composeTestRule.onNodeWithText("Backgrounded op").assertDoesNotExist()
    }

    @Test
    fun `stopping mid-delay cancels show and restarting while active shows dialog after delay`() {
        val manager = ProgressManager<String>()
        val lifecycleOwner = FakeLifecycleOwner()
        observe(manager, lifecycleOwner)

        val gate = startOp(manager, message = "Resumed op")
        composeTestRule.mainClock.advanceTimeBy(300)
        assertTrue(isWindowTouchBlocked())
        composeTestRule.onNodeWithText("Resumed op").assertDoesNotExist()

        composeTestRule.runOnUiThread { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        composeTestRule.mainClock.advanceTimeBy(500)
        assertFalse(isWindowTouchBlocked())
        composeTestRule.onNodeWithText("Resumed op").assertDoesNotExist()

        composeTestRule.runOnUiThread { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertTrue(isWindowTouchBlocked())
        composeTestRule.onNodeWithText("Resumed op").assertDoesNotExist()

        composeTestRule.mainClock.advanceTimeBy(550)
        composeTestRule.onNodeWithText("Resumed op").assertIsDisplayed()
        gate.complete(Unit)
    }

    @Test
    fun `already visible dialog restores immediately across configuration change without 600ms gap`() {
        val manager = ProgressManager<String>()
        val restorationTester = StateRestorationTester(composeTestRule)
        composeTestRule.mainClock.autoAdvance = false
        restorationTester.setContent {
            AnkiDroidTheme {
                ObserveProgress(progressManager = manager, delayMillis = SHOW_DELAY) { it }
            }
        }

        val gate = startOp(manager, message = "Rotating")
        composeTestRule.mainClock.advanceTimeBy(650)
        composeTestRule.onNodeWithText("Rotating").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithText("Rotating").assertIsDisplayed()

        gate.complete(Unit)
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.onNodeWithText("Rotating").assertDoesNotExist()
    }

    @Test
    fun `active progress blocks back and prevents predictive back shrink even when observed above NavDisplay`() {
        val manager = ProgressManager<String>()
        lateinit var navigator: Navigator
        lateinit var backDispatcher: OnBackPressedDispatcher
        lateinit var motion: PredictiveBackMotion

        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            AnkiDroidTheme {
                backDispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                val navigationState =
                    rememberNavigationState(startRoute = DeckPickerScreen, topLevelRoutes = setOf(DeckPickerScreen))
                navigator = remember(navigationState) { Navigator(navigationState) }

                // Intentionally above PredictiveBackNavDisplay to verify PRIORITY_OVERLAY wins.
                ObserveProgress(progressManager = manager, delayMillis = SHOW_DELAY) { it }

                val provider =
                    entryProvider {
                        entry<DeckPickerScreen> { Text("ROOT") }
                        entry<HelpScreen> {
                            motion = checkNotNull(LocalPredictiveBackMotion.current)
                            Text("HELP")
                        }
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

        composeTestRule.runOnUiThread { navigator.navigate(HelpScreen) }
        composeTestRule.mainClock.advanceTimeBy(500)
        assertEquals(HelpScreen, navigator.currentRoute)

        val gate = startOp(manager, message = "Busy")
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithText("Busy").assertDoesNotExist()

        composeTestRule.runOnUiThread {
            backDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            backDispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        composeTestRule.mainClock.advanceTimeBy(50)
        assertEquals(0f, motion.progress, "Predictive back shrink must not start while progress is active")
        assertTrue(motion.leavingKeys.isEmpty(), "Screen must not enter leaving state while progress is active")

        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeTestRule.mainClock.advanceTimeBy(50)
        assertEquals(HelpScreen, navigator.currentRoute, "Back press must not pop screen while progress is active")

        gate.complete(Unit)
        composeTestRule.mainClock.advanceTimeBy(50)
        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeTestRule.mainClock.advanceTimeBy(500)
        assertEquals(DeckPickerScreen, navigator.currentRoute)
    }

    companion object {
        private val SHOW_DELAY = 600.milliseconds
    }
}
