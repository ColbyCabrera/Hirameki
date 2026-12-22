// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.sync.SyncAuth
import anki.sync.SyncStatusResponse
import anki.sync.syncAuth
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.MockTime
import com.ichi2.anki.common.time.TimeManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
}
