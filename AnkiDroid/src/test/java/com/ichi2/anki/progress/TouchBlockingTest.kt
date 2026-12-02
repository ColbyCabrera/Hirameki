// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.progress

import android.view.Window
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.withProgress
import com.ichi2.testutils.EmptyAnkiActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class TouchBlockingTest : RobolectricTest() {
    private fun Window.isTouchBlocked(): Boolean = attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0

    @Test
    fun `overlapping blockTouches keep window blocked until last holder unblocks`() {
        val controller = Robolectric.buildActivity(EmptyAnkiActivity::class.java).setup()
        saveControllerForCleanup(controller)
        val window = controller.get().window

        window.unblockTouches() // no-op on fresh window
        assertFalse(window.isTouchBlocked())

        window.blockTouches()
        window.blockTouches()
        assertTrue(window.isTouchBlocked())

        window.unblockTouches()
        assertTrue(window.isTouchBlocked(), "Window must stay blocked while another holder remains")

        window.unblockTouches()
        assertFalse(window.isTouchBlocked(), "Window must unblock once all holders release")
    }

    @Test
    fun `legacy withProgress shares touch block ref-count and unblocks on cancellation`() =
        runTest {
            val controller = Robolectric.buildActivity(EmptyAnkiActivity::class.java).setup()
            saveControllerForCleanup(controller)
            val activity = controller.get()
            val window = activity.window

            window.blockTouches()
            assertTrue(window.isTouchBlocked())

            val gate = CompletableDeferred<Unit>()
            val legacyJob =
                launch(Dispatchers.Main.immediate) {
                    activity.withProgress { gate.await() }
                }
            assertTrue(window.isTouchBlocked())

            // Cancelling legacy withProgress must release its own ref without clearing the other holder.
            legacyJob.cancelAndJoin()
            assertTrue(window.isTouchBlocked(), "Other touch-block holder must remain active")

            window.unblockTouches()
            assertFalse(window.isTouchBlocked(), "Window must unblock once all holders release")
        }
}
