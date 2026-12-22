// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.content.Intent
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.deckpicker.DeckListState
import com.ichi2.anki.deckpicker.StartupState
import com.ichi2.anki.deckpicker.SyncPhase
import com.ichi2.anki.dialogs.BackupPromptDialog
import com.ichi2.anki.dialogs.DatabaseErrorDialog
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.ui.windows.permissions.PermissionsActivity
import com.ichi2.anki.utils.ext.dismissAllDialogFragments
import com.ichi2.testutils.BackupManagerTestUtilities
import com.ichi2.testutils.MockSyncBackend
import com.ichi2.testutils.MockSyncBackend.verifySyncs
import com.ichi2.utils.VersionUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests how [DeckPicker] opens the collection, and what it shows until it is open */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class DeckPickerStartupTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Before
    fun setUpStartupTest() {
        getPreferences().edit {
            putBoolean(IntroductionActivity.INTRODUCTION_SLIDES_SHOWN, true)
            putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false)
            putBoolean(getResourceString(R.string.sync_status_badge_key), false)
        }
        targetContext.sharedPrefs().edit { putBoolean(BackupPromptDialog.BACKUP_PROMPT_DISABLED, true) }
        BackupManagerTestUtilities.setupSpaceForBackup(targetContext)
        // otherwise, each failure is reported as an unmounted SD card, which closes the activity
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED)
    }

    @After
    fun tearDownStartupTest() {
        MockSyncBackend.uninstall()
        unmockkStatic("com.ichi2.anki.InitialActivityKt")
        unmockkObject(InitialActivity)
    }

    // region Collection queue

    @Test
    fun `startup does not wait for the queue on the main thread`() {
        // addDeck() bypasses CollectionManager, so isCollectionOpenFlow would remain false
        runBlocking { withCol { decks.id("Deck") } }
        val controller = buildDeckPicker()

        whileQueueIsHeld {
            controller.setup()
            advanceRobolectricLooper()
            composeTestRule.waitForIdle()

            assertEquals(
                StartupState.Loading,
                controller
                    .get()
                    .viewModel.startupState.value,
            )
            composeTestRule.onNodeWithContentDescription(getResourceString(R.string.loading)).assertIsDisplayed()
            assertDeckListScreenShown(false)
        }

        val deckPicker = controller.get()
        deckPicker.awaitStartup()
        advanceRobolectricLooperUntil { deckPicker.viewModel.deckListState.value != DeckListState.Loading }
        assertEquals(StartupState.Ready, deckPicker.viewModel.startupState.value)
        assertTrue(deckPicker.viewModel.hasCompletedStartup)
        assertTrue(assertIs<DeckListState.Loaded>(deckPicker.viewModel.deckListState.value).decks.any { it.fullDeckName == "Deck" })
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            advanceRobolectricLooper()
            composeTestRule
                .onAllNodesWithContentDescription(getResourceString(R.string.navigation_drawer_open))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun `recreation does not wait for the queue on the main thread`() {
        val controller = buildDeckPicker().setup()
        val viewModel = controller.get().viewModel
        assertEquals(StartupState.Ready, viewModel.startupState.value)

        whileQueueIsHeld {
            controller.recreate()
            advanceRobolectricLooper()

            assertEquals(StartupState.Loading, viewModel.startupState.value)
            assertFalse(viewModel.hasCompletedStartup)
        }

        controller.get().awaitStartup()
        assertEquals(StartupState.Ready, viewModel.startupState.value)
        assertTrue(viewModel.hasCompletedStartup)
    }

    @Test
    fun `login sync waits for a slow startup and runs once`() {
        mockSync()
        col
        val controller = buildDeckPicker(Intent().putExtra(DeckPicker.INTENT_SYNC_FROM_LOGIN, true))

        whileQueueIsHeld {
            controller.setup()
            advanceRobolectricLooper()
            // the login must not be forgotten if the activity is recreated before it is acted on
            controller.recreate()
            advanceRobolectricLooper()
            verifySyncs(0)
        }

        controller.get().awaitStartup()
        controller.get().awaitSync()
        verifySyncs(1)

        controller.recreate()
        controller.get().awaitStartup()
        controller.get().awaitSync()
        verifySyncs(1)
    }

    // endregion

    // region One action per check

    @Test
    fun `recreation reopens a closed collection`() {
        val controller = buildDeckPicker().setup()
        CollectionManager.closeCollectionBlocking()

        controller.recreate()
        advanceRobolectricLooper()

        assertTrue(CollectionManager.isOpenUnsafe())
        assertEquals(
            StartupState.Ready,
            controller
                .get()
                .viewModel.startupState.value,
        )
    }

    @Test
    fun `recreation after success reports a new failure`() {
        val controller = buildDeckPicker().setup()
        assertTrue(controller.get().viewModel.hasCompletedStartup)

        enableNullCollection()
        controller.recreate()
        advanceRobolectricLooper()

        assertEquals(
            StartupState.Failed(InitialActivity.StartupFailure.DatabaseLocked),
            controller
                .get()
                .viewModel.startupState.value,
        )
        assertFalse(controller.get().viewModel.hasCompletedStartup)
        assertNotNull(controller.get().databaseErrorDialog())
    }

    @Test
    fun `resuming reopens a collection closed by another screen`() {
        val controller = buildDeckPicker().setup()
        controller.pause()
        CollectionManager.closeCollectionBlocking()

        controller.resume()
        advanceRobolectricLooper()

        assertTrue(CollectionManager.isOpenUnsafe())
        assertEquals(
            StartupState.Ready,
            controller
                .get()
                .viewModel.startupState.value,
        )
        assertTrue(controller.get().viewModel.hasCompletedStartup)
    }

    @Test
    fun `failure is shown once`() {
        enableNullCollection()
        val controller = buildDeckPicker().setup()
        advanceRobolectricLooper()
        val deckPicker = controller.get()
        assertNotNull(deckPicker.databaseErrorDialog())
        deckPicker.dismissAllDialogFragments()
        advanceRobolectricLooper()
        assertNull(deckPicker.databaseErrorDialog())

        controller.pause().resume()
        advanceRobolectricLooper()

        assertIs<StartupState.Failed>(deckPicker.viewModel.startupState.value)
        assertNull(deckPicker.databaseErrorDialog())
    }

    @Test
    fun `permissions are requested once`() {
        mockkStatic("com.ichi2.anki.InitialActivityKt")
        every { selectAnkiDroidFolder(any()) } returns AnkiDroidFolder.PublicFolder(PermissionSet.EXTERNAL_MANAGER)
        val controller = buildDeckPicker().setup()
        advanceRobolectricLooper()
        val deckPicker = controller.get()
        assertEquals(StartupState.NeedsPermissions(PermissionSet.EXTERNAL_MANAGER), deckPicker.viewModel.startupState.value)
        val request = assertNotNull(shadowOf(deckPicker).nextStartedActivityForResult)
        assertEquals(PermissionsActivity::class.java.name, request.intent.component?.className)

        controller.pause().resume()
        advanceRobolectricLooper()

        assertNull(shadowOf(deckPicker).nextStartedActivityForResult)
    }

    @Test
    fun `upgrade restarts startup without losing the login sync`() {
        mockSync()
        getPreferences().edit {
            putString("lastVersion", "0.1")
            putLong(DeckPicker.UPGRADE_VERSION_KEY, VersionUtils.pkgVersionCode)
        }
        mockkObject(InitialActivity)
        every { InitialActivity.upgradePreferences(any(), any()) } returns true andThen false

        val controller = buildDeckPicker(Intent().putExtra(DeckPicker.INTENT_SYNC_FROM_LOGIN, true))
        val firstDeckPicker = controller.get()
        controller.setup()
        advanceRobolectricLooper()

        val deckPicker = controller.get()
        assertNotSame(firstDeckPicker, deckPicker, "the activity should be recreated")
        verify(exactly = 2) { InitialActivity.upgradePreferences(any(), any()) }
        assertEquals(StartupState.Ready, deckPicker.viewModel.startupState.value)
        assertTrue(deckPicker.viewModel.hasCompletedStartup)
        verifySyncs(1)
    }

    // endregion

    // region What is shown while the collection is closed

    @Test
    fun `dialogs are shown if startup failed`() {
        enableNullCollection()
        val controller = buildDeckPicker().setup()
        val viewModel = controller.get().viewModel
        advanceRobolectricLooper()
        assertIs<StartupState.Failed>(viewModel.startupState.value)

        viewModel.setShowNoSpaceLeftDialog(true)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(getResourceString(R.string.storage_full_title)).assertIsDisplayed()

        viewModel.setShowNoSpaceLeftDialog(false)
        viewModel.undo() // fails, as the collection can't be opened
        composeTestRule.waitForIdle()
        val message = targetContext.getString(R.string.database_locked_summary_new, getResourceString(R.string.col_path))
        composeTestRule.onNodeWithText(message).assertIsDisplayed()
        // nothing is loading: the user must act
        composeTestRule.onNodeWithContentDescription(getResourceString(R.string.loading)).assertDoesNotExist()
        assertDeckListScreenShown(false)
    }

    @Test
    fun `dialogs are shown while the collection is closed`() {
        mockSync()
        MockSyncBackend.mockSync { throw BackendNetworkException(backendError { }) }
        val controller = buildDeckPicker().setup()
        composeTestRule.waitForIdle()
        assertDeckListScreenShown(true)

        controller.get().sync()
        CollectionManager.closeCollectionBlocking()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(getResourceString(R.string.connection_error_message)).assertIsDisplayed()
        assertDeckListScreenShown(false)
    }

    @Test
    fun `decks are shown if the collection opens after startup failed`() {
        enableNullCollection()
        val controller = buildDeckPicker().setup()
        val viewModel = controller.get().viewModel
        advanceRobolectricLooper()
        assertIs<StartupState.Failed>(viewModel.startupState.value)
        controller.get().dismissAllDialogFragments()

        // as performed by a one-way sync, or restoring a backup
        disableNullCollection()
        runBlocking { withCol { } }
        advanceRobolectricLooper()
        composeTestRule.waitForIdle()

        assertDeckListScreenShown(true)
        assertEquals(DeckListState.NewCollection, viewModel.deckListState.value)
        assertFalse(viewModel.hasCompletedStartup, "an automatic sync could interfere with the recovery")
    }

    @Test
    fun `conflict sync is allowed if startup failed`() {
        mockSync()
        enableNullCollection()
        val deckPicker = buildDeckPicker().setup().get()
        advanceRobolectricLooper()
        assertIs<StartupState.Failed>(deckPicker.viewModel.startupState.value)

        deckPicker.sync(ConflictResolution.FULL_DOWNLOAD)

        coVerify(exactly = 1) { SyncBackend.fullUploadOrDownload(any(), upload = false, serverUsn = null) }
    }

    // endregion

    private fun buildDeckPicker(intent: Intent = Intent()): ActivityController<DeckPicker> =
        Robolectric.buildActivity(DeckPicker::class.java, intent).also(::saveControllerForCleanup)

    private fun mockSync() {
        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = true
        MockSyncBackend.install()
    }

    private fun DeckPicker.databaseErrorDialog() = supportFragmentManager.fragments.firstOrNull { it is DatabaseErrorDialog }

    private fun assertDeckListScreenShown(isShown: Boolean) {
        val drawerButton = composeTestRule.onNodeWithContentDescription(getResourceString(R.string.navigation_drawer_open))
        if (isShown) drawerButton.assertExists() else drawerButton.assertDoesNotExist()
    }

    /** Waits for the sync requested by startup, if any. Only needed if [ioDispatcher] is a real dispatcher */
    private fun DeckPicker.awaitSync() = advanceRobolectricLooperUntil { viewModel.syncPhase.value !is SyncPhase.Running }

    /**
     * Runs [block] on the main thread while another thread holds the collection queue, as a sync
     * with an unresponsive server does. Fails if [block] waits for the queue.
     *
     * This uses real dispatchers: the test dispatcher would open the collection on the main thread.
     */
    private fun whileQueueIsHeld(block: () -> Unit) {
        Dispatchers.setMain(Handler(Looper.getMainLooper()).asCoroutineDispatcher().immediate)
        ioDispatcher = Dispatchers.IO
        val queueHeld = CountDownLatch(1)
        val releaseQueue = CountDownLatch(1)
        var timedOut = false
        val hungSync =
            thread(name = "hung-sync") {
                runBlocking {
                    withCol {
                        queueHeld.countDown()
                        timedOut = !releaseQueue.await(10, TimeUnit.SECONDS)
                    }
                }
            }
        try {
            assertTrue(queueHeld.await(10, TimeUnit.SECONDS), "The queue was not acquired")
            block()
        } finally {
            releaseQueue.countDown()
            hungSync.join()
        }
        assertFalse(timedOut, "The main thread waited for the collection queue")
    }
}
