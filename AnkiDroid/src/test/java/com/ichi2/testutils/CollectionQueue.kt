// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.testutils

import android.os.Handler
import android.os.Looper
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.RobolectricTest.Companion.advanceRobolectricLooper
import com.ichi2.anki.ioDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Runs [block] on the main thread while another thread holds the collection queue, as a sync
 * with an unresponsive server does. Fails if [block] waits for the queue.
 *
 * This uses real dispatchers: the test dispatcher would open the collection on the main thread.
 */
fun whileQueueIsHeld(block: () -> Unit) {
    // the tasks posted on app startup may wait for the collection
    advanceRobolectricLooper()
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
                    timedOut = !releaseQueue.await(30, TimeUnit.SECONDS)
                }
            }
        }
    try {
        assertTrue(queueHeld.await(30, TimeUnit.SECONDS), "The queue was not acquired")
        block()
    } finally {
        releaseQueue.countDown()
        hungSync.join()
    }
    assertFalse(timedOut, "The main thread waited for the collection queue")
}
