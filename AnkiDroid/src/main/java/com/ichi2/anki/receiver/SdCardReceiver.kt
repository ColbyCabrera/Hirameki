// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2012 Norbert Nagold <norbert.nagold@gmail.com>

package com.ichi2.anki.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.ioDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.time.Duration.Companion.seconds

/**
 * This Broadcast-Receiver listens to media ejects and closes the collection prior to unmount. It then sends a broadcast
 * intent to all activities which might be open in order to show an appropriate screen After media has been remounted,
 * another broadcast intent will be sent to let the activities know about it
 */
class SdCardReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == Intent.ACTION_MEDIA_EJECT) {
            Timber.i("media eject detected - closing collection and sending broadcast")
            val i = Intent()
            i.action = MEDIA_EJECT
            context.sendBroadcast(i)
            closeCollectionAsync()
        } else if (intent.action == Intent.ACTION_MEDIA_MOUNTED) {
            Timber.i("media mount detected - sending broadcast")
            val i = Intent()
            i.action = MEDIA_MOUNT
            context.sendBroadcast(i)
        }
    }

    /** Closes the collection if it is open, without blocking the main thread */
    private fun closeCollectionAsync() {
        // null if onReceive was not called by the system
        val pendingResult: PendingResult? = goAsync()
        val closing = AnkiDroidApp.applicationScope.launch(ioDispatcher) { CollectionManager.ensureClosed() }
        AnkiDroidApp.applicationScope.launch {
            try {
                // goAsync() doesn't extend the time limit of a broadcast. If the queue is held for
                // longer, the collection is still closed afterwards
                withTimeoutOrNull(CLOSE_TIMEOUT) { closing.join() }
                    ?: Timber.w("collection is busy: closing it after the broadcast")
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        /** The system reports an ANR if a broadcast takes 10 seconds */
        private val CLOSE_TIMEOUT = 8.seconds

        const val MEDIA_EJECT = "com.ichi2.anki.action.MEDIA_EJECT"
        const val MEDIA_MOUNT = "com.ichi2.anki.action.MEDIA_MOUNT"
    }
}
