// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.deckpicker.compose

import android.view.MotionEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.dialogs.compose.NetworkErrorDialog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

@RunWith(AndroidJUnit4::class)
class DeckPickerProgressDialogTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `only the button cancels`() {
        var cancelCount = 0
        composeTestRule.setContent {
            DeckPickerProgressDialog(title = "Syncing", message = "", onCancel = { cancelCount++ })
        }
        composeTestRule.onNodeWithText("Syncing").assertIsDisplayed()

        pressBack()
        tapOutside()
        composeTestRule.onNodeWithText("Syncing").assertIsDisplayed()
        assertEquals(0, cancelCount)

        composeTestRule.onNodeWithText(getResourceString(R.string.dialog_cancel)).performClick()
        assertEquals(1, cancelCount)
    }

    /** Ensures that `only the button cancels` would fail if the dialog was dismissable */
    @Test
    fun `other dialogs are dismissed by back and outside taps`() {
        composeTestRule.setContent {
            if (isShown) NetworkErrorDialog(onDismissRequest = { isShown = false }, onRetry = {})
        }
        for (dismiss in listOf(::pressBack, ::tapOutside)) {
            isShown = true
            composeTestRule.waitForIdle()
            dismiss()
            composeTestRule.waitForIdle()
            assertFalse(isShown, dismiss.name)
        }
    }

    private var isShown by mutableStateOf(false)

    private fun pressBack() = composeTestRule.runOnIdle { latestDialog().onBackPressedDispatcher.onBackPressed() }

    private fun tapOutside() =
        composeTestRule.runOnIdle {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 0, action, -100f, -100f, 0)
                latestDialog().dispatchTouchEvent(event)
                event.recycle()
            }
        }

    private fun latestDialog() = assertIs<ComponentDialog>(ShadowDialog.getLatestDialog())
}
