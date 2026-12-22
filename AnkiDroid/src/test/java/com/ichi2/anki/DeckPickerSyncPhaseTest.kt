// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import anki.sync.SyncCollectionResponse
import com.ichi2.anki.deckpicker.SyncKind
import com.ichi2.anki.deckpicker.SyncPhase
import com.ichi2.anki.dialogs.BackupPromptDialog
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs
import com.ichi2.testutils.BackupManagerTestUtilities
import com.ichi2.testutils.MockSyncBackend
import com.ichi2.testutils.MockSyncBackend.response
import com.ichi2.testutils.MockSyncBackend.verifyFullSyncs
import com.ichi2.testutils.MockSyncBackend.verifySyncs
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestDispatcher
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Tests how [DeckPicker] shows the foreground sync of its ViewModel, and that it outlives the activity */
@RunWith(AndroidJUnit4::class)
class DeckPickerSyncPhaseTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var controller: ActivityController<DeckPicker>

    private val viewModel get() = controller.get().viewModel
    private val syncPhase get() = viewModel.syncPhase.value

    @Before
    fun setUpSyncPhaseTest() {
        getPreferences().edit {
            putBoolean(IntroductionActivity.INTRODUCTION_SLIDES_SHOWN, true)
            putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false)
            putBoolean(getResourceString(R.string.sync_status_badge_key), false)
        }
        targetContext.sharedPrefs().edit { putBoolean(BackupPromptDialog.BACKUP_PROMPT_DISABLED, true) }
        BackupManagerTestUtilities.setupSpaceForBackup(targetContext)
        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = true
        MockSyncBackend.install()
        controller = Robolectric.buildActivity(DeckPicker::class.java, Intent()).setup()
        saveControllerForCleanup(controller)
        advanceRobolectricLooper()
    }

    @After
    fun tearDownSyncPhaseTest() {
        // otherwise, the progress is polled after the test
        viewModel.cancelSync()
        MockSyncBackend.uninstall()
        BackupManagerTestUtilities.reset()
    }

    @Test
    fun `running sync and its dialog survive recreation`() {
        val result = CompletableDeferred<SyncCollectionResponse>()
        MockSyncBackend.mockSync { result.await() }
        startSyncAndAwaitDialog { sync() }
        val firstActivity = controller.get()
        val firstViewModel = viewModel

        controller.recreate()
        advanceUi()

        assertNotSame(firstActivity, controller.get())
        assertSame(firstViewModel, viewModel)
        assertFalse(result.isCancelled)
        assertIs<SyncPhase.Running>(syncPhase)
        syncingDialog().assertIsDisplayed()

        result.complete(response(SyncCollectionResponse.ChangesRequired.NO_CHANGES))
        advanceUi()
        assertEquals(SyncPhase.Idle, syncPhase)
        syncingDialog().assertDoesNotExist()
        verifySyncs(1)
    }

    @Test
    fun `conflict prompts survive recreation and process death`() {
        MockSyncBackend.mockSync { response(SyncCollectionResponse.ChangesRequired.FULL_SYNC, mediaUsn = 12) }
        controller.get().sync()
        composeTestRule.onNodeWithText(getResourceString(R.string.sync_conflict_message_new)).assertIsDisplayed()

        controller.recreate()
        composeTestRule.onNodeWithText(getResourceString(R.string.sync_conflict_message_new)).assertIsDisplayed()
        composeTestRule.onNodeWithText(getResourceString(R.string.sync_conflict_keep_remote_new)).performClick()
        composeTestRule.onNodeWithText(getResourceString(R.string.sync_conflict_remote_confirm_new)).assertIsDisplayed()

        val oldViewModel = viewModel
        restartProcess()

        assertNotSame(oldViewModel, viewModel)
        composeTestRule.onNodeWithText(getResourceString(R.string.sync_conflict_remote_confirm_new)).assertIsDisplayed()
        verifyFullSyncs(0)
        composeTestRule.onNodeWithText(getResourceString(R.string.dialog_positive_replace)).performClick()
        composeTestRule.waitForIdle()
        coVerify(exactly = 1) { SyncBackend.fullUploadOrDownload(any(), upload = false, serverUsn = 12) }
        assertEquals(SyncPhase.Idle, syncPhase)
    }

    @Test
    fun `running sync is not restored after process death`() {
        MockSyncBackend.mockSync { awaitCancellation() }
        startSyncAndAwaitDialog { sync() }
        val oldViewModel = viewModel

        restartProcess()

        oldViewModel.cancelSync()
        assertEquals(SyncPhase.Idle, syncPhase)
        MockSyncBackend.mockSync { response(SyncCollectionResponse.ChangesRequired.NO_CHANGES) }
        controller.get().sync()
        verifySyncs(2)
    }

    @Test
    fun `cancel button cancels the sync`() {
        val cancelled = CompletableDeferred<Unit>()
        MockSyncBackend.mockSync {
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        startSyncAndAwaitDialog { sync() }

        composeTestRule.onNodeWithText(getResourceString(R.string.dialog_cancel)).performClick()
        advanceUi()

        assertTrue(cancelled.isCompleted)
        assertEquals(SyncPhase.Idle, syncPhase)
        syncingDialog().assertDoesNotExist()
    }

    @Test
    fun `one-way sync blocks input before its dialog is shown`() {
        val result = CompletableDeferred<Unit>()
        MockSyncBackend.mockFullSync { result.await() }
        composeTestRule.waitForIdle()
        assertFalse(isTouchBlocked())
        composeTestRule.mainClock.autoAdvance = false

        controller.get().sync(ConflictResolution.FULL_DOWNLOAD)
        advanceUi()

        val running = assertIs<SyncPhase.Running>(syncPhase)
        assertEquals(SyncKind.FullDownload, running.kind)
        assertFalse(running.showProgressDialog)
        assertTrue(isTouchBlocked())
        val cancel = composeTestRule.onNodeWithText(getResourceString(R.string.dialog_cancel))
        cancel.assertDoesNotExist()
        // a shortcut, and closing the activity
        for (key in listOf(KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_BACK)) {
            assertTrue(controller.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertTrue(controller.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
        }
        controller.get().onBackPressedDispatcher.onBackPressed()
        assertFalse(controller.get().isFinishing)
        assertIs<com.ichi2.anki.deckpicker.DeckPickerViewModel.CreateDeckDialogState.Hidden>(viewModel.createDeckDialogState.value)

        controller.recreate()
        advanceUi()
        assertTrue(isTouchBlocked(), "input must remain blocked after recreation")

        advanceSyncClock(PROGRESS_DIALOG_DELAY_MS)
        advanceUi()
        cancel.assertIsDisplayed()

        result.complete(Unit)
        advanceUi()
        assertFalse(isTouchBlocked())
        cancel.assertDoesNotExist()
    }

    @Test
    fun `completion is notified while paused`() {
        val result = CompletableDeferred<SyncCollectionResponse>()
        MockSyncBackend.mockSync { result.await() }
        controller.get().sync()
        controller.pause()
        assertEquals(0, notifications().size)

        result.complete(response(SyncCollectionResponse.ChangesRequired.NO_CHANGES))

        assertEquals(SyncPhase.Idle, syncPhase)
        val notification = notifications().single()
        assertEquals(
            getResourceString(R.string.col_synced_media_in_background),
            notification.extras.getString("android.text"),
        )
    }

    @Test
    fun `network error dialog retries`() {
        MockSyncBackend.mockSync { throw BackendNetworkException(backendError { }) }
        controller.get().sync()
        composeTestRule.onNodeWithText(getResourceString(R.string.connection_error_message)).assertIsDisplayed()

        MockSyncBackend.mockSync { response(SyncCollectionResponse.ChangesRequired.NO_CHANGES) }
        composeTestRule.onNodeWithText(getResourceString(R.string.retry)).performClick()
        composeTestRule.waitForIdle()

        verifySyncs(2)
        composeTestRule.onNodeWithText(getResourceString(R.string.connection_error_message)).assertDoesNotExist()
    }

    /** Starts a new activity from the saved state of the current one, in a new ViewModel */
    private fun restartProcess() {
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state)
        controller = Robolectric.buildActivity(DeckPicker::class.java, Intent()).setup(state)
        saveControllerForCleanup(controller)
        advanceUi()
    }

    private fun startSyncAndAwaitDialog(start: DeckPicker.() -> Unit) {
        composeTestRule.waitForIdle()
        // the sync icon is animated until the sync ends: Compose wouldn't become idle
        composeTestRule.mainClock.autoAdvance = false
        controller.get().start()
        syncingDialog().assertDoesNotExist()
        advanceSyncClock(PROGRESS_DIALOG_DELAY_MS)
        advanceUi()
        syncingDialog().assertIsDisplayed()
    }

    private fun syncingDialog() = composeTestRule.onNodeWithText(getResourceString(R.string.syncing))

    private fun advanceUi() {
        advanceRobolectricLooper()
        composeTestRule.mainClock.advanceTimeBy(500)
        advanceRobolectricLooper()
        composeTestRule.mainClock.advanceTimeByFrame()
    }

    /** Advances the clock of `viewModelScope` */
    private fun advanceSyncClock(millis: Long) =
        with((ioDispatcher as TestDispatcher).scheduler) {
            advanceTimeBy(millis.milliseconds)
            runCurrent()
        }

    private fun isTouchBlocked() =
        controller
            .get()
            .window.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0

    private fun notifications() =
        shadowOf(targetContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications

    companion object {
        private const val PROGRESS_DIALOG_DELAY_MS = 600L
    }
}
