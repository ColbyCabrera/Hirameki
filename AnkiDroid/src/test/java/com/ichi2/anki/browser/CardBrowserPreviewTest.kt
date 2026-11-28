// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.browser

import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.model.CardsOrNotes
import com.ichi2.anki.progress.ViewModelProgress
import com.ichi2.testutils.EmptyAnkiActivity
import com.ichi2.testutils.JvmTest
import com.ichi2.testutils.createTransientDirectory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class CardBrowserPreviewTest : JvmTest() {
    private val hostControllers = mutableListOf<ActivityController<EmptyAnkiActivity>>()
    private lateinit var originalIoDispatcher: CoroutineDispatcher

    @Before
    fun saveIoDispatcher() {
        originalIoDispatcher = ioDispatcher
    }

    @After
    fun cleanUpHost() {
        ioDispatcher = originalIoDispatcher
        hostControllers.forEach { it.destroy() }
        hostControllers.clear()
        ShadowLooper.idleMainLooper()
    }

    private fun launchHostActivity(): EmptyAnkiActivity =
        Robolectric
            .buildActivity(EmptyAnkiActivity::class.java)
            .setup()
            .also(hostControllers::add)
            .get()

    private fun createActionHandler(
        activity: EmptyAnkiActivity,
        viewModel: CardBrowserViewModel,
        launchedIntents: MutableList<Intent>,
    ) = CardBrowserActionHandler(
        activity = activity,
        viewModel = viewModel,
        launchEditCard = {},
        launchAddNote = {},
        launchPreview = { launchedIntents.add(it) },
    )

    @Test
    fun `firstCardIdsOfNotes returns lowest ordinal card per note preserving order`() {
        assertEquals(emptyList(), col.firstCardIdsOfNotes(emptyList()))

        val note1 = addBasicAndReversedNote("Front 1", "Back 1")
        val note2 = addBasicAndReversedNote("Front 2", "Back 2")
        val note3 = addBasicNote("Front 3", "Back 3")

        // Remove ordinal 0 from note2 so its lowest remaining ordinal is 1.
        val note2Cards = note2.cards(col).sortedBy { it.ord }
        col.removeCardsAndOrphanedNotes(listOf(note2Cards[0].id))

        val expected1 = note1.cards(col).minBy { it.ord }.id
        val expected2 = note2Cards[1].id
        val expected3 = note3.firstCard(col).id

        assertEquals(
            listOf(expected3, expected2, expected1),
            col.firstCardIdsOfNotes(listOf(note3.id, note2.id, note1.id)),
        )
    }

    @Test
    fun `firstCardIdsOfNotes throws when note has no cards`() {
        assertFailsWith<NoSuchElementException> {
            col.firstCardIdsOfNotes(listOf(999_999L))
        }
    }

    @Test
    fun `onPreview blocks double taps and tracks progress while preview preparation is in flight`() =
        runTest(StandardTestDispatcher()) {
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            addBasicAndReversedNote("Front", "Back")
            val viewModel = createTestViewModel(CardsOrNotes.NOTES)
            val launchedIntents = mutableListOf<Intent>()
            val actionHandler = createActionHandler(launchHostActivity(), viewModel, launchedIntents)

            // Pause IO scheduling so IdsFile writing suspends while the second tap arrives.
            ioDispatcher = StandardTestDispatcher(testScheduler)
            val first = assertNotNull(actionHandler.onPreview())
            assertTrue(first.isActive, "Preview preparation should suspend while writing IdsFile on IO")
            val active = assertIs<ViewModelProgress.Active<CardBrowserProgress>>(viewModel.progressManager.progress.value)
            assertNull(active.message)
            assertFalse(active.cancellable)
            assertSame(first, actionHandler.onPreview(), "Second tap must reuse the active job")

            testScheduler.advanceUntilIdle()
            first.join()
            ShadowLooper.idleMainLooper()

            assertIs<ViewModelProgress.Idle>(viewModel.progressManager.progress.value)
            assertEquals(1, launchedIntents.size, "Double-tap must only launch the previewer once")
        }

    @Test
    fun `cancelled preview preparation resets progress and allows retry`() =
        runTest(StandardTestDispatcher()) {
            ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            addBasicNote("Front", "Back")
            val viewModel = createTestViewModel(CardsOrNotes.NOTES)
            val launchedIntents = mutableListOf<Intent>()
            val actionHandler = createActionHandler(launchHostActivity(), viewModel, launchedIntents)

            ioDispatcher = StandardTestDispatcher(testScheduler)
            val first = assertNotNull(actionHandler.onPreview())
            assertTrue(first.isActive)
            assertIs<ViewModelProgress.Active<CardBrowserProgress>>(viewModel.progressManager.progress.value)

            first.cancelAndJoin()
            assertIs<ViewModelProgress.Idle>(viewModel.progressManager.progress.value)
            assertEquals(0, launchedIntents.size)

            val retry = assertNotNull(actionHandler.onPreview())
            testScheduler.advanceUntilIdle()
            retry.join()
            ShadowLooper.idleMainLooper()

            assertIs<ViewModelProgress.Idle>(viewModel.progressManager.progress.value)
            assertEquals(1, launchedIntents.size)
        }

    private suspend fun createTestViewModel(mode: CardsOrNotes): CardBrowserViewModel {
        if (mode == CardsOrNotes.NOTES) {
            mode.saveToCollection(col)
        }
        val cache = createTransientDirectory()
        return CardBrowserViewModel(
            lastDeckIdRepository = SharedPreferencesLastDeckIdRepository(),
            cacheDir = cache,
            options = null,
            preferences = AnkiDroidApp.sharedPreferencesProvider,
            isFragmented = false,
            manualInit = false,
            savedStateHandle = SavedStateHandle(),
        ).apply {
            flowOfInitCompleted.first { it }
            searchJob?.join()
        }
    }
}
