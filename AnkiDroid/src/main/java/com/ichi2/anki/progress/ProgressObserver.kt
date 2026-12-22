// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <mailtoashish693@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.progress

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.ichi2.anki.R
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import kotlinx.coroutines.delay
import timber.log.Timber
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Observes [viewModel]'s [ProgressManager], blocking touches and back navigation immediately
 * while an operation is active and showing a Material 3 [ProgressDialog] after [delayMillis] so
 * quick operations do not flash a dialog.
 *
 * Scoped to the current composable's placement and [LocalLifecycleOwner]: input blocks and dialog
 * visibility are released on `ON_STOP` or when leaving composition (e.g., popping a Nav3 route).
 */
@Composable
fun <M : Any> ObserveProgress(
    viewModel: HasProgress<M>,
    delayMillis: Duration = 600.milliseconds,
    resolveMessage: Context.(M) -> String,
) {
    ObserveProgress(
        progressManager = viewModel.progressManager,
        delayMillis = delayMillis,
        resolveMessage = resolveMessage,
    )
}

/**
 * Core Compose observer for [progressManager].
 *
 * @see ObserveProgress
 */
@Composable
fun <M : Any> ObserveProgress(
    progressManager: ProgressManager<M>,
    delayMillis: Duration = 600.milliseconds,
    resolveMessage: Context.(M) -> String,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Persists across configuration changes so an already-visible dialog does not disappear for
    // `delayMillis` after recreation. Reset only when the ViewModel actually returns to Idle.
    var dialogShownForActiveOp by rememberSaveable { mutableStateOf(false) }

    val activeState: ViewModelProgress.Active<M>? by
        produceState<ViewModelProgress.Active<M>?>(
            initialValue = null,
            key1 = progressManager,
            key2 = lifecycleOwner,
        ) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    progressManager.progress.collect { state ->
                        when (state) {
                            is ViewModelProgress.Idle -> {
                                dialogShownForActiveOp = false
                                value = null
                            }

                            is ViewModelProgress.Active -> {
                                value = state
                            }
                        }
                    }
                } finally {
                    value = null
                }
            }
        }

    val isActive = activeState != null

    BlockInputWhileActive(isActive)

    // Keyed on `isActive` (not `activeState`) so rapid mid-operation message/amount updates do not
    // restart the anti-flash delay.
    LaunchedEffect(isActive, delayMillis) {
        if (isActive && !dialogShownForActiveOp) {
            if (delayMillis > Duration.ZERO) {
                delay(delayMillis)
            }
            dialogShownForActiveOp = true
        }
    }

    val currentActive = activeState
    if (currentActive != null && dialogShownForActiveOp) {
        ProgressDialog(
            message = context.formatProgressMessage(currentActive, resolveMessage),
            cancellable = currentActive.cancellable,
            onCancel = { progressManager.requestCancel() },
        )
    }
}

/** Ignores touches and back navigation in the activity's window. Dialogs have their own window */
@Composable
internal fun BlockInputWhileActive(isActive: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, isActive) {
        if (window != null && isActive) {
            window.blockTouches()
            onDispose { window.unblockTouches() }
        } else {
            onDispose {}
        }
    }

    BlockBackWhileActive(enabled = isActive)
}

@Composable
private fun BlockBackWhileActive(enabled: Boolean) {
    val dispatcherOwner = LocalNavigationEventDispatcherOwner.current
    if (dispatcherOwner != null) {
        val handler =
            remember {
                object : NavigationEventHandler<NavigationEventInfo>(
                    initialInfo = NavigationEventInfo.None,
                    isBackEnabled = enabled,
                    isForwardEnabled = false,
                ) {
                    override fun onBackCompleted() {
                        Timber.i("Ignoring back while an operation runs")
                    }
                }
            }
        SideEffect {
            handler.isBackEnabled = enabled
        }
        DisposableEffect(dispatcherOwner, handler) {
            dispatcherOwner.navigationEventDispatcher.addHandler(
                handler,
                NavigationEventDispatcher.PRIORITY_OVERLAY,
            )
            onDispose { handler.remove() }
        }
    } else {
        BackHandler(enabled = enabled) {
            Timber.i("Ignoring back while an operation runs")
        }
    }
}

@Composable
internal fun ProgressDialog(
    message: String,
    cancellable: Boolean,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {
            if (cancellable) {
                onCancel()
            }
        },
        properties =
            DialogProperties(
                dismissOnBackPress = cancellable,
                dismissOnClickOutside = cancellable,
            ),
        title = {
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        },
        text = { Text(text = message) },
        confirmButton = {},
        dismissButton =
            if (cancellable) {
                {
                    TextButton(onClick = onCancel) {
                        Text(text = stringResource(id = R.string.dialog_cancel))
                    }
                }
            } else {
                null
            },
    )
}

internal fun <M : Any> Context.formatProgressMessage(
    state: ViewModelProgress.Active<M>,
    resolveMessage: Context.(M) -> String,
): String {
    val text = state.message?.let { resolveMessage(it) }
    val amount = state.amount
    val combined =
        if (amount == null) {
            text
        } else {
            val formattedAmount = state.formatAmount(amount)
            if (text.isNullOrEmpty()) formattedAmount else "$text${state.separator}$formattedAmount"
        }
    return combined?.takeIf { it.isNotEmpty() } ?: getString(R.string.dialog_processing)
}

@Preview(name = "Progress Dialog")
@Composable
private fun ProgressDialogPreview() {
    AnkiDroidTheme {
        ProgressDialog(
            message = "Deleting selected notes 5/10",
            cancellable = true,
            onCancel = {},
        )
    }
}
