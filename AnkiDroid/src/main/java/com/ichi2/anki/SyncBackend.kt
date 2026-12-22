// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.annotation.VisibleForTesting
import anki.sync.SyncAuth
import anki.sync.SyncStatusResponse
import anki.sync.copy
import com.ichi2.anki.common.time.TimeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import net.ankiweb.rsdroid.Backend
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger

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
 * Coordinates off-queue sync backend calls so slow network requests cannot monopolize
 * [CollectionManager]'s serial queue or stack duplicate status checks under bad connectivity.
 */
object SyncBackend {
    internal const val STATUS_IO_TIMEOUT_SECS = 10
    internal const val INITIAL_FAILURE_BACKOFF_MS = 15_000L
    internal const val MAX_FAILURE_BACKOFF_MS = 120_000L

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

        val backend = CollectionManager.getBackend()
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
            statusScope.cancel()
            statusScope = CoroutineScope(SupervisorJob())
        }
    }
}
