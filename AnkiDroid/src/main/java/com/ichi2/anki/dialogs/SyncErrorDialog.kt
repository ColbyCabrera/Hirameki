// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2015 Timothy Rae <perceptualchaos2@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Soumya Ranjan Nanda <srnranjan2005@gmail.com>

package com.ichi2.anki.dialogs

import android.app.Dialog
import android.os.Bundle
import android.os.Message
import androidx.annotation.CheckResult
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ichi2.anki.AnkiActivity
import com.ichi2.anki.ConflictResolution
import com.ichi2.anki.R
import com.ichi2.anki.dialogs.SyncErrorDialog.Type.DIALOG_COLLECTION_TOO_LARGE
import com.ichi2.anki.dialogs.SyncErrorDialog.Type.DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL
import com.ichi2.anki.dialogs.SyncErrorDialog.Type.DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE
import com.ichi2.anki.dialogs.SyncErrorDialog.Type.DIALOG_SYNC_CONFLICT_RESOLUTION
import com.ichi2.anki.utils.ext.dismissAllDialogFragments

@Suppress("DEPRECATION") // deprecated types are still used for existing sync errors
class SyncErrorDialog : AsyncDialogFragment() {
    interface SyncErrorDialogListener {
        fun showSyncErrorDialog(dialogType: Type)

        fun showSyncErrorDialog(
            dialogType: Type,
            message: String?,
        )

        fun loginToSyncServer()

        fun sync(conflict: ConflictResolution? = null)

        fun integrityCheck()
    }

    fun requireSyncErrorDialogListener() = activity as SyncErrorDialogListener

    /** The type of the sync error dialog*/
    private val dialogType: Type
        get() = Type.fromCode(requireArguments().getInt(SYNC_ERROR_DIALOG_TYPE_KEY))

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        super.onCreate(savedInstanceState)
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(title).setMessage(message)
        return when (dialogType) {
            Type.DIALOG_USER_NOT_LOGGED_IN_SYNC,
            -> {
                dialog
                    .setIcon(R.drawable.sync_problem_24px)
                    .setPositiveButton(R.string.log_in) { _, _ ->
                        requireSyncErrorDialogListener().loginToSyncServer()
                    }.setNegativeButton(R.string.dialog_cancel) { _, _ -> }
                    .create()
            }

            DIALOG_SYNC_CONFLICT_RESOLUTION -> {
                // Sync conflict; allow user to cancel, or choose between local and remote versions
                dialog
                    .setIcon(R.drawable.sync_problem_24px)
                    .setPositiveButton(R.string.sync_conflict_keep_local_new) { _, _ ->
                        requireSyncErrorDialogListener().showSyncErrorDialog(
                            DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL,
                        )
                    }.setNegativeButton(R.string.sync_conflict_keep_remote_new) { _, _ ->
                        requireSyncErrorDialogListener().showSyncErrorDialog(
                            DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE,
                        )
                    }.setNeutralButton(R.string.dialog_cancel) { _, _ ->
                        activity?.dismissAllDialogFragments()
                    }.create()
            }

            DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL -> {
                // Confirmation before pushing local collection to server after sync conflict
                dialog
                    .setIcon(R.drawable.sync_problem_24px)
                    .setPositiveButton(R.string.dialog_positive_replace) { _, _ ->
                        syncAndDismissAllDialogFragments(ConflictResolution.FULL_UPLOAD)
                    }.setNegativeButton(R.string.dialog_cancel) { _, _ -> }
                    .create()
            }

            DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE -> {
                // Confirmation before overwriting local collection with server collection after sync conflict
                dialog
                    .setIcon(R.drawable.sync_problem_24px)
                    .setPositiveButton(R.string.dialog_positive_replace) { _, _ ->
                        syncAndDismissAllDialogFragments(ConflictResolution.FULL_DOWNLOAD)
                    }.setNegativeButton(R.string.dialog_cancel) { _, _ -> }
                    .create()
            }

            DIALOG_COLLECTION_TOO_LARGE -> {
                dialog
                    .setPositiveButton(R.string.check_db) { _, _ ->
                        activity?.dismissAllDialogFragments()
                        requireSyncErrorDialogListener().integrityCheck()
                    }.setNegativeButton(R.string.dialog_cancel) { _, _ -> }
                    .create()
            }
        }
    }

    private val title: String
        get() =
            when (dialogType) {
                Type.DIALOG_USER_NOT_LOGGED_IN_SYNC,
                -> res().getString(R.string.not_logged_in_title)
                DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL, DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE ->
                    res().getString(
                        R.string.sync_conflict_replace_title,
                    )

                DIALOG_SYNC_CONFLICT_RESOLUTION -> res().getString(R.string.sync_conflict_title_new)
                DIALOG_COLLECTION_TOO_LARGE -> res().getString(R.string.sync_error)
            }

    /**
     * Get the title which is shown in notification bar when dialog fragment can't be shown
     *
     * @return tile to be shown in notification in bar
     */
    override val notificationTitle: String
        get() {
            return title
        }

    private val message: String?
        get() =
            when (dialogType) {
                Type.DIALOG_USER_NOT_LOGGED_IN_SYNC,
                -> res().getString(R.string.login_create_account_message)
                DIALOG_SYNC_CONFLICT_RESOLUTION -> res().getString(R.string.sync_conflict_message_new)
                DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL ->
                    res().getString(
                        R.string.sync_conflict_local_confirm_new,
                    )

                DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE ->
                    res().getString(
                        R.string.sync_conflict_remote_confirm_new,
                    )

                else -> requireArguments().getString(DIALOG_MESSAGE_KEY)
            }

    /**
     * Get the message which is shown in notification bar when dialog fragment can't be shown
     *
     * @return message to be shown in notification in bar
     */
    override val notificationMessage: String?
        get() {
            return message
        }

    override val dialogHandlerMessage: SyncErrorDialogMessageHandler
        get() {
            val dialogMessage = requireArguments().getString(DIALOG_MESSAGE_KEY)
            return SyncErrorDialogMessageHandler(dialogType, dialogMessage)
        }

    /**
     * Syncs with [conflictResolution] then dismisses all dialog fragments.
     */
    fun syncAndDismissAllDialogFragments(conflictResolution: ConflictResolution? = null) {
        requireSyncErrorDialogListener().sync(conflictResolution)
        activity?.dismissAllDialogFragments()
    }

    enum class Type(
        val code: Int,
    ) {
        @Deprecated("Replaced with Compose LoginToAnkiWebDialog")
        DIALOG_USER_NOT_LOGGED_IN_SYNC(0),

        DIALOG_SYNC_CONFLICT_RESOLUTION(2),
        DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_LOCAL(
            3,
        ),
        DIALOG_SYNC_CONFLICT_CONFIRM_KEEP_REMOTE(4),
        DIALOG_COLLECTION_TOO_LARGE(12), ;

        companion object {
            fun fromCode(code: Int) = Type.entries.first { code == it.code }
        }
    }

    companion object {
        /**
         * Key for the ordinal of the sync error in Type
         */
        const val SYNC_ERROR_DIALOG_TYPE_KEY = "dialogType"

        /**
         * Key for the message to display in the dialog
         */
        const val DIALOG_MESSAGE_KEY = "dialogMessage"

        /**
         * A set of dialogs belonging to AnkiActivity which deal with sync problems
         *
         * @param dialogType An integer which specifies which of the sub-dialogs to show
         * @param dialogMessage A string which can be optionally used to set the dialog message
         */
        @CheckResult
        fun newInstance(
            dialogType: Type,
            dialogMessage: String?,
        ) = SyncErrorDialog().apply {
            arguments =
                Bundle().apply {
                    putInt(SYNC_ERROR_DIALOG_TYPE_KEY, dialogType.code)
                    putString(DIALOG_MESSAGE_KEY, dialogMessage)
                }
        }
    }

    class SyncErrorDialogMessageHandler(
        private val dialogType: Type,
        private val dialogMessage: String?,
    ) : DialogHandlerMessage(WhichDialogHandler.MSG_SHOW_SYNC_ERROR_DIALOG, "SyncErrorDialog") {
        override fun handleAsyncMessage(activity: AnkiActivity) {
            // we may be called via any AnkiActivity but media check is a DeckPicker thing
            activity.requireDeckPickerOrShowError()?.showSyncErrorDialog(dialogType, dialogMessage)
        }

        override fun toMessage(): Message =
            Message.obtain().apply {
                what = this@SyncErrorDialogMessageHandler.what
                data =
                    Bundle().apply {
                        putInt(SYNC_ERROR_DIALOG_TYPE_KEY, dialogType.code)
                        putString(DIALOG_MESSAGE_KEY, dialogMessage)
                    }
            }

        companion object {
            fun fromMessage(message: Message): SyncErrorDialogMessageHandler {
                val dialogType = Type.fromCode(message.data.getInt(SYNC_ERROR_DIALOG_TYPE_KEY))
                val dialogMessage = message.data.getString(DIALOG_MESSAGE_KEY)
                return SyncErrorDialogMessageHandler(dialogType, dialogMessage)
            }
        }
    }
}
