// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.sync.SyncAuth
import anki.sync.SyncStatusResponse
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.MockTime
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.settings.Prefs
import com.ichi2.utils.NetworkUtils
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class DeckPickerResumeAnrTest : RobolectricTest() {
    private lateinit var mockTime: MockTime

    @Before
    fun setUpResumeAnrTest() {
        mockTime = MockTime(2026, 11, 20, 12, 0, 0, 0, 0)
        TimeManager.resetWith(mockTime)
        getPreferences().edit {
            putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false)
        }
        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = true
    }

    @After
    fun tearDownResumeAnrTest() {
        SyncBackend.resetForTests()
    }

    @Test
    fun `updateDeckList returns immediately while CollectionManager queue is held by another thread`() {
        // Ensure collection is open first, and avoid real network calls when reload completes
        col.decks.id("TestDeck")
        Prefs.hkey = null
        // Use a real IO dispatcher so viewModelScope.launch doesn't eagerly enter Robolectric's
        // blocking ReentrantLock on the calling thread; a synchronous isOpenUnsafe() check before
        // launch would still block this thread and fail the assertion.
        Dispatchers.setMain(Dispatchers.IO)
        val viewModel = DeckPickerViewModel()
        val colHeld = CountDownLatch(1)
        val releaseCol = CountDownLatch(1)
        val holder =
            thread {
                runBlocking {
                    withCol {
                        colHeld.countDown()
                        assertTrue(releaseCol.await(10, TimeUnit.SECONDS))
                    }
                }
            }
        try {
            assertTrue(colHeld.await(10, TimeUnit.SECONDS), "holder never acquired collection queue")

            val returned = CountDownLatch(1)
            var job: Job? = null
            val caller =
                thread {
                    job = viewModel.updateDeckList()
                    returned.countDown()
                }
            assertTrue(
                returned.await(2, TimeUnit.SECONDS),
                "updateDeckList() blocked the calling thread while CollectionManager.queue was held",
            )
            caller.join(5_000)

            releaseCol.countDown()
            holder.join(10_000)
            runBlocking { assertNotNull(job).join() }
            assertNotNull(viewModel.dueTree)
        } finally {
            releaseCol.countDown()
            holder.join(10_000)
            Dispatchers.setMain(UnconfinedTestDispatcher())
        }
    }

    @Test
    fun `refreshSyncState does not block the caller while applying the certificate`() {
        val viewModel = DeckPickerViewModel()
        ioDispatcher = Dispatchers.IO
        val certificateRequested = CountDownLatch(1)
        val releaseCertificate = CountDownLatch(1)
        mockkObject(CollectionManager)
        mockkObject(SyncBackend)
        try {
            every { CollectionManager.updateCustomCertificate(any()) } answers {
                certificateRequested.countDown()
                releaseCertificate.await(10, TimeUnit.SECONDS)
            }
            coEvery { SyncBackend.status(any(), any(), any()) } returns SyncStatusResult.SkippedSyncActive

            // Unconfined: runs on this thread until it suspends
            val refresh = CoroutineScope(Dispatchers.Unconfined).launch { viewModel.refreshSyncState() }
            assertTrue(certificateRequested.await(10, TimeUnit.SECONDS))
            assertTrue(refresh.isActive, "refreshSyncState() blocked the caller")

            releaseCertificate.countDown()
            runBlocking { refresh.join() }
        } finally {
            releaseCertificate.countDown()
            unmockkObject(SyncBackend)
            unmockkObject(CollectionManager)
        }
    }

    @Test
    fun `refreshSyncState preserves existing sync icon when skipped during active sync`() =
        runTest {
            val backend = CollectionManager.getBackend()
            mockkObject(backend)
            try {
                every { backend.syncStatus(any<SyncAuth>()) } returns
                    SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NORMAL_SYNC).build()

                val viewModel = DeckPickerViewModel()
                viewModel.refreshSyncState()
                assertEquals(SyncIconState.PendingChanges, viewModel.syncState.value)

                SyncBackend.trackActiveSync {
                    runBlocking {
                        viewModel.refreshSyncState()
                    }
                }
                assertEquals(
                    SyncIconState.PendingChanges,
                    viewModel.syncState.value,
                    "Skipped status check during active sync must not clear existing badge",
                )
                verify(exactly = 1) { backend.syncStatus(any<SyncAuth>()) }
            } finally {
                unmockkObject(backend)
            }
        }

    @Test
    fun `failed auto-sync is throttled for the attempt interval`() {
        getPreferences().edit {
            putBoolean(getResourceString(R.string.automatic_sync_choice_key), true)
            putBoolean(getResourceString(R.string.sync_status_badge_key), false)
        }
        Prefs.lastSyncTime = 0L

        mockkObject(NetworkUtils)
        every { NetworkUtils.isOnline } returns true
        every { NetworkUtils.isActiveNetworkMetered() } returns false

        val backend = CollectionManager.getBackend()
        mockkObject(backend)
        val statusCalls = AtomicInteger(0)
        val firstAttemptDone = CountDownLatch(1)
        val secondAttemptDone = CountDownLatch(1)
        every { backend.syncStatus(any<SyncAuth>()) } answers {
            val n = statusCalls.incrementAndGet()
            if (n == 1) firstAttemptDone.countDown()
            if (n == 2) secondAttemptDone.countDown()
            throw BackendNetworkException(backendError { message = "5G UC stall" })
        }

        try {
            val viewModel = DeckPickerViewModel().apply { hasCompletedStartup = true }
            viewModel.autoSyncOnResume()
            assertTrue(firstAttemptDone.await(10, TimeUnit.SECONDS))
            advanceRobolectricLooper()

            assertEquals(0L, Prefs.lastSyncTime, "Failed auto-sync must not advance lastSyncTime")
            assertEquals(1, statusCalls.get())

            // Rapid resumes within the 10-minute interval must not retry auto-sync
            repeat(3) {
                viewModel.autoSyncOnResume()
                advanceRobolectricLooper()
            }
            assertEquals(1, statusCalls.get(), "Rapid resumes after a failed attempt must not retry auto-sync")

            // After the 10-minute attempt interval passes (and failure backoff expires), resume tries again
            mockTime.addMs(11 * 60 * 1000L)
            viewModel.autoSyncOnResume()
            assertTrue(secondAttemptDone.await(10, TimeUnit.SECONDS))
            advanceRobolectricLooper()

            assertEquals(2, statusCalls.get(), "Resume after attempt interval should retry auto-sync")
        } finally {
            unmockkObject(backend)
            unmockkObject(NetworkUtils)
        }
    }
}
