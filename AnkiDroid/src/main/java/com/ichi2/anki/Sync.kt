// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2022 Ankitects Pty Ltd <http://apps.ankiweb.net>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Soumya Ranjan Nanda <srnranjan2005@gmail.com>

package com.ichi2.anki

import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.lifecycleScope
import anki.backend.backendError
import anki.collection.Progress
import anki.sync.SyncAuth
import anki.sync.SyncCollectionResponse
import anki.sync.SyncStatusResponse
import anki.sync.syncAuth
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.dialogs.SyncErrorDialog
import com.ichi2.anki.observability.ChangeManager.notifySubscribersAllValuesChanged
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.settings.enums.ShouldFetchMedia
import com.ichi2.anki.worker.SyncMediaWorker
import com.ichi2.preferences.VersatileTextWithASwitchPreference
import com.ichi2.utils.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import net.ankiweb.rsdroid.exceptions.BackendSyncException
import timber.log.Timber
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

private const val SYNC_DIALOG_MINIMUM_INTERVAL_SECONDS = 5L

object SyncPreferences {
    const val CURRENT_SYNC_URI = "currentSyncUri"
    const val CUSTOM_SYNC_URI = "syncBaseUrl"
    const val CUSTOM_SYNC_ENABLED =
        CUSTOM_SYNC_URI + VersatileTextWithASwitchPreference.SWITCH_SUFFIX
}

enum class ConflictResolution {
    FULL_DOWNLOAD,
    FULL_UPLOAD,
}

fun syncAuth(): SyncAuth? {
    // Grab custom sync certificate from preferences (default is the empty string) and set it in CollectionManager
    val currentSyncCertificate = Prefs.customSyncCertificate ?: ""
    CollectionManager.updateCustomCertificate(currentSyncCertificate)

    val resolvedEndpoint = getEndpoint()
    return Prefs.hkey?.let {
        syncAuth {
            this.hkey = it
            if (resolvedEndpoint != null) {
                this.endpoint = resolvedEndpoint
            }
        }
    }
}

fun getEndpoint(): String? {
    val currentEndpoint = Prefs.currentSyncUri?.ifEmpty { null }
    val customEndpoint =
        if (Prefs.isCustomSyncEnabled) {
            Prefs.customSyncUri
        } else {
            null
        }
    return currentEndpoint ?: customEndpoint
}

/**
 * Whether the user has a sync account.
 * Returning true does not guarantee that the user actually synced recently,
 * or even that the ankiweb account is still valid.
 */
fun isLoggedIn(): Boolean = !Prefs.hkey.isNullOrEmpty()

fun millisecondsSinceLastSync() = TimeManager.time.intTimeMS() - Prefs.lastSyncTime

fun DeckPicker.handleNewSync(
    conflict: ConflictResolution?,
    syncMedia: Boolean,
) {
    val auth = syncAuth()
    if (auth == null) {
        viewModel.isSyncing.value = false
        return
    }
    val deckPicker = this
    launchCatchingTask {
        try {
            val syncCompleted =
                when (conflict) {
                    ConflictResolution.FULL_DOWNLOAD -> {
                        handleDownload(
                            deckPicker,
                            auth,
                            deckPicker.mediaUsnOnConflict,
                        )
                        true
                    }

                    ConflictResolution.FULL_UPLOAD -> {
                        handleUpload(
                            deckPicker,
                            auth,
                            deckPicker.mediaUsnOnConflict,
                        )
                        true
                    }

                    null -> handleNormalSync(deckPicker, auth, syncMedia)
                }
            if (syncCompleted) {
                withCol { notetypes.clearCache() }
                notifySubscribersAllValuesChanged(deckPicker)
                setLastSyncTimeToNow()
                refreshState()
            }
        } catch (exc: BackendSyncException.BackendSyncAuthFailedException) {
            // auth failed; log out
            updateLogin("", "")
            throw exc
        } catch (exc: BackendSyncException) {
            if (exc.isCollectionTooLargeException()) {
                deckPicker.showSyncErrorDialog(
                    SyncErrorDialog.Type.DIALOG_COLLECTION_TOO_LARGE,
                    exc.localizedMessage,
                )
                return@launchCatchingTask
            }
            throw exc
        } catch (exc: BackendNetworkException) {
            Timber.w(exc, "Network error during sync")
            deckPicker.viewModel.setShowNetworkErrorDialog(true)
            deckPicker.refreshState()
        } finally {
            deckPicker.viewModel.isSyncing.value = false
        }
    }
}

private val collectionTooLargeDetailsRegex =
    Regex("""\b\d+(?:\.\d{2})?(?: MB)? > \d+(?:\.\d{2})?(?: MB)?\b""")

@VisibleForTesting
internal fun BackendSyncException.isCollectionTooLargeException(): Boolean =
    message?.let { collectionTooLargeDetailsRegex.containsMatchIn(it) } == true

fun updateLogin(
    username: String,
    hkey: String,
) {
    Prefs.username = username
    Prefs.hkey = hkey
    SyncBackend.clearStatusFailureBackoff()
}

fun cancelSync(backend: Backend) {
    backend.setWantsAbort()
    backend.abortSync()
}

private suspend fun handleNormalSync(
    deckPicker: DeckPicker,
    auth: SyncAuth,
    syncMedia: Boolean,
): Boolean {
    Timber.i("Sync: Normal collection sync")
    var auth2 = auth
    val viewModel = deckPicker.viewModel
    val backend = CollectionManager.getBackend()

    val hasChanges =
        when (
            val statusResult =
                SyncBackend.status(
                    auth = auth,
                    respectFailureBackoff = false,
                    dispatcher = Dispatchers.IO,
                )
        ) {
            is SyncStatusResult.Success -> statusResult.response.required != SyncStatusResponse.Required.NO_CHANGES
            SyncStatusResult.SkippedSyncActive,
            SyncStatusResult.SkippedFailureBackoff,
            -> true
            is SyncStatusResult.Failed -> {
                Timber.e(statusResult.error, "Failed to get sync status")
                true
            }
        }
    val showDialog =
        hasChanges ||
            millisecondsSinceLastSync() >
            TimeUnit.SECONDS.toMillis(
                SYNC_DIALOG_MINIMUM_INTERVAL_SECONDS,
            )

    if (showDialog) {
        viewModel.showSyncDialog(deckPicker.getString(R.string.syncing), "") {
            cancelSync(backend)
        }
    }

    val syncJob =
        if (showDialog) {
            deckPicker.lifecycleScope.launch {
                while (isActive) {
                    val progress = backend.latestProgress()
                    if (progress.hasNormalSync()) {
                        val added = progress.normalSync.added
                        val removed = progress.normalSync.removed
                        viewModel.updateSyncDialog("$added\n$removed")
                    }
                    delay(100.milliseconds)
                }
            }
        } else {
            null
        }

    val output =
        try {
            withCol {
                SyncBackend.trackActiveSync {
                    syncCollection(auth2, syncMedia = false) // media is synced by SyncMediaWorker
                }
            }
        } finally {
            syncJob?.cancel()
            if (showDialog) {
                viewModel.hideSyncDialog()
            }
        }

    if (output.hasNewEndpoint() && output.newEndpoint.isNotEmpty()) {
        Timber.i("sync endpoint updated")
        Prefs.currentSyncUri = output.newEndpoint
        auth2 =
            syncAuth {
                this.hkey = auth.hkey
                endpoint = output.newEndpoint
            }
    }
    val mediaUsn =
        if (syncMedia) {
            output.serverMediaUsn
        } else {
            null
        }

    Timber.i("sync result: ${output.required}")
    return when (output.required) {
        // a successful sync returns this value
        SyncCollectionResponse.ChangesRequired.NO_CHANGES -> {
            // scheduler version may have changed
            withCol { _loadScheduler() }
            if (hasChanges) {
                val message =
                    if (syncMedia) {
                        R.string.col_synced_media_in_background
                    } else {
                        R.string.sync_database_acknowledge
                    }
                deckPicker.showSyncLogMessage(message, output.serverMessage)
            }
            if (syncMedia) {
                SyncMediaWorker.start(deckPicker, auth2)
            }
            true
        }

        SyncCollectionResponse.ChangesRequired.FULL_DOWNLOAD -> {
            handleDownload(deckPicker, auth2, mediaUsn)
            true
        }

        SyncCollectionResponse.ChangesRequired.FULL_UPLOAD -> {
            handleUpload(deckPicker, auth2, mediaUsn)
            true
        }

        SyncCollectionResponse.ChangesRequired.FULL_SYNC -> {
            deckPicker.mediaUsnOnConflict = mediaUsn
            deckPicker.showSyncErrorDialog(SyncErrorDialog.Type.DIALOG_SYNC_CONFLICT_RESOLUTION)
            false
        }

        SyncCollectionResponse.ChangesRequired.NORMAL_SYNC,
        SyncCollectionResponse.ChangesRequired.UNRECOGNIZED,
        null,
        -> {
            Timber.e("Unexpected sync status: ${output.required}")
            throw BackendNetworkException(backendError {})
        }
    }
}

private fun fullDownloadProgress(title: String): ProgressContext.() -> Unit =
    {
        fun Progress.FullSync.toAmount() = ProgressContext.Amount(transferred.toLong(), total.toLong())
        text = title
        amount =
            if (progress.hasFullSync() && progress.fullSync.total > 0) {
                progress.fullSync.toAmount()
            } else {
                null
            }
    }

private suspend fun handleDownload(
    deckPicker: DeckPicker,
    auth: SyncAuth,
    mediaUsn: Int?,
) {
    Timber.i("Sync: Full collection download requested")
    deckPicker.withProgress(
        progressContext = ProgressContext.ofBytes(context = deckPicker).copy(separator = "\n"),
        extractProgress = fullDownloadProgress(TR.syncDownloadingFromAnkiweb()),
        onCancel = ::cancelSync,
        manualCancelButton = R.string.dialog_cancel,
    ) {
        withCol {
            try {
                createBackup(
                    BackupManager.getBackupDirectoryFromCollection(colDb),
                    force = true,
                    waitForCompletion = true,
                )
                close(downgrade = false, forFullSync = true)
                SyncBackend.trackActiveSync {
                    fullUploadOrDownload(auth, upload = false, serverUsn = mediaUsn)
                }
            } finally {
                reopen(afterFullSync = true)
            }
        }
        if (mediaUsn != null) {
            SyncMediaWorker.start(deckPicker, auth)
        }
    }

    Timber.i("Full Download Completed")
    deckPicker.showSyncLogMessage(R.string.backup_one_way_sync_from_server, "")
}

private suspend fun handleUpload(
    deckPicker: DeckPicker,
    auth: SyncAuth,
    mediaUsn: Int?,
) {
    Timber.i("Sync: Full collection upload requested")
    deckPicker.withProgress(
        progressContext = ProgressContext.ofBytes(context = deckPicker).copy(separator = "\n"),
        extractProgress = fullDownloadProgress(TR.syncUploadingToAnkiweb()),
        onCancel = ::cancelSync,
        manualCancelButton = R.string.dialog_cancel,
    ) {
        withCol {
            close(downgrade = false, forFullSync = true)
            try {
                SyncBackend.trackActiveSync {
                    fullUploadOrDownload(auth, upload = true, serverUsn = mediaUsn)
                }
            } finally {
                reopen(afterFullSync = true)
            }
        }
        if (mediaUsn != null) {
            SyncMediaWorker.start(deckPicker, auth)
        }
    }
    Timber.i("Full Upload Completed")
    deckPicker.showSyncLogMessage(R.string.sync_log_uploading_message, "")
}

fun cancelMediaSync(backend: Backend) {
    backend.setWantsAbort()
    backend.abortMediaSync()
}

/**
 * Whether media should be fetched on sync. Options from preferences are:
 * * Always
 * * Only if unmetered
 * * Never
 */
fun shouldFetchMedia(): Boolean {
    val shouldFetchMedia = Prefs.shouldFetchMedia
    return shouldFetchMedia == ShouldFetchMedia.ALWAYS ||
        (shouldFetchMedia == ShouldFetchMedia.ONLY_UNMETERED && !NetworkUtils.isActiveNetworkMetered())
}

suspend fun monitorMediaSync(deckPicker: DeckPicker) {
    val backend = CollectionManager.getBackend()
    val viewModel = deckPicker.viewModel

    viewModel.showSyncDialog(TR.syncMediaLogTitle(), "") {
        cancelMediaSync(backend)
    }

    suspend fun showMessage(msg: String) = viewModel.showSnackbar(msg)

    withContext(Dispatchers.IO) {
        try {
            while (isActive) {
                // this will throw if the sync exited with an error
                val resp = backend.mediaSyncStatus()
                if (!resp.active) {
                    break
                }
                val text = resp.progress.run { "$added\n$removed\n$checked" }
                viewModel.updateSyncDialog(text)
                delay(100.milliseconds)
            }
            showMessage(TR.syncMediaComplete())
        } catch (_: BackendInterruptedException) {
            showMessage(TR.syncMediaAborted())
        } catch (_: CancellationException) {
            // do nothing
        } catch (_: Exception) {
            showMessage(TR.syncMediaFailed())
        } finally {
            viewModel.hideSyncDialog()
        }
    }
}

/**
 * Show a simple snackbar message or notification if the activity is not in foreground
 * @param messageResource String resource for message
 */
suspend fun DeckPicker.showSyncLogMessage(
    @StringRes messageResource: Int,
    syncMessage: String?,
) {
    if (activityPaused) {
        val res = AnkiDroidApp.appResources
        showSimpleNotification(
            res.getString(R.string.app_name),
            res.getString(messageResource),
            Channel.SYNC,
        )
    } else {
        if (syncMessage.isNullOrEmpty()) {
            viewModel.showSnackbar(getString(messageResource))
        } else {
            val res = AnkiDroidApp.appResources
            showSimpleMessageDialog(title = res.getString(messageResource), message = syncMessage)
        }
    }
}

fun setLastSyncTimeToNow() {
    Prefs.lastSyncTime = TimeManager.time.intTimeMS()
    SyncBackend.clearStatusFailureBackoff()
}
