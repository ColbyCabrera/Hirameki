// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <mailtoashish693@gmail.com>

package com.ichi2.anki.progress

import com.ichi2.anki.ProgressContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProgressManagerTest {
    @Test
    fun `withProgress transitions to Active, returns result, and resets to Idle`() =
        runTest {
            val manager = ProgressManager<String>()
            assertIs<ViewModelProgress.Idle>(manager.progress.value)

            val result =
                manager.withProgress(message = "Loading...") {
                    val state = assertIs<ViewModelProgress.Active<String>>(manager.progress.value)
                    assertEquals("Loading...", state.message)
                    assertEquals(false, state.cancellable)
                    42
                }

            assertEquals(42, result)
            assertIs<ViewModelProgress.Idle>(manager.progress.value)
        }

    @Test
    fun `withProgress returns to Idle even on exception`() =
        runTest {
            val manager = ProgressManager<String>()
            try {
                manager.withProgress {
                    throw RuntimeException("test error")
                }
            } catch (_: RuntimeException) {
                // expected
            }
            assertIs<ViewModelProgress.Idle>(manager.progress.value)
        }

    @Test
    fun `concurrent operations keep Active until all complete`() =
        runTest {
            val manager = ProgressManager<String>()
            val deferred1 = CompletableDeferred<Unit>()
            val deferred2 = CompletableDeferred<Unit>()

            val job1 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "Op 1") { deferred1.await() }
                }
            val job2 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "Op 2") { deferred2.await() }
                }

            assertIs<ViewModelProgress.Active<String>>(manager.progress.value)

            deferred1.complete(Unit)
            assertIs<ViewModelProgress.Active<String>>(manager.progress.value)

            deferred2.complete(Unit)
            assertIs<ViewModelProgress.Idle>(manager.progress.value)

            job1.join()
            job2.join()
        }

    @Test
    fun `updateProgress updates state mid-operation and null message preserves current`() =
        runTest {
            val manager = ProgressManager<String>()

            manager.withProgress(message = "Starting") {
                val testAmount = ProgressContext.Amount(current = 5, max = 10)
                updateProgress(message = "Step 2", amount = testAmount)

                val updated = assertIs<ViewModelProgress.Active<String>>(manager.progress.value)
                assertEquals("Step 2", updated.message)
                assertEquals(testAmount, updated.amount)

                val nextAmount = ProgressContext.Amount(current = 7, max = 10)
                updateProgress(amount = nextAmount)

                val keptMessage = assertIs<ViewModelProgress.Active<String>>(manager.progress.value)
                assertEquals("Step 2", keptMessage.message)
                assertEquals(nextAmount, keptMessage.amount)
            }
        }

    @Test
    fun `requestCancel invokes every active cancellable op`() =
        runTest {
            val manager = ProgressManager<String>()
            var firstCalled = false
            var secondCalled = false

            val job1 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { firstCalled = true }) {
                        CompletableDeferred<Unit>().await()
                    }
                }
            val job2 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { secondCalled = true }) {
                        CompletableDeferred<Unit>().await()
                    }
                }

            manager.requestCancel()
            assertTrue(firstCalled)
            assertTrue(secondCalled)

            job1.cancel()
            job2.cancel()
        }

    @Test
    fun `state is cancellable while any cancellable op is active`() =
        runTest {
            val manager = ProgressManager<String>()
            val cancellableDone = CompletableDeferred<Unit>()
            val nonCancellableDone = CompletableDeferred<Unit>()

            val cancellableJob =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { }) { cancellableDone.await() }
                }
            val nonCancellableJob =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress { nonCancellableDone.await() }
                }

            assertEquals(true, (manager.progress.value as ViewModelProgress.Active<String>).cancellable)

            cancellableDone.complete(Unit)
            assertEquals(false, (manager.progress.value as ViewModelProgress.Active<String>).cancellable)

            nonCancellableDone.complete(Unit)
            cancellableJob.join()
            nonCancellableJob.join()
        }

    @Test
    fun `cancellability stays true when one of many cancellable ops ends`() =
        runTest {
            val manager = ProgressManager<String>()
            val done1 = CompletableDeferred<Unit>()
            val done2 = CompletableDeferred<Unit>()

            val job1 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { }) { done1.await() }
                }
            val job2 =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { }) { done2.await() }
                }

            done1.complete(Unit)
            job1.join()
            assertEquals(true, (manager.progress.value as ViewModelProgress.Active<String>).cancellable)

            done2.complete(Unit)
            job2.join()
        }

    @Test
    fun `updateProgress preserves derived cancellable flag`() =
        runTest {
            val manager = ProgressManager<String>()
            val cancellableDone = CompletableDeferred<Unit>()
            val nonCancellableDone = CompletableDeferred<Unit>()

            val cancellableJob =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(onCancel = { }) { cancellableDone.await() }
                }
            val nonCancellableJob =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress {
                        updateProgress(message = "mid-update")
                        nonCancellableDone.await()
                    }
                }

            val state = assertIs<ViewModelProgress.Active<String>>(manager.progress.value)
            assertEquals("mid-update", state.message)
            assertEquals(true, state.cancellable)

            cancellableDone.complete(Unit)
            nonCancellableDone.complete(Unit)
            cancellableJob.join()
            nonCancellableJob.join()
        }

    @Test
    fun `newest op message wins and remaining op message surfaces when it ends`() =
        runTest {
            val manager = ProgressManager<String>()
            val aDone = CompletableDeferred<Unit>()
            val bDone = CompletableDeferred<Unit>()

            val jobA =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "A") { aDone.await() }
                }
            val jobB =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "B") { bDone.await() }
                }

            assertEquals("B", (manager.progress.value as ViewModelProgress.Active<String>).message)

            bDone.complete(Unit)
            jobB.join()
            assertEquals("A", (manager.progress.value as ViewModelProgress.Active<String>).message)

            aDone.complete(Unit)
            jobA.join()
            assertIs<ViewModelProgress.Idle>(manager.progress.value)
        }

    @Test
    fun `updateProgress on a non-displayed op does not flicker the message`() =
        runTest {
            val manager = ProgressManager<String>()
            val aDone = CompletableDeferred<Unit>()
            val bDone = CompletableDeferred<Unit>()
            val aUpdated = CompletableDeferred<Unit>()

            val jobA =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "A") {
                        aUpdated.await()
                        updateProgress(message = "A-updated")
                        aDone.await()
                    }
                }
            val jobB =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    manager.withProgress(message = "B") { bDone.await() }
                }

            assertEquals("B", (manager.progress.value as ViewModelProgress.Active<String>).message)

            // A updates while B is displayed — displayed message must NOT flicker.
            aUpdated.complete(Unit)
            assertEquals("B", (manager.progress.value as ViewModelProgress.Active<String>).message)

            // Once B ends, A surfaces its held update.
            bDone.complete(Unit)
            jobB.join()
            assertEquals("A-updated", (manager.progress.value as ViewModelProgress.Active<String>).message)

            aDone.complete(Unit)
            jobA.join()
        }
}
