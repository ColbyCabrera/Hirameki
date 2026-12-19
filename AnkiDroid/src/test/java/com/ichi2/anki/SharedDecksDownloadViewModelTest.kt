// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.app.DownloadManager
import android.database.MatrixCursor
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.ichi2.anki.ui.compose.shareddecks.DownloadIntent
import com.ichi2.anki.ui.compose.shareddecks.DownloadStatus
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SharedDecksDownloadViewModelTest : RobolectricTest() {
    private val downloadManager: DownloadManager = mockk()

    @Test
    fun `test initial state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                val first = awaitItem()
                assertEquals(DownloadStatus.Idle, first.status)
                assertEquals(0f, first.progress)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test setFileName updates state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.setFileName("test.apkg")
                val item = awaitItem()
                assertEquals("test.apkg", item.fileName)
                assertEquals(DownloadStatus.Downloading, item.status)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test onDownloadComplete updates state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.onDownloadComplete()
                val item = awaitItem()
                assertEquals(DownloadStatus.Complete, item.status)
                assertEquals(100f, item.progress)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test onDownloadFailed updates state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.onDownloadFailed()
                assertEquals(DownloadStatus.Failed, awaitItem().status)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test show and dismiss cancel dialog`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                assertFalse(awaitItem().showCancelDialog)
                viewModel.showCancelDialog()
                assertTrue(awaitItem().showCancelDialog)
                viewModel.dismissCancelDialog()
                assertFalse(awaitItem().showCancelDialog)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test polling updates progress`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(50L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 123L)

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Idle, downloadIdState.status)

                advanceTimeBy(100)
                val item = awaitItem()
                assertEquals(50f, item.progress)
                assertEquals(DownloadStatus.Downloading, item.status)
                viewModel.stopPolling()

                advanceTimeBy(2000)
                expectNoEvents()

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test polling handles waiting for network`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(
                        arrayOf<Any>(
                            0L,
                            100L,
                            DownloadManager.STATUS_PAUSED,
                            DownloadManager.PAUSED_WAITING_FOR_NETWORK,
                        ),
                    )
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 123L)

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Idle, downloadIdState.status)

                advanceTimeBy(100)
                val item = awaitItem()
                assertEquals(DownloadStatus.WaitingForNetwork, item.status)
                viewModel.stopPolling()

                advanceTimeBy(2000)
                expectNoEvents()

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test stopPolling cancels an immediate polling start`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(50L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)

                viewModel.startPolling(downloadManager, 123L)
                viewModel.stopPolling()

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Idle, downloadIdState.status)

                advanceTimeBy(1100)

                expectNoEvents()
                verify(exactly = 0) { downloadManager.query(any()) }

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test ConfirmCancel with null downloadManager resets state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            viewModel.uiState.test {
                awaitItem() // Initial (Idle)

                // Drive to non-Idle state
                viewModel.setFileName("test.apkg")
                assertEquals(DownloadStatus.Downloading, awaitItem().status)

                viewModel.showCancelDialog()
                assertTrue(awaitItem().showCancelDialog)

                viewModel.onIntent(DownloadIntent.ConfirmCancel, null)

                val item = awaitItem()
                assertFalse(item.showCancelDialog)
                assertEquals(DownloadStatus.Idle, item.status)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test RetryClicked updates state and removes download`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            val downloadId = 123L

            every { downloadManager.remove(downloadId) } returns 1

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.setDownloadId(downloadId)
                viewModel.onDownloadFailed()

                val downloadIdState = awaitItem()
                assertEquals(downloadId, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Idle, downloadIdState.status)

                assertEquals(DownloadStatus.Failed, awaitItem().status)
                viewModel.onIntent(DownloadIntent.RetryClicked, downloadManager)

                val item = awaitItem()
                assertEquals(DownloadStatus.Downloading, item.status)
                assertEquals(0f, item.progress)

                verify { downloadManager.remove(downloadId) }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test RetryClicked with null downloadManager still updates state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            val downloadId = 123L

            viewModel.setDownloadId(downloadId)
            viewModel.onDownloadFailed()

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Failed, awaitItem().status)
                viewModel.onIntent(DownloadIntent.RetryClicked, null)

                val item = awaitItem()
                assertEquals(DownloadStatus.Downloading, item.status)
                assertEquals(0f, item.progress)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test OpenInBrowserClicked resets state and removes download`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            val downloadId = 123L
            viewModel.setDownloadId(downloadId)
            viewModel.onDownloadComplete()

            every { downloadManager.remove(downloadId) } returns 1

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Complete, awaitItem().status)
                viewModel.onIntent(DownloadIntent.OpenInBrowserClicked, downloadManager)

                val item = awaitItem()
                assertEquals(DownloadStatus.Idle, item.status)

                verify { downloadManager.remove(downloadId) }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test OpenInBrowserClicked with null downloadManager still resets state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            val downloadId = 123L
            viewModel.setDownloadId(downloadId)
            viewModel.onDownloadComplete()

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Complete, awaitItem().status)
                viewModel.onIntent(DownloadIntent.OpenInBrowserClicked, null)

                val item = awaitItem()
                assertEquals(DownloadStatus.Idle, item.status)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test ConfirmCancel with downloadManager removes download and resets state`() =
        runTest {
            val viewModel = SharedDecksDownloadViewModel()
            val downloadId = 123L
            viewModel.setDownloadId(downloadId)
            viewModel.setFileName("test.apkg")

            every { downloadManager.remove(downloadId) } returns 1

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Downloading, awaitItem().status)
                viewModel.onIntent(DownloadIntent.ConfirmCancel, downloadManager)

                val item = awaitItem()
                assertEquals(DownloadStatus.Idle, item.status)

                verify { downloadManager.remove(downloadId) }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test polling does not overwrite terminal states`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            // Mock DownloadManager to return a running status
            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(80L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)

                // Start downloading state
                viewModel.setFileName("test.apkg")
                assertEquals(DownloadStatus.Downloading, awaitItem().status)

                // Start polling
                viewModel.startPolling(downloadManager, 123L)

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Downloading, downloadIdState.status)

                // Advance small amount to trigger first query, but we'll race it with onDownloadComplete
                // Actually, with StandardTestDispatcher, the polling coroutine won't run until we yield or advance.

                // Set terminal state BEFORE the polling loop has a chance to update (simulating race)
                viewModel.onDownloadComplete()
                assertEquals(DownloadStatus.Complete, awaitItem().status)

                // Now let the polling loop execute checkDownloadProgress
                advanceTimeBy(1100)

                expectNoEvents()
                assertEquals(DownloadStatus.Complete, viewModel.uiState.value.status)
                assertEquals(100f, viewModel.uiState.value.progress)

                viewModel.stopPolling()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test polling does not overwrite failed state`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(80L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)

                viewModel.setFileName("test.apkg")
                assertEquals(DownloadStatus.Downloading, awaitItem().status)

                viewModel.startPolling(downloadManager, 123L)

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Downloading, downloadIdState.status)

                viewModel.onDownloadFailed()
                assertEquals(DownloadStatus.Failed, awaitItem().status)

                advanceTimeBy(1100)

                expectNoEvents()
                assertEquals(DownloadStatus.Failed, viewModel.uiState.value.status)

                viewModel.stopPolling()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test polling does not overwrite idle state after reset`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(50L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                awaitItem() // Idle
                viewModel.setFileName("test.apkg")
                awaitItem() // Downloading

                viewModel.startPolling(downloadManager, 123L)

                val downloadIdState = awaitItem()
                assertEquals(123L, downloadIdState.downloadId)
                assertEquals(DownloadStatus.Downloading, downloadIdState.status)

                // Reset state while polling might be active
                viewModel.resetState()
                assertEquals(DownloadStatus.Idle, awaitItem().status)

                // Let polling loop run
                advanceTimeBy(1100)

                // Should remain Idle
                expectNoEvents()
                assertEquals(DownloadStatus.Idle, viewModel.uiState.value.status)
                assertEquals(0f, viewModel.uiState.value.progress)

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test clearing ViewModel cancels polling without blocking`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)
            val store = ViewModelStore()
            store.put("download", viewModel)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(50L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 123L)
                assertEquals(123L, awaitItem().downloadId)

                advanceTimeBy(100)
                assertEquals(50f, awaitItem().progress)
                verify(exactly = 1) { downloadManager.query(any()) }

                store.clear()

                advanceTimeBy(2500)
                expectNoEvents()
                verify(exactly = 1) { downloadManager.query(any()) }

                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test startPolling cancels previous polling job`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(50L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 1L)
                assertEquals(1L, awaitItem().downloadId)

                advanceTimeBy(100)
                assertEquals(50f, awaitItem().progress)
                verify(exactly = 1) { downloadManager.query(any()) }

                viewModel.startPolling(downloadManager, 2L)
                assertEquals(2L, awaitItem().downloadId)

                advanceTimeBy(100)
                verify(exactly = 2) { downloadManager.query(any()) }

                advanceTimeBy(1000)
                verify(exactly = 3) { downloadManager.query(any()) }

                viewModel.stopPolling()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test in-flight stale poll does not overwrite state after resetState`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)

            every { downloadManager.query(any()) } answers {
                viewModel.resetState()
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(75L, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 123L)
                assertEquals(123L, awaitItem().downloadId)

                advanceTimeBy(100)
                val resetItem = awaitItem()
                assertEquals(0L, resetItem.downloadId)
                assertEquals(DownloadStatus.Idle, resetItem.status)
                assertEquals(0f, resetItem.progress)

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `test in-flight stale poll does not overwrite state after replacing startPolling`() =
        runTest {
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val viewModel = SharedDecksDownloadViewModel(testDispatcher)
            var queryCount = 0

            every { downloadManager.query(any()) } answers {
                val downloadedBytes =
                    if (queryCount++ == 0) {
                        viewModel.startPolling(downloadManager, 2L)
                        75L
                    } else {
                        10L
                    }
                MatrixCursor(
                    arrayOf(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                        DownloadManager.COLUMN_STATUS,
                        DownloadManager.COLUMN_REASON,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(downloadedBytes, 100L, DownloadManager.STATUS_RUNNING, 0))
                }
            }

            viewModel.uiState.test {
                assertEquals(DownloadStatus.Idle, awaitItem().status)
                viewModel.startPolling(downloadManager, 1L)
                assertEquals(1L, awaitItem().downloadId)

                advanceTimeBy(100)
                val replacedItem = awaitItem()
                assertEquals(2L, replacedItem.downloadId)
                assertEquals(DownloadStatus.Idle, replacedItem.status)
                assertEquals(0f, replacedItem.progress)

                val newProgressItem = awaitItem()
                assertEquals(2L, newProgressItem.downloadId)
                assertEquals(DownloadStatus.Downloading, newProgressItem.status)
                assertEquals(10f, newProgressItem.progress)

                expectNoEvents()
                viewModel.stopPolling()
                cancelAndIgnoreRemainingEvents()
            }
        }
}
