// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Nishant <nishantbhandari0019@gmail.com>

package com.ichi2.anki

import android.content.Intent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.sync.SyncStatusResponse
import com.ichi2.anki.deckpicker.SyncPhase
import com.ichi2.anki.dialogs.BackupPromptDialog
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.settings.enums.ShouldFetchMedia
import com.ichi2.testutils.BackupManagerTestUtilities
import com.ichi2.testutils.MockSyncBackend
import com.ichi2.testutils.MockSyncBackend.verifyFullSyncs
import com.ichi2.testutils.MockSyncBackend.verifyMediaSyncs
import com.ichi2.testutils.MockSyncBackend.verifySyncs
import com.ichi2.utils.NetworkUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class DeckPickerMeteredConfirmationTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var controller: ActivityController<DeckPicker>

    private var metered = true

    @Before
    fun setUpMeteredSyncTest() {
        getPreferences().edit {
            putBoolean(IntroductionActivity.INTRODUCTION_SLIDES_SHOWN, true)
            putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false)
            putBoolean(getResourceString(R.string.sync_status_badge_key), false)
            putString(getResourceString(R.string.sync_fetch_media_key), getResourceString(ShouldFetchMedia.ALWAYS.entryResId))
        }
        BackupManagerTestUtilities.setupSpaceForBackup(targetContext)
        targetContext.sharedPrefs().edit { putBoolean(BackupPromptDialog.BACKUP_PROMPT_DISABLED, true) }

        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = false

        mockkObject(NetworkUtils)
        every { NetworkUtils.isActiveNetworkMetered() } answers { metered }
        every { NetworkUtils.isOnline } returns true

        MockSyncBackend.install()

        controller = Robolectric.buildActivity(DeckPicker::class.java, Intent()).setup()
        saveControllerForCleanup(controller)
    }

    @After
    fun tearDownMeteredSyncTest() {
        MockSyncBackend.uninstall()
        unmockkObject(NetworkUtils)
    }

    @Test
    fun `recreation retains metered sync confirmation, media choice, and checkbox state`() {
        controller.get().sync()
        assertMeteredDialogShown(true)

        checkBox().assertIsOff().performClick().assertIsOn()
        assertTrue(Prefs.allowSyncOnMeteredConnections)

        // Change sync-media pref before recreation; the retained dialog keeps the original media choice
        setFetchMedia(ShouldFetchMedia.NEVER)
        controller.recreate()
        advanceRobolectricLooper()

        assertMeteredDialogShown(true)
        checkBox().assertIsOn()

        clickContinue()

        verifySyncs(1)
        verifyMediaSyncs(1)
        assertMeteredDialogShown(false)
    }

    @Test
    fun `unchecking the checkbox asks again`() {
        controller.get().sync()

        checkBox()
            .performClick()
            .assertIsOn()
            .performClick()
            .assertIsOff()

        assertFalse(Prefs.allowSyncOnMeteredConnections)
        assertEquals(SyncPhase.AwaitingMeteredConfirmation(syncMedia = true), syncPhase)
    }

    @Test
    fun `cancel dismisses metered dialog without syncing`() {
        val deckPicker = controller.get()
        deckPicker.sync()
        assertMeteredDialogShown(true)

        composeTestRule.onNodeWithText(getResourceString(R.string.dialog_cancel)).performClick()

        verifySyncs(0)
        assertFalse(deckPicker.viewModel.isSyncing.value)
        assertEquals(SyncPhase.Idle, syncPhase)
        assertMeteredDialogShown(false)
    }

    @Test
    fun `deferred metered confirmation shows when resumed`() {
        controller.pause().stop()

        controller.get().sync()
        advanceRobolectricLooper()

        assertMeteredDialogShown(false)
        assertEquals(SyncPhase.AwaitingMeteredConfirmation(syncMedia = true), syncPhase)

        controller.start().resume()
        advanceRobolectricLooper()

        assertMeteredDialogShown(true)
    }

    @Test
    fun `sync from login on a metered network waits for confirmation`() {
        controller =
            Robolectric.buildActivity(DeckPicker::class.java, Intent().putExtra(DeckPicker.INTENT_SYNC_FROM_LOGIN, true)).setup()
        saveControllerForCleanup(controller)
        advanceRobolectricLooper()

        assertMeteredDialogShown(true)
        verifySyncs(0)
    }

    @Test
    fun `unmetered sync does not show a warning`() {
        metered = false

        controller.get().sync()
        advanceRobolectricLooper()

        assertMeteredDialogShown(false)
        verifySyncs(1)
        verifyMediaSyncs(1)
    }

    @Test
    fun `allowed metered sync does not show a warning`() {
        Prefs.allowSyncOnMeteredConnections = true

        controller.get().sync()
        advanceRobolectricLooper()

        assertMeteredDialogShown(false)
        verifySyncs(1)
        verifyMediaSyncs(1)
    }

    @Test
    fun `conflict retries skip the warning`() {
        for (conflict in ConflictResolution.entries) {
            controller.get().sync(conflict)
            advanceRobolectricLooper()
            coVerify(exactly = 1) {
                SyncBackend.fullUploadOrDownload(any(), upload = conflict == ConflictResolution.FULL_UPLOAD, serverUsn = null)
            }
        }

        verifyFullSyncs(2)
        assertMeteredDialogShown(false)
    }

    @Test
    fun `recreation without a pending decision does not sync`() {
        controller.recreate()
        advanceRobolectricLooper()

        assertMeteredDialogShown(false)
        verifySyncs(0)
    }

    @Test
    fun `pending confirmation blocks repeated requests after changing to an unmetered network`() {
        val deckPicker = controller.get()
        deckPicker.sync()
        val phase = syncPhase
        assertMeteredDialogShown(true)
        metered = false
        setFetchMedia(ShouldFetchMedia.NEVER)

        deckPicker.sync()
        advanceRobolectricLooper()

        assertSame(phase, syncPhase)
        assertMeteredDialogShown(true)
        verifySyncs(0)
        clickContinue()
        verifySyncs(1)
        verifyMediaSyncs(1)
    }

    @Test
    fun `confirmation opened during the automatic status query blocks media only completion`() {
        getPreferences().edit { putBoolean(getResourceString(R.string.automatic_sync_choice_key), true) }
        setFetchMedia(ShouldFetchMedia.NEVER)
        Prefs.lastSyncTime = 0
        metered = false
        val queryEntered = CompletableDeferred<Unit>()
        val releaseQuery = CompletableDeferred<Unit>()
        MockSyncBackend.mockStatus {
            queryEntered.complete(Unit)
            // the response of a request which can't be cancelled
            withContext(NonCancellable) { releaseQuery.await() }
            SyncStatusResult.Success(
                SyncStatusResponse.newBuilder().setRequired(SyncStatusResponse.Required.NO_CHANGES).build(),
            )
        }
        controller = Robolectric.buildActivity(DeckPicker::class.java, Intent()).setup()
        saveControllerForCleanup(controller)
        advanceRobolectricLooper()
        assertTrue(queryEntered.isCompleted, "the automatic sync should have started")

        metered = true
        controller.get().sync()
        assertMeteredDialogShown(true)
        releaseQuery.complete(Unit)
        advanceRobolectricLooper()

        verifySyncs(0)
        assertMeteredDialogShown(true)
        assertEquals(0L, Prefs.lastSyncTime, "Pending confirmation must stop automatic sync before recording completion")
    }

    private val syncPhase: SyncPhase
        get() =
            controller
                .get()
                .viewModel.syncPhase.value

    private fun checkBox() =
        composeTestRule.onNode(isToggleable() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))

    private fun clickContinue() {
        composeTestRule.onNodeWithText(getResourceString(R.string.dialog_continue)).performClick()
        composeTestRule.waitForIdle()
        advanceRobolectricLooper()
    }

    private fun setFetchMedia(value: ShouldFetchMedia) =
        editPreferences {
            putString(getResourceString(R.string.sync_fetch_media_key), getResourceString(value.entryResId))
        }

    private fun assertMeteredDialogShown(isShown: Boolean) {
        composeTestRule.waitForIdle()
        val message = composeTestRule.onNodeWithText(getResourceString(R.string.metered_sync_data_warning))
        if (isShown) message.assertIsDisplayed() else message.assertDoesNotExist()
    }
}
