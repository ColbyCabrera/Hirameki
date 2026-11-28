// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki.noteeditor

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.multimedia.MultimediaActivity
import com.ichi2.anki.multimedia.MultimediaActivity.Companion.MULTIMEDIA_ARGS_EXTRA
import com.ichi2.anki.multimedia.MultimediaActivityExtra
import com.ichi2.anki.multimedia.MultimediaBottomSheet
import com.ichi2.compat.CompatHelper.Companion.getSerializableCompat
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(AndroidJUnit4::class)
class NoteEditorMultimediaActionTest : RobolectricTest() {
    @Test
    fun `attachment choice waits for busy collection instead of being dropped`() =
        runTest {
            ensureCollectionLoadIsSynchronous()
            val previousIo = ioDispatcher
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            try {
                val intent = NoteEditorLauncher.AddNote().toIntent(targetContext)
                Robolectric.buildActivity(NoteEditorActivity::class.java, intent).use { controller ->
                    controller.setup()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                    val activity = controller.get()

                    // Pause IO so getCurrentMultimediaEditableNote() suspends as when the collection is busy.
                    ioDispatcher = StandardTestDispatcher(testScheduler)

                    activity.handleMultimediaActions(fieldIndex = 0)
                    activity.multimediaViewModel.setMultimediaAction(
                        MultimediaBottomSheet.MultimediaAction.SELECT_AUDIO_RECORDING,
                    )
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                    assertNull(
                        shadowOf(activity).nextStartedActivity,
                        "Recorder should wait while collection work is pending",
                    )

                    testScheduler.advanceUntilIdle()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    val started = assertNotNull(shadowOf(activity).nextStartedActivity)
                    assertEquals(MultimediaActivity::class.java.name, started.component?.className)
                }
            } finally {
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                ioDispatcher = previousIo
            }
        }

    @Test
    fun `reopening multimedia actions on another field replaces the previous subscription`() =
        runTest {
            ensureCollectionLoadIsSynchronous()
            val previousIo = ioDispatcher
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            try {
                val intent = NoteEditorLauncher.AddNote().toIntent(targetContext)
                Robolectric.buildActivity(NoteEditorActivity::class.java, intent).use { controller ->
                    controller.setup()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                    val activity = controller.get()

                    activity.handleMultimediaActions(fieldIndex = 0)
                    activity.handleMultimediaActions(fieldIndex = 1)
                    activity.multimediaViewModel.setMultimediaAction(
                        MultimediaBottomSheet.MultimediaAction.SELECT_AUDIO_RECORDING,
                    )
                    testScheduler.advanceUntilIdle()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    val started = assertNotNull(shadowOf(activity).nextStartedActivity)
                    assertEquals(MultimediaActivity::class.java.name, started.component?.className)
                    val args =
                        assertNotNull(
                            started.extras?.getSerializableCompat<MultimediaActivityExtra>(
                                MULTIMEDIA_ARGS_EXTRA,
                            ),
                        )
                    assertEquals(1, args.index)
                    assertNull(shadowOf(activity).nextStartedActivity, "Previous field subscription must be cancelled")
                }
            } finally {
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                ioDispatcher = previousIo
            }
        }
}
