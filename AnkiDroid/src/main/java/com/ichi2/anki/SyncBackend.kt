// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.annotation.VisibleForTesting
import anki.sync.SyncAuth
import anki.sync.SyncCollectionResponse
import anki.sync.SyncStatusResponse
import anki.sync.copy
import anki.sync.syncLoginRequest
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.TimeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ankiweb.rsdroid.Backend
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

sealed interface SyncStatusResult {
    data class Success(
        val response: SyncStatusResponse,
    ) : SyncStatusResult

    data object SkippedSyncActive : SyncStatusResult

    data object SkippedFailureBackoff : SyncStatusResult

    data class Failed(
        val error: Exception,
    ) : SyncStatusResult
}

/**
 * Coordinates sync backend calls so slow network requests cannot monopolize [CollectionManager]'s
 * serial queue, stack duplicate status checks under bad connectivity, or overwrite each other's
 * abort handle.
 *
 * Lock order: [syncMutex] is always acquired *before* [CollectionManager]'s queue, never inside it.
 */
object SyncBackend {
    internal const val STATUS_IO_TIMEOUT_SECS = 10
    internal const val INITIAL_FAILURE_BACKOFF_MS = 15_000L
    internal const val MAX_FAILURE_BACKOFF_MS = 120_000L
    private val ABORT_RETRY_INTERVAL = 100.milliseconds

    private data class StatusKey(
        val backend: Backend,
        val hkey: String,
        val endpoint: String,
    )

    private data class AccountKey(
        val hkey: String,
        val endpoint: String,
    )

    private data class FailureBackoff(
        val consecutiveFailures: Int,
        val retryAfterMs: Long,
    )

    private val lock = Any()
    private val activeSyncCount = AtomicInteger(0)

    /**
     * Serializes login and collection syncs. The backend has a single abort slot for all of them, so
     * overlapping calls would leave the first unabortable, and an abort could hit the wrong one.
     * Media sync has its own slot, and status checks are not abortable: neither needs this.
     */
    @Volatile
    private var syncMutex = Mutex()
    private var statusScope = CoroutineScope(SupervisorJob())
    private val inFlightStatus = HashMap<StatusKey, Deferred<SyncStatusResult>>()
    private val failureBackoffs = HashMap<AccountKey, FailureBackoff>()

    val isSyncActive: Boolean
        get() = activeSyncCount.get() > 0

    internal inline fun <T> trackActiveSync(block: () -> T): T {
        activeSyncCount.incrementAndGet()
        return try {
            block()
        } finally {
            activeSyncCount.decrementAndGet()
        }
    }

    /**
     * Logs in to the sync server, off [CollectionManager]'s serial queue.
     *
     * Cancelling the caller aborts the request.
     */
    suspend fun login(
        username: String,
        password: String,
        endpoint: String?,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): SyncAuth {
        assertNotOnCollectionQueue("SyncBackend.login")
        return withContext(dispatcher) {
            val backend = CollectionManager.getBackend()
            val request =
                syncLoginRequest {
                    this.username = username
                    this.password = password
                    // the backend uses the default endpoint if this is unset
                    endpoint?.let { this.endpoint = it }
                }
            runAbortableSyncOp(backend) { backend.syncLogin(request) }
        }
    }

    /**
     * Performs a normal collection sync, on [CollectionManager]'s serial queue.
     *
     * Cancelling the caller aborts the sync.
     */
    suspend fun syncCollection(
        auth: SyncAuth,
        syncMedia: Boolean = false,
    ): SyncCollectionResponse {
        assertNotOnCollectionQueue("SyncBackend.syncCollection")
        // CollectionManager.getBackend may wait on the queue: don't block the calling thread
        val backend = withContext(Dispatchers.IO) { CollectionManager.getBackend() }
        return runAbortableSyncOp(backend) {
            val syncOp = this
            withCol {
                // the caller may have been cancelled while waiting for the queue
                syncOp.ensureActive()
                trackActiveSync { this.syncCollection(auth, syncMedia) }
            }
        }
    }

    /**
     * Replaces the server's collection with the local one if [upload], or the local collection with
     * the server's, on [CollectionManager]'s serial queue. The local collection is backed up before
     * it is replaced.
     *
     * Cancelling the caller aborts the transfer, which leaves the replaced collection unchanged.
     *
     * @param serverUsn see [SyncCollectionResponse.getServerMediaUsn]. `null` if media isn't synced
     */
    suspend fun fullUploadOrDownload(
        auth: SyncAuth,
        upload: Boolean,
        serverUsn: Int?,
    ) {
        assertNotOnCollectionQueue("SyncBackend.fullUploadOrDownload")
        val backend = withContext(Dispatchers.IO) { CollectionManager.getBackend() }
        runAbortableSyncOp(backend) {
            val syncOp = this
            try {
                withCol {
                    // the caller may have been cancelled while waiting for the queue
                    syncOp.ensureActive()
                    if (!upload) {
                        createBackup(
                            BackupManager.getBackupDirectoryFromCollection(colDb),
                            force = true,
                            waitForCompletion = true,
                        )
                        // a backup can't be aborted, so the caller may have been cancelled during it
                        syncOp.ensureActive()
                    }
                    close(downgrade = false, forFullSync = true)
                    try {
                        trackActiveSync { this.fullUploadOrDownload(auth, upload = upload, serverUsn = serverUsn) }
                    } finally {
                        reopen(afterFullSync = true)
                    }
                }
            } catch (e: Exception) {
                if (!CollectionManager.isOpenWithoutWaiting()) {
                    withContext(NonCancellable) { CollectionManager.ensureClosed() }
                }
                throw e
            }
        }
    }

    /**
     * Runs a blocking backend call which uses the backend's sync abort slot, aborting it as soon as
     * the calling coroutine is cancelled.
     *
     * Coroutine cancellation is cooperative, so it can't interrupt a thread which is blocked in the
     * backend. A sibling coroutine waits for the cancellation instead, on [Dispatchers.Default] as
     * the caller's dispatcher may be the blocked one.
     *
     * If [block] waits before making its backend call, it must check
     * [ensureActive][CoroutineScope.ensureActive] immediately before the call.
     *
     * @throws CancellationException if the caller was cancelled, regardless of how [block] failed.
     *  An abort from elsewhere is still a
     *  [BackendInterruptedException][net.ankiweb.rsdroid.exceptions.BackendInterruptedException].
     */
    private suspend fun <T> runAbortableSyncOp(
        backend: Backend,
        block: suspend CoroutineScope.() -> T,
    ): T =
        syncMutex.withLock {
            // joins the watcher before the lock is released: an abort can't hit the next operation
            coroutineScope {
                ensureActive()
                val finished = AtomicBoolean(false)
                val watcher =
                    launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) { abortUntilFinished(backend, finished) }
                        }
                    }
                try {
                    ensureActive()
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (isActive) throw e
                    Timber.i(e, "Sync operation failed after cancellation")
                    throw CancellationException("Sync operation cancelled", e)
                } finally {
                    finished.set(true)
                    watcher.cancel()
                }
            }
        }

    /**
     * An abort is lost if it arrives before the backend registers the operation's abort handle, so
     * repeat it until the operation returns.
     *
     * Do not use [Backend.setWantsAbort]: it is global, and would also stop a media sync.
     */
    private suspend fun abortUntilFinished(
        backend: Backend,
        finished: AtomicBoolean,
    ) {
        while (!finished.get()) {
            runCatching { backend.abortSync() }
                .onFailure { Timber.w(it, "Failed to abort sync") }
            delay(ABORT_RETRY_INTERVAL)
        }
    }

    fun clearStatusFailureBackoff() {
        synchronized(lock) {
            failureBackoffs.clear()
        }
    }

    /**
     * Queries `backend.syncStatus` off [CollectionManager]'s serial queue.
     *
     * - Fails fast in debug builds if accidentally invoked inside `withCol`.
     * - Skips while a collection sync is active (Rust holds its collection lock for the full sync).
     * - Coalesces concurrent requests for the same backend/account in its own scope so cancelling
     *   one caller does not cancel others.
     * - Applies exponential backoff after failures when [respectFailureBackoff] is `true`.
     */
    suspend fun status(
        auth: SyncAuth,
        respectFailureBackoff: Boolean = true,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): SyncStatusResult {
        assertNotOnCollectionQueue("SyncBackend.status")

        if (isSyncActive) {
            Timber.d("SyncBackend.status: skipping while a collection sync is active")
            return SyncStatusResult.SkippedSyncActive
        }

        // CollectionManager.getBackend may wait on the queue: don't block the calling thread
        val backend = withContext(dispatcher) { CollectionManager.getBackend() }
        val key = StatusKey(backend = backend, hkey = auth.hkey, endpoint = auth.endpoint)
        val accountKey = AccountKey(hkey = auth.hkey, endpoint = auth.endpoint)
        val requestAuth =
            if (auth.hasIoTimeoutSecs()) {
                auth
            } else {
                auth.copy { ioTimeoutSecs = STATUS_IO_TIMEOUT_SECS }
            }

        val (deferred, shouldStart) =
            synchronized(lock) {
                inFlightStatus[key]?.let { return@synchronized it to false }

                if (respectFailureBackoff) {
                    val backoff = failureBackoffs[accountKey]
                    val now = TimeManager.time.intTimeMS()
                    if (backoff != null && now < backoff.retryAfterMs) {
                        Timber.d(
                            "SyncBackend.status: skipping due to failure backoff (%dms remaining)",
                            backoff.retryAfterMs - now,
                        )
                        return SyncStatusResult.SkippedFailureBackoff
                    }
                }

                lateinit var created: Deferred<SyncStatusResult>
                created =
                    statusScope.async(dispatcher, start = CoroutineStart.LAZY) {
                        try {
                            executeStatus(backend, accountKey, requestAuth)
                        } finally {
                            synchronized(lock) {
                                if (inFlightStatus[key] === created) {
                                    inFlightStatus.remove(key)
                                }
                            }
                        }
                    }
                inFlightStatus[key] = created
                created to true
            }

        if (shouldStart) {
            deferred.start()
        }
        return deferred.await()
    }

    private fun executeStatus(
        backend: Backend,
        accountKey: AccountKey,
        auth: SyncAuth,
    ): SyncStatusResult {
        assertNotOnCollectionQueue("SyncBackend.executeStatus")
        if (isSyncActive) {
            return SyncStatusResult.SkippedSyncActive
        }
        val result =
            try {
                SyncStatusResult.Success(backend.syncStatus(auth))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyncStatusResult.Failed(e)
            }

        synchronized(lock) {
            when (result) {
                is SyncStatusResult.Success -> failureBackoffs.remove(accountKey)
                is SyncStatusResult.Failed -> recordFailureLocked(accountKey)
                SyncStatusResult.SkippedSyncActive,
                SyncStatusResult.SkippedFailureBackoff,
                -> Unit
            }
        }
        return result
    }

    private fun recordFailureLocked(accountKey: AccountKey) {
        val previousCount = failureBackoffs[accountKey]?.consecutiveFailures ?: 0
        val nextCount = (previousCount + 1).coerceAtMost(4)
        val backoffMs =
            (INITIAL_FAILURE_BACKOFF_MS shl (nextCount - 1))
                .coerceAtMost(MAX_FAILURE_BACKOFF_MS)
        failureBackoffs[accountKey] =
            FailureBackoff(
                consecutiveFailures = nextCount,
                retryAfterMs = TimeManager.time.intTimeMS() + backoffMs,
            )
    }

    private fun assertNotOnCollectionQueue(operation: String) {
        if (!CollectionManager.isOnQueueThread()) return
        val message = "$operation must not run inside CollectionManager's serial queue"
        if (BuildConfig.DEBUG) {
            throw IllegalStateException(message)
        } else {
            Timber.e(IllegalStateException(message), message)
        }
    }

    @VisibleForTesting
    fun resetForTests() {
        synchronized(lock) {
            inFlightStatus.clear()
            failureBackoffs.clear()
            activeSyncCount.set(0)
            // replaced rather than unlocked: a leaked holder releases the instance it locked
            syncMutex = Mutex()
            statusScope.cancel()
            statusScope = CoroutineScope(SupervisorJob())
        }
    }
}
