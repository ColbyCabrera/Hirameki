// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.testutils

import anki.sync.SyncCollectionResponse
import anki.sync.SyncStatusResponse
import anki.sync.syncCollectionResponse
import com.ichi2.anki.SyncBackend
import com.ichi2.anki.SyncStatusResult
import com.ichi2.anki.worker.SyncMediaWorker
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify

/**
 * Replaces the requests which a foreground sync makes to the server. By default, there are changes
 * to sync and each request succeeds immediately.
 *
 * Call [install] before opening the `DeckPicker` if it syncs on startup, and [uninstall] afterwards.
 */
object MockSyncBackend {
    fun install() {
        mockkObject(SyncBackend, SyncMediaWorker.Companion)
        mockStatus(SyncStatusResponse.Required.NORMAL_SYNC)
        mockSync { response(SyncCollectionResponse.ChangesRequired.NO_CHANGES) }
        mockFullSync { }
        every { SyncMediaWorker.start(any(), any()) } just Runs
    }

    fun uninstall() = unmockkObject(SyncBackend, SyncMediaWorker.Companion)

    fun mockStatus(required: SyncStatusResponse.Required) =
        mockStatus { SyncStatusResult.Success(SyncStatusResponse.newBuilder().setRequired(required).build()) }

    fun mockStatus(result: suspend () -> SyncStatusResult) {
        coEvery { SyncBackend.status(any(), any(), any()) } coAnswers { result() }
    }

    fun mockSync(result: suspend () -> SyncCollectionResponse) {
        coEvery { SyncBackend.syncCollection(any(), any()) } coAnswers { result() }
    }

    fun mockFullSync(result: suspend () -> Unit) {
        coEvery { SyncBackend.fullUploadOrDownload(any(), any(), any()) } coAnswers { result() }
    }

    fun response(
        required: SyncCollectionResponse.ChangesRequired,
        mediaUsn: Int = 0,
        serverMessage: String = "",
    ): SyncCollectionResponse =
        syncCollectionResponse {
            this.required = required
            this.serverMediaUsn = mediaUsn
            this.serverMessage = serverMessage
        }

    fun verifySyncs(count: Int) = coVerify(exactly = count) { SyncBackend.syncCollection(any(), any()) }

    fun verifyFullSyncs(count: Int) = coVerify(exactly = count) { SyncBackend.fullUploadOrDownload(any(), any(), any()) }

    fun verifyMediaSyncs(count: Int) = verify(exactly = count) { SyncMediaWorker.start(any(), any()) }
}
