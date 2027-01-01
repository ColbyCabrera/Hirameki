// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.ui.compose

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.core.os.LocaleListCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.ui.compose.shareddecks.DownloadStatus
import com.ichi2.anki.ui.compose.shareddecks.DownloadUiState
import com.ichi2.anki.ui.compose.shareddecks.SharedDecksDownloadScreen
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import com.ichi2.anki.ui.compose.theme.LocalMonospaceFontFamily
import com.ichi2.anki.ui.compose.theme.RobotoMono
import com.ichi2.anki.ui.compose.theme.Vazirmatn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class CongratsScreenTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    override fun tearDown() {
        super.tearDown()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    @Config(qualifiers = "fa-w600dp-h1280dp")
    fun persianLocaleWithArabicScriptFontOnUsesVazirmatnForCountdown() {
        Prefs.putBoolean(R.string.arabic_script_font_key, true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nextReviewLabel = context.getString(R.string.next_review_in)
        val formattedZero = "%02d:%02d:%02d".format(Locale.forLanguageTag("fa"), 0L, 0L, 0L)

        composeTestRule.setContent {
            CongratsScreen(
                onNavigateUp = {},
                onDeckOptions = {},
                onCustomStudy = {},
                timeUntilNextDay = 0L,
            )
        }

        val labelStyle = composeTestRule.onNodeWithText(nextReviewLabel).resolvedTextStyle()
        val timerStyle = composeTestRule.onNodeWithText(formattedZero).resolvedTextStyle()

        assertEquals(Vazirmatn, labelStyle.fontFamily)
        assertEquals(Vazirmatn, timerStyle.fontFamily)
        assertEquals("tnum", timerStyle.fontFeatureSettings)
    }

    @Test
    @Config(qualifiers = "fa-w600dp-h1280dp")
    fun persianLocaleWithArabicScriptFontOffKeepsRobotoMonoForCountdown() {
        Prefs.putBoolean(R.string.arabic_script_font_key, false)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nextReviewLabel = context.getString(R.string.next_review_in)
        val formattedZero = "%02d:%02d:%02d".format(Locale.forLanguageTag("fa"), 0L, 0L, 0L)

        composeTestRule.setContent {
            CongratsScreen(
                onNavigateUp = {},
                onDeckOptions = {},
                onCustomStudy = {},
                timeUntilNextDay = 0L,
            )
        }

        assertEquals(RobotoMono, composeTestRule.onNodeWithText(nextReviewLabel).resolvedTextStyle().fontFamily)
        assertEquals(RobotoMono, composeTestRule.onNodeWithText(formattedZero).resolvedTextStyle().fontFamily)
    }

    @Test
    @Config(qualifiers = "en-w600dp-h1280dp")
    fun englishLocaleKeepsRobotoMonoForCountdown() {
        Prefs.putBoolean(R.string.arabic_script_font_key, true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nextReviewLabel = context.getString(R.string.next_review_in)

        composeTestRule.setContent {
            CongratsScreen(
                onNavigateUp = {},
                onDeckOptions = {},
                onCustomStudy = {},
                timeUntilNextDay = 0L,
            )
        }

        assertEquals(RobotoMono, composeTestRule.onNodeWithText(nextReviewLabel).resolvedTextStyle().fontFamily)
        assertEquals(RobotoMono, composeTestRule.onNodeWithText("00:00:00").resolvedTextStyle().fontFamily)
    }

    @Test
    @Config(qualifiers = "fa-w600dp-h1280dp")
    fun sharedDecksDownloadScreenUsesVazirmatnInPersianWhenEnabled() {
        Prefs.putBoolean(R.string.arabic_script_font_key, true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val downloadingLabel = context.getString(R.string.download_status_downloading)
        val activeLabel = context.getString(R.string.download_status_active)

        composeTestRule.mainClock.autoAdvance = false
        var providedFont = RobotoMono
        composeTestRule.setContent {
            AnkiDroidTheme {
                providedFont = LocalMonospaceFontFamily.current
                SharedDecksDownloadScreen(
                    state =
                        DownloadUiState(
                            fileName = "test.apkg",
                            progress = 50f,
                            status = DownloadStatus.Downloading,
                        ),
                    onNavigateUp = {},
                    onIntent = {},
                )
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()

        assertEquals(Vazirmatn, providedFont)
        assertEquals(Vazirmatn, composeTestRule.onNodeWithText(downloadingLabel).resolvedTextStyle().fontFamily)
        assertEquals(Vazirmatn, composeTestRule.onNodeWithText(activeLabel).resolvedTextStyle().fontFamily)
    }

    private fun SemanticsNodeInteraction.resolvedTextStyle(): TextStyle {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(action?.invoke(results) == true)
        return results.single().layoutInput.style
    }
}
