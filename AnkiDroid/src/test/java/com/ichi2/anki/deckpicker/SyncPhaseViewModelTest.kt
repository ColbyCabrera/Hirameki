// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.deckpicker

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Parcel
import androidx.core.content.edit
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.collection.Progress
import anki.sync.SyncCollectionResponse.ChangesRequired
import anki.sync.SyncStatusResponse.Required
import anki.sync.syncStatusResponse
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.ConflictResolution
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.SyncBackend
import com.ichi2.anki.SyncStatusResult
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.isLocalNetworkSyncBlocked
import com.ichi2.anki.settings.Prefs
import com.ichi2.testutils.MockSyncBackend
import com.ichi2.testutils.MockSyncBackend.response
import com.ichi2.testutils.MockSyncBackend.verifyFullSyncs
import com.ichi2.testutils.MockSyncBackend.verifyMediaSyncs
import com.ichi2.testutils.MockSyncBackend.verifySyncs
import com.ichi2.utils.NetworkUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.ankiweb.rsdroid.BackendException.BackendDbException.BackendDbCorruptException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import net.ankiweb.rsdroid.exceptions.BackendSyncException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Tests the transitions between each [SyncPhase], without an activity */
@RunWith(AndroidJUnit4::class)
class SyncPhaseViewModelTest : RobolectricTest() {
    private lateinit var savedState: SavedStateHandle
    private lateinit var viewModel: DeckPickerViewModel

    private val phase get() = viewModel.syncPhase.value

    private var metered = false
    private var localNetworkBlocked = false

    @Before
    fun setUpViewModel() {
        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = false
        getPreferences().edit { putBoolean(getResourceString(R.string.sync_status_badge_key), false) }
        mockkObject(NetworkUtils)
        every { NetworkUtils.isActiveNetworkMetered() } answers { metered }
        every { NetworkUtils.isOnline } returns true
        mockkStatic("com.ichi2.anki.LocalNetworkSyncKt")
        every { isLocalNetworkSyncBlocked(any(), any(), any()) } answers { localNetworkBlocked }
        MockSyncBackend.install()
        savedState = SavedStateHandle()
        viewModel = DeckPickerViewModel(savedState).apply { isInForeground = true }
    }

    @After
    fun tearDownViewModel() {
        viewModel.cancelSync()
        MockSyncBackend.uninstall()
        unmockkStatic("com.ichi2.anki.LocalNetworkSyncKt")
        unmockkObject(NetworkUtils)
    }

    // region Conflict

    @Test
    fun `media USN is kept through both conflict steps and process death`() {
        MockSyncBackend.mockSync { response(ChangesRequired.FULL_SYNC, mediaUsn = 12) }
        viewModel.sync()
        assertEquals(SyncPhase.AwaitingConflictChoice(mediaUsn = 12), phase)
        recreateFromSavedState()
        assertEquals(SyncPhase.AwaitingConflictChoice(mediaUsn = 12), phase)

        viewModel.chooseConflictResolution(ConflictResolution.FULL_UPLOAD)
        val confirming = SyncPhase.ConfirmingConflictReplace(ConflictResolution.FULL_UPLOAD, mediaUsn = 12)
        assertEquals(confirming, phase)
        recreateFromSavedState()
        assertEquals(confirming, phase)
        verifyFullSyncs(0)

        viewModel.confirmConflictReplace()
        coVerify(exactly = 1) { SyncBackend.fullUploadOrDownload(any(), upload = true, serverUsn = 12) }
        verifyMediaSyncs(1)
        assertEquals(SyncPhase.Idle, phase)
    }

    @Test
    fun `cancelling either conflict step does not sync`() {
        MockSyncBackend.mockSync { response(ChangesRequired.FULL_SYNC) }
        viewModel.sync()
        viewModel.dismissSyncPrompt()
        assertEquals(SyncPhase.Idle, phase)

        viewModel.sync()
        viewModel.chooseConflictResolution(ConflictResolution.FULL_DOWNLOAD)
        viewModel.dismissSyncPrompt()
        assertEquals(SyncPhase.Idle, phase)

        viewModel.confirmConflictReplace()
        verifyFullSyncs(0)
    }

    @Test
    fun `conflict is not bypassed by another normal sync`() {
        MockSyncBackend.mockSync { response(ChangesRequired.FULL_SYNC) }
        viewModel.sync()
        val prompt = phase

        viewModel.sync()

        assertSame(prompt, phase)
        verifySyncs(1)
    }

    // endregion

    // region Persistence

    @Test
    fun `running is never saved`() {
        MockSyncBackend.mockSync { awaitCancellation() }
        viewModel.sync()
        assertIs<SyncPhase.Running>(phase)
        val running = viewModel

        recreateFromSavedState()

        assertEquals(SyncPhase.Idle, phase)
        running.cancelSync()
    }

    @Test
    fun `each prompt is saved`() {
        val prompts =
            listOf(
                SyncPhase.NeedsLogin,
                SyncPhase.NetworkError,
                SyncPhase.CollectionTooLarge("300.14 MB > 300.00 MB"),
                SyncPhase.AwaitingLocalNetworkRationale("http://192.168.1.10", ConflictResolution.FULL_UPLOAD, 12),
                SyncPhase.LocalNetworkPermissionPromptOpen(ConflictResolution.FULL_DOWNLOAD, 12),
                SyncPhase.LocalNetworkPermanentlyDenied("http://192.168.1.10"),
                SyncPhase.AwaitingMeteredConfirmation(syncMedia = true, alwaysAllowChecked = true),
                SyncPhase.AwaitingConflictChoice(null),
                SyncPhase.ConfirmingConflictReplace(ConflictResolution.FULL_UPLOAD, 12),
            )
        for (prompt in prompts) {
            val state = Bundle().apply { putParcelable("syncPhase", prompt) }
            savedState = SavedStateHandle(mapOf("syncPhase" to state))
            viewModel = DeckPickerViewModel(savedState)
            assertEquals(prompt, phase)
            recreateFromSavedState()
            assertEquals(prompt, phase)
        }
    }

    // endregion

    // region Prompts before the sync

    @Test
    fun `logged out user is asked to log in`() {
        Prefs.hkey = ""
        viewModel.sync()
        assertEquals(SyncPhase.NeedsLogin, phase)
        verifySyncs(0)

        // after logging in
        Prefs.hkey = "test-hkey"
        viewModel.sync()
        verifySyncs(1)
    }

    @Test
    fun `granting local network access resumes the sync`() {
        openLocalNetworkPrompt(ConflictResolution.FULL_DOWNLOAD)

        localNetworkBlocked = false
        viewModel.onLocalNetworkPermissionResult(granted = true, canAskAgain = false)

        coVerify(exactly = 1) { SyncBackend.fullUploadOrDownload(any(), upload = false, serverUsn = null) }
        assertEquals(SyncPhase.Idle, phase)
    }

    @Test
    fun `denying local network access does not sync`() {
        openLocalNetworkPrompt()
        viewModel.onLocalNetworkPermissionResult(granted = false, canAskAgain = true)
        assertEquals(SyncPhase.Idle, phase)

        openLocalNetworkPrompt()
        viewModel.onLocalNetworkPermissionResult(granted = false, canAskAgain = false)
        assertIs<SyncPhase.LocalNetworkPermanentlyDenied>(phase)
        viewModel.dismissSyncPrompt()
        assertEquals(SyncPhase.Idle, phase)
        verifySyncs(0)
    }

    @Test
    fun `lost permission result does not prevent later syncs`() {
        openLocalNetworkPrompt()

        localNetworkBlocked = false
        viewModel.sync()

        verifySyncs(1)
        assertEquals(SyncPhase.Idle, phase)
    }

    private fun openLocalNetworkPrompt(conflict: ConflictResolution? = null) {
        localNetworkBlocked = true
        viewModel.sync(conflict)
        assertEquals(conflict, assertIs<SyncPhase.AwaitingLocalNetworkRationale>(phase).conflict)
        assertTrue(viewModel.openLocalNetworkPermissionPrompt())
        assertEquals(SyncPhase.LocalNetworkPermissionPromptOpen(conflict), phase)
        assertFalse(viewModel.openLocalNetworkPermissionPrompt(), "the prompt must be opened once")
    }

    // endregion

    // region Running

    @Test
    fun `requests are ignored while running`() {
        val result = CompletableDeferred<Unit>()
        MockSyncBackend.mockSync {
            result.await()
            response(ChangesRequired.NO_CHANGES)
        }
        viewModel.sync()
        assertTrue(viewModel.isSyncing.value)

        viewModel.sync()
        viewModel.sync(ConflictResolution.FULL_DOWNLOAD)
        viewModel.dismissSyncPrompt()
        assertIs<SyncPhase.Running>(phase)

        result.complete(Unit)
        assertEquals(SyncPhase.Idle, phase)
        assertFalse(viewModel.isSyncing.value)
        verifySyncs(1)
        verifyFullSyncs(0)
    }

    @Test
    fun `network error can be retried`() {
        MockSyncBackend.mockSync { throw BackendNetworkException(backendError { }) }
        viewModel.sync()
        assertEquals(SyncPhase.NetworkError, phase)

        MockSyncBackend.mockSync { awaitCancellation() }
        viewModel.sync()
        assertIs<SyncPhase.Running>(phase)
        verifySyncs(2)
    }

    @Test
    fun `cancelled sync is running until it has stopped`() {
        val stopped = CompletableDeferred<Unit>()
        MockSyncBackend.mockSync {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { stopped.await() }
            }
        }
        viewModel.sync()

        viewModel.cancelSync()
        assertIs<SyncPhase.Running>(phase)
        viewModel.sync()
        verifySyncs(1)

        stopped.complete(Unit)
        assertEquals(SyncPhase.Idle, phase)
        assertEquals(0L, Prefs.lastSyncTime)
        MockSyncBackend.mockSync { response(ChangesRequired.NO_CHANGES) }
        viewModel.sync()
        verifySyncs(2)
        assertTrue(Prefs.lastSyncTime > 0)
    }

    @Test
    fun `sync which is cancelled immediately does not remain running`() {
        MockSyncBackend.mockStatus { awaitCancellation() }
        viewModel.sync()
        viewModel.cancelSync()
        assertEquals(SyncPhase.Idle, phase)
    }

    @Test
    fun `progress dialog is shown after a delay`() {
        MockSyncBackend.mockSync { awaitCancellation() }
        viewModel.sync()

        advanceTime(599)
        assertFalse(assertIs<SyncPhase.Running>(phase).showProgressDialog)
        advanceTime(1)
        val running = assertIs<SyncPhase.Running>(phase)
        assertTrue(running.showProgressDialog)
        assertFalse(running.blockInput)
        assertEquals(getResourceString(R.string.syncing), running.title)
    }

    @Test
    fun `repeated sync without changes is quiet`() {
        MockSyncBackend.mockStatus(Required.NO_CHANGES)
        MockSyncBackend.mockSync { awaitCancellation() }
        Prefs.lastSyncTime = TimeManager.time.intTimeMS()
        viewModel.sync()
        advanceTime(5_000)
        assertFalse(assertIs<SyncPhase.Running>(phase).showProgressDialog)
        viewModel.cancelSync()

        // the server may be slow to report that nothing has changed since an older sync
        Prefs.lastSyncTime = 0
        viewModel.sync()
        advanceTime(600)
        assertTrue(assertIs<SyncPhase.Running>(phase).showProgressDialog)
    }

    @Test
    fun `normal sync which continues as a download keeps its dialog`() {
        val result = CompletableDeferred<Unit>()
        MockSyncBackend.mockSync {
            result.await()
            response(ChangesRequired.FULL_DOWNLOAD, mediaUsn = 12)
        }
        MockSyncBackend.mockFullSync { awaitCancellation() }
        viewModel.sync()
        advanceTime(600)

        result.complete(Unit)

        val running = assertIs<SyncPhase.Running>(phase)
        assertEquals(SyncKind.FullDownload, running.kind)
        assertTrue(running.showProgressDialog)
        assertTrue(running.blockInput)
        coVerify { SyncBackend.fullUploadOrDownload(any(), upload = false, serverUsn = 12) }
    }

    @Test
    fun `progress is shown while running and does not replace the next phase`() {
        val backend = CollectionManager.getBackend()
        mockkObject(backend)
        try {
            var added = 1
            every { backend.latestProgress() } answers {
                Progress
                    .newBuilder()
                    .setNormalSync(
                        Progress.NormalSync
                            .newBuilder()
                            .setAdded("added ${added++}")
                            .setRemoved("removed"),
                    ).build()
            }
            val result = CompletableDeferred<Unit>()
            MockSyncBackend.mockSync {
                result.await()
                response(ChangesRequired.FULL_SYNC)
            }
            viewModel.sync()
            assertEquals("added 1\nremoved", assertIs<SyncPhase.Running>(phase).message)
            advanceTime(100)
            assertEquals("added 2\nremoved", assertIs<SyncPhase.Running>(phase).message)

            result.complete(Unit)
            advanceTime(5_000)
            assertIs<SyncPhase.AwaitingConflictChoice>(phase)
            assertEquals(3, added, "progress must not be polled after the sync")
        } finally {
            unmockkObject(backend)
        }
    }

    // endregion

    // region Results

    @Test
    fun `exceptions are handled by the activity`() {
        val corruption = BackendDbCorruptException(backendError { })
        MockSyncBackend.mockSync { throw corruption }
        viewModel.sync()

        assertEquals(SyncPhase.Idle, phase)
        // buffered: the activity may be stopped
        assertSame(corruption, awaitEffect<DeckPickerEffect.HandleException>().exception)
    }

    @Test
    fun `failed authentication logs out and is reported`() {
        MockSyncBackend.mockSync { throw BackendSyncException.BackendSyncAuthFailedException(backendError { }) }
        viewModel.sync()

        assertEquals("", Prefs.hkey)
        assertEquals(SyncPhase.Idle, phase)
        assertIs<BackendSyncException.BackendSyncAuthFailedException>(awaitEffect<DeckPickerEffect.HandleException>().exception)
    }

    @Test
    fun `too large collection offers a database check`() {
        val details = "300.14 MB > 300.00 MB"
        MockSyncBackend.mockSync { throw BackendSyncException(backendError { message = details }) }
        viewModel.sync()
        assertEquals(SyncPhase.CollectionTooLarge(details), phase)

        viewModel.checkTooLargeCollection()
        assertEquals(SyncPhase.Idle, phase)
        awaitEffect<DeckPickerEffect.RunDatabaseCheck>()
    }

    @Test
    fun `server message is shown in the foreground`() {
        MockSyncBackend.mockSync { response(ChangesRequired.NO_CHANGES, serverMessage = "maintenance") }
        viewModel.sync()
        assertEquals("maintenance", awaitEffect<DeckPickerEffect.ShowSyncMessage>().message)
    }

    @Test
    fun `errors are kept until they are received`() {
        enableNullCollection()
        viewModel.undo()
        viewModel.undo()
        // subscribed after the errors
        repeat(2) { runBlocking { withTimeout(5.seconds) { viewModel.errors.first() } } }
    }

    private inline fun <reified T : DeckPickerEffect> awaitEffect(): T =
        runBlocking { withTimeout(5.seconds) { viewModel.effects.first { it is T } as T } }

    // endregion

    // region Automatic sync

    @Test
    fun `manual sync cancels an automatic one`() {
        enableAutoSync()
        val status = CompletableDeferred<SyncStatusResult>()
        var isCancelled = false
        MockSyncBackend.mockStatus {
            try {
                status.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                isCancelled = true
                throw e
            }
        }
        viewModel.autoSyncOnResume()
        assertEquals(SyncPhase.Idle, phase)
        assertFalse(isCancelled)

        MockSyncBackend.mockStatus(Required.NORMAL_SYNC)
        viewModel.sync()

        assertTrue(isCancelled)
        verifySyncs(1)
    }

    @Test
    fun `automatic sync syncs changes`() {
        enableAutoSync()
        viewModel.autoSyncOnResume()
        verifySyncs(1)
        assertEquals(SyncPhase.Idle, phase)

        // the interval has not passed
        viewModel.autoSyncOnResume()
        verifySyncs(1)
    }

    @Test
    fun `automatic sync does not start over a prompt`() {
        enableAutoSync()
        MockSyncBackend.mockSync { throw BackendNetworkException(backendError { }) }
        viewModel.sync()
        assertEquals(SyncPhase.NetworkError, phase)

        viewModel.autoSyncOnResume()
        assertEquals(0L, viewModel.lastAutoSyncAttemptMs)
        assertEquals(SyncPhase.NetworkError, phase)

        viewModel.dismissSyncPrompt()
        viewModel.autoSyncOnResume()
        verifySyncs(2)
    }

    @Test
    fun `automatic sync ignores NO_CHANGES after logout`() {
        enableAutoSync()
        MockSyncBackend.mockStatus {
            Prefs.hkey = null
            SyncStatusResult.Success(syncStatusResponse { required = Required.NO_CHANGES })
        }

        viewModel.autoSyncOnResume()

        assertEquals(0L, Prefs.lastSyncTime)
        verifyMediaSyncs(0)
    }

    private fun enableAutoSync() {
        getPreferences().edit { putBoolean(getResourceString(R.string.automatic_sync_choice_key), true) }
        Prefs.lastSyncTime = 0
        viewModel.hasCompletedStartup = true
    }

    // endregion

    /** Restores a new ViewModel from the state saved by the current one, as after process death */
    @SuppressLint("RestrictedApi")
    private fun recreateFromSavedState() {
        val parcel = Parcel.obtain()
        try {
            savedState.savedStateProvider().saveState().writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val restored = Bundle.CREATOR.createFromParcel(parcel)
            savedState = SavedStateHandle.createHandle(restored, null)
        } finally {
            parcel.recycle()
        }
        viewModel = DeckPickerViewModel(savedState).apply { isInForeground = true }
    }

    /** Advances the clock of `viewModelScope` */
    private fun advanceTime(millis: Long) =
        with((ioDispatcher as TestDispatcher).scheduler) {
            advanceTimeBy(millis.milliseconds)
            runCurrent()
        }
}
