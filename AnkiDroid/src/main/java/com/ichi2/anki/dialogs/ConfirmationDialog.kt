// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2015 Timothy Rae <perceptualchaos2@gmail.com>

package com.ichi2.anki.dialogs

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ichi2.anki.R
import com.ichi2.utils.create
import com.ichi2.utils.message
import com.ichi2.utils.negativeButton
import com.ichi2.utils.positiveButton
import com.ichi2.utils.title

/**
 * This is a reusable convenience class which makes it easy to show a confirmation dialog as a DialogFragment.
 * Create a new instance, call setArgs(...), setConfirm(), and setCancel() then show it via the fragment manager as usual.
 *
 * [setConfirm] and [setCancel] are lost if the activity is recreated. To act on a confirmation after
 * recreation, use [newInstance] and listen for its fragment result.
 */
class ConfirmationDialog : DialogFragment() {
    private var confirm = Runnable {} // Do nothing by default
    private var cancel = Runnable {} // Do nothing by default

    fun setArgs(message: String?) {
        setArgs("", message)
    }

    fun setArgs(
        title: String?,
        message: String?,
    ) {
        val args = Bundle()
        args.putString("message", message)
        args.putString("title", title)
        arguments = args
    }

    fun setConfirm(confirm: Runnable) {
        this.confirm = confirm
    }

    fun setCancel(cancel: Runnable) {
        this.cancel = cancel
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): AlertDialog {
        super.onCreate(savedInstanceState)
        val res = requireActivity().resources
        val title = requireArguments().getString("title")
        return MaterialAlertDialogBuilder(requireContext()).create {
            title(text = (if ("" == title) res.getString(R.string.app_name) else title)!!)
            message(text = requireArguments().getString("message")!!)
            positiveButton(R.string.dialog_ok) {
                requireArguments().getString(ARG_REQUEST_KEY)?.let { requestKey ->
                    setFragmentResult(requestKey, requireNotNull(requireArguments().getBundle(ARG_RESULT)))
                }
                confirm.run()
            }
            negativeButton(R.string.dialog_cancel) {
                cancel.run()
            }
        }
    }

    companion object {
        private const val ARG_REQUEST_KEY = "requestKey"
        private const val ARG_RESULT = "result"

        /** A dialog which sends [result] as the fragment result for [requestKey] when confirmed */
        fun newInstance(
            message: String,
            requestKey: String,
            result: Bundle,
        ) = ConfirmationDialog().apply {
            setArgs(message)
            requireArguments().putString(ARG_REQUEST_KEY, requestKey)
            requireArguments().putBundle(ARG_RESULT, result)
        }
    }
}
