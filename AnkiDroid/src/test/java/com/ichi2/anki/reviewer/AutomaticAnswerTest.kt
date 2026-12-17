// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2021 David Allison <davidallisongithub@gmail.com>

package com.ichi2.anki.reviewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.reviewer.AutomaticAnswer.AutomaticallyAnswered
import com.ichi2.testutils.EmptyApplication
import com.ichi2.testutils.JvmTest
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.MatcherAssert.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.runUiThreadTasksIncludingDelayedTasks

@RunWith(AndroidJUnit4::class)
@Config(application = EmptyApplication::class)
class AutomaticAnswerTest : JvmTest() {
    @Test
    fun disableWorks() {
        val answer = validAnswer(automaticallyAnsweredMock())
        answer.enable()

        answer.delayedShowQuestion(0)
        answer.delayedShowAnswer(0)

        assertThat("it should have messages", answer.timeoutHandler.hasMessages(0), equalTo(true))
        assertThat("answer should be enabled", answer.isDisabled, equalTo(false))

        answer.disable()

        assertThat("it should not have messages", answer.timeoutHandler.hasMessages(0), equalTo(false))
        assertThat("answer should be disabled", answer.isDisabled, equalTo(true))
    }

    @Test
    fun noExecutionIfTimerIsZero_issue8923() {
        val answer =
            AutomaticAnswer(
                target = automaticallyAnsweredMock(),
                settings =
                    AutomaticAnswerSettings(
                        secondsToShowQuestionFor = 0.0,
                        secondsToShowAnswerFor = 0.0,
                    ),
            )

        answer.scheduleAutomaticDisplayQuestion(10)

        assertThat("no messages even if delay provided", answer.timeoutHandler.hasMessages(0), equalTo(false))

        answer.scheduleAutomaticDisplayAnswer(10)

        assertThat("no messages even if delay provided", answer.timeoutHandler.hasMessages(0), equalTo(false))
    }

    @Test
    fun testEnableDisable() {
        val answer = validAnswer(automaticallyAnsweredMock(), enable = false)
        assertThat("answer should be disabled", answer.isDisabled, equalTo(true))
        answer.enable()
        assertThat("answer should be enabled", answer.isDisabled, equalTo(false))
        answer.disable()
        assertThat("answer should be disabled", answer.isDisabled, equalTo(true))
    }

    /** Ensures [disableStopsImmediateCallAnswer] can fail */
    @Test
    fun immediateCall() {
        val answerValue = AutoAnswerMock()
        val answer = validAnswer(answerValue)

        answer.scheduleAutomaticDisplayAnswer()
        waitForTaskCompletion()
        assertThat("answer should be shown", answerValue.answerShown)

        answer.scheduleAutomaticDisplayQuestion()
        waitForTaskCompletion()
        assertThat("question should be shown", answerValue.questionShown)
    }

    @Test
    fun disableStopsImmediateCallAnswer() {
        val answerValue = AutoAnswerMock()
        val answer = validAnswer(answerValue)
        answer.scheduleAutomaticDisplayAnswer()
        answer.disable()
        assertThat("call did not complete early", answerValue.answerShown, equalTo(false))
        waitForTaskCompletion()
        assertThat("call not executed due to disable", answerValue.answerShown, equalTo(false))
    }

    @Test
    fun disableStopsImmediateCallQuestion() {
        val answerValue = AutoAnswerMock()
        val answer = validAnswer(answerValue)
        answer.scheduleAutomaticDisplayQuestion()
        answer.disable()
        assertThat("call did not complete early", answerValue.questionShown, equalTo(false))
        waitForTaskCompletion()
        assertThat("call not executed due to disable", answerValue.questionShown, equalTo(false))
    }

    @Test
    fun `updateSettings replaces config, cancels pending tasks, and keeps enabled state`() {
        val answerValue = AutoAnswerMock()
        val answer = validAnswer(answerValue, enable = true)
        answer.scheduleAutomaticDisplayAnswer()

        val updated =
            AutomaticAnswerSettings(
                answerAction = AutomaticAnswerAction.ANSWER_GOOD,
                secondsToShowQuestionFor = 2.0,
                secondsToShowAnswerFor = 4.0,
            )
        answer.updateSettings(updated)

        assertThat("settings updated", answer.settings, equalTo(updated))
        assertThat("still enabled after update", answer.isEnabled(), equalTo(true))
        waitForTaskCompletion()
        assertThat("previously scheduled task was cancelled", answerValue.answerShown, equalTo(false))

        // Rescheduling after updateSettings must work (hasPlayedSounds was reset) and pass updated action
        answer.scheduleAutomaticDisplayAnswer()
        waitForTaskCompletion()
        assertThat("rescheduled task fires with new settings", answerValue.answerShown, equalTo(true))

        answer.scheduleAutomaticDisplayQuestion()
        waitForTaskCompletion()
        assertThat("question action uses updated answerAction", answerValue.lastAction, equalTo(AutomaticAnswerAction.ANSWER_GOOD))
    }

    private fun waitForTaskCompletion() {
        runUiThreadTasksIncludingDelayedTasks()
    }

    private fun validAnswer(
        automaticallyAnswered: AutomaticallyAnswered? = null,
        enable: Boolean = true,
    ): AutomaticAnswer {
        var automaticAnswerHandle: AutomaticAnswer? = null

        val automaticAnswerHandler =
            object : AutomaticallyAnswered {
                override fun automaticShowAnswer() {
                    automaticAnswerHandle?.simulateCardFlip()
                    automaticallyAnswered?.automaticShowAnswer()
                }

                override fun automaticShowQuestion(action: AutomaticAnswerAction) {
                    automaticAnswerHandle?.simulateCardFlip()
                    automaticallyAnswered?.automaticShowQuestion(action)
                }
            }
        return AutomaticAnswer(
            target = automaticAnswerHandler,
            settings =
                AutomaticAnswerSettings(
                    secondsToShowQuestionFor = 10.0,
                    secondsToShowAnswerFor = 10.0,
                ),
        ).apply {
            automaticAnswerHandle = this
            if (enable) {
                this.enable()
            }
        }
    }

    private class AutoAnswerMock(
        var answerShown: Boolean = false,
        var questionShown: Boolean = false,
        var lastAction: AutomaticAnswerAction? = null,
    ) : AutomaticallyAnswered {
        override fun automaticShowAnswer() {
            answerShown = true
        }

        override fun automaticShowQuestion(action: AutomaticAnswerAction) {
            questionShown = true
            lastAction = action
        }
    }

    private fun automaticallyAnsweredMock(): AutomaticallyAnswered = mock()
}
