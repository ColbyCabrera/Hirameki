// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.worker

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import anki.backend.backendError
import anki.collection.OpChanges
import anki.collection.Progress
import anki.sync.SyncCollectionResponse
import anki.sync.SyncCollectionResponse.ChangesRequired
import anki.sync.syncAuth
import anki.sync.syncCollectionResponse
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.notifications.NotificationId
import com.ichi2.anki.observability.ChangeManager
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.settings.enums.ShouldFetchMedia
import com.ichi2.utils.NetworkUtils
import com.ichi2.utils.Permissions
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class SyncWorkerTest : RobolectricTest() {
    private lateinit var backend: Backend

    @Before
    fun setUpSyncWorkerTest() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(assertNotNull(Permissions.postNotification))
        editPreferences { putBoolean(getResourceString(R.string.custom_sync_server_enabled_key), false) }
        Prefs.hkey = "hkey"
        Prefs.lastSyncTime = 0L
        Prefs.currentSyncUri = null
        Prefs.allowSyncOnMeteredConnections = false
        mockkObject(NetworkUtils)
        every { NetworkUtils.isActiveNetworkMetered() } returns false
        backend = col.backend
        mockkObject(backend)
    }

    @After
    fun tearDownSyncWorkerTest() {
        unmockkObject(backend)
        unmockkObject(NetworkUtils)
    }

    @Test
    fun `completed sync updates lastSyncTime and endpoint without media`() {
        var notifiedStudyQueues = false
        val subscriber =
            object : ChangeManager.Subscriber {
                override fun opExecuted(
                    changes: OpChanges,
                    handler: Any?,
                ) {
                    if (changes.studyQueues) notifiedStudyQueues = true
                }
            }
        ChangeManager.subscribe(subscriber)
        mockResponse(ChangesRequired.NO_CHANGES, endpoint = "https://new.example.com")

        assertEquals(Result.success(), doWork())

        assertNotEquals(0L, Prefs.lastSyncTime)
        assertEquals("https://new.example.com", Prefs.currentSyncUri)
        assertNull(syncNotification)
        assertEquals(0, workInfos(UniqueWorkNames.SYNC_MEDIA).size)
        assertEquals(true, notifiedStudyQueues)
    }

    @Test
    fun `completed sync enqueues media sync if requested`() {
        mockResponse(ChangesRequired.NO_CHANGES)

        assertEquals(Result.success(), doWork(syncMedia = true))

        assertEquals(1, workInfos(UniqueWorkNames.SYNC_MEDIA).size)
    }

    @Test
    fun `deferred media policy is evaluated when worker runs`() {
        editPreferences {
            putString(
                getResourceString(R.string.sync_fetch_media_key),
                getResourceString(ShouldFetchMedia.ONLY_UNMETERED.entryResId),
            )
        }
        Prefs.allowSyncOnMeteredConnections = true
        mockResponse(ChangesRequired.NO_CHANGES)

        every { NetworkUtils.isActiveNetworkMetered() } returns true
        assertEquals(Result.success(), doWork(syncMedia = null))
        assertEquals(0, workInfos(UniqueWorkNames.SYNC_MEDIA).size)

        every { NetworkUtils.isActiveNetworkMetered() } returns false
        assertEquals(Result.success(), doWork(syncMedia = null))
        assertEquals(1, workInfos(UniqueWorkNames.SYNC_MEDIA).size)
    }

    @Test
    fun `skipped one-way sync does not update lastSyncTime`() {
        var notified = false
        val subscriber =
            object : ChangeManager.Subscriber {
                override fun opExecuted(
                    changes: OpChanges,
                    handler: Any?,
                ) {
                    notified = true
                }
            }
        ChangeManager.subscribe(subscriber)
        for (required in listOf(ChangesRequired.FULL_SYNC, ChangesRequired.FULL_DOWNLOAD, ChangesRequired.FULL_UPLOAD)) {
            Prefs.currentSyncUri = null
            mockResponse(required, endpoint = "https://new.example.com")

            assertEquals(Result.success(), doWork(syncMedia = true))

            assertEquals(0L, Prefs.lastSyncTime, "$required")
            assertEquals("https://new.example.com", Prefs.currentSyncUri, "$required")
            assertNull(syncNotification)
            assertEquals(0, workInfos(UniqueWorkNames.SYNC_MEDIA).size)
            assertEquals(false, notified, "$required")
        }
    }

    @Test
    fun `account changed since enqueue is skipped silently`() {
        Prefs.hkey = null
        mockResponse(ChangesRequired.NO_CHANGES, endpoint = "https://new.example.com")

        assertEquals(Result.failure(), doWork(syncMedia = true))

        verify(exactly = 0) { backend.syncCollection(any(), any()) }
        assertNull(syncNotification)
        assertNull(Prefs.currentSyncUri)
        assertEquals(0L, Prefs.lastSyncTime)
    }

    @Test
    fun `cancelling aborts the sync without an error`() {
        val entered = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val normalSync = Progress.NormalSync.newBuilder().setAdded("added")
        every { backend.latestProgress() } returns
            Progress
                .newBuilder()
                .setNormalSync(normalSync)
                .build()
        every { backend.abortSync() } answers { aborted.countDown() }
        every { backend.syncCollection(any(), any()) } answers {
            entered.countDown()
            check(aborted.await(10, TimeUnit.SECONDS)) { "sync was not aborted" }
            throw BackendInterruptedException(backendError { })
        }

        runBlocking {
            val work = async(Dispatchers.IO) { runCatching { worker().doWork() } }
            check(entered.await(10, TimeUnit.SECONDS)) { "sync did not start" }
            // Not by advancing the looper: work queued there by app startup may wait for the collection,
            // which the sync holds
            withTimeout(5.seconds) { while (syncNotification == null) delay(10.milliseconds) }
            work.cancel()
            withTimeout(5.seconds) { work.join() }
            assertFailsWith<CancellationException> { work.await() }
        }

        assertNull(syncNotification)
        assertEquals(0L, Prefs.lastSyncTime)
        verify(exactly = 0) { backend.setWantsAbort() }
    }

    @Test
    fun `external abort does not show an error`() {
        every { backend.syncCollection(any(), any()) } throws BackendInterruptedException(backendError { })

        assertEquals(Result.failure(), doWork())

        assertNull(syncNotification)
        assertEquals(0L, Prefs.lastSyncTime)
    }

    @Test
    fun `failure shows an error`() {
        every { backend.syncCollection(any(), any()) } throws BackendNetworkException(backendError { message = "timed out" })

        assertEquals(Result.failure(), doWork())

        val title = assertNotNull(syncNotification).extras.getString(Notification.EXTRA_TITLE)
        assertEquals(getResourceString(R.string.sync_error), title)
        assertEquals(0L, Prefs.lastSyncTime)
    }

    @Test
    fun `metered network is skipped silently if disallowed`() {
        every { NetworkUtils.isActiveNetworkMetered() } returns true
        mockResponse(ChangesRequired.NO_CHANGES)

        assertEquals(Result.failure(), doWork())

        verify(exactly = 0) { backend.syncCollection(any(), any()) }
        assertNull(syncNotification)
        assertEquals(0L, Prefs.lastSyncTime)

        Prefs.allowSyncOnMeteredConnections = true
        assertEquals(Result.success(), doWork())
        verify(exactly = 1) { backend.syncCollection(any(), any()) }
    }

    @Test
    fun `start requires an unmetered network if metered is disallowed`() {
        assertEquals(NetworkType.UNMETERED, startedNetworkType())
    }

    @Test
    fun `start requires any network if metered is allowed`() {
        Prefs.allowSyncOnMeteredConnections = true
        assertEquals(NetworkType.CONNECTED, startedNetworkType())
    }

    private fun startedNetworkType(): NetworkType {
        SyncWorker.start(targetContext, syncAuth { hkey = "hkey" }, syncMedia = false)
        return workInfos(UniqueWorkNames.SYNC).single().constraints.requiredNetworkType
    }

    private fun mockResponse(
        changesRequired: ChangesRequired,
        endpoint: String? = null,
    ) {
        val response: SyncCollectionResponse =
            syncCollectionResponse {
                required = changesRequired
                endpoint?.let { newEndpoint = it }
            }
        every { backend.syncCollection(any(), any()) } returns response
    }

    private fun worker(syncMedia: Boolean? = false): SyncWorker {
        val pairs =
            buildList {
                add("hkey" to "hkey")
                add("endpoint" to "https://example.com")
                syncMedia?.let { add("syncMedia" to it) }
            }.toTypedArray()
        return TestListenableWorkerBuilder<SyncWorker>(targetContext)
            .setInputData(workDataOf(*pairs))
            .build()
    }

    private fun doWork(syncMedia: Boolean? = false) = runBlocking { worker(syncMedia).doWork() }

    private fun workInfos(name: String) = WorkManager.getInstance(targetContext).getWorkInfosForUniqueWork(name).get()

    private val syncNotification: Notification?
        get() =
            shadowOf(targetContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .getNotification(NotificationId.SYNC)
}
