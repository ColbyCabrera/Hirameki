// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2015 Ryan Annis <squeenix@live.ca>
// SPDX-FileCopyrightText: Copyright (c) 2015 Timothy Rae <perceptualchaos2@gmail.com>
// SPDX-FileCopyrightText: 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.core.os.BundleCompat
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.annotations.NeedsTest
import com.ichi2.anki.dialogs.ConfirmationDialog
import com.ichi2.anki.dialogs.LocaleSelectionDialog
import com.ichi2.anki.dialogs.LocaleSelectionDialog.Companion.KEY_SELECTED_LOCALE
import com.ichi2.anki.dialogs.LocaleSelectionDialog.Companion.REQUEST_HINT_LOCALE_SELECTION
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.Companion.newInstance
import com.ichi2.anki.dialogs.NoteTypeFieldEditorContextMenu.NoteTypeFieldEditorContextMenuAction
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.Fields
import com.ichi2.anki.libanki.NotetypeJson
import com.ichi2.anki.libanki.exception.ConfirmModSchemaException
import com.ichi2.anki.servicelayer.LanguageHintService.setLanguageHintForField
import com.ichi2.anki.snackbar.showSnackbar
import com.ichi2.anki.utils.ext.dismissAllDialogFragments
import com.ichi2.anki.utils.ext.setCompoundDrawablesRelativeWithIntrinsicBoundsKt
import com.ichi2.anki.utils.ext.setFragmentResultListener
import com.ichi2.anki.utils.ext.showDialogFragment
import com.ichi2.ui.FixedEditText
import com.ichi2.utils.customView
import com.ichi2.utils.getInputField
import com.ichi2.utils.input
import com.ichi2.utils.negativeButton
import com.ichi2.utils.positiveButton
import com.ichi2.utils.show
import com.ichi2.utils.title
import com.ichi2.widget.WidgetStatus
import kotlinx.parcelize.Parcelize
import org.json.JSONArray
import timber.log.Timber
import java.util.Locale

@NeedsTest("perform one action, then another")
class NoteTypeFieldEditor : AnkiActivity() {
    /** The field chosen in the context menu. Kept by name, so recreation or reordering can't change it */
    private var selectedFieldName: String? = null

    /** Position of [selectedFieldName], or -1 if the field no longer exists */
    private val currentPos: Int
        get() = fieldsLabels.indexOf(selectedFieldName)
    private lateinit var fieldsListView: ListView
    private var fieldNameInput: EditText? = null

    // Backing field for [notetype]. Not with _ because it's only allowed for public field.
    private var notetypeBackup: NotetypeJson? = null
    private var notetype: NotetypeJson
        get() = notetypeBackup!!
        set(value) {
            notetypeBackup = value
        }

    private lateinit var fieldsLabels: List<String>

    // WARN: this should be lateinit, but this can't yet be done on an inline class
    private var noteFields: Fields = Fields(JSONArray())

    // ----------------------------------------------------------------------------
    // ANDROID METHODS
    // ----------------------------------------------------------------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        if (showedActivityFailedScreen(savedInstanceState)) {
            return
        }
        super.onCreate(savedInstanceState)
        selectedFieldName = savedInstanceState?.getString(STATE_SELECTED_FIELD)
        setContentView(R.layout.note_type_field_editor)
        fieldsListView = findViewById(R.id.note_type_editor_fields)
        enableToolbar().apply {
            setTitle(R.string.model_field_editor_title)
            subtitle = intent.getStringExtra("title")
        }
        startLoadingCollection()
        setFragmentResultListener(REQUEST_CONFIRM_CHANGE) { _, bundle ->
            onChangeConfirmed(requireNotNull(BundleCompat.getParcelable(bundle, KEY_CHANGE, FieldChange::class.java)))
        }
        setFragmentResultListener(REQUEST_HINT_LOCALE_SELECTION) { _, bundle ->
            val selectedLocale =
                BundleCompat.getSerializable(
                    bundle,
                    KEY_SELECTED_LOCALE,
                    Locale::class.java,
                )
            if (selectedLocale != null && isSelectedFieldAvailable()) {
                addFieldLocaleHint(selectedLocale)
            }
            // The dialog doesn't dismiss itself
            dismissAllDialogFragments()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_FIELD, selectedFieldName)
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) {
            WidgetStatus.updateInBackground(this)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        menuInflater.inflate(R.menu.note_type_editor, menu)
        return true
    }

    // ----------------------------------------------------------------------------
    // ANKI METHODS
    // ----------------------------------------------------------------------------
    override fun onCollectionLoaded(col: Collection) {
        super.onCollectionLoaded(col)
        initialize(col)
    }

    // ----------------------------------------------------------------------------
    // UI SETUP
    // ----------------------------------------------------------------------------

    /**
     * Initialize the data holding properties and the UI from the model. This method expects that it
     * isn't followed by other type of work that access the data properties as it has the capability
     * to finish the activity.
     */
    private fun initialize(col: Collection = getColUnsafe) {
        val noteTypeID = intent.getLongExtra("noteTypeID", 0)
        val collectionModel = col.notetypes.get(noteTypeID)
        if (collectionModel == null) {
            showThemedToast(this, R.string.field_editor_model_not_available, true)
            finish()
            return
        }
        notetype = collectionModel
        noteFields = notetype.fields
        fieldsLabels = notetype.fieldsNames
        fieldsListView.adapter = NoteFieldAdapter(this, fieldNamesWithKind())
        fieldsListView.onItemClickListener =
            AdapterView.OnItemClickListener { _, _, position: Int, _ ->
                showDialogFragment(newInstance(fieldsLabels[position]))
                selectedFieldName = fieldsLabels[position]
            }
    }
    // ----------------------------------------------------------------------------
    // CONTEXT MENU DIALOGUES
    // ----------------------------------------------------------------------------

    /**
     * Clean the input field or explain why it's rejected
     * @param fieldNameInput Editor to get the input
     * @return The value to use, or null in case of failure
     */
    private fun uniqueName(fieldNameInput: EditText): String? {
        var input =
            fieldNameInput.text
                .toString()
                .replace("[\\n\\r{}:\"]".toRegex(), "")
        // The number of #, ^, /, space, tab, starting the input
        var offset = 0
        while (offset < input.length) {
            if (!listOf('#', '^', '/', ' ', '\t').contains(input[offset])) {
                break
            }
            offset++
        }
        input = input.substring(offset).trim()
        if (input.isEmpty()) {
            showThemedToast(this, resources.getString(R.string.toast_empty_name), true)
            return null
        }
        if (fieldsLabels.any { input == it }) {
            showThemedToast(this, resources.getString(R.string.toast_duplicate_field), true)
            return null
        }
        return input
    }

    /*
     * Creates a dialog to create a field
     */
    private fun addFieldDialog() {
        fieldNameInput =
            FixedEditText(this).apply {
                focusWithKeyboard()
            }
        fieldNameInput?.let { fieldNameInput ->
            fieldNameInput.isSingleLine = true
            MaterialAlertDialogBuilder(this).show {
                customView(view = fieldNameInput, paddingStart = 64, paddingEnd = 64, paddingTop = 32)
                title(R.string.model_field_editor_add)
                positiveButton(R.string.dialog_ok) {
                    // Name is valid, now field is added
                    val fieldName = uniqueName(fieldNameInput) ?: return@positiveButton
                    try {
                        addField(fieldName, true)
                    } catch (e: ConfirmModSchemaException) {
                        e.log()
                        confirm(FieldChange.Add(fieldName), R.string.full_sync_confirmation)
                    }
                    getColUnsafe.notetypes.update(notetype)
                    initialize()
                }
                negativeButton(R.string.dialog_cancel)
            }
        }
    }

    /**
     * Adds a field with the given name
     */
    @Throws(ConfirmModSchemaException::class)
    private fun addField(
        fieldName: String?,
        modSchemaCheck: Boolean,
    ) {
        fieldName ?: return
        // Name is valid, now field is added
        if (modSchemaCheck) {
            getColUnsafe.modSchema()
        } else {
            getColUnsafe.modSchemaNoCheck()
        }
        launchCatchingTask {
            Timber.d("doInBackgroundAddField")
            withProgress {
                withCol {
                    notetypes.addFieldModChanged(notetype, notetypes.newField(fieldName))
                }
            }
            initialize()
        }
    }

    /*
     * Creates a dialog to delete the currently selected field
     */
    private fun deleteFieldDialog() {
        if (fieldsLabels.size < 2) {
            showThemedToast(this, resources.getString(R.string.toast_last_field), true)
        } else {
            try {
                getColUnsafe.modSchema()
                confirm(FieldChange.Delete, R.string.field_delete_warning)
            } catch (e: ConfirmModSchemaException) {
                e.log()
                confirm(FieldChange.Delete, R.string.full_sync_confirmation)
            }
        }
    }

    private fun deleteField() {
        launchCatchingTask {
            Timber.d("doInBackGroundDeleteField")
            withProgress(message = getString(R.string.model_field_editor_changing)) {
                val result =
                    withCol {
                        try {
                            notetypes.remFieldLegacy(notetype, noteFields[currentPos])
                            true
                        } catch (e: ConfirmModSchemaException) {
                            // Should never be reached
                            e.log()
                            false
                        }
                    }
                if (!result) {
                    closeActivity()
                }
                initialize()
            }
        }
    }

    /*
     * Creates a dialog to rename the currently selected field
     * Processing time is constant
     */
    private fun renameFieldDialog() {
        fieldNameInput = FixedEditText(this).apply { focusWithKeyboard() }
        fieldNameInput?.let { fieldNameInput ->
            fieldNameInput.isSingleLine = true
            fieldNameInput.setText(fieldsLabels[currentPos])
            fieldNameInput.setSelection(fieldNameInput.text!!.length)
            MaterialAlertDialogBuilder(this).show {
                customView(view = fieldNameInput, paddingStart = 64, paddingEnd = 64, paddingTop = 32)
                title(R.string.model_field_editor_rename)
                positiveButton(R.string.rename) {
                    if (uniqueName(fieldNameInput) == null) {
                        return@positiveButton
                    }
                    // Field is valid, now rename
                    val fieldLabel = fieldNameInput.fieldLabel()
                    try {
                        renameField(fieldLabel)
                    } catch (e: ConfirmModSchemaException) {
                        e.log()
                        confirm(FieldChange.Rename(fieldLabel), R.string.full_sync_confirmation)
                    }
                }
                negativeButton(R.string.dialog_cancel)
            }
        }
    }

    /**
     * Displays a dialog to allow the user to reposition a field within a list.
     */
    private fun repositionFieldDialog() {
        /**
         * Shows an input dialog for selecting a new position.
         *
         * @param numberOfTemplates The total number of available positions.
         * @param result A lambda function that receives the validated new position as an integer.
         */
        fun showDialog(
            numberOfTemplates: Int,
            result: (Int) -> Unit,
        ) {
            MaterialAlertDialogBuilder(this)
                .show {
                    positiveButton(R.string.dialog_ok) {
                        val input = (it as AlertDialog).getInputField()
                        result(input.text.toString().toInt())
                    }
                    negativeButton(R.string.dialog_cancel)
                    setMessage(TR.fieldsNewPosition1(numberOfTemplates))
                    setView(R.layout.dialog_generic_text_input)
                }.input(
                    prefill = (currentPos + 1).toString(),
                    inputType = InputType.TYPE_CLASS_NUMBER,
                    displayKeyboard = true,
                    waitForPositiveButton = false,
                ) { dialog, text: CharSequence ->
                    val number = text.toString().toIntOrNull()
                    dialog.positiveButton.isEnabled = number != null && number in 1..numberOfTemplates
                }
        }

        // handle repositioning
        showDialog(fieldsLabels.size) { newPosition ->
            if (newPosition == currentPos + 1) return@showDialog

            Timber.i("Repositioning field from %d to %d", currentPos, newPosition)
            try {
                getColUnsafe.modSchema()
                repositionField(newPosition - 1)
            } catch (e: ConfirmModSchemaException) {
                e.log()
                confirm(FieldChange.Reposition(newPosition - 1), R.string.full_sync_confirmation)
            }
        }
    }

    private fun repositionField(index: Int) {
        launchCatchingTask {
            withProgress(message = getString(R.string.model_field_editor_changing)) {
                val result =
                    withCol {
                        Timber.d("doInBackgroundRepositionField")
                        try {
                            notetypes.moveFieldLegacy(notetype, noteFields[currentPos], index)
                            true
                        } catch (e: ConfirmModSchemaException) {
                            e.log()
                            // Should never be reached
                            false
                        }
                    }
                if (!result) {
                    closeActivity()
                }
                initialize()
            }
        }
    }

    /*
     * Renames the current field
     */
    @Throws(ConfirmModSchemaException::class)
    private fun renameField(fieldLabel: String) {
        val field = noteFields[currentPos]
        getColUnsafe.notetypes.renameFieldLegacy(notetype, field, fieldLabel)
        initialize()
    }

    /*
     * Changes the sort field (that displays in card browser) to the current field
     */
    private fun sortByField() {
        try {
            getColUnsafe.modSchema()
            launchCatchingTask { changeSortField(notetype, currentPos) }
        } catch (e: ConfirmModSchemaException) {
            e.log()
            confirm(FieldChange.Sort, R.string.full_sync_confirmation)
        }
    }

    private suspend fun changeSortField(
        notetype: NotetypeJson,
        idx: Int,
    ) {
        withProgress(resources.getString(R.string.model_field_editor_changing)) {
            withCol {
                Timber.d("doInBackgroundChangeSortField")
                notetypes.setSortIndex(notetype, idx)
                notetypes.save(notetype)
            }
        }
        initialize()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_add_new_model -> {
                // the menu is shown before the note type is loaded
                if (notetypeBackup != null) addFieldDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun closeActivity() {
        finish()
    }

    fun handleAction(contextMenuAction: NoteTypeFieldEditorContextMenuAction) {
        if (!isSelectedFieldAvailable()) return
        when (contextMenuAction) {
            NoteTypeFieldEditorContextMenuAction.Sort -> sortByField()
            NoteTypeFieldEditorContextMenuAction.Reposition -> repositionFieldDialog()
            NoteTypeFieldEditorContextMenuAction.Delete -> deleteFieldDialog()
            NoteTypeFieldEditorContextMenuAction.Rename -> renameFieldDialog()
            NoteTypeFieldEditorContextMenuAction.AddLanguageHint -> localeHintDialog()
        }
    }

    /**
     * Asks the user to confirm [change]. [onChangeConfirmed] applies it, even if the activity was
     * recreated while the dialog was shown.
     */
    private fun confirm(
        change: FieldChange,
        @StringRes message: Int,
    ) {
        val result = Bundle().apply { putParcelable(KEY_CHANGE, change) }
        showDialogFragment(ConfirmationDialog.newInstance(getString(message), REQUEST_CONFIRM_CHANGE, result))
    }

    private fun onChangeConfirmed(change: FieldChange) {
        // Revalidate: after recreation, the note type may have changed while the dialog was shown
        val canApply =
            notetypeBackup != null &&
                when (change) {
                    is FieldChange.Add -> change.name !in fieldsLabels
                    is FieldChange.Delete -> isSelectedFieldAvailable() && fieldsLabels.size > 1
                    is FieldChange.Rename -> isSelectedFieldAvailable() && change.name !in fieldsLabels
                    is FieldChange.Reposition, FieldChange.Sort -> isSelectedFieldAvailable()
                }
        if (!canApply) {
            Timber.w("Ignoring confirmed %s: it no longer applies to the note type", change)
            dismissAllDialogFragments()
            return
        }
        getColUnsafe.modSchemaNoCheck()
        when (change) {
            is FieldChange.Add -> addField(change.name, modSchemaCheck = false)
            is FieldChange.Delete -> {
                deleteField()
                // This ensures that the context menu closes after the field has been deleted
                supportFragmentManager.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
            is FieldChange.Rename -> renameField(change.name)
            is FieldChange.Reposition -> repositionField(change.index)
            is FieldChange.Sort -> launchCatchingTask { changeSortField(notetype, currentPos) }
        }
    }

    /**
     * Whether the note type is loaded and still has [selectedFieldName]. After recreation, a restored
     * dialog may be used before the note type loads, or after the field was changed elsewhere.
     */
    private fun isSelectedFieldAvailable(): Boolean {
        val available = notetypeBackup != null && selectedFieldName in fieldsLabels
        if (!available) Timber.w("Selected field '%s' is unavailable", selectedFieldName)
        return available
    }

    private fun localeHintDialog() {
        Timber.i("displaying locale hint dialog")
        // We don't currently show the current value, but we may want to in the future
        showDialogFragment(LocaleSelectionDialog())
    }

    /*
     * Sets the Locale Hint of the field to the provided value.
     * This allows some keyboard (GBoard) to change language
     */
    private fun addFieldLocaleHint(selectedLocale: Locale) {
        setLanguageHintForField(getColUnsafe.notetypes, notetype, currentPos, selectedLocale)
        val format = getString(R.string.model_field_editor_language_hint_dialog_success_result, selectedLocale.displayName)
        showSnackbar(format, Snackbar.LENGTH_SHORT)
        initialize()
    }

    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    @Throws(ConfirmModSchemaException::class)
    fun addField(fieldNameInput: EditText) {
        val fieldName = uniqueName(fieldNameInput)
        addField(fieldName, true)
    }

    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    @Throws(ConfirmModSchemaException::class)
    fun renameField(
        position: Int,
        fieldNameInput: EditText,
    ) {
        selectedFieldName = fieldsLabels[position]
        renameField(fieldNameInput.fieldLabel())
    }

    private fun EditText.fieldLabel() = text.toString().replace("[\\n\\r]".toRegex(), "")

    /*
     * Returns a list of field names with their kind
     * So far the only kind is SORT, which defines the field upon which notes could be sorted
     */
    private fun fieldNamesWithKind(): List<Pair<String, NodetypeKind>> =
        fieldsLabels.mapIndexed { index, fieldName ->
            Pair(
                fieldName,
                if (index == notetype.sortf) NodetypeKind.SORT else NodetypeKind.UNDEFINED,
            )
        }

    companion object {
        private const val STATE_SELECTED_FIELD = "selectedField"
        private const val REQUEST_CONFIRM_CHANGE = "request_confirm_field_change"
        private const val KEY_CHANGE = "change"
    }
}

/** A change to a note type's fields, applied once the user confirms it */
internal sealed interface FieldChange : Parcelable {
    @Parcelize
    data class Add(
        val name: String,
    ) : FieldChange

    @Parcelize
    data object Delete : FieldChange

    @Parcelize
    data class Rename(
        val name: String,
    ) : FieldChange

    @Parcelize
    data class Reposition(
        val index: Int,
    ) : FieldChange

    @Parcelize
    data object Sort : FieldChange
}

enum class NodetypeKind {
    SORT,
    UNDEFINED,
}

internal class NoteFieldAdapter(
    private val context: Context,
    labels: List<Pair<String, NodetypeKind>>,
) : ArrayAdapter<Pair<String, NodetypeKind>>(context, 0, labels) {
    override fun getView(
        position: Int,
        convertView: View?,
        parent: ViewGroup,
    ): View {
        val view =
            convertView ?: LayoutInflater
                .from(context)
                .inflate(R.layout.note_type_field_editor_list_item, parent, false)

        val nameTextView: TextView = view.findViewById(R.id.model_editor_list_display)

        getItem(position)?.let {
            val (name, kind) = it
            nameTextView.text = name
            nameTextView.setCompoundDrawablesRelativeWithIntrinsicBoundsKt(
                end =
                    when (kind) {
                        NodetypeKind.SORT -> R.drawable.ic_sort
                        NodetypeKind.UNDEFINED -> 0
                    },
            )
        }
        return view
    }
}
