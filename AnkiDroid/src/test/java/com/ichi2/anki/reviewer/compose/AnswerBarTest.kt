// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer.compose

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import anki.scheduler.CardAnswer
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.reviewer.AnswerButtonsAppearance
import com.ichi2.anki.settings.enums.AnswerButtonsLayout
import com.ichi2.anki.settings.enums.MoreOptionsPosition
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h914dp")
class AnswerBarTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val nextTimes = listOf("1m", "2d", "4d", "7d")
    private val ratingResIds =
        listOf(
            R.string.ease_button_again,
            R.string.ease_button_hard,
            R.string.ease_button_good,
            R.string.ease_button_easy,
        )

    @Test
    fun everyLayoutAndPositionShowsItsControlsAndAnswers() {
        var state by mutableStateOf(AnswerBarState(isAnswerShown = false, nextTimes = nextTimes))
        var appearance by mutableStateOf(AnswerButtonsAppearance())
        var showAnswerClicks = 0
        var moreOptionsClicks = 0
        val ratings = mutableListOf<CardAnswer.Rating>()

        composeTestRule.setContent {
            AnkiDroidTheme {
                AnswerBar(
                    state = state,
                    appearance = appearance,
                    onShowAnswer = { showAnswerClicks++ },
                    onRateCard = { ratings.add(it) },
                    onTypedAnswerChanged = {},
                    onMoreOptionsClick = { moreOptionsClicks++ },
                )
            }
        }

        val showAnswer = context.getString(R.string.show_answer)
        val moreOptions = context.getString(R.string.more_options)

        for (layout in AnswerButtonsLayout.entries) {
            for (position in MoreOptionsPosition.entries) {
                appearance = AnswerButtonsAppearance(layout = layout, moreOptionsPosition = position)

                // Question side
                state = state.copy(isAnswerShown = false)
                composeTestRule.waitForIdle()
                composeTestRule.onNodeWithText(showAnswer).assertIsDisplayed().performClick()
                assertMoreOptions(position, moreOptions)

                // Answer side
                state = state.copy(isAnswerShown = true)
                composeTestRule.waitForIdle()
                composeTestRule.onNodeWithText(showAnswer).assertDoesNotExist()
                composeTestRule.onNodeWithContentDescription(ratingDescription(2)).assertIsDisplayed().performClick()
                assertMoreOptions(position, moreOptions)
            }
        }

        val cases = AnswerButtonsLayout.entries.size * MoreOptionsPosition.entries.size
        assertEquals(cases, showAnswerClicks, "'Show answer' clicks")
        assertEquals(List(cases) { CardAnswer.Rating.GOOD }, ratings)
        val casesWithMoreOptionsInBar = AnswerButtonsLayout.entries.size * 2
        assertEquals(casesWithMoreOptionsInBar * 2, moreOptionsClicks, "'More options' clicks")
    }

    @Test
    fun dockedGridArrangesTwoRowsInPortrait() {
        composeTestRule.setContent {
            AnkiDroidTheme {
                AnswerBar(
                    state = AnswerBarState(isAnswerShown = true, nextTimes = nextTimes),
                    appearance = AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED_GRID),
                    onShowAnswer = {},
                    onRateCard = {},
                    onTypedAnswerChanged = {},
                    onMoreOptionsClick = {},
                )
            }
        }

        val again = ratingBounds(0)
        val hard = ratingBounds(1)
        val good = ratingBounds(2)
        val easy = ratingBounds(3)

        assertEquals(again.top, hard.top, "Again and Hard should share the top row")
        assertEquals(good.top, easy.top, "Good and Easy should share the bottom row")
        assertTrue(good.top >= again.bottom, "Second row should sit below the first row")
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp")
    fun dockedGridCollapsesToSingleRowOnCompactHeight() {
        composeTestRule.setContent {
            AnkiDroidTheme {
                AnswerBar(
                    state = AnswerBarState(isAnswerShown = true, nextTimes = nextTimes),
                    appearance = AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED_GRID),
                    onShowAnswer = {},
                    onRateCard = {},
                    onTypedAnswerChanged = {},
                    onMoreOptionsClick = {},
                )
            }
        }

        val again = ratingBounds(0)
        val easy = ratingBounds(3)

        assertEquals(again.top, easy.top, "Compact-height window should collapse 2x2 to a single row")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun allFourRatingsStayReachableAndKeepHeightParityAtLargeFontScale() {
        var state by mutableStateOf(AnswerBarState(isAnswerShown = false, nextTimes = nextTimes))
        var appearance by mutableStateOf(AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED))
        val clicked = mutableListOf<CardAnswer.Rating>()

        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2f)) {
                AnkiDroidTheme {
                    AnswerBar(
                        state = state,
                        appearance = appearance,
                        onShowAnswer = {},
                        onRateCard = { clicked.add(it) },
                        onTypedAnswerChanged = {},
                        onMoreOptionsClick = {},
                    )
                }
            }
        }

        val showAnswer = context.getString(R.string.show_answer)

        for (layout in AnswerButtonsLayout.entries) {
            clicked.clear()
            appearance = AnswerButtonsAppearance(layout = layout)

            state = state.copy(isAnswerShown = false)
            composeTestRule.waitForIdle()
            val showAnswerBounds = composeTestRule.onNodeWithText(showAnswer).getUnclippedBoundsInRoot()

            state = state.copy(isAnswerShown = true)
            composeTestRule.waitForIdle()

            for (index in ratingResIds.indices) {
                composeTestRule.onNodeWithContentDescription(ratingDescription(index)).assertIsDisplayed().performClick()
            }
            assertEquals(
                listOf(
                    CardAnswer.Rating.AGAIN,
                    CardAnswer.Rating.HARD,
                    CardAnswer.Rating.GOOD,
                    CardAnswer.Rating.EASY,
                ),
                clicked,
                "All four ratings should remain clickable in $layout at w320dp and 2x font scale",
            )

            if (layout != AnswerButtonsLayout.FLOATING) {
                val ratingsSpan = ratingBounds(3).bottom - ratingBounds(0).top
                assertEquals(
                    showAnswerBounds.height,
                    ratingsSpan,
                    "Docked question and answer controls should match height in $layout at 2x font scale",
                )
            }
        }
    }

    @Test
    fun typeInFieldIsShownInEveryLayout() {
        var appearance by mutableStateOf(AnswerButtonsAppearance())
        composeTestRule.setContent {
            AnkiDroidTheme {
                AnswerBar(
                    state =
                        AnswerBarState(
                            isAnswerShown = false,
                            nextTimes = nextTimes,
                            typeIn = TypeInAnswerState(typedAnswer = "typed", isNumber = false),
                        ),
                    appearance = appearance,
                    onShowAnswer = {},
                    onRateCard = {},
                    onTypedAnswerChanged = {},
                    onMoreOptionsClick = {},
                )
            }
        }

        for (layout in AnswerButtonsLayout.entries) {
            appearance = AnswerButtonsAppearance(layout = layout)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("typed").assertIsDisplayed()
            composeTestRule.onNodeWithText(context.getString(R.string.show_answer)).assertIsDisplayed()
        }
    }

    private fun ratingDescription(index: Int): String = "${context.getString(ratingResIds[index])}, ${nextTimes[index]}"

    private fun ratingBounds(index: Int): DpRect =
        composeTestRule.onNodeWithContentDescription(ratingDescription(index)).getUnclippedBoundsInRoot()

    private fun assertMoreOptions(
        position: MoreOptionsPosition,
        label: String,
    ) {
        val node = composeTestRule.onNodeWithContentDescription(label)
        if (position == MoreOptionsPosition.TOP_APP_BAR) {
            node.assertDoesNotExist()
        } else {
            node.assertIsDisplayed().performClick()
        }
    }
}
