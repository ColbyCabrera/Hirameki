// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2021 Mike Hardy <github@mikehardy.net>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.collection.OpChanges
import com.ichi2.anim.ActivityTransitionAnimation
import com.ichi2.anki.cardviewer.Gesture
import com.ichi2.anki.cardviewer.GestureProcessor
import com.ichi2.anki.cardviewer.ViewerCommand
import com.ichi2.anki.libanki.Consts
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.sched.SetDueDateDays
import com.ichi2.anki.pages.CongratsPage
import com.ichi2.anki.reviewer.AutomaticAnswer
import com.ichi2.anki.reviewer.AutomaticAnswerAction
import com.ichi2.anki.reviewer.AutomaticAnswerAction.Companion.answerAction
import com.ichi2.anki.reviewer.AutomaticAnswerSettings
import com.ichi2.anki.reviewer.Axis
import com.ichi2.anki.reviewer.Binding
import com.ichi2.anki.reviewer.CardSide
import com.ichi2.anki.reviewer.ReviewerBinding
import com.ichi2.anki.reviewer.ReviewerEvent
import com.ichi2.anki.reviewer.compose.CardTouchGesture
import com.ichi2.anki.utils.ext.addBinding
import junit.framework.TestCase.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowMediaPlayer
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for [Reviewer] activity.
 *
 * Note: Many tests were removed because they were written for the legacy View-based Reviewer
 * and don't work with the new Compose-based architecture. Tests should be added to
 * [com.ichi2.anki.reviewer.ReviewerViewModelTest] for ViewModel behavior or use
 * Compose testing for UI behavior.
 */
@RunWith(AndroidJUnit4::class)
class ReviewerTest : RobolectricTest() {
    override fun getCollectionStorageMode() = CollectionStorageMode.IN_MEMORY_WITH_MEDIA

    @Test
    fun testAddNoteAnimation() {
        // Arrange
        val reviewer = startRegularActivity<Reviewer>()
        val fromGesture = Gesture.SWIPE_DOWN

        // Act
        reviewer.addNote(fromGesture)

        // Assert
        val shadowApplication =
            Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
        val intent = shadowApplication.nextStartedActivity
        val fragmentBundle = intent.getBundleExtra(NoteEditorActivity.FRAGMENT_ARGS_EXTRA)
        val actualAnimation =
            BundleCompat.getParcelable(
                fragmentBundle!!,
                AnkiActivity.FINISH_ANIMATION_EXTRA,
                ActivityTransitionAnimation.Direction::class.java,
            )
        val expectedAnimation =
            ActivityTransitionAnimation.getInverseTransition(
                AbstractFlashcardViewer.getAnimationTransitionFromGesture(fromGesture),
            )

        assertEquals(
            "Animation from swipe should be inverse to the finishing one",
            expectedAnimation,
            actualAnimation,
        )
    }

    @Test
    fun `the compose reviewer builds no legacy card WebView`() {
        addBasicNote("Front", "Back")

        val reviewer = startReviewer(this)

        // #143: it has no card frame to attach one to, and a detached WebView's renderer-loss
        // handler crashed the app
        assertNull(reviewer.webView, "no detached legacy WebView")
    }

    @Test
    fun `card commands are safe without a legacy card WebView`() {
        addBasicNote("Front", "Back")
        val reviewer = startReviewer(this)

        // each of these dereferenced the legacy card WebView, which the compose reviewer no longer builds
        listOf(
            ViewerCommand.PAGE_UP,
            ViewerCommand.PAGE_DOWN,
            ViewerCommand.SHOW_HINT,
            ViewerCommand.SHOW_ALL_HINTS,
            ViewerCommand.USER_ACTION_1,
        ).forEach { reviewer.executeCommand(it) }
        for (keyCode in listOf(KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN)) {
            reviewer.onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        }
        reviewer.scrollCurrentCardBy(100)
        reviewer.tapOnCurrentCard(10, 10)
        advanceRobolectricLooper()
    }

    @Test
    fun `a bound gesture reaches the compose reviewer`() =
        runTest {
            // #185: gestures were never connected to the compose reviewer, so none of them did anything.
            // 'Enable gestures' is left unset: gestures are on by default
            val note = addBasicNote("Front", "Back")
            ViewerCommand.FLIP_OR_ANSWER_EASE3.addBinding(getPreferences(), ReviewerBinding.fromGesture(Gesture.DOUBLE_TAP))
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            val firstCardIndex = reviewer.viewModel.state.value.cardDisplayIndex

            reviewer.onCardTouchGesture(CardTouchGesture.DoubleTap)
            advanceRobolectricLooper()
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "first double tap shows the answer")

            reviewer.onCardTouchGesture(CardTouchGesture.DoubleTap)
            advanceRobolectricLooper()
            assertEquals("second double tap answers the card", 1, note.firstCard(col).reps)
            assertNotEquals(firstCardIndex, reviewer.viewModel.state.value.cardDisplayIndex)
        }

    @Test
    fun `gestures can be turned off`() =
        runTest {
            addBasicNote("Front", "Back")
            getPreferences().edit { putBoolean(GestureProcessor.PREF_KEY, false) }
            ViewerCommand.SHOW_ANSWER.addBinding(getPreferences(), ReviewerBinding.fromGesture(Gesture.DOUBLE_TAP))
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            reviewer.onCardTouchGesture(CardTouchGesture.DoubleTap)
            advanceRobolectricLooper()

            assertFalse(reviewer.viewModel.state.value.isAnswerShown)
        }

    @Test
    fun `an unbound gesture does nothing`() =
        runTest {
            addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            reviewer.onCardTouchGesture(CardTouchGesture.DoubleTap)
            reviewer.onCardTouchGesture(CardTouchGesture.Tap(x = 50f, y = 50f, width = 100, height = 100))
            advanceRobolectricLooper()

            assertFalse(reviewer.viewModel.state.value.isAnswerShown)
        }

    @Test
    fun `show answer command updates the compose reviewer`() =
        runTest {
            // #185: shakes and the space key ran the legacy reviewer's 'show answer', which the compose UI never saw
            addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            assertTrue(reviewer.executeCommand(ViewerCommand.SHOW_ANSWER))
            advanceRobolectricLooper()
            assertTrue(reviewer.viewModel.state.value.isAnswerShown)

            assertFalse(reviewer.executeCommand(ViewerCommand.SHOW_ANSWER), "answer already shown")
        }

    @Test
    fun `bound keys reach the compose reviewer`() =
        runTest {
            // #231: the reviewer stopped reading key bindings, so remapped controller buttons did nothing
            val note = addBasicNote("Front", "Back")
            ViewerCommand.SHOW_ANSWER.addBinding(getPreferences(), keyBinding(KeyEvent.KEYCODE_J))
            ViewerCommand.FLIP_OR_ANSWER_EASE3.addBinding(getPreferences(), keyBinding(KeyEvent.KEYCODE_K))
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            assertTrue(reviewer.pressKey(KeyEvent.KEYCODE_J), "show answer key consumed")
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "bound key shows the answer")

            assertTrue(reviewer.pressKey(KeyEvent.KEYCODE_K), "answer key consumed")
            assertEquals("bound key answers the card", 1, note.firstCard(col).reps)
        }

    @Test
    fun `an answer-side key binding runs only on the answer`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            reviewer.pressKey(KeyEvent.KEYCODE_3)
            assertFalse(reviewer.viewModel.state.value.isAnswerShown, "ignored on question")
            assertEquals(0, note.firstCard(col).reps)

            reviewer.executeCommand(ViewerCommand.SHOW_ANSWER)
            advanceRobolectricLooper()
            assertTrue(reviewer.viewModel.state.value.isAnswerShown)

            assertTrue(reviewer.pressKey(KeyEvent.KEYCODE_3), "answer-side binding runs on answer")
            assertEquals(1, note.firstCard(col).reps)
        }

    @Test
    fun `key bindings are ignored while typing`() =
        runTest {
            addBasicNote("Front", "Back")
            ViewerCommand.SHOW_ANSWER.addBinding(getPreferences(), keyBinding(KeyEvent.KEYCODE_F2))
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.focusNewTextField()

            reviewer.pressKey(KeyEvent.KEYCODE_F2)

            assertFalse(reviewer.viewModel.state.value.isAnswerShown)
        }

    @Test
    fun `a focused button takes its confirm key before the bindings`() =
        runTest {
            // matches upstream: D-pad center is bound to 'Good', but a focused control gets the press first
            addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            var clicked = false
            reviewer.focusNewButton { clicked = true }

            reviewer.pressKey(KeyEvent.KEYCODE_DPAD_CENTER)

            assertTrue(clicked, "button clicked")
            assertFalse(reviewer.viewModel.state.value.isAnswerShown, "binding not run")
        }

    @Test
    fun `a new card takes focus back for the key bindings`() =
        runTest {
            addBasicNote("Front", "Back")
            addBasicNote("Front 2", "Back 2")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.focusNewButton {}

            reviewer.executeCommand(ViewerCommand.SHOW_ANSWER)
            reviewer.executeCommand(ViewerCommand.FLIP_OR_ANSWER_EASE3)
            advanceRobolectricLooper()

            assertTrue(reviewer.findViewById<ViewGroup>(R.id.root_layout).isFocused)
        }

    @Test
    fun `showing the answer takes focus back for the key bindings`() =
        runTest {
            addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.focusNewButton {}

            reviewer.executeCommand(ViewerCommand.SHOW_ANSWER)
            advanceRobolectricLooper()

            assertTrue(reviewer.findViewById<ViewGroup>(R.id.root_layout).isFocused)
        }

    @Test
    fun `resuming the same card preserves editor focus`() =
        runTest {
            addBasicNote("Front", "Back")
            ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(1, 0) }
            val controller =
                Robolectric
                    .buildActivity(Reviewer::class.java, Intent())
                    .create()
                    .start()
                    .resume()
                    .visible()
            val reviewer = controller.get()
            waitForCard(reviewer)

            val editor = EditText(reviewer)
            reviewer.focusTextField(editor)
            assertTrue(editor.isFocused, "editor focused before stop")

            controller.pause().stop()
            advanceRobolectricLooper()
            controller.restart().start().resume()
            advanceRobolectricLooper()

            assertTrue(editor.isFocused, "editor keeps focus across stop/start of the same card")
            assertFalse(reviewer.findViewById<ViewGroup>(R.id.root_layout).isFocused)
        }

    @Test
    fun `auto advance shows the answer, then moves on to the next card`() =
        runTest {
            addBasicNote("One", "Back")
            addBasicNote("Two", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.useAutoAdvance(secondsToShowQuestionFor = 3.0, secondsToShowAnswerFor = 7.0)
            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)
            val firstCard = reviewer.viewModel.state.value.cardDisplayIndex

            advanceSeconds(3)
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "answer shown")

            advanceSeconds(7)
            assertNotEquals(firstCard, reviewer.viewModel.state.value.cardDisplayIndex, "moved on to the next card")
            assertFalse(reviewer.viewModel.state.value.isAnswerShown)

            advanceSeconds(3)
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "next card's answer shown")
        }

    @Test
    fun `showing the answer restarts the auto advance timer`() =
        runTest {
            addBasicNote("One", "Back")
            addBasicNote("Two", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.useAutoAdvance(secondsToShowQuestionFor = 3.0, secondsToShowAnswerFor = 7.0)
            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)
            val firstCard = reviewer.viewModel.state.value.cardDisplayIndex

            advanceSeconds(2)
            reviewer.executeCommand(ViewerCommand.SHOW_ANSWER)
            advanceSeconds(6)
            assertEquals("answer timer started on the flip", firstCard, reviewer.viewModel.state.value.cardDisplayIndex)

            advanceSeconds(1)
            assertNotEquals(firstCard, reviewer.viewModel.state.value.cardDisplayIndex)
        }

    @Test
    fun `re-enabling auto advance on the answer schedules the next question`() =
        runTest {
            addBasicNote("Front", "Back")
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.useAutoAdvanceOnlyOnTheAnswer()
            reviewer.executeCommand(ViewerCommand.SHOW_ANSWER)
            advanceRobolectricLooper()

            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)

            assertTrue(reviewer.automaticAnswer.timeoutHandler.hasMessages(0), "next question scheduled")
        }

    @Test
    fun `returning from editor pause and reloading re-arms auto advance`() =
        runTest {
            addBasicNote("One", "Back")
            val controller =
                Robolectric
                    .buildActivity(Reviewer::class.java, Intent())
                    .create()
                    .start()
                    .resume()
                    .visible()
            val reviewer = controller.get()
            waitForCard(reviewer)
            reviewer.useAutoAdvance(secondsToShowQuestionFor = 3.0, secondsToShowAnswerFor = 7.0)
            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)

            // Simulate opening NoteEditor (pauses activity, cancelling countdown) and returning (ReloadCard)
            controller.pause()
            assertFalse(reviewer.automaticAnswer.timeoutHandler.hasMessages(0), "countdown cancelled on pause")

            controller.resume()
            reviewer.viewModel.onEvent(ReviewerEvent.ReloadCard)
            advanceRobolectricLooper()

            assertTrue(reviewer.automaticAnswer.timeoutHandler.hasMessages(0), "countdown re-armed on reload")
            advanceSeconds(3)
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "answer shown after re-armed countdown")
        }

    @Test
    fun `auto advance loads real deck options on startup`() =
        runTest {
            val firstCard = addBasicNote("One", "Back").firstCard()
            addBasicNote("Two", "Back")
            setDeckAutoAdvance(
                deckId = col.decks.selected(),
                secondsToShowQuestion = 3.0,
                secondsToShowAnswer = 5.0,
                action = AutomaticAnswerAction.ANSWER_GOOD,
            )

            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)

            advanceSeconds(3)
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "flipped using deck's 3s question timer")

            advanceSeconds(5)
            assertEquals("answered Good using deck's 5s answer timer and action", 1, col.getCard(firstCard.id).reps)
            assertFalse(reviewer.viewModel.state.value.isAnswerShown, "advanced to next card")
        }

    @Test
    fun `auto advance preserves deck options across activity recreation`() =
        runTest {
            addBasicNote("One", "Back")
            setDeckAutoAdvance(
                deckId = col.decks.selected(),
                secondsToShowQuestion = 3.0,
                secondsToShowAnswer = 5.0,
                action = AutomaticAnswerAction.ANSWER_GOOD,
            )
            val controller =
                Robolectric
                    .buildActivity(Reviewer::class.java, Intent())
                    .create()
                    .start()
                    .resume()
                    .visible()
            waitForCard(controller.get())

            controller.recreate()
            val recreated = controller.get()
            waitForCard(recreated)
            recreated.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)

            advanceSeconds(3)
            assertTrue(recreated.viewModel.state.value.isAnswerShown, "recreated activity still uses deck's 3s timer")
        }

    @Test
    fun `returning from deck options while paused updates settings and re-arms auto advance on resume`() =
        runTest {
            addBasicNote("One", "Back")
            setDeckAutoAdvance(
                deckId = col.decks.selected(),
                secondsToShowQuestion = 10.0,
                secondsToShowAnswer = 10.0,
                action = AutomaticAnswerAction.BURY_CARD,
            )
            val controller =
                Robolectric
                    .buildActivity(Reviewer::class.java, Intent())
                    .create()
                    .start()
                    .resume()
                    .visible()
            val reviewer = controller.get()
            waitForCard(reviewer)
            reviewer.executeCommand(ViewerCommand.TOGGLE_AUTO_ADVANCE)

            // DeckOptions opens (pauses Reviewer), user shortens timer to 2s, launcher fires performReload() before onResume()
            controller.pause()
            setDeckAutoAdvance(
                deckId = col.decks.selected(),
                secondsToShowQuestion = 2.0,
                secondsToShowAnswer = 10.0,
                action = AutomaticAnswerAction.BURY_CARD,
            )
            reviewer.performReload()
            advanceRobolectricLooper()
            assertFalse(reviewer.automaticAnswer.timeoutHandler.hasMessages(0), "timer waits until resumed")

            controller.resume()
            advanceRobolectricLooper()
            assertTrue(reviewer.automaticAnswer.timeoutHandler.hasMessages(0), "timer re-armed after resume")

            advanceSeconds(2)
            assertTrue(reviewer.viewModel.state.value.isAnswerShown, "flipped using updated 2s timer")
        }

    @Test
    fun `restores persisted voice playback toolbar state on startup`() =
        runTest {
            MetaDB.resetDB(targetContext)
            addBasicNote("Front", "Back")
            MetaDB.storeMicToolbarState(targetContext, Consts.DEFAULT_DECK_ID, true)

            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)

            assertTrue(reviewer.voicePlaybackViewModel.isVisible.value, "voice playback toolbar restored from MetaDB")
        }

    @Test
    fun `ACTION_VIEW with EXTRA_DECK_ID selects requested deck on startup`() =
        runTest {
            addBasicNote("Default Front", "Back")
            val otherDeckId = addDeck("TargetDeck")
            val targetCardId =
                addBasicNote("Target Front", "Back")
                    .firstCard()
                    .apply { did = otherDeckId }
                    .also { col.updateCard(it) }
                    .id

            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    putExtra(Reviewer.EXTRA_DECK_ID, otherDeckId)
                }
            val reviewer = startActivityNormallyOpenCollectionWithIntent(this@ReviewerTest, Reviewer::class.java, intent)
            waitForCard(reviewer)

            assertEquals("selected requested deck", otherDeckId, col.decks.selected())
            assertEquals("loaded card from requested deck", targetCardId, reviewer.currentCard?.id)
        }

    @Test
    fun `EXTRA_STARTED_WITH_SHORTCUT opens CongratsPage once when no cards are due`() =
        runTest {
            getPreferences().edit { putBoolean("new_congrats_screen", true) }
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    putExtra(NavigationDrawerActivity.EXTRA_STARTED_WITH_SHORTCUT, true)
                }
            val reviewer = startActivityNormallyOpenCollectionWithIntent(this@ReviewerTest, Reviewer::class.java, intent)
            advanceRobolectricLooper()

            assertTrue(reviewer.isFinishing, "reviewer finishes when queue is empty")
            val shadow = Shadows.shadowOf(reviewer)
            val launched = shadow.nextStartedActivity
            assertNotNull(launched, "CongratsPage launched for shortcut with no due cards")
            assertEquals(
                CongratsPage::class.java.name,
                launched.getStringExtra(SingleFragmentActivity.FRAGMENT_NAME_EXTRA),
            )
            assertNull(shadow.nextStartedActivity, "CongratsPage launched only once")
        }

    @Test
    fun `external opExecuted while paused coalesces and reloads card on resume`() =
        runTest {
            val card1 = addBasicNote("One", "Back").firstCard().id
            val card2 = addBasicNote("Two", "Back").firstCard().id
            val controller =
                Robolectric
                    .buildActivity(Reviewer::class.java, Intent())
                    .create()
                    .start()
                    .resume()
                    .visible()
            val reviewer = controller.get()
            waitForCard(reviewer)
            assertEquals(card1, reviewer.currentCard?.id)

            controller.pause()
            col.sched.setDueDate(listOf(card1), SetDueDateDays("5"))
            reviewer.opExecuted(OpChanges.getDefaultInstance(), handler = null)
            reviewer.opExecuted(OpChanges.getDefaultInstance(), handler = null)
            advanceRobolectricLooper()
            assertEquals("reload deferred while paused", card1, reviewer.currentCard?.id)

            controller.resume()
            advanceRobolectricLooper()
            assertEquals("reloaded leading card on resume", card2, reviewer.currentCard?.id)
        }

    @Test
    fun `a bound joystick axis reaches the compose reviewer`() =
        runTest {
            addBasicNote("Front", "Back")
            ViewerCommand.SHOW_ANSWER.addBinding(
                getPreferences(),
                ReviewerBinding(Binding.AxisButtonBinding(Axis.Y, 1f), CardSide.QUESTION),
            )
            val reviewer = startReviewer(this@ReviewerTest)
            waitForCard(reviewer)
            val motionEvent =
                mock(MotionEvent::class.java).apply {
                    whenever(getAxisValue(MotionEvent.AXIS_Y)).thenReturn(1f)
                }

            assertTrue(reviewer.onGenericMotionEvent(motionEvent))
            advanceRobolectricLooper()

            assertTrue(reviewer.viewModel.state.value.isAnswerShown)
        }

    private fun keyBinding(keyCode: Int) = ReviewerBinding(Binding.keyCode(keyCode, Binding.ModifierKeys.none()), CardSide.BOTH)

    private fun Reviewer.pressKey(keyCode: Int): Boolean {
        val pressConsumed = dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        advanceRobolectricLooper()
        return pressConsumed
    }

    private fun Reviewer.focusNewTextField() = focusTextField(EditText(this))

    private fun Reviewer.focusTextField(textField: EditText) {
        findViewById<ViewGroup>(R.id.root_layout).addView(textField)
        advanceRobolectricLooper()
        assertTrue(textField.requestFocus(), "text field focused")
        // Robolectric reports its own currentFocus rather than the view that took focus
        Shadows.shadowOf(this).setCurrentFocus(textField)
    }

    private fun Reviewer.focusNewButton(onClick: () -> Unit) {
        val button = Button(this).apply { isFocusableInTouchMode = true }
        button.setOnClickListener { onClick() }
        findViewById<ViewGroup>(R.id.root_layout).addView(button)
        advanceRobolectricLooper()
        assertTrue(button.requestFocus(), "button focused")
    }

    private fun Reviewer.useAutoAdvanceOnlyOnTheAnswer() = useAutoAdvance(secondsToShowQuestionFor = 0.0, secondsToShowAnswerFor = 5.0)

    private fun Reviewer.useAutoAdvance(
        secondsToShowQuestionFor: Double,
        secondsToShowAnswerFor: Double,
    ) {
        lifecycle.removeObserver(automaticAnswer)
        automaticAnswer =
            AutomaticAnswer(
                this,
                AutomaticAnswerSettings(AutomaticAnswerAction.BURY_CARD, secondsToShowQuestionFor, secondsToShowAnswerFor),
            )
        lifecycle.addObserver(automaticAnswer)
    }

    private fun setDeckAutoAdvance(
        deckId: DeckId,
        secondsToShowQuestion: Double,
        secondsToShowAnswer: Double,
        action: AutomaticAnswerAction,
    ) {
        val conf =
            col.decks.configDictForDeckId(deckId).apply {
                this.secondsToShowQuestion = secondsToShowQuestion
                this.secondsToShowAnswer = secondsToShowAnswer
                this.answerAction = action
            }
        col.decks.save(conf)
    }

    private fun advanceSeconds(seconds: Int) {
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        repeat(seconds) { mainLooper.idleFor(Duration.ofSeconds(1)) }
    }

    private fun waitForCard(reviewer: Reviewer) {
        advanceRobolectricLooper()
        assertTrue(
            reviewer.viewModel.state.value.questionHtml
                .isNotEmpty(),
            "card loaded",
        )
    }

    companion object {
        fun startReviewer(testClass: RobolectricTest): Reviewer = startReviewer(testClass, Reviewer::class.java)

        fun <T : Reviewer?> startReviewer(
            testClass: RobolectricTest,
            clazz: Class<T>,
        ): T =
            startActivityNormallyOpenCollectionWithIntent(testClass, clazz, Intent()).apply {
                advanceRobolectricLooper()
            }
    }
}
