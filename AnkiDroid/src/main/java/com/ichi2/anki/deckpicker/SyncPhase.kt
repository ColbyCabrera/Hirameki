// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.deckpicker

import android.os.Parcelable
import com.ichi2.anki.ConflictResolution
import kotlinx.parcelize.Parcelize

/**
 * What the foreground sync of [DeckPickerViewModel] is doing, or is waiting for the user to answer.
 *
 * One value, so the sync can't be running while a prompt about it is open.
 *
 * ```
 *            ┌─ NeedsLogin / AwaitingLocalNetworkRationale / AwaitingMeteredConfirmation ─┐
 * Idle ──────┴────────────────────────────────────────────────────────────────────────────┴─> Running
 *                                                                                               │
 *   Idle / NetworkError / CollectionTooLarge / NeedsLogin / AwaitingConflictChoice <────────────┘
 *
 * AwaitingConflictChoice ─> ConfirmingConflictReplace ─> Running
 * ```
 *
 * A media sync runs concurrently in [com.ichi2.anki.worker.SyncMediaWorker]: it isn't tracked here.
 */
sealed interface SyncPhase {
    /** Nothing is running, and there is nothing to ask. The only phase in which an automatic sync may start */
    data object Idle : SyncPhase

    /**
     * @param title Heading of the progress dialog
     * @param message Progress of the sync. Empty if unknown
     * @param showProgressDialog `false` until the sync has taken long enough that the dialog wouldn't just flash
     * @param blockInput Whether the screen must not be interacted with, even if the dialog isn't shown
     */
    data class Running(
        val kind: SyncKind,
        val title: String = "",
        val message: String = "",
        val showProgressDialog: Boolean = false,
        val blockInput: Boolean = false,
    ) : SyncPhase

    /**
     * The sync waits for the user.
     *
     * Only these are restored after process death. [Running] isn't, as its sync died with the
     * process: a restored one would never end, and would prevent all later syncs.
     */
    sealed interface Prompt :
        SyncPhase,
        Parcelable

    /** The user has no account */
    @Parcelize
    data object NeedsLogin : Prompt

    /** Explains why the system is about to ask for access to the local network, which hosts [endpoint] */
    @Parcelize
    data class AwaitingLocalNetworkRationale(
        val endpoint: String?,
        val conflict: ConflictResolution?,
        val mediaUsn: Int? = null,
    ) : Prompt

    /** The system is asking for access to the local network. Nothing is shown by the app */
    @Parcelize
    data class LocalNetworkPermissionPromptOpen(
        val conflict: ConflictResolution?,
        val mediaUsn: Int? = null,
    ) : Prompt

    /** The system no longer asks for access to the local network: it must be granted in the settings */
    @Parcelize
    data class LocalNetworkPermanentlyDenied(
        val endpoint: String?,
    ) : Prompt

    /**
     * @param syncMedia Whether media was to be synced when the sync was requested
     * @param alwaysAllowChecked State of the 'Don't show again' checkbox
     */
    @Parcelize
    data class AwaitingMeteredConfirmation(
        val syncMedia: Boolean,
        val alwaysAllowChecked: Boolean = false,
    ) : Prompt

    /**
     * The collections can't be merged. First step: choose which one to keep.
     *
     * @param mediaUsn received from the sync which found the conflict, for the one which resolves
     * it. `null` if media isn't synced
     */
    @Parcelize
    data class AwaitingConflictChoice(
        val mediaUsn: Int?,
    ) : Prompt

    /** Second step: confirm that the other collection will be lost */
    @Parcelize
    data class ConfirmingConflictReplace(
        val resolution: ConflictResolution,
        val mediaUsn: Int?,
    ) : Prompt

    @Parcelize
    data object NetworkError : Prompt

    /** @param details Localized message of the server */
    @Parcelize
    data class CollectionTooLarge(
        val details: String?,
    ) : Prompt
}

enum class SyncKind {
    Normal,
    FullDownload,
    FullUpload,
}

/**
 * Whether a newly requested sync may replace this phase.
 *
 * [conflict] is set if the user has already chosen which collection to keep, which also answers
 * [SyncPhase.AwaitingMeteredConfirmation] and the conflict prompts. Other requests must not bypass them.
 */
internal fun SyncPhase.canStartSync(conflict: ConflictResolution?): Boolean =
    when (this) {
        is SyncPhase.Running -> false

        is SyncPhase.AwaitingMeteredConfirmation,
        is SyncPhase.AwaitingConflictChoice,
        is SyncPhase.ConfirmingConflictReplace,
        -> conflict != null

        SyncPhase.Idle,
        SyncPhase.NeedsLogin,
        SyncPhase.NetworkError,
        is SyncPhase.AwaitingLocalNetworkRationale,
        // the user can't request a sync while the system's prompt is open: its result was lost
        is SyncPhase.LocalNetworkPermissionPromptOpen,
        is SyncPhase.LocalNetworkPermanentlyDenied,
        is SyncPhase.CollectionTooLarge,
        -> true
    }
