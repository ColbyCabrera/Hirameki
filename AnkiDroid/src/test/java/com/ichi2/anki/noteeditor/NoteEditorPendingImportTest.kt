// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki.noteeditor

import android.os.Bundle
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.NoteEditorActivity
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.multimedia.MultimediaActivity.Companion.MULTIMEDIA_RESULT
import com.ichi2.anki.multimedia.MultimediaActivity.Companion.MULTIMEDIA_RESULT_FIELD_INDEX
import com.ichi2.anki.multimediacard.fields.AudioRecordingField
import com.ichi2.anki.multimediacard.fields.IField
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.equalTo
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class NoteEditorPendingImportTest : RobolectricTest() {
    override fun getCollectionStorageMode() = CollectionStorageMode.ON_DISK

    private lateinit var originalIoDispatcher: CoroutineDispatcher

    @Before
    override fun setUp() {
        super.setUp()
        ensureCollectionLoadIsSynchronous()
        originalIoDispatcher = ioDispatcher
        ioDispatcher = UnconfinedTestDispatcher()
        idleMainLooper()
    }

    @After
    override fun tearDown() {
        idleMainLooper()
        ioDispatcher = originalIoDispatcher
        super.tearDown()
    }

    @Test
    fun `save waits for pending media insertion when editing a note`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val cardId = withCol { note.firstCard(this).id }
            val audio = createTempAudioFile("pending-edit")
            val field =
                AudioRecordingField().apply {
                    mediaFile = audio
                    hasTemporaryMedia = true
                }

            val intent = NoteEditorLauncher.EditNoteFromPreviewer(cardId).toIntent(targetContext)
            ActivityScenario.launchActivityForResult<NoteEditorActivity>(intent).use { scenario ->
                idleMainLooper()
                var activity: NoteEditorActivity? = null
                scenario.onActivity { activity = it }
                val editor = requireNotNull(activity)

                editor.setFieldValueFromUi(0, "Edited front")
                idleMainLooper()

                ioDispatcher = StandardTestDispatcher(testScheduler)
                try {
                    editor.handleMultimediaResult(multimediaResultBundle(1, field))
                    editor.saveNoteWithSchemaConfirmation()

                    assertTrue(
                        editor.touchesBlocked(),
                        "a second Save tap must not reach the editor while the first waits",
                    )
                    assertFalse(
                        editor.isFinishing,
                        "editor must not finish before pending media import completes",
                    )

                    testScheduler.advanceUntilIdle()
                    idleMainLooper()

                    assertFalse(editor.touchesBlocked(), "touches should be restored after waiting completes")
                    assertTrue(editor.isFinishing, "editor should finish after saving")
                } finally {
                    ioDispatcher = UnconfinedTestDispatcher()
                    idleMainLooper()
                }
            }

            assertThat("the media import succeeded", withCol { media.have(field.mediaFile!!.name) }, equalTo(true))
            val savedNote = withCol { getNote(note.id) }
            assertEquals("Edited front", savedNote.fields[0])
            assertThat("the saved note includes the incoming audio", savedNote.fields[1], containsString("[sound:"))
        }

    @Test
    fun `save waits for pending media insertion when adding a new note`() =
        runTest {
            val audio = createTempAudioFile("pending-add")
            val field =
                AudioRecordingField().apply {
                    mediaFile = audio
                    hasTemporaryMedia = true
                }

            val intent = NoteEditorLauncher.AddNote().toIntent(targetContext)
            ActivityScenario.launchActivityForResult<NoteEditorActivity>(intent).use { scenario ->
                idleMainLooper()
                var activity: NoteEditorActivity? = null
                scenario.onActivity { activity = it }
                val editor = requireNotNull(activity)

                editor.setFieldValueFromUi(0, "New front")
                idleMainLooper()

                ioDispatcher = StandardTestDispatcher(testScheduler)
                try {
                    editor.handleMultimediaResult(multimediaResultBundle(1, field))
                    editor.saveNoteWithSchemaConfirmation()

                    assertTrue(editor.touchesBlocked(), "touches should be blocked while waiting for media import")
                    assertEquals(0, withCol { noteCount() }, "note must not be saved before import finishes")

                    testScheduler.advanceUntilIdle()
                    idleMainLooper()

                    assertFalse(editor.touchesBlocked(), "touches should be restored after save completes")
                } finally {
                    ioDispatcher = UnconfinedTestDispatcher()
                    idleMainLooper()
                }
            }

            assertThat("the media import succeeded", withCol { media.have(field.mediaFile!!.name) }, equalTo(true))
            val savedNote =
                withCol {
                    val noteIds = findNotes("")
                    assertEquals(1, noteIds.size)
                    getNote(noteIds.single())
                }
            assertEquals("New front", savedNote.fields[0])
            assertThat("the added note includes the incoming audio", savedNote.fields[1], containsString("[sound:"))
        }

    @Test
    fun `save waits for multiple concurrent media imports`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val cardId = withCol { note.firstCard(this).id }
            val firstField =
                AudioRecordingField().apply {
                    mediaFile = createTempAudioFile("pending-first")
                    hasTemporaryMedia = true
                }
            val secondField =
                AudioRecordingField().apply {
                    mediaFile = createTempAudioFile("pending-second")
                    hasTemporaryMedia = true
                }

            val intent = NoteEditorLauncher.EditNoteFromPreviewer(cardId).toIntent(targetContext)
            ActivityScenario.launchActivityForResult<NoteEditorActivity>(intent).use { scenario ->
                idleMainLooper()
                var activity: NoteEditorActivity? = null
                scenario.onActivity { activity = it }
                val editor = requireNotNull(activity)

                ioDispatcher = StandardTestDispatcher(testScheduler)
                try {
                    editor.handleMultimediaResult(multimediaResultBundle(0, firstField))
                    editor.handleMultimediaResult(multimediaResultBundle(1, secondField))
                    editor.saveNoteWithSchemaConfirmation()

                    assertTrue(editor.touchesBlocked(), "touches should be blocked while imports are pending")
                    assertFalse(editor.isFinishing, "editor must wait for all concurrent imports")

                    testScheduler.advanceUntilIdle()
                    idleMainLooper()

                    assertTrue(editor.isFinishing, "editor should finish once all imports and save complete")
                } finally {
                    ioDispatcher = UnconfinedTestDispatcher()
                    idleMainLooper()
                }
            }

            assertThat(withCol { media.have(firstField.mediaFile!!.name) }, equalTo(true))
            assertThat(withCol { media.have(secondField.mediaFile!!.name) }, equalTo(true))
            val savedNote = withCol { getNote(note.id) }
            assertThat(savedNote.fields[0], containsString("[sound:"))
            assertThat(savedNote.fields[1], containsString("[sound:"))
        }

    @Test
    fun `save still succeeds when a pending media import has no media file`() =
        runTest {
            val note = addBasicNote("Front", "Back")
            val cardId = withCol { note.firstCard(this).id }
            val emptyField = AudioRecordingField()

            val intent = NoteEditorLauncher.EditNoteFromPreviewer(cardId).toIntent(targetContext)
            ActivityScenario.launchActivityForResult<NoteEditorActivity>(intent).use { scenario ->
                idleMainLooper()
                var activity: NoteEditorActivity? = null
                scenario.onActivity { activity = it }
                val editor = requireNotNull(activity)

                editor.setFieldValueFromUi(0, "Updated front")
                idleMainLooper()

                ioDispatcher = StandardTestDispatcher(testScheduler)
                try {
                    editor.handleMultimediaResult(multimediaResultBundle(1, emptyField))
                    editor.saveNoteWithSchemaConfirmation()

                    assertTrue(editor.touchesBlocked())
                    assertFalse(editor.isFinishing)

                    testScheduler.advanceUntilIdle()
                    idleMainLooper()

                    assertFalse(editor.touchesBlocked())
                    assertTrue(editor.isFinishing)
                } finally {
                    ioDispatcher = UnconfinedTestDispatcher()
                    idleMainLooper()
                }
            }

            val savedNote = withCol { getNote(note.id) }
            assertEquals("Updated front", savedNote.fields[0])
            assertEquals("Back", savedNote.fields[1])
        }

    private fun createTempAudioFile(prefix: String): File =
        File.createTempFile(prefix, ".3gp", targetContext.cacheDir).apply {
            writeBytes(ByteArray(256) { it.toByte() })
        }

    private fun multimediaResultBundle(
        fieldIndex: Int,
        field: IField,
    ): Bundle =
        Bundle().apply {
            putInt(MULTIMEDIA_RESULT_FIELD_INDEX, fieldIndex)
            putSerializable(MULTIMEDIA_RESULT, field)
        }

    private fun NoteEditorActivity.touchesBlocked(): Boolean =
        window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0

    private fun idleMainLooper() {
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
    }
}
