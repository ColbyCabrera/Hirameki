// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import anki.backend.backendError
import anki.sync.SyncAuth
import anki.sync.SyncLoginRequest
import anki.sync.syncAuth
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.worker.SyncWorker
import com.ichi2.anki.worker.UniqueWorkNames
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class MyAccountViewModelTest : RobolectricTest() {
    private lateinit var backend: Backend
    private lateinit var viewModel: MyAccountViewModel
    private val successes = AtomicInteger(0)

    private val auth = syncAuth { hkey = "new-hkey" }

    @Before
    fun setUpViewModel() {
        Prefs.hkey = null
        Prefs.username = null
        backend = mockk(relaxed = true)
        mockkObject(CollectionManager)
        every { CollectionManager.getBackend() } returns backend
        viewModel = MyAccountViewModel().apply { onEmailChanged("a@example.com") }
    }

    @After
    fun tearDownViewModel() {
        unmockkObject(CollectionManager)
    }

    @Test
    fun `login runs off the queue and clears status backoff`() {
        var onQueue = true
        every { backend.syncStatus(any()) } throws BackendNetworkException(backendError { })
        every { backend.syncLogin(any<SyncLoginRequest>()) } answers {
            onQueue = CollectionManager.isOnQueueThread()
            auth
        }
        assertIs<SyncStatusResult.Failed>(status())
        assertEquals(SyncStatusResult.SkippedFailureBackoff, status())

        loginAndWait()

        assertFalse(onQueue)
        assertEquals("new-hkey", Prefs.hkey)
        assertEquals("a@example.com", Prefs.username)
        assertTrue(viewModel.state.value.isLoggedIn)
        assertFalse(viewModel.state.value.isLoginLoading)
        advanceRobolectricLooperUntil { successes.get() == 1 }
        assertIs<SyncStatusResult.Failed>(status(), "backoff should have been cleared")
    }

    @Test
    fun `cancelLogin aborts the request without an error`() {
        ioDispatcher = Dispatchers.IO
        val entered = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val returned = CountDownLatch(1)
        every { backend.abortSync() } answers { aborted.countDown() }
        every { backend.syncLogin(any<SyncLoginRequest>()) } answers {
            entered.countDown()
            aborted.awaitOrFail()
            returned.countDown()
            throw BackendInterruptedException(backendError { })
        }

        login()
        entered.awaitOrFail()
        assertTrue(viewModel.state.value.isLoginLoading)
        viewModel.cancelLogin()

        assertFalse(viewModel.state.value.isLoginLoading)
        returned.awaitOrFail()
        // waits for the lock, which the cancelled login must have released
        every { backend.syncLogin(any<SyncLoginRequest>()) } returns auth
        runBlocking { SyncBackend.login("other", "password", endpoint = null) }
        Thread.sleep(100) // allow the login to handle its cancellation
        assertNull(viewModel.state.value.loginError)
        assertFalse(viewModel.state.value.isLoggedIn)
        assertNull(Prefs.hkey)
        assertEquals(0, successes.get())
        verify(exactly = 0) { backend.setWantsAbort() }
    }

    @Test
    fun `cancelled login does not affect a newer one`() {
        ioDispatcher = Dispatchers.IO
        val calls = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        every { backend.syncLogin(any<SyncLoginRequest>()) } answers {
            if (calls.incrementAndGet() == 1) {
                firstEntered.countDown()
                releaseFirst.awaitOrFail()
                throw BackendInterruptedException(backendError { })
            }
            secondEntered.countDown()
            releaseSecond.awaitOrFail()
            auth
        }

        login()
        firstEntered.awaitOrFail()
        viewModel.cancelLogin()
        login()
        releaseFirst.countDown()
        secondEntered.awaitOrFail()
        Thread.sleep(100) // allow the first login to handle its cancellation
        assertTrue(viewModel.state.value.isLoginLoading, "the first login cleared the state of the second")

        // it must still be cancellable, and be considered in progress
        login()
        assertEquals(2, calls.get())
        releaseSecond.countDown()
        advanceRobolectricLooperUntil { successes.get() == 1 }
        assertEquals("new-hkey", Prefs.hkey)
        assertFalse(viewModel.state.value.isLoginLoading)
    }

    @Test
    fun `external abort clears loading without an error`() {
        every { backend.syncLogin(any<SyncLoginRequest>()) } throws BackendInterruptedException(backendError { })

        loginAndWait()

        assertFalse(viewModel.state.value.isLoginLoading)
        assertNull(viewModel.state.value.loginError)
    }

    @Test
    fun `network failure shows an error`() {
        every { backend.syncLogin(any<SyncLoginRequest>()) } throws BackendNetworkException(backendError { })

        loginAndWait()

        assertFalse(viewModel.state.value.isLoginLoading)
        assertEquals(LoginError.StringResource(R.string.login_error_network), viewModel.state.value.loginError)
    }

    @Test
    fun `logout cancels queued SyncWorker`() {
        Prefs.hkey = "old-hkey"
        Prefs.allowSyncOnMeteredConnections = false
        SyncWorker.start(targetContext, syncAuth { hkey = "old-hkey" }, syncMedia = false)
        val workManager = WorkManager.getInstance(targetContext)
        val enqueuedState =
            workManager
                .getWorkInfosForUniqueWork(UniqueWorkNames.SYNC)
                .get()
                .single()
                .state
        assertEquals(WorkInfo.State.ENQUEUED, enqueuedState)

        viewModel.logout()
        advanceRobolectricLooperUntil { Prefs.hkey == null }

        assertNull(Prefs.hkey)
        val cancelledState =
            workManager
                .getWorkInfosForUniqueWork(UniqueWorkNames.SYNC)
                .get()
                .single()
                .state
        assertEquals(WorkInfo.State.CANCELLED, cancelledState)
    }

    /** The login waits for its abort watcher, which is on a real dispatcher */
    private fun loginAndWait() {
        login()
        advanceRobolectricLooperUntil { !viewModel.state.value.isLoginLoading }
    }

    private fun login() = viewModel.login("password") { successes.incrementAndGet() }

    private fun status() = runBlocking { SyncBackend.status(SyncAuth.getDefaultInstance(), dispatcher = Dispatchers.IO) }

    private fun CountDownLatch.awaitOrFail() = check(await(10, TimeUnit.SECONDS)) { "timed out" }
}
