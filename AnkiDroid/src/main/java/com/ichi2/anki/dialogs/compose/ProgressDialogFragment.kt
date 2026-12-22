// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.dialogs.compose

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme

class ProgressDialogFragment : DialogFragment() {
    private companion object {
        const val STATE_TITLE = "title"
        const val STATE_MESSAGE = "message"
    }

    private val titleState = mutableStateOf("")
    private val messageState = mutableStateOf("")
    private val mainThreadHandler = Handler(Looper.getMainLooper())
    private var onCancelCallback: (() -> Unit)? = null

    var title: String
        get() = titleState.value
        set(value) {
            titleState.value = value
        }

    var message: String
        get() = messageState.value
        set(value) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                updateMessageState(value)
            } else {
                mainThreadHandler.post {
                    updateMessageState(value)
                }
            }
        }

    private fun updateMessageState(value: String) {
        val lines = value.split('\n')
        if (lines.size > 1) {
            titleState.value = lines[0]
            messageState.value = lines.subList(1, lines.size).joinToString("\n")
        } else {
            titleState.value = ""
            messageState.value = value
        }
    }

    fun setOnCancel(onCancel: (() -> Unit)?) {
        onCancelCallback = onCancel
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            titleState.value = savedInstanceState.getString(STATE_TITLE).orEmpty()
            messageState.value = savedInstanceState.getString(STATE_MESSAGE).orEmpty()
        }
        // Dialog should be non-dismissable if onCancelCallback is null
        isCancelable = onCancelCallback != null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TITLE, title)
        outState.putString(STATE_MESSAGE, message)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AnkiDroidTheme {
                    val title by titleState
                    val message by messageState
                    ProgressDialogContent(
                        title = title,
                        message = message,
                        onCancel = onCancelCallback,
                        isCancelable = isCancelable,
                        onDismiss = { dismissAllowingStateLoss() },
                    )
                }
            }
        }
}

@Composable
internal fun ProgressDialogContent(
    title: String,
    message: String,
    onCancel: (() -> Unit)?,
    isCancelable: Boolean,
    onDismiss: () -> Unit,
) {
    AlertDialog(onDismissRequest = {
        if (isCancelable) {
            onCancel?.invoke()
            onDismiss()
        }
    }, title = {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (title.isNotEmpty()) {
                Text(text = title)
            }
            LinearWavyProgressIndicator(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
            )
        }
    }, text = {
        if (message.isNotEmpty()) {
            Text(text = message)
        }
    }, confirmButton = {})
}

@Preview(name = "Progress Dialog - Title and Message", heightDp = 400, widthDp = 500)
@Composable
private fun ProgressDialogContentPreview() {
    AnkiDroidTheme {
        ProgressDialogContent(
            title = "Importing...",
            message = "Please wait while the file is being imported.",
            onCancel = {},
            isCancelable = true,
            onDismiss = {},
        )
    }
}

@Preview(name = "Progress Dialog - Message Only", heightDp = 400, widthDp = 500)
@Composable
private fun ProgressDialogContentMessageOnlyPreview() {
    AnkiDroidTheme {
        ProgressDialogContent(
            title = "",
            message = "Syncing with AnkiWeb...",
            onCancel = null,
            isCancelable = false,
            onDismiss = {},
        )
    }
}
