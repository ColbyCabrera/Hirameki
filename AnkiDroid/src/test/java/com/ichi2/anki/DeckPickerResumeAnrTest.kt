// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.sync.SyncAuth
import anki.sync.SyncStatusResponse
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.common.time.MockTime
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.deckpicker.StartupState
import com.ichi2.anki.dialogs.BackupPromptDialog
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs
import com.ichi2.testutils.BackupManagerTestUtilities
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class DeckPickerResumeAnrTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var mockTime: MockTime

    @Before
    fun setUpResumeAnrTest() {
        mockTime = MockTime(2026, 11, 20, 12, 0, 0, 0, 0)
        TimeManager.resetWith(mockTime)
        getPreferences().edit {
            putBoolean(IntroductionActivity.INTRODUCTION_SLIDES_SHOWN, true)
            putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false)
        }
        BackupManagerTestUtilities.setupSpaceForBackup(targetContext)
        targetContext.sharedPrefs().edit { putBoolean(BackupPromptDialog.BACKUP_PROMPT_DISABLED, true) }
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
    fun `handleStartup resets hasCompletedStartup before emitting new response`() {
        val viewModel = DeckPickerViewModel()
        viewModel.hasCompletedStartup = true

        viewModel.handleStartup(
            object : DeckPickerViewModel.AnkiDroidEnvironment {
                override fun hasRequiredPermissions(): Boolean = false

                override val requiredPermissions: PermissionSet = PermissionSet.LEGACY_ACCESS

                override fun initializeAnkiDroidFolder(): Boolean = false
            },
        )

        assertFalse(viewModel.hasCompletedStartup)
        assertIs<StartupState.NeedsPermissions>(viewModel.startupState.value)
    }

    @Test
    fun `consumes startup and throttles failed auto-sync`() {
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
            val controller = Robolectric.buildActivity(DeckPicker::class.java, Intent()).setup()
            saveControllerForCleanup(controller)
            advanceRobolectricLooperUntil { firstAttemptDone.count == 0L }
            advanceRobolectricLooper()

            val deckPicker = controller.get()
            assertFalse(
                deckPicker.viewModel.hasPendingStartupResult,
                "The startup result must be consumed so onResume doesn't replay startup",
            )
            assertTrue(deckPicker.viewModel.hasCompletedStartup)
            assertEquals(0L, Prefs.lastSyncTime, "Failed auto-sync must not advance lastSyncTime")
            assertEquals(1, statusCalls.get())

            // Rapid Bubble collapse/re-expand within the 10-minute interval must not retry auto-sync
            repeat(3) {
                controller.pause()
                controller.resume()
                advanceRobolectricLooper()
            }
            assertEquals(1, statusCalls.get(), "Rapid resumes after a failed attempt must not retry auto-sync")

            // After the 10-minute attempt interval passes (and failure backoff expires), resume tries again
            mockTime.addMs(11 * 60 * 1000L)
            controller.pause()
            controller.resume()
            advanceRobolectricLooperUntil { secondAttemptDone.count == 0L }
            advanceRobolectricLooper()

            assertEquals(2, statusCalls.get(), "Resume after attempt interval should retry auto-sync")
        } finally {
            unmockkObject(backend)
            unmockkObject(NetworkUtils)
        }
    }
}
