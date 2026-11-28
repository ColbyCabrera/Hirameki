// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import android.widget.EditText
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.allViews
import androidx.fragment.app.DialogFragment
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.dialogs.ConfirmationDialog
import com.ichi2.anki.dialogs.LocaleSelectionDialog
import com.ichi2.anki.dialogs.LocaleSelectionDialog.Companion.KEY_SELECTED_LOCALE
import com.ichi2.anki.dialogs.LocaleSelectionDialog.Companion.REQUEST_HINT_LOCALE_SELECTION
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.NoteTypeFieldEditorContextMenuAction
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.NoteTypeFieldEditorContextMenuAction.AddLanguageHint
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.NoteTypeFieldEditorContextMenuAction.Delete
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.NoteTypeFieldEditorContextMenuAction.Reposition
import com.ichi2.anki.utils.ext.DIALOG_FRAGMENT_TAG
import com.ichi2.utils.getInputField
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.shadows.ShadowDialog
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull

/** The field editor's context menu and confirmations keep working after the activity is recreated */
@RunWith(AndroidJUnit4::class)
@SuppressLint("ThreadConstraint")
class NoteTypeFieldEditorRecreationTest : RobolectricTest() {
    private lateinit var controller: ActivityController<NoteTypeFieldEditor>

    @Test
    fun `context menu acts on the chosen field after recreation`() {
        launch()
        openContextMenu(BACK)
        switchNightMode()
        chooseAction(Delete)
        confirm()
        assertEquals(listOf("Front"), fieldNames())
    }

    @Test
    fun `full sync confirmation for adding works after recreation`() {
        markCollectionSynced()
        launch()
        controller.get().onOptionsItemSelected(RoboMenuItem(R.id.action_add_new_model))
        advanceRobolectricLooper()
        latestAlertDialog().apply {
            window!!
                .decorView.allViews
                .filterIsInstance<EditText>()
                .single()
                .setText("Extra")
            getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        }
        advanceRobolectricLooper()
        switchNightMode()
        confirm()
        assertEquals(listOf("Front", "Back", "Extra"), fieldNames())
    }

    @Test
    fun `full sync confirmation for repositioning survives process death`() {
        markCollectionSynced()
        launch()
        openContextMenu(BACK)
        chooseAction(Reposition)
        latestAlertDialog().apply {
            getInputField().setText("1")
            getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        }
        advanceRobolectricLooper()
        restore(saveAndDestroy())
        confirm()
        assertEquals(listOf("Back", "Front"), fieldNames())
    }

    @Test
    fun `restored delete follows the chosen field after it moved`() {
        launch()
        openContextMenu(BACK)
        chooseAction(Delete)
        val saved = saveAndDestroy()
        val notetype = getCurrentDatabaseNoteTypeCopy("Basic")
        col.notetypes.moveFieldLegacy(notetype, notetype.fields[BACK], 0)
        restore(saved)
        confirm()
        assertEquals(listOf("Front"), fieldNames())
    }

    @Test
    fun `restored delete does nothing once the chosen field was removed`() {
        launch()
        openContextMenu(BACK)
        chooseAction(Delete)
        val saved = saveAndDestroy()
        removeBack()
        restore(saved)
        confirm()
        assertEquals(listOf("Front"), fieldNames())
        assertNull(shownDialog())
    }

    @Test
    fun `restored delete does not remove the last remaining field`() {
        launch()
        openContextMenu(FRONT)
        chooseAction(Delete)
        val saved = saveAndDestroy()
        removeBack()
        restore(saved)
        confirm()
        assertEquals(listOf("Front"), fieldNames())
    }

    @Test
    fun `language hint dialog closes once the chosen field was removed`() {
        launch()
        openContextMenu(BACK)
        chooseAction(AddLanguageHint)
        val saved = saveAndDestroy()
        removeBack()
        restore(saved)
        assertIs<LocaleSelectionDialog>(shownDialog()).parentFragmentManager.setFragmentResult(
            REQUEST_HINT_LOCALE_SELECTION,
            Bundle().apply { putSerializable(KEY_SELECTED_LOCALE, Locale.JAPANESE) },
        )
        advanceRobolectricLooper()
        assertNull(shownDialog())
    }

    private fun removeBack() {
        val notetype = getCurrentDatabaseNoteTypeCopy("Basic")
        col.notetypes.remFieldLegacy(notetype, notetype.fields[BACK])
    }

    private fun launch() {
        val intent =
            Intent()
                .putExtra("title", "Basic")
                .putExtra("noteTypeID", col.notetypes.idForName("Basic")!!)
        controller = Robolectric.buildActivity(NoteTypeFieldEditor::class.java, intent).setup()
        saveControllerForCleanup(controller)
        advanceRobolectricLooper()
    }

    private fun markCollectionSynced() {
        col.modSchemaNoCheck()
        col.db.execute("update col set ls = scm")
        assertFalse(col.schemaChanged())
    }

    /** Destroys the activity as the system does before killing the process, returning its parcelled state */
    private fun saveAndDestroy(): Bundle {
        val saved = Bundle()
        controller
            .pause()
            .stop()
            .saveInstanceState(saved)
            .destroy()
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            parcel.setDataPosition(0)
            return parcel.readBundle(NoteTypeFieldEditor::class.java.classLoader)!!
        } finally {
            parcel.recycle()
        }
    }

    private fun restore(saved: Bundle) {
        controller = Robolectric.buildActivity(NoteTypeFieldEditor::class.java, controller.get().intent).setup(saved)
        saveControllerForCleanup(controller)
        advanceRobolectricLooper()
    }

    private fun switchNightMode() {
        val activity = controller.get()
        RuntimeEnvironment.setQualifiers("+night")
        controller.configurationChange()
        advanceRobolectricLooper()
        assertNotSame(activity, controller.get())
    }

    private fun openContextMenu(position: Int) {
        controller.get().findViewById<ListView>(R.id.note_type_editor_fields).performItemClick(null, position, 0)
        advanceRobolectricLooper()
        assertIs<NoteTypeFieldEditorContextMenu>(shownDialog())
    }

    private fun chooseAction(action: NoteTypeFieldEditorContextMenuAction) {
        val menu = assertIs<NoteTypeFieldEditorContextMenu>(shownDialog()).dialog as AlertDialog
        val index = NoteTypeFieldEditorContextMenuAction.entries.sortedBy { it.order }.indexOf(action)
        menu.listView.performItemClick(null, index, 0)
        advanceRobolectricLooper()
    }

    private fun confirm() {
        val dialog = assertIs<ConfirmationDialog>(shownDialog()).dialog as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        advanceRobolectricLooper()
    }

    private fun shownDialog() = controller.get().supportFragmentManager.findFragmentByTag(DIALOG_FRAGMENT_TAG) as DialogFragment?

    private fun latestAlertDialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun fieldNames() = getCurrentDatabaseNoteTypeCopy("Basic").fieldsNames

    companion object {
        private const val FRONT = 0
        private const val BACK = 1
    }
}
