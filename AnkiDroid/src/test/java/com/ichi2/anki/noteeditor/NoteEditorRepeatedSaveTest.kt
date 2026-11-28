// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki.noteeditor

import android.content.Intent
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ioDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A second Save or Ctrl+Enter while a save is running is ignored. */
@RunWith(AndroidJUnit4::class)
class NoteEditorRepeatedSaveTest : RobolectricTest() {
    @Test
    fun `repeated save while adding adds one note without an error`() =
        runTest {
            withEditor(NoteEditorLauncher.AddNote().toIntent(targetContext)) { editor ->
                editor.setFieldValueFromUi(0, "Front")
                idleMainLooper()

                editor.saveTwiceWhileFirstIsRunning(this)
                assertEquals(0, withCol { noteCount() }, "the first save should still be running")
                testScheduler.advanceUntilIdle()
                idleMainLooper()
                assertEquals(1, withCol { noteCount() })
                assertNull(editor.addNoteErrorMessage, "the ignored save must not report an error")

                // Once the first save completes, saving works again
                editor.setFieldValueFromUi(0, "Second front")
                idleMainLooper()
                editor.saveNoteWithSchemaConfirmation()
                testScheduler.advanceUntilIdle()
                idleMainLooper()
                assertEquals(2, withCol { noteCount() })
            }
        }

    private fun NoteEditorActivity.saveTwiceWhileFirstIsRunning(scope: TestScope) {
        noteEditorViewModel.ioDispatcher = StandardTestDispatcher(scope.testScheduler)
        saveNoteWithSchemaConfirmation()
        dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON))
    }

    private suspend fun TestScope.withEditor(
        intent: Intent,
        block: suspend (NoteEditorActivity) -> Unit,
    ) {
        ensureCollectionLoadIsSynchronous()
        val previousIo = ioDispatcher
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        try {
            Robolectric.buildActivity(NoteEditorActivity::class.java, intent).use { controller ->
                controller.setup()
                idleMainLooper()
                block(controller.get())
            }
        } finally {
            idleMainLooper()
            ioDispatcher = previousIo
        }
    }

    private fun idleMainLooper() = ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
}
