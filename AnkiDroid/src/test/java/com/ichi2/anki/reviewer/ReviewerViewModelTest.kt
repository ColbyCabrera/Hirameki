// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.libanki.sched.SetDueDateDays
import com.ichi2.anki.libanki.undoAvailable
import com.ichi2.anki.servicelayer.NoteService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.withContext
import net.ankiweb.rsdroid.BackendException
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.not
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/**
 * Tests for [ReviewerViewModel].
 *
 * These tests require [CollectionStorageMode.IN_MEMORY_WITH_MEDIA] because the ViewModel
 * accesses the media directory during card loading.
 */
@RunWith(AndroidJUnit4::class)
class ReviewerViewModelTest : RobolectricTest() {
    // Must use IN_MEMORY_WITH_MEDIA to provide media directory access
    override fun getCollectionStorageMode() = CollectionStorageMode.IN_MEMORY_WITH_MEDIA

    @Test
    fun `initial state has empty counts`() =
        runTest {
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            // When there are no cards, the review should finish
            val state = viewModel.state.first()
            assertThat("No cards means review is finished", state.isFinished, equalTo(true))
            assertThat("New count should be 0", state.newCount, equalTo(0))
            assertThat("Learn count should be 0", state.learnCount, equalTo(0))
            assertThat("Review count should be 0", state.reviewCount, equalTo(0))
        }

    @Test
    fun `card loads successfully when cards exist`() =
        runTest {
            // Add a card so there's something to review
            addBasicNote("Front", "Back")

            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat(
                "Review should not be finished when cards exist",
                state.isFinished,
                equalTo(false),
            )
            assertThat("New count should be 1", state.newCount, equalTo(1))
        }

    @Test
    fun `video tags render as inline video in reviewer html`() =
        runTest {
            addBasicNote("Front [sound:test.mp4]", "Back")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat(
                "Video tags should render as inline video",
                state.questionHtml,
                containsString("<video"),
            )
            assertThat(
                "Video tags should include the file name for JS playback",
                state.questionHtml,
                containsString("data-file=\"test.mp4\""),
            )
            assertThat(
                "Video tags should report completion through the WebView",
                state.questionHtml,
                containsString("videoended:q:0"),
            )
            assertThat(
                "Video tags should not fall back to replay buttons",
                state.questionHtml,
                not(containsString("href=playsound:q:0")),
            )
        }

    @Test
    fun `audio tags remain replay buttons in reviewer html`() =
        runTest {
            addBasicNote("Front [sound:test.mp3]", "Back")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat(
                "Audio tags should still render replay links",
                state.questionHtml,
                containsString("href=\"playsound:q:0\""),
            )
            assertThat(
                "Audio tags should render the shared replay button wrapper",
                state.questionHtml,
                containsString("class=\"replay-button soundLink\""),
            )
            assertThat(
                "Audio tags should render the historical triangle play icon",
                state.questionHtml,
                containsString("class=\"play-action\""),
            )
            assertThat(
                "Audio tags should paint the icon from currentColor",
                state.questionHtml,
                containsString("fill=\"currentColor\""),
            )
            assertThat(
                "Audio tags should not hardcode icon colors in the markup",
                state.questionHtml,
                not(containsString("fill=\"black\"")),
            )
            assertThat(
                "Audio tags should not render inline video",
                state.questionHtml,
                not(containsString("<video")),
            )
        }

    @Test
    fun `video autoplay emits javascript when autoplay is enabled`() =
        runTest {
            addBasicNote("Front [sound:test.mp4]", "Back")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)

            viewModel.evalCommand.test {
                assertThat(
                    "No JavaScript should be queued before the scheduler runs",
                    awaitItem().isEmpty(),
                    equalTo(true),
                )
                testScheduler.advanceUntilIdle()
                advanceRobolectricLooper()

                val script = awaitItem().single().script
                assertThat(
                    "Autoplay should wait until the DOM is ready",
                    script,
                    containsString("document.readyState"),
                )
                assertThat(
                    "Autoplay should target the inline video element",
                    script,
                    containsString("video.play();"),
                )
                assertThat(
                    "Autoplay should target the card video file",
                    script,
                    containsString("test.mp4"),
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `auto advance hears each side before its media finishes`() =
        runTest {
            addBasicNote("Front", "Back")
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), StandardTestDispatcher(testScheduler))

            viewModel.autoAdvanceSignals.test {
                testScheduler.advanceUntilIdle()
                advanceRobolectricLooper()
                assertThat(awaitItem(), equalTo(AutoAdvanceSignal.SideShown(CardSide.QUESTION, waitsForMedia = true, token = 1L)))
                assertThat(awaitItem(), equalTo(AutoAdvanceSignal.MediaFinished(CardSide.QUESTION, token = 1L)))

                viewModel.onEvent(ReviewerEvent.ShowAnswer)
                testScheduler.advanceUntilIdle()
                advanceRobolectricLooper()
                assertThat(awaitItem(), equalTo(AutoAdvanceSignal.SideShown(CardSide.ANSWER, waitsForMedia = true, token = 1L)))
                assertThat(awaitItem(), equalTo(AutoAdvanceSignal.MediaFinished(CardSide.ANSWER, token = 1L)))
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `undo with nothing to undo shows a message instead of crashing`() =
        runTest {
            assertFalse(col.undoAvailable(), "a new collection has nothing to undo")
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), StandardTestDispatcher(testScheduler))

            viewModel.effect.test {
                viewModel.onEvent(ReviewerEvent.Undo)
                advanceUntilIdle()
                advanceRobolectricLooper()

                while (awaitItem() != ReviewerEffect.ShowSnackbar(TR.actionsNothingToUndo())) {
                    // ignore effects from loading the (empty) queue
                }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a typed number answer asks for the number keyboard`() =
        runTest {
            addBasicWithTypingNote("Front", "<b>42</b>")

            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            assertThat(viewModel.state.first().typedAnswerIsNumber, equalTo(true))
        }

    @Test
    fun `a typed text answer keeps the text keyboard`() =
        runTest {
            addBasicWithTypingNote("Front", "forty-two")

            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            assertThat(viewModel.state.first().typedAnswerIsNumber, equalTo(false))
        }

    @Test
    fun `isUnsignedNumber matches only unsigned numbers`() {
        for (number in listOf("0", "42", "3.14", "3,14", "7.", " 8 ", "<b>9</b>")) {
            assertThat(number, isUnsignedNumber(number), equalTo(true))
        }
        for (other in listOf(null, "", "-1", "1a", "1.2.3", ".5", "one", "1<br>2", "<div>1</div><div>2</div>")) {
            assertThat(other.toString(), isUnsignedNumber(other), equalTo(false))
        }
    }

    @Test
    fun `typed answer is updated via event`() =
        runTest {
            addBasicNote()
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            viewModel.onEvent(ReviewerEvent.OnTypedAnswerChanged("test answer"))

            val state = viewModel.state.first()
            assertThat("Typed answer should be updated", state.typedAnswer, equalTo("test answer"))
        }

    @Test
    fun `whiteboard state is updated via event`() =
        runTest {
            addBasicNote()
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            viewModel.onEvent(ReviewerEvent.OnWhiteboardStateChanged(true))

            val state = viewModel.state.first()
            assertThat("Whiteboard should be enabled", state.isWhiteboardEnabled, equalTo(true))

            viewModel.onEvent(ReviewerEvent.OnWhiteboardStateChanged(false))

            val state2 = viewModel.state.first()
            assertThat("Whiteboard should be disabled", state2.isWhiteboardEnabled, equalTo(false))
        }

    @Test
    fun `initial card load sets cardDisplayIndex to 1`() =
        runTest {
            addBasicNote("Front 1", "Back 1")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)

            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat(
                "Initial card load should set cardDisplayIndex to 1",
                state.cardDisplayIndex,
                equalTo(1L),
            )
        }

    @Test
    fun `answering a card increments cardDisplayIndex`() =
        runTest {
            addBasicNote("Front 1", "Back 1")
            addBasicNote("Front 2", "Back 2")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)

            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Initial cardDisplayIndex is 1",
                viewModel.state.first().cardDisplayIndex,
                equalTo(1L),
            )

            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.EASY))
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Answering card increments cardDisplayIndex to 2",
                viewModel.state.first().cardDisplayIndex,
                equalTo(2L),
            )
        }

    @Test
    fun `a rating sent while question audio is still stopping is not dropped and does not wait for audio`() =
        runTest {
            val rated = addBasicNote("Front 1", "Back 1").firstCard().id
            addBasicNote("Front 2", "Back 2")
            val viewModel = viewModelWithAnswerShownWhileAudioStops()

            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            testScheduler.runCurrent()

            assertThat("rating completed without waiting for the 1s audio delay", currentTime, equalTo(0L))
            assertThat("the rating was recorded", col.getCard(rated).reps, equalTo(1))
            assertThat("the next card is shown", viewModel.state.value.cardDisplayIndex, equalTo(2L))

            settle()
        }

    @Test
    fun `a double-tapped rating does not grade the next card unseen`() =
        runTest {
            addBasicNote("Front 1", "Back 1")
            val next = addBasicNote("Front 2", "Back 2").firstCard().id
            addBasicNote("Front 3", "Back 3")
            val viewModel = viewModelWithAnswerShownWhileAudioStops()

            repeat(2) { viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD)) }
            settle()

            assertThat("the next card was not graded", col.getCard(next).reps, equalTo(0))
            assertThat("the next card is shown", viewModel.state.value.cardDisplayIndex, equalTo(2L))
        }

    @Test
    fun `a rating before showing the answer or after unanswer does not grade the card`() =
        runTest {
            val first = addBasicNote("Front 1", "Back 1").firstCard().id
            addBasicNote("Front 2", "Back 2")
            val viewModel = loadedViewModel()

            // Stale tap arriving when answer is not shown (e.g. before Compose recomposes on card change)
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()
            assertThat("card was not graded while answer is hidden", col.getCard(first).reps, equalTo(0))

            // UnanswerCard sent before RateCard runs first in FIFO order, so RateCard skips
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()
            viewModel.onEvent(ReviewerEvent.UnanswerCard)
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()
            assertThat("card was not graded after UnanswerCard", col.getCard(first).reps, equalTo(0))
            assertThat("answer is hidden", viewModel.state.value.isAnswerShown, equalTo(false))
            assertThat("card remains on screen", viewModel.state.value.cardDisplayIndex, equalTo(1L))
        }

    @Test
    fun `rateCard followed by unanswerCard executes in FIFO order and grades the card`() =
        runTest {
            val first = addBasicNote("Front 1", "Back 1").firstCard().id
            addBasicNote("Front 2", "Back 2")
            val viewModel = loadedViewModel()
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()

            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            viewModel.onEvent(ReviewerEvent.UnanswerCard)
            settle()

            assertThat("first card was graded", col.getCard(first).reps, equalTo(1))
            assertThat("next card is shown", viewModel.state.value.cardDisplayIndex, equalTo(2L))
        }

    @Test
    fun `reload or tag update queued before a stale rating prevents grading`() =
        runTest {
            val first = addBasicNote("Front 1", "Back 1").firstCard().id
            addBasicNote("Front 2", "Back 2")
            val viewModel = loadedViewModel()
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()

            viewModel.updateNoteTags(setOf("updated_tag"))
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()

            assertThat("stale rating after tag reload was skipped", col.getCard(first).reps, equalTo(0))
            assertThat(
                "tag update persisted",
                col
                    .getCard(first)
                    .note(col)
                    .tags
                    .contains("updated_tag"),
                equalTo(true),
            )
            assertThat("card stayed on same display index", viewModel.state.value.cardDisplayIndex, equalTo(1L))
            assertThat("answer is hidden after reload", viewModel.state.value.isAnswerShown, equalTo(false))
        }

    @Test
    fun `finishing the final card clears answer state and allows undo without stalling`() =
        runTest {
            val only = addBasicNote("Front 1", "Back 1").firstCard().id
            val viewModel = loadedViewModel()
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()

            // No _effect collector attached: actor must still finish cleanly with non-torn state
            // EASY graduates a new card out of today's queue (GOOD keeps it in learning).
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.EASY))
            settle()

            val finished = viewModel.state.value
            assertThat("phase is Finished", finished.phase, equalTo(CardPhase.Finished))
            assertThat("isFinished is true", finished.isFinished, equalTo(true))
            assertThat("isAnswerShown is cleared", finished.isAnswerShown, equalTo(false))
            assertThat("currentCard is null", viewModel.currentCard, equalTo(null))
            assertThat("currentQueueState is null", viewModel.currentQueueState, equalTo(null))

            // Reloading while already finished keeps phase Finished without emitting effects
            viewModel.effect.test {
                viewModel.onEvent(ReviewerEvent.ReloadCard)
                settle()
                assertThat("remains Finished", viewModel.state.value.phase, equalTo(CardPhase.Finished))
                expectNoEvents()
            }

            // Undo from Finished still restores the card with a strictly higher display index
            viewModel.onEvent(ReviewerEvent.Undo)
            settle()
            assertThat("review resumed after undo", viewModel.state.value.isFinished, equalTo(false))
            assertThat("original card restored", viewModel.currentCard?.id, equalTo(only))
            assertThat("display index advanced past 1", viewModel.state.value.cardDisplayIndex, equalTo(2L))
        }

    @Test
    fun `reloading after set due date moves card out of queue shows the next leading card`() =
        runTest {
            val card1 = addBasicNote("Front 1", "Back 1").firstCard().id
            val card2 = addBasicNote("Front 2", "Back 2").firstCard().id
            val card3 = addBasicNote("Front 3", "Back 3").firstCard().id
            val viewModel = loadedViewModel()
            assertThat("starts on card 1", viewModel.currentCard?.id, equalTo(card1))

            // #285: move card 1 out of today's queue via Set Due Date, then reload via both
            // ReloadCard (opExecuted path) and SetDueDateConfirmed
            col.sched.setDueDate(listOf(card1), SetDueDateDays("5"))
            viewModel.onEvent(ReviewerEvent.ReloadCard)
            viewModel.onEvent(ReviewerEvent.SetDueDateConfirmed(1))
            settle()

            assertThat("card 2 is now displayed", viewModel.currentCard?.id, equalTo(card2))
            assertThat("display index incremented once for the new card", viewModel.state.value.cardDisplayIndex, equalTo(2L))

            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()

            assertThat("card 2 (the displayed card) was graded", col.getCard(card2).reps, equalTo(1))
            assertThat("card 1 was not graded", col.getCard(card1).reps, equalTo(0))
            assertThat("card 3 is now displayed and untouched", viewModel.currentCard?.id, equalTo(card3))
            assertThat("card 3 was not graded", col.getCard(card3).reps, equalTo(0))
        }

    @Test
    fun `reloading after moving the only card out of queue finishes review`() =
        runTest {
            val only = addBasicNote("Front 1", "Back 1").firstCard().id
            val viewModel = loadedViewModel()

            col.sched.setDueDate(listOf(only), SetDueDateDays("5"))
            viewModel.onEvent(ReviewerEvent.SetDueDateConfirmed(1))
            settle()

            assertThat("review finished when queue became empty", viewModel.state.value.isFinished, equalTo(true))
            assertThat("no stale card remains", viewModel.currentCard, equalTo(null))
        }

    @Test
    fun `same-card reload retains cardDisplayIndex and study timer`() =
        runTest {
            addBasicNote("Front 1", "Back 1")
            val viewModel = loadedViewModel()
            val originalTimerStarted = viewModel.currentCard!!.timerStarted

            viewModel.currentCard!!.timerStarted = originalTimerStarted - 5_000L
            val expectedTimerStarted = viewModel.currentCard!!.timerStarted

            viewModel.onEvent(ReviewerEvent.ReloadCard)
            viewModel.onEvent(ReviewerEvent.ReloadCard)
            settle()

            assertThat("cardDisplayIndex retained on same-card reload", viewModel.state.value.cardDisplayIndex, equalTo(1L))
            assertThat("timerStarted preserved on same-card reload", viewModel.currentCard!!.timerStarted, equalTo(expectedTimerStarted))
        }

    @Test
    fun `reloading the same card after returning from the editor re-arms auto-advance`() =
        runTest {
            addBasicNote("Front", "Back")
            val viewModel = loadedViewModel()

            viewModel.autoAdvanceSignals.test {
                viewModel.onEvent(ReviewerEvent.ReloadCard)
                settle()

                assertThat(
                    awaitItem(),
                    equalTo(AutoAdvanceSignal.SideShown(CardSide.QUESTION, waitsForMedia = false, token = 1L)),
                )
                expectNoEvents()
            }
        }

    /**
     * Shows the answer while the question's audio is slow to stop (as `MediaPlayer.prepare()` can
     * be), leaving the question's playback job still stopping after the answer buttons appear (#284).
     */
    private fun TestScope.viewModelWithAnswerShownWhileAudioStops(): ReviewerViewModel {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
        testScheduler.advanceUntilIdle()
        advanceRobolectricLooper()

        viewModel.cardMediaPlayer.playAvTagsJob = launch(testDispatcher) { withContext(NonCancellable) { delay(1_000) } }
        viewModel.onEvent(ReviewerEvent.ShowAnswer)
        testScheduler.runCurrent()
        assertThat("answer buttons are visible", viewModel.state.value.isAnswerShown, equalTo(true))
        return viewModel
    }

    @Test
    fun `answering same card in 1-card deck increments cardDisplayIndex`() =
        runTest {
            addBasicNote("Front 1", "Back 1")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)

            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Initial cardDisplayIndex is 1",
                viewModel.state.first().cardDisplayIndex,
                equalTo(1L),
            )

            // Rating AGAIN keeps the same card in the learning queue
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.AGAIN))
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Repeating same card increments cardDisplayIndex to 2",
                viewModel.state.first().cardDisplayIndex,
                equalTo(2L),
            )
        }

    @Test
    fun `reloading card retains cardDisplayIndex`() =
        runTest {
            addBasicNote("Front 1", "Back 1")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)

            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Initial cardDisplayIndex is 1",
                viewModel.state.first().cardDisplayIndex,
                equalTo(1L),
            )

            viewModel.onEvent(ReviewerEvent.ReloadCard)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            assertThat(
                "Reloading same card keeps cardDisplayIndex at 1",
                viewModel.state.first().cardDisplayIndex,
                equalTo(1L),
            )
        }

    @Test
    fun `initialDeckId selects target deck before loading first card`() =
        runTest {
            addBasicNote("Default Deck Front", "Back")
            val otherDeckId = addDeck("OtherDeck")
            val otherCardId =
                addBasicNote(
                    "Other Deck Front",
                    "Back",
                ).firstCard().apply { did = otherDeckId }.also { col.updateCard(it) }.id

            val viewModel =
                ReviewerViewModel(
                    ApplicationProvider.getApplicationContext(),
                    StandardTestDispatcher(testScheduler),
                    initialDeckId = otherDeckId,
                )
            settle()

            assertThat("selected deck switched to initialDeckId", col.decks.selected(), equalTo(otherDeckId))
            assertThat("state deckId matches selected deck", viewModel.state.value.deckId, equalTo(otherDeckId))
            assertThat("first card comes from target deck", viewModel.currentCard?.id, equalTo(otherCardId))
        }

    @Test
    fun `toggleMark updates reviewer state after note is marked`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            assertThat("Note should start unmarked", NoteService.isMarked(note), equalTo(false))
            assertThat("State should start unmarked", viewModel.state.value.isMarked, equalTo(false))

            viewModel.onEvent(ReviewerEvent.ToggleMark)
            advanceRobolectricLooper()

            val reloadedNote = col.getNote(note.id)
            assertThat(
                "Note should be marked after toggle",
                NoteService.isMarked(reloadedNote),
                equalTo(true),
            )
            assertThat(
                "State should reflect marked note",
                viewModel.state.value.isMarked,
                equalTo(true),
            )
        }

    @Test
    fun `toggleMark uses canonical mark state instead of flipping reviewer state`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            NoteService.toggleMark(note)

            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            assertThat("State should start marked", viewModel.state.value.isMarked, equalTo(true))

            mockkObject(NoteService)
            try {
                coEvery {
                    NoteService.toggleMark(note = any(), handler = viewModel)
                } answers { }
                coEvery { NoteService.isMarked(note = any()) } returns true

                viewModel.onEvent(ReviewerEvent.ToggleMark)
                advanceRobolectricLooper()

                assertThat(
                    "State should follow the canonical note mark state",
                    viewModel.state.value.isMarked,
                    equalTo(true),
                )
            } finally {
                unmockkObject(NoteService)
            }
        }

    @Test
    fun `toggleMark leaves reviewer state unchanged when note toggle fails`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            mockkObject(NoteService)
            try {
                coEvery {
                    NoteService.toggleMark(note = any(), handler = viewModel)
                } throws IllegalStateException("toggle failed")

                viewModel.onEvent(ReviewerEvent.ToggleMark)
                advanceRobolectricLooper()

                val reloadedNote = col.getNote(note.id)
                assertThat(
                    "Note should remain unmarked after failure",
                    NoteService.isMarked(reloadedNote),
                    equalTo(false),
                )
                assertThat(
                    "State should remain unchanged after failure",
                    viewModel.state.value.isMarked,
                    equalTo(false),
                )
            } finally {
                unmockkObject(NoteService)
            }
        }

    @Test
    fun `showAnswer updates state correctly`() =
        runTest {
            addBasicNote("Front", "Back")
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            // Initially answer should not be shown
            var state = viewModel.state.first()
            assertThat("Answer should not be shown initially", state.isAnswerShown, equalTo(false))

            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            state = viewModel.state.first()
            assertThat(
                "Answer should be shown after ShowAnswer event",
                state.isAnswerShown,
                equalTo(true),
            )
            assertThat(
                "Next times should be populated",
                state.nextTimes.any { it.isNotEmpty() },
                equalTo(true),
            )
        }

    @Test
    fun `rateCard loads next card`() =
        runTest {
            // Add two cards so we can verify navigation to next
            addBasicNote("Front1", "Back1")
            addBasicNote("Front2", "Back2")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            var state = viewModel.state.first()
            assertThat("Should have 2 new cards", state.newCount, equalTo(2))

            // Show answer first (required before rating)
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            // Rate the card
            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            state = viewModel.state.first()
            // After rating, we should be on the next card with answer hidden
            assertThat("Answer should be hidden after rating", state.isAnswerShown, equalTo(false))
            assertThat("New count should decrease", state.newCount, equalTo(1))
        }

    @Test
    fun `confirmDeleteNote deletes current note and loads next card`() =
        runTest {
            addBasicNote("Front1", "Back1")
            addBasicNote("Front2", "Back2")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            val initialState = viewModel.state.first()
            assertThat(
                "Initial card should be loaded before deleting",
                initialState.questionHtml,
                containsString("Front1"),
            )
            assertThat("Should have 2 new cards before deleting", initialState.newCount, equalTo(2))

            viewModel.confirmDeleteNote()
            testScheduler.advanceUntilIdle()
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat("Reviewer should continue with the next card", state.isFinished, equalTo(false))
            assertThat(
                "New count should decrease after deleting the current note",
                state.newCount,
                equalTo(1),
            )
            assertThat("The next card should be loaded", state.questionHtml, containsString("Front2"))
        }

    @Test
    fun `undoDelete restores note when undo is requested immediately from delete result`() =
        runTest {
            addBasicNote("Front1", "Back1")
            addBasicNote("Front2", "Back2")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            advanceRobolectricLooper()

            var deletedCount: Int? = null
            launch {
                viewModel.flowOfDeleteResult.collect { count ->
                    deletedCount = count
                    viewModel.undoDelete()
                    cancel()
                }
            }
            advanceUntilIdle()

            viewModel.confirmDeleteNote()
            advanceUntilIdle()
            advanceRobolectricLooper()
            advanceUntilIdle()

            val state = viewModel.state.value
            assertThat("Delete result should report one deleted note", deletedCount, equalTo(1))
            assertThat("Undo should restore the deleted note", col.noteCount(), equalTo(2))
            assertThat("Review should continue after undo", state.isFinished, equalTo(false))
        }

    @Test
    fun `undoDelete restores note after deleting the final card`() =
        runTest {
            addBasicNote("Front1", "Back1")

            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                ReviewerViewModel(ApplicationProvider.getApplicationContext(), testDispatcher)
            advanceRobolectricLooper()

            var deletedCount: Int? = null
            launch {
                viewModel.flowOfDeleteResult.collect { count ->
                    deletedCount = count
                    viewModel.undoDelete()
                    cancel()
                }
            }
            advanceUntilIdle()

            viewModel.confirmDeleteNote()
            advanceUntilIdle()
            advanceRobolectricLooper()
            advanceUntilIdle()

            val state = viewModel.state.value
            assertThat("Delete result should report one deleted note", deletedCount, equalTo(1))
            assertThat(
                "Undo should restore the deleted note even after finishing review",
                col.noteCount(),
                equalTo(1),
            )
            assertThat("Review should resume after undo", state.isFinished, equalTo(false))
        }

    @Test
    fun `card actions are blocked when review is finished`() =
        runTest {
            // Create a ViewModel with no cards (will be finished immediately)
            val viewModel = ReviewerViewModel(ApplicationProvider.getApplicationContext())
            advanceRobolectricLooper()

            val state = viewModel.state.first()
            assertThat("Review should be finished with no cards", state.isFinished, equalTo(true))

            // Try to show answer - should have no effect since isFinished is true
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            advanceRobolectricLooper()

            val stateAfter = viewModel.state.first()
            assertThat("State should remain finished", stateAfter.isFinished, equalTo(true))
            assertThat("Answer should not be shown", stateAfter.isAnswerShown, equalTo(false))
        }

    @Test
    fun `a rating refused because the card changed reloads instead of crashing`() =
        runTest {
            val cardId = addBasicNote("Front 1", "Back 1").firstCard().id
            val viewModel = loadedViewModel()
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()
            val stale = viewModel.currentQueueState!!

            // #143: the card changes while the app is in the background, as after a day cutoff
            col.sched.answerCard(col.sched.currentQueueState()!!, anki.scheduler.CardAnswer.Rating.GOOD)
            val refusal =
                assertFailsWith<BackendException> {
                    col.sched.answerCard(stale, anki.scheduler.CardAnswer.Rating.GOOD)
                }
            assertThat("the text isStaleQueueAnswer matches", refusal.isStaleQueueAnswer(), equalTo(true))
            assertThat(refusal.message, containsString("card was modified"))

            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()

            assertThat("the refused rating is not recorded", col.getCard(cardId).reps, equalTo(1))
            assertThat("the queue was reloaded", viewModel.state.value.cardDisplayIndex, equalTo(2L))
            assertThat("the reloaded card shows its question", viewModel.state.value.isAnswerShown, equalTo(false))
        }

    @Test
    fun `a rating refused because another card leads the queue reloads instead of crashing`() =
        runTest {
            addBasicNote("Front 1", "Back 1")
            addBasicNote("Front 2", "Back 2")
            val viewModel = loadedViewModel()
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
            settle()
            val stale = viewModel.currentQueueState!!
            val shownCardId = stale.topCard.id

            // another card now leads the backend's queue, as when a learning card falls due while
            // the app is in the background; suspending the shown card gets there without changing
            // its scheduling state
            col.sched.suspendCards(listOf(shownCardId))
            col.sched.currentQueueState()
            val refusal =
                assertFailsWith<BackendException> {
                    col.sched.answerCard(stale, anki.scheduler.CardAnswer.Rating.GOOD)
                }
            assertThat("the text isStaleQueueAnswer matches", refusal.isStaleQueueAnswer(), equalTo(true))
            assertThat(refusal.message, containsString("not at top of queue"))
            // the refusal dropped the backend's cached queue; rebuild it so the other card leads again
            col.sched.currentQueueState()

            viewModel.onEvent(ReviewerEvent.RateCard(anki.scheduler.CardAnswer.Rating.GOOD))
            settle()

            assertThat("the refused rating is not recorded", col.getCard(shownCardId).reps, equalTo(0))
            assertThat("the card now leading is shown", viewModel.currentCard?.id, not(equalTo(shownCardId)))
            assertThat("it shows its question", viewModel.state.value.isAnswerShown, equalTo(false))
        }

    @Test
    fun `other backend errors from a rating are not treated as a stale queue`() {
        fun backendError(text: String?) = mockk<BackendException> { every { message } returns text }
        assertThat(backendError("CardNotFound").isStaleQueueAnswer(), equalTo(false))
        assertThat(backendError(null).isStaleQueueAnswer(), equalTo(false))
    }

    private fun kotlinx.coroutines.test.TestScope.loadedViewModel(): ReviewerViewModel {
        val viewModel =
            ReviewerViewModel(ApplicationProvider.getApplicationContext(), StandardTestDispatcher(testScheduler))
        settle()
        return viewModel
    }

    private fun kotlinx.coroutines.test.TestScope.settle() {
        testScheduler.advanceUntilIdle()
        advanceRobolectricLooper()
    }
}
