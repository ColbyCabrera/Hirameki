// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2020 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.noteeditor.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.R
import com.ichi2.anki.ui.compose.components.ExpressiveTextFieldDefaults
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme

/**
 * A Composable dialog that warns the user when they're saving a note with a cloze note type
 * but without any cloze deletions in the fields.
 *
 * @param message The error/warning message to display
 * @param onDismissRequest Called when the user taps outside the dialog or presses back/cancel
 * @param onSaveAnyway Called when the user chooses to save despite the warning
 */
@Composable
fun NoClozeConfirmationDialog(
    message: String,
    onDismissRequest: () -> Unit,
    onSaveAnyway: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        text = { Text(text = message) },
        confirmButton = {
            TextButton(onClick = onSaveAnyway) {
                Text(text = stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun NoClozeConfirmationDialogPreview() {
    AnkiDroidTheme {
        NoClozeConfirmationDialog(
            message = "You have a cloze deletion note type, but the text you have entered does not contain any cloze deletions.",
            onDismissRequest = {},
            onSaveAnyway = {},
        )
    }
}

/**
 * Data class representing the state for the Add/Edit Toolbar Item dialog
 */
data class ToolbarItemDialogState(
    val isVisible: Boolean = false,
    val isEditMode: Boolean = false,
    val icon: String = "",
    val prefix: String = "",
    val suffix: String = "",
    val buttonIndex: Int = -1,
)

/**
 * A Composable dialog for adding or editing custom toolbar items.
 *
 * @param state The current dialog state
 * @param onDismissRequest Called when dialog is dismissed
 * @param onConfirm Called with (icon, prefix, suffix) when user confirms
 * @param onDelete Called when user wants to delete the item (edit mode only)
 * @param onHelpClick Called when user clicks the help button
 */
@Composable
fun AddToolbarItemDialog(
    state: ToolbarItemDialogState,
    onDismissRequest: () -> Unit,
    onConfirm: (icon: String, prefix: String, suffix: String) -> Unit,
    onDelete: (() -> Unit)? = null,
    onHelpClick: () -> Unit,
) {
    if (!state.isVisible) return

    var iconText by remember(state) { mutableStateOf(state.icon) }
    var prefixText by remember(state) { mutableStateOf(state.prefix) }
    var suffixText by remember(state) { mutableStateOf(state.suffix) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(
                text =
                    stringResource(
                        if (state.isEditMode) R.string.edit_toolbar_item else R.string.add_toolbar_item,
                    ),
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.toolbar_item_explain_edit_or_remove),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextField(
                    value = iconText,
                    onValueChange = { iconText = it },
                    label = { Text(stringResource(R.string.note_editor_toolbar_icon)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = iconText.isBlank(),
                    shape = ExpressiveTextFieldDefaults.shape,
                    colors = ExpressiveTextFieldDefaults.colorsOnContainer(),
                )
                TextField(
                    value = prefixText,
                    onValueChange = { prefixText = it },
                    label = { Text(stringResource(R.string.before_text)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = ExpressiveTextFieldDefaults.shape,
                    colors = ExpressiveTextFieldDefaults.colorsOnContainer(),
                )
                TextField(
                    value = suffixText,
                    onValueChange = { suffixText = it },
                    label = { Text(stringResource(R.string.after_text)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = ExpressiveTextFieldDefaults.shape,
                    colors = ExpressiveTextFieldDefaults.colorsOnContainer(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (state.isEditMode && onDelete != null) {
                        TextButton(
                            onClick = onDelete,
                            colors =
                                ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                        ) {
                            Text(text = stringResource(R.string.dialog_positive_delete))
                        }
                    }
                    TextButton(onClick = onHelpClick) {
                        Text(text = stringResource(R.string.help))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(iconText.trim(), prefixText.trim(), suffixText.trim())
                },
                enabled = iconText.isNotBlank(),
            ) {
                Text(
                    text =
                        stringResource(
                            if (state.isEditMode) R.string.save else R.string.dialog_positive_create,
                        ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun AddToolbarItemDialogPreview() {
    AnkiDroidTheme {
        AddToolbarItemDialog(
            state = ToolbarItemDialogState(isVisible = true),
            onDismissRequest = {},
            onConfirm = { _, _, _ -> },
            onHelpClick = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun EditToolbarItemDialogPreview() {
    AnkiDroidTheme {
        AddToolbarItemDialog(
            state =
                ToolbarItemDialogState(
                    isVisible = true,
                    isEditMode = true,
                    icon = "function",
                    prefix = "<b>",
                    suffix = "</b>",
                ),
            onDismissRequest = {},
            onConfirm = { _, _, _ -> },
            onDelete = {},
            onHelpClick = {},
        )
    }
}

@Composable
fun FontSizeDialog(
    show: Boolean,
    onSizeSelected: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    if (!show) return

    val sizeLabels = stringArrayResource(R.array.html_size_code_labels)
    val sizeCodes = stringArrayResource(R.array.html_size_codes)

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(R.string.menu_font_size)) },
        text = {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
            ) {
                items(sizeLabels.zip(sizeCodes)) { (label, code) ->
                    TextButton(
                        onClick = {
                            onSizeSelected(code)
                            onDismissRequest()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = label,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}

@Composable
fun InsertHeadingDialog(
    show: Boolean,
    onHeadingSelected: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    if (!show) return

    val headingTags = remember { arrayOf("h1", "h2", "h3", "h4", "h5") }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(R.string.insert_heading)) },
        text = {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
            ) {
                items(headingTags) { tag ->
                    TextButton(
                        onClick = {
                            onHeadingSelected(tag)
                            onDismissRequest()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = tag,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}

data class MathJaxOption(
    val label: String,
    val prefix: String,
    val suffix: String,
)

@Composable
fun InsertMathJaxDialog(
    show: Boolean,
    onOptionSelected: (String, String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    if (!show) return

    val options =
        remember {
            listOf(
                MathJaxOption(TR.editingMathjaxBlock(), prefix = "\\[\\", suffix = "\\]"),
                MathJaxOption(TR.editingMathjaxChemistry(), prefix = "\\( \\ce{", suffix = "} \\)"),
            )
        }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(R.string.insert_mathjax)) },
        text = {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp),
            ) {
                items(options) { option ->
                    TextButton(
                        onClick = {
                            onOptionSelected(option.prefix, option.suffix)
                            onDismissRequest()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = option.label,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}

@Composable
fun DeckSelectionDialog(
    show: Boolean,
    decks: List<String>,
    onDeckSelected: (String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    if (!show) return

    var searchQueryParams by remember { mutableStateOf("") }
    val filteredDecks =
        remember(decks, searchQueryParams) {
            if (searchQueryParams.isBlank()) {
                decks
            } else {
                decks.filter { it.contains(searchQueryParams, ignoreCase = true) }
            }
        }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(R.string.select_deck_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = searchQueryParams,
                    onValueChange = { searchQueryParams = it },
                    placeholder = { Text(stringResource(R.string.search_deck)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = ExpressiveTextFieldDefaults.shape,
                    colors = ExpressiveTextFieldDefaults.colorsOnContainer(),
                )
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp),
                ) {
                    items(filteredDecks) { deckName ->
                        TextButton(
                            onClick = {
                                onDeckSelected(deckName)
                                onDismissRequest()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = deckName,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Start,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_cancel))
            }
        },
    )
}
