// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2023 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.cardviewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.CardUtils
import com.ichi2.anki.cardviewer.MediaErrorBehavior.CONTINUE_MEDIA
import com.ichi2.anki.cardviewer.MediaErrorBehavior.RETRY_MEDIA
import com.ichi2.anki.cardviewer.MediaErrorBehavior.STOP_MEDIA
import com.ichi2.anki.cardviewer.SingleCardSide.BACK
import com.ichi2.anki.libanki.AvTag
import com.ichi2.anki.libanki.SoundOrVideoTag
import com.ichi2.anki.libanki.TemplateManager
import com.ichi2.anki.libanki.TtsPlayer
import com.ichi2.anki.reviewer.CardSide
import com.ichi2.testutils.JvmTest
import com.ichi2.testutils.TestException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.coVerifySequence
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.equalTo
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class CardMediaPlayerTest : JvmTest() {
    internal val tagPlayer: SoundTagPlayer =
        mockk<SoundTagPlayer>().also {
            every { it.stop() } just runs
        }
    internal val ttsPlayer: TtsPlayer = mockk<TtsPlayer>()
    internal val onMediaGroupCompleted: (CardSide) -> Unit =
        mockk<(CardSide) -> Unit>().also {
            every { it.invoke(any()) } answers { }
        }

    @Test
    fun `no sounds fires completed listener`() =
        runSoundPlayerTest(
            answers = emptyList(),
            questions = emptyList(),
        ) {
            playAllAndWait(BACK)

            verifyNoSoundsPlayed()
        }

    @Test
    fun singleSoundSuccess() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("abc.mp3")),
        ) {
            playAllAndWait()

            coVerify(exactly = 1) { tagPlayer.play(SoundOrVideoTag("abc.mp3"), any()) }
            coVerify(exactly = 0) { ttsPlayer.play(any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `back is not played on front`() =
        runSoundPlayerTest(
            answers = listOf(SoundOrVideoTag("abc.mp3")),
        ) {
            playAllAndWait()

            verifyNoSoundsPlayed()
        }

    @Test
    fun `front is not played on back`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("abc.mp3")),
        ) {
            playAllAndWait(BACK)

            verifyNoSoundsPlayed()
        }

    @Test
    fun `replay - front may be played on back`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("front.mp3")),
            answers = listOf(SoundOrVideoTag("back.mp3")),
            replayQuestion = true,
        ) {
            replayAllAndWait(BACK)

            coVerifyOrder {
                tagPlayer.play(SoundOrVideoTag("front.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("back.mp3"), any())
            }
        }

    @Test
    fun `replay when replayQuestion is false`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("front.mp3")),
            answers = listOf(SoundOrVideoTag("back.mp3")),
            replayQuestion = false,
        ) {
            replayAllAndWait(BACK)

            coVerifyOrder {
                tagPlayer.play(SoundOrVideoTag("back.mp3"), any())
            }
        }

    @Test
    fun `onMediaGroupCompleted is called after exception`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("aa.mp3")),
        ) {
            coEvery { tagPlayer.play(any(), any()) } throws TestException("test")

            playAllAndWait()

            coVerify(exactly = 1) { tagPlayer.play(any(), any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `replay calls play twice`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("aa.mp3"), SoundOrVideoTag("bb.mp3")),
        ) {
            coEvery { tagPlayer.play(any(), any()) } throws MediaException(RETRY_MEDIA)

            playAllAndWait()

            coVerifySequence {
                tagPlayer.stop()
                tagPlayer.play(SoundOrVideoTag("aa.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("aa.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("bb.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("bb.mp3"), any())
            }

            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `stop stops playback and calls completed listener`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("aa.mp3"), SoundOrVideoTag("bb.mp3")),
        ) {
            coEvery { tagPlayer.play(any(), any()) } throws MediaException(STOP_MEDIA)

            playAllAndWait()

            coVerifySequence {
                tagPlayer.stop()
                tagPlayer.play(SoundOrVideoTag("aa.mp3"), any())
            }

            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `continue continues playback and calls completed listener`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("aa.mp3"), SoundOrVideoTag("bb.mp3")),
        ) {
            coEvery { tagPlayer.play(any(), any()) } throws MediaException(CONTINUE_MEDIA)

            playAllAndWait()

            coVerifySequence {
                tagPlayer.stop()
                tagPlayer.play(SoundOrVideoTag("aa.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("bb.mp3"), any())
            }

            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `retry playing single sound`() =
        runSoundPlayerTest {
            coEvery { tagPlayer.play(any(), any()) } throws MediaException(RETRY_MEDIA)

            playOneAndWait(SoundOrVideoTag("a.mp3"))

            coVerifySequence {
                tagPlayer.stop()
                tagPlayer.play(SoundOrVideoTag("a.mp3"), any())
                tagPlayer.play(SoundOrVideoTag("a.mp3"), any())
            }
        }

    @Test
    fun `video respects autoplay off`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("video.mp4")),
            autoplay = false,
        ) {
            autoplayAllForSide(SingleCardSide.FRONT.toCardSide())
            playAvTagsJob?.join()

            coVerify(exactly = 0) { tagPlayer.play(any(), any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `video respects autoplay on`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("video.mp4")),
            autoplay = true,
        ) {
            autoplayAllForSide(SingleCardSide.FRONT.toCardSide())
            playAvTagsJob?.join()

            coVerify(exactly = 1) { tagPlayer.play(SoundOrVideoTag("video.mp4"), any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `manual replay plays video even if autoplay is off`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("video.mp4")),
            autoplay = false,
        ) {
            replayAllAndWait(SingleCardSide.FRONT)

            coVerify(exactly = 1) { tagPlayer.play(SoundOrVideoTag("video.mp4"), any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `playAllForSide manual plays video even if autoplay is off`() =
        runSoundPlayerTest(
            questions = listOf(SoundOrVideoTag("video.mp4")),
            autoplay = false,
        ) {
            playAllAndWait(SingleCardSide.FRONT, isAutomaticPlayback = false)

            coVerify(exactly = 1) { tagPlayer.play(SoundOrVideoTag("video.mp4"), any()) }
            ensureOnMediaGroupCompletedCalled()
        }

    @Test
    fun `enqueueAutoplay superseded by setCardMedia never plays stale or next card answer audio`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val cardMediaPlayer =
                CardMediaPlayer(
                    soundTagPlayer = tagPlayer,
                    ttsPlayer = CompletableDeferred(ttsPlayer),
                    mediaErrorListener = mockk(),
                    dispatcher = testDispatcher,
                )
            val config = CardSoundConfig(autoplay = true, replayQuestion = false, deckId = 1L)
            cardMediaPlayer.setCardMedia(
                questionAvTags = listOf(SoundOrVideoTag("c1_q.mp3")),
                answerAvTags = listOf(SoundOrVideoTag("c1_a.mp3")),
                config = config,
            )

            // Simulate Card 1 question audio slow to stop when ShowAnswer fires
            cardMediaPlayer.playAvTagsJob = launch(testDispatcher) { withContext(NonCancellable) { delay(1_000) } }
            cardMediaPlayer.enqueueAutoplay(CardSide.ANSWER, token = 1L)
            testScheduler.runCurrent()

            // Immediately rate Card 1 and load Card 2 before Card 1's question audio finishes stopping
            cardMediaPlayer.setCardMedia(
                questionAvTags = listOf(SoundOrVideoTag("c2_q.mp3")),
                answerAvTags = listOf(SoundOrVideoTag("c2_a.mp3")),
                config = config,
            )
            cardMediaPlayer.enqueueAutoplay(CardSide.QUESTION, token = 2L)
            testScheduler.advanceUntilIdle()

            coVerify(exactly = 0) { tagPlayer.play(SoundOrVideoTag("c1_a.mp3"), any()) }
            coVerify(exactly = 0) { tagPlayer.play(SoundOrVideoTag("c2_a.mp3"), any()) }
            coVerify(exactly = 1) { tagPlayer.play(SoundOrVideoTag("c2_q.mp3"), any()) }
        }

    @Test
    fun `cancelled playback from replay or disable does not fire premature completion`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val completions = mutableListOf<Pair<CardSide, Long>>()
            val gate = CompletableDeferred<Unit>()
            coEvery { tagPlayer.play(SoundOrVideoTag("q.mp3"), any()) } coAnswers { gate.await() }

            val cardMediaPlayer =
                CardMediaPlayer(
                    soundTagPlayer = tagPlayer,
                    ttsPlayer = CompletableDeferred(ttsPlayer),
                    mediaErrorListener = mockk(),
                    dispatcher = testDispatcher,
                ).apply {
                    setOnMediaGroupCompletedWithTokenListener { side, token -> completions.add(side to token) }
                    setCardMedia(
                        questionAvTags = listOf(SoundOrVideoTag("q.mp3")),
                        answerAvTags = emptyList(),
                        config = CardSoundConfig(autoplay = true, replayQuestion = false, deckId = 1L),
                    )
                }

            cardMediaPlayer.enqueueAutoplay(CardSide.QUESTION, token = 1L)
            testScheduler.runCurrent()

            // Disabling cancels the active playback and must not report MediaFinished
            cardMediaPlayer.setEnabled(false)
            testScheduler.advanceUntilIdle()
            assertThat("disabled playback emitted no completion", completions.isEmpty(), equalTo(true))

            // Re-enable, start autoplay, then supersede with Replay: only Replay's completion fires
            cardMediaPlayer.setEnabled(true)
            cardMediaPlayer.enqueueAutoplay(CardSide.QUESTION, token = 1L)
            testScheduler.runCurrent()
            cardMediaPlayer.enqueueReplayAll(SingleCardSide.FRONT, token = 1L)
            testScheduler.runCurrent()
            assertThat("superseded autoplay emitted no premature completion", completions.isEmpty(), equalTo(true))

            gate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertThat("replay fired a single completion once finished", completions, equalTo(listOf(CardSide.QUESTION to 1L)))

            // Tapping an inline clip mid-autoplay suppresses the cancelled autoplay and completes once the clip ends
            completions.clear()
            val singleClipGate = CompletableDeferred<Unit>()
            coEvery { tagPlayer.play(SoundOrVideoTag("q.mp3"), any()) } coAnswers { singleClipGate.await() }

            cardMediaPlayer.enqueueAutoplay(CardSide.QUESTION, token = 2L)
            testScheduler.runCurrent()
            cardMediaPlayer.enqueuePlayAt(CardSide.QUESTION, index = 0, completionSide = CardSide.QUESTION, token = 2L)
            testScheduler.runCurrent()
            assertThat("inline clip superseding autoplay emitted no premature completion", completions.isEmpty(), equalTo(true))

            singleClipGate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertThat("inline clip resolved auto-advance wait once finished", completions, equalTo(listOf(CardSide.QUESTION to 2L)))
        }

    @Test
    fun `SoundTagPlayer stop does not block caller while media thread is busy`() {
        val player = SoundTagPlayer(soundUriBase = "file:///", videoPlayer = mockk(relaxed = true))
        val busyStarted = CountDownLatch(1)
        val releaseBusy = CountDownLatch(1)
        val stopCompleted = CountDownLatch(1)
        try {
            val handlerField = SoundTagPlayer::class.java.getDeclaredField("mediaPlayerHandler")
            handlerField.isAccessible = true
            val handler = handlerField.get(player) as android.os.Handler

            handler.post {
                busyStarted.countDown()
                releaseBusy.await()
            }
            assertThat("media thread entered busy task", busyStarted.await(5, TimeUnit.SECONDS), equalTo(true))

            val caller =
                Thread {
                    player.stop()
                    stopCompleted.countDown()
                }.apply { start() }

            // Must finish while releaseBusy is still held (a blocking stop() would time out here)
            assertThat(
                "stop() returned while media thread remained blocked",
                stopCompleted.await(1, TimeUnit.SECONDS),
                equalTo(true),
            )
            caller.join(1_000)
        } finally {
            releaseBusy.countDown()
            player.release()
        }
    }

    private fun verifyNoSoundsPlayed() {
        coVerify(exactly = 0) { tagPlayer.play(any(), any()) }
        coVerify(exactly = 0) { ttsPlayer.play(any()) }
        ensureOnMediaGroupCompletedCalled()
    }

    private fun ensureOnMediaGroupCompletedCalled() {
        verify(exactly = 1) { onMediaGroupCompleted.invoke(any()) }
    }

    private suspend fun CardMediaPlayer.playAllAndWait(
        side: SingleCardSide = SingleCardSide.FRONT,
        isAutomaticPlayback: Boolean = false,
    ) {
        this.playAllForSide(side.toCardSide(), isAutomaticPlayback)
        playAvTagsJob?.join()
    }

    private suspend fun CardMediaPlayer.replayAllAndWait(side: SingleCardSide) {
        this.replayAll(side)
        playAvTagsJob?.join()
    }

    private suspend fun CardMediaPlayer.playOneAndWait(tag: AvTag) {
        playOne(tag)
        playAvTagsJob?.join()
    }

    suspend fun CardMediaPlayer.setup(
        questions: List<AvTag>,
        answers: List<AvTag>,
        replayQuestion: Boolean?,
        autoplay: Boolean?,
    ) {
        val card = addBasicNote().firstCard()
        mockkObject(card)

        every { card.renderOutput(any()) } answers {
            TemplateManager.TemplateRenderContext.TemplateRenderOutput(
                questionText = "",
                answerText = "",
                questionAvTags = questions,
                answerAvTags = answers,
                css = "",
            )
        }

        if (replayQuestion != null) {
            updateDeckConfig(CardUtils.getDeckIdForCard(card)) {
                replayq = replayQuestion
            }
        }
        if (autoplay != null) {
            updateDeckConfig(CardUtils.getDeckIdForCard(card)) {
                this.autoplay = autoplay
            }
        }

        this.loadCardAvTags(card)
    }
}

/**
 *
 * @param autoplay [CardSoundConfig.autoplay]
 * @param replayQuestion [CardSoundConfig.replayQuestion]
 */
fun CardMediaPlayerTest.runSoundPlayerTest(
    questions: List<AvTag> = emptyList(),
    answers: List<AvTag> = emptyList(),
    replayQuestion: Boolean? = null,
    autoplay: Boolean? = null,
    testBody: suspend CardMediaPlayer.() -> Unit,
) = runTest {
    val cardMediaPlayer =
        CardMediaPlayer(
            soundTagPlayer = tagPlayer,
            ttsPlayer = CompletableDeferred(ttsPlayer),
            mediaErrorListener = mockk(),
        )
    cardMediaPlayer.setOnMediaGroupCompletedListener(onMediaGroupCompleted)
    assertThat("can play sounds", cardMediaPlayer.isEnabled)
    cardMediaPlayer.setup(questions, answers, replayQuestion, autoplay)
    testBody(cardMediaPlayer)
}
