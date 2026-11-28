// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki.noteeditor

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anim.ActivityTransitionAnimation.Direction.DEFAULT
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ioDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class NoteEditorRepeatedSaveTest : RobolectricTest() {
    @Test
    fun `second Ctrl+Enter does not close the editor while the first save is running`() = saveEditTwice { pressCtrlEnter() }

    @Test
    fun `Ctrl+Enter does not close the editor while a Save tap is running`() = saveEditTwice { saveNoteWithSchemaConfirmation() }

    @Test
    fun `repeated Save while adding a note only adds one note`() =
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
                    activity.setFieldValueFromUi(0, "First note")
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    val pausedIo = StandardTestDispatcher(testScheduler)
                    activity.noteEditorViewModel.ioDispatcher = pausedIo

                    activity.saveNoteWithSchemaConfirmation()
                    val firstJob = assertNotNull(activity.saveNoteJob)
                    assertTrue(firstJob.isActive, "First save should be in flight")

                    activity.pressCtrlEnter()
                    assertSame(firstJob, activity.saveNoteJob, "Second save must be ignored while first is running")

                    testScheduler.advanceUntilIdle()
                    firstJob.join()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    assertEquals(1, withCol { noteCount() }, "Repeated Save must not add duplicate notes")

                    // Subsequent save after completion must succeed normally.
                    activity.setFieldValueFromUi(0, "Second note")
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                    activity.saveNoteWithSchemaConfirmation()
                    val secondJob = assertNotNull(activity.saveNoteJob)
                    testScheduler.advanceUntilIdle()
                    secondJob.join()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    assertEquals(2, withCol { noteCount() }, "A subsequent Save after completion must add the next note")
                }
            } finally {
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                ioDispatcher = previousIo
            }
        }

    private fun saveEditTwice(firstSave: NoteEditorActivity.() -> Unit) =
        runTest {
            ensureCollectionLoadIsSynchronous()
            val previousIo = ioDispatcher
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            try {
                val note = addBasicNote("Front", "Back")
                val intent =
                    NoteEditorLauncher
                        .EditCard(
                            note.firstCard().id,
                            DEFAULT,
                            inCardBrowserActivity = false,
                        ).toIntent(targetContext)
                Robolectric.buildActivity(NoteEditorActivity::class.java, intent).use { controller ->
                    controller.setup()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                    val activity = controller.get()
                    activity.setFieldValueFromUi(0, "Edited front")
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    val pausedIo = StandardTestDispatcher(testScheduler)
                    activity.noteEditorViewModel.ioDispatcher = pausedIo

                    activity.firstSave()
                    val firstJob = assertNotNull(activity.saveNoteJob)
                    assertTrue(firstJob.isActive, "First save should be in flight")

                    activity.pressCtrlEnter()
                    assertSame(firstJob, activity.saveNoteJob, "Second save must be ignored while first is running")
                    assertFalse(activity.isFinishing, "The editor closed while the first save was still running")

                    testScheduler.advanceUntilIdle()
                    firstJob.join()
                    ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

                    assertTrue(activity.isFinishing, "The editor should close after the first save finishes")
                    assertEquals("Edited front", withCol { getNote(note.id).fields[0] })
                }
            } finally {
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
                ioDispatcher = previousIo
            }
        }

    private fun NoteEditorActivity.pressCtrlEnter() {
        dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON))
    }
}
