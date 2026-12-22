// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2024 Brayan Oliveira <brayandso.dev@gmail.com>

package com.ichi2.anki.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import anki.collection.Progress
import anki.sync.SyncAuth
import anki.sync.SyncCollectionResponse
import anki.sync.syncAuth
import com.ichi2.anki.Channel
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.SyncBackend
import com.ichi2.anki.applyCustomSyncCertificate
import com.ichi2.anki.notifications.NotificationId
import com.ichi2.anki.observability.ChangeManager.notifySubscribersAllValuesChanged
import com.ichi2.anki.setLastSyncTimeToNow
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.shouldFetchMedia
import com.ichi2.anki.utils.ext.trySetForeground
import com.ichi2.utils.NetworkUtils
import com.ichi2.utils.Permissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import timber.log.Timber
import kotlin.coroutines.cancellation.CancellationException

/**
 * Syncs collection and media in the background.
 *
 * The collection will be blocked while synchronizing, so any component that
 * depends on it should be blocked as well until the task ends.
 *
 * Media is synced by enqueueing a [SyncMediaWorker] work, which doesn't block the collection.
 *
 * Note that one-way syncs will be ignored, since they require user input.
 *
 * That is useful when the user isn't interacting with
 * the app, like when doing an automatic sync after leaving the app.
 */
class SyncWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val workManager = WorkManager.getInstance(context)
    private val cancelIntent = WorkManager.getInstance(context).createCancelPendingIntent(id)
    private val notificationManager: NotificationManagerCompat? =
        if (Permissions.canPostNotifications(context)) {
            NotificationManagerCompat.from(context)
        } else {
            null
        }

    override suspend fun doWork(): Result {
        Timber.v("SyncWorker::doWork")

        // Background work cannot prompt: skip LAN endpoints silently instead of hitting a timeout.
        val requestedEndpoint = inputData.getString(ENDPOINT_KEY)
        failFastIfLocalNetworkBlocked("SyncWorker", requestedEndpoint, Prefs.isCustomSyncEnabled)?.let {
            return it
        }

        // The constraint set by `start` normally guarantees this, but the preference may have been
        // changed since. Not a retry: it could loop on the metered network, and the sync is
        // requested again the next time it's needed.
        if (!Prefs.allowSyncOnMeteredConnections && NetworkUtils.isActiveNetworkMetered()) {
            Timber.i("SyncWorker: syncing on metered connections is disabled; skipping")
            return Result.failure()
        }

        val hkey =
            inputData.getString(HKEY_KEY)
                ?: return Result.failure()
        if (hkey != Prefs.hkey) {
            Timber.i("SyncWorker: account changed since enqueue; skipping")
            return Result.failure()
        }

        trySetForeground(getForegroundInfo())

        val auth =
            syncAuth {
                this.hkey = hkey
                inputData.getString(ENDPOINT_KEY)?.let {
                    endpoint = it
                }
            }
        val shouldSyncMedia =
            if (inputData.keyValueMap.containsKey(SYNC_MEDIA_KEY)) {
                inputData.getBoolean(SYNC_MEDIA_KEY, false)
            } else {
                shouldFetchMedia()
            }

        val syncCompleted =
            try {
                // WorkManager may have started the process, so the certificate may not be set yet
                applyCustomSyncCertificate()
                syncCollection(auth, shouldSyncMedia)
            } catch (cancellationException: CancellationException) {
                // SyncBackend has already aborted the sync
                Timber.i("SyncWorker: cancelled")
                notificationManager?.cancel(NotificationId.SYNC)
                throw cancellationException
            } catch (interruptedException: BackendInterruptedException) {
                // the user cancelled a sync in the foreground, which aborted this one: not an error
                Timber.i(interruptedException, "SyncWorker: aborted")
                notificationManager?.cancel(NotificationId.SYNC)
                return Result.failure()
            } catch (throwable: Throwable) {
                Timber.w(throwable)
                notify {
                    setContentTitle(applicationContext.getString(R.string.sync_error))
                    throwable.localizedMessage?.let { message ->
                        setContentText(message)
                    }
                }
                return Result.failure()
            }
        Timber.d("SyncWorker: cancelling notification")
        notificationManager?.cancel(NotificationId.SYNC)

        Timber.d("SyncWorker: success. Collection synced: %b", syncCompleted)
        if (syncCompleted) {
            if (Prefs.hkey == auth.hkey) {
                setLastSyncTimeToNow()
            }
            withContext(Dispatchers.Main.immediate) {
                notifySubscribersAllValuesChanged()
            }
        }
        return Result.success()
    }

    /**
     * @return whether the collection was synced. `false` if a one-way sync is required, as this is
     * skipped
     */
    private suspend fun syncCollection(
        auth: SyncAuth,
        syncMedia: Boolean,
    ): Boolean {
        Timber.v("SyncWorker::syncCollection")
        val response =
            coroutineScope {
                val monitor = launchProgressMonitor()
                try {
                    // media is synced by SyncMediaWorker
                    SyncBackend.syncCollection(auth, syncMedia = false)
                } finally {
                    Timber.d("Collection sync completed. Cancelling monitor...")
                    monitor.cancel()
                }
            }
        val syncAuth =
            if (response.hasNewEndpoint() && response.newEndpoint.isNotEmpty()) {
                Timber.i("sync endpoint updated")
                if (Prefs.hkey == auth.hkey) {
                    Prefs.currentSyncUri = response.newEndpoint
                }
                syncAuth {
                    hkey = auth.hkey
                    endpoint = response.newEndpoint
                }
            } else {
                auth
            }
        Timber.i("Sync required: %s", response.required)
        return when (response.required) {
            // a successful sync returns this value
            SyncCollectionResponse.ChangesRequired.NO_CHANGES -> {
                withCol {
                    _loadScheduler() // scheduler version may have changed
                    notetypes.clearCache()
                }
                if (syncMedia && Prefs.hkey == auth.hkey) {
                    syncMedia(syncAuth)
                }
                true
            }
            SyncCollectionResponse.ChangesRequired.FULL_SYNC,
            SyncCollectionResponse.ChangesRequired.FULL_DOWNLOAD,
            SyncCollectionResponse.ChangesRequired.FULL_UPLOAD,
            -> {
                Timber.d("One-way sync required: Skipping background sync")
                false
            }
            SyncCollectionResponse.ChangesRequired.UNRECOGNIZED,
            SyncCollectionResponse.ChangesRequired.NORMAL_SYNC,
            null,
            -> {
                TODO("should never happen")
            }
        }
    }

    /** Shows the progress of the sync in a notification until cancelled */
    private fun CoroutineScope.launchProgressMonitor() =
        launch(Dispatchers.IO) {
            try {
                val backend = CollectionManager.getBackend()
                var syncProgress: Progress.NormalSync? = null
                while (true) {
                    val progress = backend.latestProgress() // avoid sending repeated notifications
                    if (progress.hasNormalSync() && syncProgress != progress.normalSync) {
                        syncProgress = progress.normalSync
                        val text = syncProgress.run { "$added\n$removed" }
                        notify(getProgressNotification(text))
                    }
                    delay(100)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // failing to report progress must not fail the sync
                Timber.w(e, "Failed to monitor sync progress")
            }
        }

    private fun syncMedia(auth: SyncAuth) {
        Timber.i("Enqueuing SyncMediaWorker")
        workManager.enqueueUniqueWork(
            UniqueWorkNames.SYNC_MEDIA,
            ExistingWorkPolicy.KEEP,
            SyncMediaWorker.getWorkRequest(auth),
        )
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val cancelTitle = applicationContext.getString(R.string.dialog_cancel)
        val notification =
            buildNotification {
                setContentTitle(TR.syncSyncing())
                setOngoing(true)
                setProgress(0, 0, true)
                addAction(R.drawable.close_icon, cancelTitle, cancelIntent)
                foregroundServiceBehavior = NotificationCompat.FOREGROUND_SERVICE_DEFERRED
            }
        return ForegroundInfo(NotificationId.SYNC, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notify(notification: Notification) {
        notificationManager?.notify(NotificationId.SYNC, notification)
    }

    private fun notify(builder: NotificationCompat.Builder.() -> Unit) {
        notify(buildNotification(builder))
    }

    private fun buildNotification(block: NotificationCompat.Builder.() -> Unit): Notification =
        NotificationCompat
            .Builder(applicationContext, Channel.SYNC.id)
            .apply {
                priority = NotificationCompat.PRIORITY_LOW
                setSmallIcon(R.drawable.ic_star_notify)
                setCategory(NotificationCompat.CATEGORY_PROGRESS)
                setSilent(true)
                block()
            }.build()

    private fun getProgressNotification(progress: CharSequence): Notification {
        val cancelTitle = applicationContext.getString(R.string.dialog_cancel)

        return buildNotification {
            setContentTitle(TR.syncSyncing())
            setContentText(progress)
            setOngoing(true)
            addAction(R.drawable.close_icon, cancelTitle, cancelIntent)
        }
    }

    companion object {
        private const val HKEY_KEY = "hkey"
        private const val ENDPOINT_KEY = "endpoint"
        private const val SYNC_MEDIA_KEY = "syncMedia"

        /**
         * Enqueues a background sync, unless one is already enqueued or running.
         *
         * It waits for an unmetered network if the user hasn't allowed syncing on metered ones.
         */
        fun start(
            context: Context,
            syncAuth: SyncAuth,
            syncMedia: Boolean? = null,
        ) {
            val networkType =
                if (Prefs.allowSyncOnMeteredConnections) NetworkType.CONNECTED else NetworkType.UNMETERED
            val constraints =
                Constraints
                    .Builder()
                    .setRequiredNetworkType(networkType)
                    .build()

            val data =
                Data
                    .Builder()
                    .putString(HKEY_KEY, syncAuth.hkey)
                    .putString(ENDPOINT_KEY, syncAuth.endpoint)
                    .apply { syncMedia?.let { putBoolean(SYNC_MEDIA_KEY, it) } }
                    .build()

            val request =
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setInputData(data)
                    .setConstraints(constraints)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()

            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(UniqueWorkNames.SYNC, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager
                .getInstance(context)
                .cancelUniqueWork(UniqueWorkNames.SYNC)
        }
    }
}
