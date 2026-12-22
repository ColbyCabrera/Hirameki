// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2015 Timothy Rae <perceptualchaos2@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Nishant <nishantbhandari0019@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Soumya Ranjan Nanda <srnranjan2005@gmail.com>

package com.ichi2.anki.deckpicker.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ichi2.anki.ConflictResolution
import com.ichi2.anki.R
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.deckpicker.SyncPhase
import com.ichi2.anki.dialogs.compose.LoginToAnkiWebDialog
import com.ichi2.anki.dialogs.compose.NetworkErrorDialog
import com.ichi2.anki.progress.BlockInputWhileActive
import com.ichi2.anki.ui.compose.LocalNetworkPermissionPermanentlyDeniedDialog
import com.ichi2.anki.ui.compose.LocalNetworkPermissionRationaleDialog
import com.ichi2.anki.ui.compose.components.CheckboxPrompt
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme

/** Shows the progress of the foreground sync, or the question it waits for: see [SyncPhase] */
@Composable
internal fun SyncPhaseDialogs(
    viewModel: DeckPickerViewModel,
    onLoginToAnkiWeb: () -> Unit,
    onLocalNetworkPermissionRequest: () -> Unit,
) {
    val syncPhase by viewModel.syncPhase.collectAsStateWithLifecycle()

    BlockInputWhileActive((syncPhase as? SyncPhase.Running)?.blockInput == true)

    when (val phase = syncPhase) {
        SyncPhase.Idle, is SyncPhase.LocalNetworkPermissionPromptOpen -> {}

        is SyncPhase.Running ->
            if (phase.showProgressDialog) {
                DeckPickerProgressDialog(
                    title = phase.title,
                    message = phase.message,
                    onCancel = viewModel::cancelSync,
                )
            }

        SyncPhase.NeedsLogin ->
            LoginToAnkiWebDialog(
                onDismissRequest = viewModel::dismissSyncPrompt,
                onLoginClick = {
                    viewModel.dismissSyncPrompt()
                    onLoginToAnkiWeb()
                },
            )

        is SyncPhase.AwaitingLocalNetworkRationale ->
            LocalNetworkPermissionRationaleDialog(
                endpoint = phase.endpoint,
                onContinue = { if (viewModel.openLocalNetworkPermissionPrompt()) onLocalNetworkPermissionRequest() },
                onDismiss = viewModel::dismissSyncPrompt,
            )

        is SyncPhase.LocalNetworkPermanentlyDenied ->
            LocalNetworkPermissionPermanentlyDeniedDialog(
                endpoint = phase.endpoint,
                onDismiss = viewModel::dismissSyncPrompt,
            )

        is SyncPhase.AwaitingMeteredConfirmation ->
            MeteredSyncDialog(
                alwaysAllowChecked = phase.alwaysAllowChecked,
                onAlwaysAllowChange = viewModel::setAlwaysAllowMeteredSync,
                onConfirm = viewModel::confirmMeteredSync,
                onDismiss = viewModel::dismissSyncPrompt,
            )

        is SyncPhase.AwaitingConflictChoice ->
            SyncConflictDialog(
                onChoose = viewModel::chooseConflictResolution,
                onDismiss = viewModel::dismissSyncPrompt,
            )

        is SyncPhase.ConfirmingConflictReplace ->
            ConfirmConflictReplaceDialog(
                resolution = phase.resolution,
                onConfirm = viewModel::confirmConflictReplace,
                onDismiss = viewModel::dismissSyncPrompt,
            )

        SyncPhase.NetworkError ->
            NetworkErrorDialog(
                onDismissRequest = viewModel::dismissSyncPrompt,
                onRetry = { viewModel.sync() },
            )

        is SyncPhase.CollectionTooLarge ->
            CollectionTooLargeDialog(
                details = phase.details,
                onCheckDatabase = viewModel::checkTooLargeCollection,
                onDismiss = viewModel::dismissSyncPrompt,
            )
    }
}

@Composable
private fun MeteredSyncDialog(
    alwaysAllowChecked: Boolean,
    onAlwaysAllowChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column {
                Text(text = stringResource(id = R.string.metered_sync_data_warning))
                Spacer(modifier = Modifier.height(16.dp))
                CheckboxPrompt(
                    text = stringResource(id = R.string.button_do_not_show_again),
                    isChecked = alwaysAllowChecked,
                    onCheckedChange = onAlwaysAllowChange,
                    horizontalPadding = 0.dp,
                )
            }
        },
        confirmButton = { DialogButton(R.string.dialog_continue, onConfirm) },
        dismissButton = { DialogButton(R.string.dialog_cancel, onDismiss) },
    )
}

/** Asks which collection to keep. [ConfirmConflictReplaceDialog] follows, as the other one will be lost */
@Composable
private fun SyncConflictDialog(
    onChoose: (ConflictResolution) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { SyncProblemIcon() },
        title = { Text(text = stringResource(id = R.string.sync_conflict_title_new)) },
        text = { Text(text = stringResource(id = R.string.sync_conflict_message_new)) },
        confirmButton = {
            DialogButton(R.string.sync_conflict_keep_local_new) { onChoose(ConflictResolution.FULL_UPLOAD) }
        },
        dismissButton = {
            DialogButton(R.string.dialog_cancel, onDismiss)
            DialogButton(R.string.sync_conflict_keep_remote_new) { onChoose(ConflictResolution.FULL_DOWNLOAD) }
        },
    )
}

@Composable
private fun ConfirmConflictReplaceDialog(
    resolution: ConflictResolution,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message =
        when (resolution) {
            ConflictResolution.FULL_UPLOAD -> R.string.sync_conflict_local_confirm_new
            ConflictResolution.FULL_DOWNLOAD -> R.string.sync_conflict_remote_confirm_new
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { SyncProblemIcon() },
        title = { Text(text = stringResource(id = R.string.sync_conflict_replace_title)) },
        text = { Text(text = stringResource(id = message)) },
        confirmButton = { DialogButton(R.string.dialog_positive_replace, onConfirm) },
        dismissButton = { DialogButton(R.string.dialog_cancel, onDismiss) },
    )
}

@Composable
private fun CollectionTooLargeDialog(
    details: String?,
    onCheckDatabase: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(id = R.string.sync_error)) },
        text = { Text(text = details.orEmpty()) },
        confirmButton = { DialogButton(R.string.check_db, onCheckDatabase) },
        dismissButton = { DialogButton(R.string.dialog_cancel, onDismiss) },
    )
}

@Composable
private fun SyncProblemIcon() = Icon(painter = painterResource(id = R.drawable.sync_problem_24px), contentDescription = null)

@Composable
private fun DialogButton(
    textResId: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick) {
        Text(text = stringResource(id = textResId))
    }
}

@Preview
@Composable
private fun MeteredSyncDialogPreview() {
    AnkiDroidTheme {
        MeteredSyncDialog(alwaysAllowChecked = false, onAlwaysAllowChange = {}, onConfirm = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun SyncConflictDialogPreview() {
    AnkiDroidTheme {
        SyncConflictDialog(onChoose = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun ConfirmConflictReplaceDialogPreview() {
    AnkiDroidTheme {
        ConfirmConflictReplaceDialog(resolution = ConflictResolution.FULL_DOWNLOAD, onConfirm = {}, onDismiss = {})
    }
}

@Preview
@Composable
private fun CollectionTooLargeDialogPreview() {
    AnkiDroidTheme {
        CollectionTooLargeDialog(details = "300.14 MB > 300.00 MB", onCheckDatabase = {}, onDismiss = {})
    }
}
