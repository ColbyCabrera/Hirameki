// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.notifications.NotificationId
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.worker.SyncWorker
import com.ichi2.anki.worker.UniqueWorkNames
import com.ichi2.utils.NetworkUtils
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests [IntentHandler] with the `com.ichi2.anki.DO_SYNC` intent */
@RunWith(AndroidJUnit4::class)
class IntentHandlerSyncTest : RobolectricTest() {
    @Before
    fun setUpSyncIntentTest() {
        Prefs.hkey = "hkey"
        Prefs.lastSyncTime = 0L
        mockkObject(NetworkUtils)
        every { NetworkUtils.isOnline } returns true
        every { NetworkUtils.isActiveNetworkMetered() } returns false
        mockkObject(SyncWorker.Companion)
    }

    @After
    fun tearDownSyncIntentTest() {
        unmockkObject(SyncWorker.Companion)
        unmockkObject(NetworkUtils)
    }

    @Test
    fun `sync is enqueued`() {
        sendSyncIntent()

        assertEquals(WorkInfo.State.ENQUEUED, syncWork.single().state)
        assertNull(notificationText)
        verify(exactly = 1) { SyncWorker.start(any(), match { it.hkey == "hkey" }, syncMedia = null) }
    }

    @Test
    fun `second intent keeps the enqueued sync`() {
        sendSyncIntent()
        val first = syncWork.single().id
        sendSyncIntent()

        assertEquals(first, syncWork.single().id)
        verify(exactly = 0) { SyncWorker.cancel(any()) }
    }

    @Test
    fun `recent sync shows the remaining time`() {
        Prefs.lastSyncTime = TimeManager.time.intTimeMS()

        sendSyncIntent()

        assertNotSynced()
        // the mocked time advances on each call, so the remaining seconds are approximate
        val expected = (110..120).map { getQuantityString(R.plurals.sync_automatic_sync_needs_more_time, it, it) }
        assertTrue(notificationText in expected, "$notificationText")
    }

    @Test
    fun `offline shows a notification`() {
        every { NetworkUtils.isOnline } returns false

        sendSyncIntent()

        assertNotSynced()
        assertEquals(getResourceString(R.string.youre_offline), notificationText)
    }

    @Test
    fun `logged out shows a notification`() {
        // empty after the server rejects the key
        for (hkey in listOf(null, "")) {
            Prefs.hkey = hkey

            sendSyncIntent()

            assertNotSynced()
            assertEquals(getResourceString(R.string.youre_offline), notificationText)
            notificationManager.cancelAll()
        }
    }

    /** Also asserts that the activity finishes without opening the [DeckPicker] */
    private fun sendSyncIntent() {
        val controller = Robolectric.buildActivity(IntentHandler::class.java, Intent("com.ichi2.anki.DO_SYNC"))
        saveControllerForCleanup(controller)
        val activity = controller.create().get()
        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    private fun assertNotSynced() = assertEquals(emptyList(), syncWork)

    private val syncWork: List<WorkInfo>
        get() = WorkManager.getInstance(targetContext).getWorkInfosForUniqueWork(UniqueWorkNames.SYNC).get()

    private val notificationManager
        get() = targetContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val notificationText: String?
        get() {
            assertNull(shadowOf(notificationManager).getNotification(SIMPLE_NOTIFICATION_ID))
            val notification = shadowOf(notificationManager).getNotification(NotificationId.SYNC_ERROR) ?: return null
            assertEquals(getResourceString(R.string.sync_error), notification.extras.getString(Notification.EXTRA_TITLE))
            return assertNotNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT)).toString()
        }
}
