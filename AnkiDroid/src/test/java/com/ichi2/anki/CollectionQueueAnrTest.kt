// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Looper
import android.widget.ListView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.fragment.app.commitNow
import androidx.preference.ListPreference
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.noteeditor.NoteEditorLauncher
import com.ichi2.anki.preferences.GeneralSettingsFragment
import com.ichi2.anki.preferences.PreferencesActivity
import com.ichi2.anki.preferences.requirePreference
import com.ichi2.anki.receiver.SdCardReceiver
import com.ichi2.testutils.whileQueueIsHeld
import com.ichi2.utils.LanguageUtil
import com.ichi2.widget.WidgetStatus
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.ankiweb.rsdroid.BackendFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lifecycle callbacks and receivers don't wait for [CollectionManager]'s queue on the main thread */
@RunWith(AndroidJUnit4::class)
class CollectionQueueAnrTest : RobolectricTest() {
    override fun getCollectionStorageMode() = CollectionStorageMode.IN_MEMORY_WITH_MEDIA

    // region Reviewer

    @Test
    fun `stopping the reviewer updates the widget`() =
        withMockedWidget {
            val reviewer = startReviewer()

            whileQueueIsHeld { reviewer.pause().stop() }

            verify(exactly = 1) { WidgetStatus.updateInBackground(any()) }
        }

    @Test
    fun `stopping the reviewer does not reopen the collection`() =
        withMockedWidget {
            val reviewer = startReviewer()
            runBlocking { CollectionManager.ensureClosed() }

            reviewer.pause().stop()

            verify(exactly = 0) { WidgetStatus.updateInBackground(any()) }
        }

    private fun startReviewer(): ActivityController<Reviewer> {
        addBasicNote("Front", "Back")
        openCollection()
        return build<Reviewer>(Intent()).setup().also { advanceRobolectricLooper() }
    }

    private fun withMockedWidget(block: () -> Unit) {
        mockkObject(WidgetStatus)
        every { WidgetStatus.updateInBackground(any()) } returns Unit
        try {
            block()
        } finally {
            unmockkObject(WidgetStatus)
        }
    }

    // endregion

    // region AnkiActivity.startLoadingCollection

    @Test
    fun `field editor loads once the queue is free`() {
        val controller = buildFieldEditor()
        val activity = controller.get()
        whileQueueIsHeld {
            controller.setup()
            assertNull(activity.fieldList.adapter)

            // the menu is usable before the fields are loaded
            activity.onOptionsItemSelected(RoboMenuItem(R.id.action_add_new_model))
            assertNull(ShadowDialog.getLatestDialog())
        }
        advanceRobolectricLooperUntil { activity.fieldList.adapter != null }
        assertEquals(2, activity.fieldList.adapter.count)
    }

    @Test
    fun `closed activity does not load`() {
        for (destroy in listOf(false, true)) {
            val controller = buildFieldEditor()
            whileQueueIsHeld {
                controller.setup()
                controller.get().finish()
                if (destroy) controller.pause().stop().destroy()
            }
            awaitIdleQueue()
            assertNull(controller.get().fieldList.adapter)
        }
    }

    @Test
    fun `note editor loads once the queue is free`() {
        openCollection()
        val controller = build<NoteEditorActivity>(NoteEditorLauncher.AddNote().toIntent(targetContext))
        val viewModel =
            whileHeld {
                controller
                    .setup()
                    .get()
                    .noteEditorViewModel
                    .also { assertNull(it.currentNote.value) }
            }
        advanceRobolectricLooperUntil { viewModel.currentNote.value != null }
    }

    @Test
    fun `template editor loads once the queue is free`() {
        assertTemplateEditorLoads()
    }

    @Test
    @Config(qualifiers = "xlarge")
    fun `template editor with previewer loads once the queue is free`() {
        val editor = assertTemplateEditorLoads()
        advanceRobolectricLooperUntil { editor.supportFragmentManager.findFragmentById(R.id.fragment_container) != null }
    }

    private fun assertTemplateEditorLoads(): CardTemplateEditor {
        val controller = buildTemplateEditor()
        val editor = controller.get()
        whileQueueIsHeld {
            controller.setup()
            assertNull(editor.tempNoteType)
        }
        advanceRobolectricLooperUntil { editor.currentFragment != null }
        assertEquals(2, editor.viewPager.adapter!!.itemCount)
        return editor
    }

    @Test
    fun `recreated template editor shows edits while the queue is held`() {
        val controller = buildTemplateEditor().setup()
        val original = controller.get()

        whileQueueIsHeld {
            controller.recreate()
            assertNotSame(original, controller.get())
            // the restored fragments use the adapter
            assertEquals(2, assertNotNull(controller.get().viewPager.adapter).itemCount)
            assertTrue(controller.get().noteTypeHasChanged(), "edits must not be discarded silently")
        }
        advanceRobolectricLooperUntil { !controller.get().noteTypeHasChanged() }
    }

    private fun buildTemplateEditor(): ActivityController<CardTemplateEditor> {
        val noteType = col.notetypes.byName("Basic (and reversed card)")!!
        openCollection()
        return build(Intent().putExtra("noteTypeId", noteType.id))
    }

    private fun buildFieldEditor(): ActivityController<NoteTypeFieldEditor> {
        val noteTypeId = col.notetypes.byName("Basic")!!.id
        openCollection()
        return build(Intent().putExtra("title", "Basic").putExtra("noteTypeID", noteTypeId))
    }

    private val NoteTypeFieldEditor.fieldList get() = findViewById<ListView>(R.id.note_type_editor_fields)

    // endregion

    // region IntentHandler

    @Test
    fun `review intent opens the deck once the queue is free`() {
        addBasicNote("Default", "Back")
        val deckId = addDeck("Target")
        val card = addBasicNote("Target", "Back").firstCard().apply { did = deckId }
        col.updateCard(card)
        openCollection()

        lateinit var reviewIntent: Intent
        whileQueueIsHeld {
            val handler = build<IntentHandler>(IntentHandler.getReviewDeckIntent(targetContext, deckId)).create().get()
            assertTrue(handler.isFinishing)
            val started =
                generateSequence {
                    shadowOf(
                        ApplicationProvider.getApplicationContext<AnkiDroidApp>(),
                    ).nextStartedActivity
                }.toList()
            assertEquals(
                setOf(DeckPicker::class.java.name, Reviewer::class.java.name),
                started.map { it.component!!.className }.toSet(),
            )
            reviewIntent = started.single { it.component!!.className == Reviewer::class.java.name }
        }
        val reviewer = build<Reviewer>(reviewIntent).setup()
        advanceRobolectricLooperUntil { reviewer.get().currentCard != null }

        assertEquals(deckId, col.decks.selected())
        assertEquals(card.id, reviewer.get().currentCard!!.id)
    }

    @Test
    fun `review intent for a deleted deck keeps the selected deck`() {
        val card = addBasicNote("Default", "Back").firstCard()
        openCollection()
        build<IntentHandler>(IntentHandler.getReviewDeckIntent(targetContext, 12345L)).create()
        val app = shadowOf(ApplicationProvider.getApplicationContext<AnkiDroidApp>())
        val reviewIntent = generateSequence { app.nextStartedActivity }.single { it.component!!.className == Reviewer::class.java.name }

        val reviewer = build<Reviewer>(reviewIntent).setup()
        advanceRobolectricLooperUntil { reviewer.get().currentCard != null }

        assertEquals(card.id, reviewer.get().currentCard!!.id)
    }

    // endregion

    // region SdCardReceiver

    @Test
    fun `media eject closes the collection once the queue is free`() {
        openCollection()
        whileQueueIsHeld {
            SdCardReceiver().onReceive(targetContext, Intent(Intent.ACTION_MEDIA_EJECT))
            assertEjectBroadcast()
            assertTrue(CollectionManager.isCollectionOpenFlow.value)
        }
        advanceRobolectricLooperUntil { !CollectionManager.isCollectionOpenFlow.value }
        assertFalse(CollectionManager.isOpenUnsafe())
    }

    @Test
    fun `media eject does not open a closed collection`() {
        advanceRobolectricLooper()
        runBlocking { CollectionManager.ensureClosed() }
        mockkObject(CollectionManager)
        try {
            SdCardReceiver().onReceive(targetContext, Intent(Intent.ACTION_MEDIA_EJECT))
            assertEjectBroadcast()
            verify(exactly = 0) { CollectionManager.getColUnsafe() }
        } finally {
            unmockkObject(CollectionManager)
        }
        assertFalse(CollectionManager.isCollectionOpenFlow.value)
        assertFalse(CollectionManager.isOpenUnsafe())
    }

    /** The system reports an ANR if a broadcast isn't finished, even if it uses `goAsync` */
    @Test
    fun `media eject broadcast finishes while the queue is held`() {
        openCollection()
        val pendingResult = mockk<BroadcastReceiver.PendingResult>(relaxed = true)
        val receiver = spyk(SdCardReceiver()) { every { goAsync() } returns pendingResult }
        whileQueueIsHeld {
            receiver.onReceive(targetContext, Intent(Intent.ACTION_MEDIA_EJECT))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
            verify(exactly = 0) { pendingResult.finish() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            verify(exactly = 1) { pendingResult.finish() }
        }
        advanceRobolectricLooperUntil { !CollectionManager.isCollectionOpenFlow.value }
        verify(exactly = 1) { pendingResult.finish() }
    }

    private fun assertEjectBroadcast() {
        val broadcasts = shadowOf(ApplicationProvider.getApplicationContext<AnkiDroidApp>()).broadcastIntents
        assertEquals(1, broadcasts.count { it.action == SdCardReceiver.MEDIA_EJECT })
    }

    // endregion

    // region Language preference

    @Test
    fun `only the last selected language is applied`() =
        withLanguagePreference { _, languagePreference ->
            val oldBackend = CollectionManager.getBackend()
            whileQueueIsHeld {
                assertTrue(languagePreference.callChangeListener("fr"))
                assertTrue(languagePreference.callChangeListener("de"))
                verify(exactly = 0) { AppCompatDelegate.setApplicationLocales(any()) }
            }
            awaitLocale("de")
            verify(exactly = 1) { AppCompatDelegate.setApplicationLocales(any()) }
            assertEquals(listOf("de"), BackendFactory.defaultLanguages.toList())
            assertNotSame(oldBackend, CollectionManager.getBackend())
            assertFalse(CollectionManager.isCollectionOpenFlow.value)
        }

    @Test
    fun `language is applied if settings are closed`() =
        withLanguagePreference { controller, languagePreference ->
            whileQueueIsHeld {
                languagePreference.callChangeListener("fr")
                controller.pause().stop().destroy()
            }
            awaitLocale("fr")
        }

    private fun awaitLocale(languageTag: String) {
        val expected = LocaleListCompat.forLanguageTags(languageTag)
        advanceRobolectricLooperUntil {
            runCatching { verify { AppCompatDelegate.setApplicationLocales(expected) } }.isSuccess
        }
    }

    private fun withLanguagePreference(block: (ActivityController<PreferencesActivity>, ListPreference) -> Unit) {
        openCollection()
        val controller = build<PreferencesActivity>(PreferencesActivity.getIntent(targetContext)).setup()
        val fragment = GeneralSettingsFragment()
        controller.get().supportFragmentManager.commitNow { add(R.id.settings_container, fragment) }
        mockkStatic(AppCompatDelegate::class)
        every { AppCompatDelegate.setApplicationLocales(any()) } returns Unit
        try {
            block(controller, fragment.requirePreference(R.string.pref_language_key))
        } finally {
            unmockkStatic(AppCompatDelegate::class)
            LanguageUtil.setDefaultBackendLanguages()
        }
    }

    // endregion

    /** [col] bypasses [CollectionManager], so [CollectionManager.isCollectionOpenFlow] remains false */
    private fun openCollection() = CollectionManager.setColForTests(col)

    private inline fun <reified T : android.app.Activity> build(intent: Intent): ActivityController<T> =
        Robolectric.buildActivity(T::class.java, intent).also(::saveControllerForCleanup)

    private fun <T : Any> whileHeld(block: () -> T): T {
        lateinit var result: T
        whileQueueIsHeld { result = block() }
        return result
    }

    /** Waits for the operations which were blocked by [whileQueueIsHeld], and handles their results */
    private fun awaitIdleQueue() {
        Thread.sleep(200)
        advanceRobolectricLooper()
    }
}
