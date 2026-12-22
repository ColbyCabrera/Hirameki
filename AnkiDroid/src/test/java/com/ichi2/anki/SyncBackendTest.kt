// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.sync.SyncAuth
import anki.sync.SyncCollectionResponse
import anki.sync.SyncLoginRequest
import anki.sync.SyncStatusResponse
import anki.sync.syncAuth
import anki.sync.syncCollectionResponse
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.MockTime
import com.ichi2.anki.common.time.TimeManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class SyncBackendTest : RobolectricTest() {
    private lateinit var mockBackend: Backend
    private lateinit var mockTime: MockTime

    private val defaultAuth: SyncAuth =
        syncAuth {
            hkey = "test-hkey"
            endpoint = "https://sync.example.com"
        }

    @Before
    fun setUpSyncBackendTest() {
        mockTime = MockTime(1_000_000L)
        TimeManager.resetWith(mockTime)
        SyncBackend.resetForTests()
        mockBackend = mockk(relaxed = true)
        mockkObject(CollectionManager)
        every { CollectionManager.getBackend() } returns mockBackend
    }

    @After
    fun tearDownSyncBackendTest() {
        unmockkObject(mockBackend)
        unmockkObject(CollectionManager)
        SyncBackend.resetForTests()
    }

    @Test
    fun `status throws in debug builds if invoked inside CollectionManager queue`() {
        runBlocking {
            withCol {
                assertFailsWith<IllegalStateException> {
                    runBlocking {
                        SyncBackend.status(defaultAuth)
                    }
                }
            }
        }
        verify(exactly = 0) { mockBackend.syncStatus(any()) }
    }

    @Test
    fun `status applies short ioTimeoutSecs by default and preserves explicit timeout`() =
        runBlocking {
            val captured = mutableListOf<SyncAuth>()
            every { mockBackend.syncStatus(capture(captured)) } returns
                SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NO_CHANGES).build()

            val result1 = SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO)
            assertIs<SyncStatusResult.Success>(result1)
            assertEquals(SyncBackend.STATUS_IO_TIMEOUT_SECS, captured[0].ioTimeoutSecs)

            val explicitAuth =
                syncAuth {
                    hkey = "test-hkey"
                    endpoint = "https://sync.example.com"
                    ioTimeoutSecs = 42
                }
            val result2 = SyncBackend.status(explicitAuth, dispatcher = Dispatchers.IO)
            assertIs<SyncStatusResult.Success>(result2)
            assertEquals(42, captured[1].ioTimeoutSecs)
        }

    @Test
    fun `stalled status call does not block CollectionManager withCol`() {
        // Ensure the collection is open before blocking the status request
        col
        val statusEntered = CountDownLatch(1)
        val releaseStatus = CountDownLatch(1)
        every { mockBackend.syncStatus(any()) } answers {
            statusEntered.countDown()
            assertTrue(releaseStatus.await(10, TimeUnit.SECONDS))
            SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NO_CHANGES).build()
        }

        val statusThread =
            thread {
                runBlocking {
                    SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO)
                }
            }
        try {
            assertTrue(statusEntered.await(10, TimeUnit.SECONDS), "syncStatus never started")

            val colCompleted = CountDownLatch(1)
            val colThread =
                thread {
                    runBlocking {
                        withCol { decks.count() }
                        colCompleted.countDown()
                    }
                }
            assertTrue(
                colCompleted.await(5, TimeUnit.SECONDS),
                "withCol was blocked by a stalled SyncBackend.status() call",
            )
            colThread.join(5_000)
        } finally {
            releaseStatus.countDown()
            statusThread.join(10_000)
        }
    }

    @Test
    fun `stalled CollectionManager withCol does not block SyncBackend status`() {
        col
        val colHeld = CountDownLatch(1)
        val releaseCol = CountDownLatch(1)
        every { mockBackend.syncStatus(any()) } returns
            SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NORMAL_SYNC).build()

        val holderThread =
            thread {
                runBlocking {
                    withCol {
                        colHeld.countDown()
                        assertTrue(releaseCol.await(10, TimeUnit.SECONDS))
                    }
                }
            }
        try {
            assertTrue(colHeld.await(10, TimeUnit.SECONDS), "withCol holder never acquired queue")

            val statusDone = CountDownLatch(1)
            var result: SyncStatusResult? = null
            val statusThread =
                thread {
                    runBlocking {
                        result = SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO)
                        statusDone.countDown()
                    }
                }
            assertTrue(
                statusDone.await(5, TimeUnit.SECONDS),
                "SyncBackend.status() waited on CollectionManager.queue",
            )
            statusThread.join(5_000)
            val success = assertIs<SyncStatusResult.Success>(result)
            assertEquals(SyncStatusResponse.Required.NORMAL_SYNC, success.response.required)
        } finally {
            releaseCol.countDown()
            holderThread.join(10_000)
        }
    }

    @Test
    fun `status does not obtain the backend on the calling thread`() {
        // getBackend waits for the queue if the backend must be created
        val requestedOn = CopyOnWriteArrayList<Thread>()
        every { CollectionManager.getBackend() } answers {
            requestedOn.add(Thread.currentThread())
            mockBackend
        }
        every { mockBackend.syncStatus(any()) } returns
            SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NORMAL_SYNC).build()

        assertIs<SyncStatusResult.Success>(runBlocking { SyncBackend.status(defaultAuth) })

        assertTrue(requestedOn.isNotEmpty(), "the backend was not requested")
        assertFalse(Thread.currentThread() in requestedOn, "status() may block the caller")
    }

    @Test
    fun `single-flight coalesces concurrent callers and survives one caller cancelling`() =
        runBlocking {
            val statusEntered = CountDownLatch(1)
            val releaseStatus = CountDownLatch(1)
            val callCount = AtomicInteger(0)
            every { mockBackend.syncStatus(any()) } answers {
                callCount.incrementAndGet()
                statusEntered.countDown()
                assertTrue(releaseStatus.await(10, TimeUnit.SECONDS))
                SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NORMAL_SYNC).build()
            }

            val callerA = async(Dispatchers.IO) { SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO) }
            try {
                assertTrue(statusEntered.await(10, TimeUnit.SECONDS), "syncStatus never entered")
                val callerB = async(Dispatchers.IO) { SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO) }

                // Give callerB a moment to attach to the in-flight Deferred before cancelling callerA
                Thread.sleep(50)
                callerA.cancelAndJoin()

                releaseStatus.countDown()
                val resultB = assertIs<SyncStatusResult.Success>(callerB.await())
                assertEquals(SyncStatusResponse.Required.NORMAL_SYNC, resultB.response.required)
                assertEquals(1, callCount.get(), "Concurrent callers should coalesce into a single backend call")
            } finally {
                releaseStatus.countDown()
            }
        }

    @Test
    fun `failure applies exponential backoff, manual bypass resets on success, and clear resets`() =
        runBlocking {
            val networkError = BackendNetworkException(backendError { message = "timed out" })
            every { mockBackend.syncStatus(any()) } throws networkError

            // 1st failure -> 15s backoff
            assertIs<SyncStatusResult.Failed>(SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            assertEquals(SyncStatusResult.SkippedFailureBackoff, SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            verify(exactly = 1) { mockBackend.syncStatus(any()) }

            // Still inside 15s backoff window
            mockTime.addMs(SyncBackend.INITIAL_FAILURE_BACKOFF_MS - 1)
            assertEquals(SyncStatusResult.SkippedFailureBackoff, SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            verify(exactly = 1) { mockBackend.syncStatus(any()) }

            // Past 15s -> 2nd failure doubles backoff to 30s
            mockTime.addMs(1)
            assertIs<SyncStatusResult.Failed>(SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            verify(exactly = 2) { mockBackend.syncStatus(any()) }

            mockTime.addMs(SyncBackend.INITIAL_FAILURE_BACKOFF_MS)
            assertEquals(SyncStatusResult.SkippedFailureBackoff, SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            verify(exactly = 2) { mockBackend.syncStatus(any()) }

            // Manual status check bypasses backoff and clears it on success
            val okSlot = slot<SyncAuth>()
            every { mockBackend.syncStatus(capture(okSlot)) } returns
                SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NO_CHANGES).build()

            assertIs<SyncStatusResult.Success>(
                SyncBackend.status(defaultAuth, respectFailureBackoff = false, dispatcher = Dispatchers.IO),
            )
            assertIs<SyncStatusResult.Success>(
                SyncBackend.status(defaultAuth, respectFailureBackoff = true, dispatcher = Dispatchers.IO),
            )
            verify(exactly = 4) { mockBackend.syncStatus(any()) }

            // Explicit clearStatusFailureBackoff also lifts backoff immediately
            every { mockBackend.syncStatus(any()) } throws networkError
            assertIs<SyncStatusResult.Failed>(SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            assertEquals(SyncStatusResult.SkippedFailureBackoff, SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            SyncBackend.clearStatusFailureBackoff()
            assertIs<SyncStatusResult.Failed>(SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO))
            verify(exactly = 6) { mockBackend.syncStatus(any()) }
        }

    @Test
    fun `cancellation during status does not record failure backoff`() =
        runBlocking {
            every { mockBackend.syncStatus(any()) } throws CancellationException("cancelled")

            assertFailsWith<CancellationException> {
                SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO)
            }

            every { mockBackend.syncStatus(any()) } returns
                SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NO_CHANGES).build()
            assertIs<SyncStatusResult.Success>(
                SyncBackend.status(defaultAuth, respectFailureBackoff = true, dispatcher = Dispatchers.IO),
            )
            verify(exactly = 2) { mockBackend.syncStatus(any()) }
        }

    @Test
    fun `status skips without calling backend while a collection sync is active`() =
        runBlocking {
            val result =
                SyncBackend.trackActiveSync {
                    runBlocking {
                        SyncBackend.status(defaultAuth, dispatcher = Dispatchers.IO)
                    }
                }
            assertEquals(SyncStatusResult.SkippedSyncActive, result)
            verify(exactly = 0) { mockBackend.syncStatus(any()) }
        }

    @Test
    fun `login and syncCollection throw inside CollectionManager queue`() {
        runBlocking {
            withCol {
                assertFailsWith<IllegalStateException> { runBlocking { login() } }
                assertFailsWith<IllegalStateException> { runBlocking { SyncBackend.syncCollection(defaultAuth) } }
                assertFailsWith<IllegalStateException> { runBlocking { fullSync(upload = true) } }
            }
        }
        verify(exactly = 0) { mockBackend.syncLogin(any<SyncLoginRequest>()) }
    }

    @Test
    fun `login passes credentials and does not abort on completion`() =
        runBlocking {
            val requests = mutableListOf<SyncLoginRequest>()
            every { mockBackend.syncLogin(capture(requests)) } returns defaultAuth

            assertEquals(defaultAuth, login(endpoint = null))
            assertFalse(requests[0].hasEndpoint())

            login(endpoint = "https://sync.example.com")
            assertEquals("user", requests[1].username)
            assertEquals("pass", requests[1].password)
            assertEquals("https://sync.example.com", requests[1].endpoint)

            verify(exactly = 0) { mockBackend.abortSync() }
        }

    @Test
    fun `stalled login does not block withCol`() =
        runBlocking {
            col
            val op = BlockedOp(defaultAuth)
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } answers { op.run() }
            val login = async(Dispatchers.IO) { login() }
            try {
                op.awaitEntered()
                withTimeout(5.seconds) { async(Dispatchers.IO) { withCol { decks.count() } }.await() }
            } finally {
                op.release()
            }
            assertEquals(defaultAuth, login.await())
        }

    @Test
    fun `stalled withCol does not block login`() =
        runBlocking {
            col
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } returns defaultAuth
            val op = BlockedOp(Unit)
            val holder = async(Dispatchers.IO) { withCol { op.run() } }
            try {
                op.awaitEntered()
                withTimeout(5.seconds) { login() }
            } finally {
                op.release()
            }
            holder.await()
        }

    @Test
    fun `cancelling login aborts it while blocked`() =
        runBlocking {
            val op = BlockedOp(defaultAuth)
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } answers { op.run() }
            every { mockBackend.abortSync() } answers { op.abort() }

            assertCancellationAborts(op) { login() }
        }

    @Test
    fun `cancelling syncCollection aborts it while blocked`() =
        runBlocking {
            val op = BlockedOp(syncedResponse)
            useCollectionBackend()
            every { mockBackend.syncCollection(any(), any()) } answers { op.run() }
            every { mockBackend.abortSync() } answers { op.abort() }

            assertCancellationAborts(op) { SyncBackend.syncCollection(defaultAuth) }
            assertFalse(SyncBackend.isSyncActive)
        }

    @Test
    fun `abort is repeated if it arrives before the backend can handle it`() =
        runBlocking {
            val op = BlockedOp(defaultAuth)
            val aborts = AtomicInteger(0)
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } answers { op.run() }
            // no abort handle is registered for the first call
            every { mockBackend.abortSync() } answers { if (aborts.incrementAndGet() > 1) op.abort() }

            assertCancellationAborts(op) { login() }
        }

    @Test
    fun `failure after cancellation is reported as cancellation`() =
        runBlocking {
            val op = BlockedOp(defaultAuth) { BackendNetworkException(backendError { }) }
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } answers { op.run() }
            every { mockBackend.abortSync() } answers { op.abort() }

            assertCancellationAborts(op) { login() }
        }

    @Test
    fun `external abort is not reported as cancellation`() =
        runBlocking {
            useCollectionBackend()
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } throws BackendInterruptedException(backendError { })
            every { mockBackend.syncCollection(any(), any()) } throws BackendInterruptedException(backendError { })

            assertFailsWith<BackendInterruptedException> { login() }
            assertFailsWith<BackendInterruptedException> { SyncBackend.syncCollection(defaultAuth) }
            verify(exactly = 0) { mockBackend.abortSync() }
        }

    @Test
    fun `syncCollection returns response, tracks activity and does not abort`() =
        runBlocking {
            useCollectionBackend()
            var activeDuringSync = false
            every { mockBackend.syncCollection(any(), any()) } answers {
                activeDuringSync = SyncBackend.isSyncActive
                syncedResponse
            }

            assertEquals(syncedResponse, SyncBackend.syncCollection(defaultAuth))
            assertTrue(activeDuringSync)
            assertFalse(SyncBackend.isSyncActive)
            verify(exactly = 1) { mockBackend.syncCollection(defaultAuth, false) }
            verify(exactly = 0) { mockBackend.abortSync() }
        }

    @Test
    fun `login and syncCollection do not overlap`() =
        runBlocking {
            useCollectionBackend()
            val loginOp = BlockedOp(defaultAuth)
            val syncOp = BlockedOp(syncedResponse)
            every { mockBackend.syncLogin(any<SyncLoginRequest>()) } answers { loginOp.run() }
            every { mockBackend.syncCollection(any(), any()) } answers { syncOp.run() }

            val login = async(Dispatchers.IO) { login() }
            try {
                loginOp.awaitEntered()
                val sync = async(Dispatchers.IO) { SyncBackend.syncCollection(defaultAuth) }
                syncOp.assertNotEntered()
                loginOp.release()
                login.await()

                syncOp.awaitEntered()
                val secondLogin = async(Dispatchers.IO) { login() }
                Thread.sleep(NOT_ENTERED_WAIT_MS)
                verify(exactly = 1) { mockBackend.syncLogin(any<SyncLoginRequest>()) }
                syncOp.release()
                assertEquals(syncedResponse, sync.await())
                assertEquals(defaultAuth, secondLogin.await())
            } finally {
                loginOp.release()
                syncOp.release()
            }
        }

    @Test
    fun `cancelling while waiting for the lock neither calls nor aborts the backend`() =
        runBlocking {
            useCollectionBackend()
            val op = BlockedOp(syncedResponse)
            every { mockBackend.syncCollection(any(), any()) } answers { op.run() }
            val holder = launch(Dispatchers.IO) { SyncBackend.syncCollection(defaultAuth) }
            try {
                op.awaitEntered()
                val login = launch(Dispatchers.IO) { login() }
                Thread.sleep(NOT_ENTERED_WAIT_MS)
                withTimeout(5.seconds) { login.cancelAndJoin() }
            } finally {
                op.release()
            }
            holder.join()
            verify(exactly = 0) { mockBackend.syncLogin(any<SyncLoginRequest>()) }
            verify(exactly = 0) { mockBackend.abortSync() }
        }

    @Test
    fun `cancelling while waiting for the queue does not start syncCollection`() =
        runBlocking {
            useCollectionBackend()
            every { mockBackend.syncCollection(any(), any()) } returns syncedResponse
            val op = BlockedOp(Unit)
            val holder = launch(Dispatchers.IO) { withCol { op.run() } }
            try {
                op.awaitEntered()
                val sync = launch(Dispatchers.IO) { SyncBackend.syncCollection(defaultAuth) }
                Thread.sleep(NOT_ENTERED_WAIT_MS)
                sync.cancel()
                op.release()
                withTimeout(5.seconds) { sync.join() }
            } finally {
                op.release()
            }
            holder.join()
            verify(exactly = 0) { mockBackend.syncCollection(any(), any()) }
        }

    @Test
    fun `cancelling a full sync aborts it and reopens the collection`() =
        runBlocking {
            for (upload in listOf(true, false)) {
                val fullSync = MockFullSync()
                val op = BlockedOp(Unit)
                every { fullSync.collection.fullUploadOrDownload(any(), any(), any()) } answers { op.run() }
                every { mockBackend.abortSync() } answers { op.abort() }

                assertCancellationAborts(op) { fullSync(upload) }

                assertFalse(SyncBackend.isSyncActive)
                verify(exactly = 1) { fullSync.collection.fullUploadOrDownload(defaultAuth, 12, upload) }
                assertEquals(1, fullSync.closed)
                assertEquals(1, fullSync.reopened)
            }
        }

    @Test
    fun `cancelling during the backup does not start the download`() =
        runBlocking {
            val fullSync = MockFullSync()
            val backup = BlockedOp(true)
            every { fullSync.collection.createBackup(any(), any(), any()) } answers { backup.run() }
            val download = launch(Dispatchers.IO) { fullSync(upload = false) }
            try {
                backup.awaitEntered()
                download.cancel()
            } finally {
                backup.release()
            }
            withTimeout(5.seconds) { download.join() }

            verify(exactly = 0) { fullSync.collection.fullUploadOrDownload(any(), any(), any()) }
            assertEquals(0, fullSync.closed, "the collection must remain open")
        }

    @Test
    fun `failed full sync reopens the collection`() =
        runBlocking {
            val fullSync = MockFullSync()
            every { fullSync.collection.fullUploadOrDownload(any(), any(), any()) } throws
                BackendNetworkException(backendError { })

            assertFailsWith<BackendNetworkException> { fullSync(upload = false) }

            assertEquals(1, fullSync.reopened)
            verify(exactly = 0) { mockBackend.abortSync() }
        }

    @Test
    fun `failed full-sync reopen clears open collection state`() =
        runBlocking {
            val fullSync = MockFullSync()
            every { fullSync.collection.close(any(), any()) } answers {
                fullSync.closed++
                every { fullSync.collection.dbClosed } returns true
            }
            every { fullSync.collection.reopen(afterFullSync = true, databaseBuilder = any()) } throws
                BackendNetworkException(backendError { })

            assertFailsWith<BackendNetworkException> { fullSync(upload = false) }

            assertFalse(CollectionManager.isCollectionOpenFlow.value)
        }

    @Test
    fun `only a download makes a backup`() =
        runBlocking {
            val fullSync = MockFullSync()

            fullSync(upload = true)
            verify(exactly = 0) { fullSync.collection.createBackup(any(), any(), any()) }

            fullSync(upload = false)
            verifyOrder {
                fullSync.collection.createBackup(any(), force = true, waitForCompletion = true)
                fullSync.collection.close(downgrade = false, forFullSync = true)
                fullSync.collection.fullUploadOrDownload(defaultAuth, 12, false)
            }
            assertEquals(2, fullSync.reopened)
        }

    private suspend fun fullSync(upload: Boolean) = SyncBackend.fullUploadOrDownload(defaultAuth, upload = upload, serverUsn = 12)

    /** A collection which appears to be on the disk, and whose sync succeeds */
    private inner class MockFullSync {
        var closed = 0
        var reopened = 0
        val collection =
            spyk(col) {
                every { colDb } returns File(tempFolder.root, "collection.anki2")
                every { createBackup(any(), any(), any()) } returns true
                every { close(any(), any()) } answers { closed++ }
                every { fullUploadOrDownload(any(), any(), any()) } returns Unit
                every { reopen(afterFullSync = true, databaseBuilder = any()) } answers {
                    reopened++
                    false
                }
            }

        init {
            CollectionManager.setColForTests(collection)
        }
    }

    private suspend fun login(endpoint: String? = null) = SyncBackend.login("user", "pass", endpoint, dispatcher = Dispatchers.IO)

    /** [withCol] uses the backend of the collection, so spy on it rather than using a mock */
    private fun useCollectionBackend() {
        mockBackend = col.backend
        mockkObject(mockBackend)
        every { CollectionManager.getBackend() } returns mockBackend
    }

    /** Asserts that cancelling [call] while [op] is blocked aborts it */
    private suspend fun <T> assertCancellationAborts(
        op: BlockedOp<T>,
        call: suspend () -> Unit,
    ) {
        var failure: Throwable? = null
        val scope = CoroutineScope(Dispatchers.IO)
        val job =
            scope.launch {
                try {
                    call()
                } catch (e: Throwable) {
                    failure = e
                    throw e
                }
            }
        op.awaitEntered()
        job.cancel()
        withTimeout(5.seconds) { job.join() }
        scope.cancel()

        assertTrue(op.wasAborted, "the backend call was not aborted")
        assertIs<CancellationException>(failure)
        verify(exactly = 0) { mockBackend.setWantsAbort() }
    }

    /** A backend call which blocks its thread until released or aborted */
    private class BlockedOp<T>(
        private val result: T,
        private val abortedException: () -> Exception = { BackendInterruptedException(backendError { }) },
    ) {
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        @Volatile
        var wasAborted = false
            private set

        fun run(): T {
            entered.countDown()
            check(released.await(10, TimeUnit.SECONDS)) { "never released" }
            if (wasAborted) throw abortedException()
            return result
        }

        fun release() = released.countDown()

        fun abort() {
            wasAborted = true
            released.countDown()
        }

        fun awaitEntered() = assertTrue(entered.await(10, TimeUnit.SECONDS), "backend call never started")

        fun assertNotEntered() = assertFalse(entered.await(NOT_ENTERED_WAIT_MS, TimeUnit.MILLISECONDS), "backend call started")
    }

    companion object {
        private const val NOT_ENTERED_WAIT_MS = 200L

        private val syncedResponse =
            syncCollectionResponse { required = SyncCollectionResponse.ChangesRequired.NO_CHANGES }
    }
}
