// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki.noteeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.multimedia.MultimediaActivity
import com.ichi2.anki.multimedia.MultimediaBottomSheet.MultimediaAction.SELECT_AUDIO_RECORDING
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(AndroidJUnit4::class)
class NoteEditorMultimediaActionTest : RobolectricTest() {
    @Test
    fun `attachment choice made while the collection is busy is not dropped`() =
        runTest {
            ensureCollectionLoadIsSynchronous()
            val previousIo = ioDispatcher
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            try {
                val intent = NoteEditorLauncher.AddNote().toIntent(targetContext)
                Robolectric.buildActivity(NoteEditorActivity::class.java, intent).use { controller ->
                    controller.setup()
                    idleMainLooper()
                    val activity = controller.get()

                    // Pause collection work, as if the collection were busy
                    ioDispatcher = StandardTestDispatcher(testScheduler)
                    activity.handleMultimediaActions(fieldIndex = 0)
                    activity.multimediaViewModel.setMultimediaAction(SELECT_AUDIO_RECORDING)
                    idleMainLooper()
                    assertNull(shadowOf(activity).nextStartedActivity, "the note is still loading")

                    testScheduler.advanceUntilIdle()
                    idleMainLooper()
                    assertEquals(MultimediaActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
                }
            } finally {
                idleMainLooper()
                ioDispatcher = previousIo
            }
        }

    private fun idleMainLooper() = ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
}
