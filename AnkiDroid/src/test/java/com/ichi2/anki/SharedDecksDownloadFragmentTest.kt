// SPDX-License-Identifier: GPL-3.0-or-later

package com.ichi2.anki

import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.SharedDecksDownloadFragment.Companion.getDeckPageUri
import com.ichi2.anki.workarounds.SafeWebViewLayout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertNull

@RunWith(AndroidJUnit4::class)
class SharedDecksDownloadFragmentTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Test
    fun `test getDeckIdFromDownloadURL with valid URL`() {
        val url = "https://ankiweb.net/svc/shared/download-deck/1104981491?t=some-token"
        assertEquals("1104981491", SharedDecksDownloadFragment.getDeckIdFromDownloadURL(url))
    }

    @Test
    fun `test getDeckIdFromDownloadURL without Query Parameter`() {
        val url = "https://ankiweb.net/svc/shared/download-deck/1104981491"
        assertEquals("1104981491", SharedDecksDownloadFragment.getDeckIdFromDownloadURL(url))
    }

    @Test
    fun `test getDeckIdFromDownloadURL with invalid URL`() {
        val url = "https://ankiweb.net/svc/shared/download-deck/"
        assertNull(SharedDecksDownloadFragment.getDeckIdFromDownloadURL(url), "Expected deckId to be null")
    }

    @Test
    fun `test getDeckPageUri with valid deck URL`() {
        val url = "https://ankiweb.net/svc/shared/download-deck/1104981491?t=some-token"
        assertEquals("https://ankiweb.net/shared/info/1104981491", targetContext.getDeckPageUri(url))
    }

    @Test
    fun `test getDeckPageUri with invalid deck URL`() {
        val url = "https://ankiweb.net/svc/shared/download-deck/"
        assertEquals("https://ankiweb.net/shared/decks/", targetContext.getDeckPageUri(url))
    }

    @Test
    fun `test uiState collection stops when fragment lifecycle is stopped`() {
        val controller = Robolectric.buildActivity(SharedDecksActivity::class.java, Intent())
        saveControllerForCleanup(controller)
        controller.setup()
        val activity = controller.get()

        val webView = requireNotNull(activity.findViewById<SafeWebViewLayout>(R.id.media_check_webview).webView)
        shadowOf(webView).downloadListener.onDownloadStart(
            "https://ankiweb.net/shared/info/12345678",
            "userAgent",
            "attachment; filename=deck.apkg",
            "application/octet-stream",
            1000L,
        )
        activity.supportFragmentManager.executePendingTransactions()

        val fragment =
            requireNotNull(
                activity.supportFragmentManager.findFragmentByTag(SharedDecksActivity.SHARED_DECKS_DOWNLOAD_FRAGMENT)
                    as? SharedDecksDownloadFragment,
            )
        val viewModel = ViewModelProvider(fragment)[SharedDecksDownloadViewModel::class.java]

        // 2 active collectors while STARTED: Compose collectAsStateWithLifecycle + repeatOnLifecycle back-press observer.
        composeTestRule.waitForIdle()
        assertEquals(2, viewModel.uiStateSubscriptionCount)
        viewModel.setFileName("active.apkg")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("active.apkg", substring = true).assertExists()

        controller.pause().stop()
        composeTestRule.waitForIdle()
        assertEquals(0, viewModel.uiStateSubscriptionCount)
        viewModel.setFileName("stopped.apkg")

        controller.start().resume()
        composeTestRule.waitForIdle()
        assertEquals(2, viewModel.uiStateSubscriptionCount)
        composeTestRule.onNodeWithText("stopped.apkg", substring = true).assertExists()

        activity.supportFragmentManager.popBackStackImmediate()
        composeTestRule.waitForIdle()
        assertEquals(0, viewModel.uiStateSubscriptionCount)
    }
}
