// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.dialogs.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ichi2.anki.R
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.equalTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1280dp-h1280dp")
class TagsDialogTest : RobolectricTest() {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun addTagChipHiddenWhenOnAddTagIsNull() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Loaded(listOf("tag1", "tag2")),
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule.onNodeWithText("tag1").assertIsDisplayed()
        composeTestRule.onNodeWithText("tag2").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(addTagDescription).assertDoesNotExist()
    }

    @Test
    fun loadFailureShowsAnErrorRatherThanClaimingThereAreNoTags() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Error,
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_load_tags_failed))
            .assertIsDisplayed()
        // The reassuring "no tags found" message would be actively misleading here.
        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_no_tags_found))
            .assertDoesNotExist()
    }

    /**
     * Regression test.
     *
     * If a failed tag lookup leaves confirmation enabled, OK sends an empty include-tag list to
     * the scheduler. An empty list means "no tag restriction", so the user gets a study session
     * covering every card in the deck rather than just the tags they picked.
     */
    @Test
    fun confirmationIsBlockedWhileTheTagsFailedToLoad() {
        var confirmed = false

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> confirmed = true },
                    allTags = TagsState.Error,
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule.onNodeWithText("OK").assertIsNotEnabled()
        composeTestRule.onNodeWithText("OK").performClick()
        assertThat("onConfirm must not fire while in the error state", confirmed, equalTo(false))
    }

    @Test
    fun retryIsOfferedAndInvokedOnlyWhenTheCallerSuppliesIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var retryCount = 0

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Error,
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onRetry = { retryCount++ },
                    onAddTag = null,
                )
            }
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.retry))
            .assertIsDisplayed()
            .performClick()
        assertThat(retryCount, equalTo(1))
    }

    @Test
    fun retryIsHiddenWhenTheCallerCannotRetry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Error,
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.retry))
            .assertDoesNotExist()
        // Cancel is still available, so the user is never trapped.
        composeTestRule.onNodeWithText(context.getString(R.string.dialog_cancel)).assertIsEnabled()
    }

    /**
     * Regression test.
     *
     * Guarding only against `TagsState.Error` is not enough: `TagsState.Loading` also leaves
     * `checkedTags` empty, and an empty include-tag list means "no tag restriction" to the
     * scheduler. So while the tag query is still in flight the user must not be able to confirm
     * either, or a quick tap starts an unrestricted study session.
     */
    @Test
    fun confirmationIsBlockedWhileTagsAreStillLoading() {
        var confirmed = false

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> confirmed = true },
                    allTags = TagsState.Loading,
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule.onNodeWithText("OK").assertIsNotEnabled()
        composeTestRule.onNodeWithText("OK").performClick()
        assertThat("onConfirm must not fire while tags are loading", confirmed, equalTo(false))
    }

    /**
     * The counterpart to the two tests above: once tags have actually loaded, confirming is
     * allowed again. Guards against "fixing" this by disabling OK permanently.
     */
    @Test
    fun confirmationIsEnabledOnceTagsHaveLoaded() {
        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Loaded(listOf("tag1")),
                    initialSelection = emptySet(),
                    title = "Test",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule.onNodeWithText("OK").assertIsEnabled()
    }

    /**
     * Tag comparison must not vary with the device locale.
     *
     * In Turkish and Azerbaijani, the default locale lowercases "I" to a dotless "\u0131". With
     * `Locale.getDefault()` that made "IPHONE" normalize to something other than "iphone", so the
     * dialog offered to create a tag that already existed.
     */
    @Test
    fun duplicateTagDetectionIsIndependentOfDeviceLocale() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)

        val originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr"))
        try {
            composeTestRule.setContent {
                AnkiDroidTheme {
                    TagsDialog(
                        onDismissRequest = {},
                        onConfirm = { _, _ -> },
                        allTags = TagsState.Loaded(listOf("IPHONE")),
                        initialSelection = emptySet(),
                        title = "Test",
                        confirmButtonText = "OK",
                        onAddTag = {},
                    )
                }
            }

            composeTestRule.onNode(hasSetTextAction()).performTextInput("iphone")
            // No "add tag" chip, because "iphone" is already covered by "IPHONE".
            composeTestRule.onNodeWithContentDescription(addTagDescription).assertDoesNotExist()
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun maxSelectionRestrictsCheckingBeyondLimitWhilePermittingUnchecking() {
        var maxSelectionReachedCalled = false
        var confirmedTags = emptySet<String>()

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { checked, _ -> confirmedTags = checked },
                    allTags = TagsState.Loaded(listOf("tag1", "tag2", "tag3")),
                    initialSelection = setOf("tag1"),
                    title = "Test",
                    confirmButtonText = "OK",
                    maxSelection = 2,
                    onMaxSelectionReached = { maxSelectionReachedCalled = true },
                    onAddTag = null,
                )
            }
        }

        // tag1 is initially checked. Checking tag2 reaches the limit of 2.
        composeTestRule.onNodeWithText("tag2").performClick()

        // Checking tag3 should be rejected because maxSelection = 2.
        composeTestRule.onNodeWithText("tag3").performClick()
        assertThat("onMaxSelectionReached was called", maxSelectionReachedCalled, equalTo(true))

        // Unchecking tag1 should be allowed even when at the limit.
        composeTestRule.onNodeWithText("tag1").performClick()

        // Now confirm and verify only tag2 was selected.
        composeTestRule.onNodeWithText("OK").performClick()
        assertThat(confirmedTags, equalTo(setOf("tag2")))
    }

    /**
     * Regression test.
     *
     * When the search query does not match any existing tag, `filteredTags.chunked(...)` is empty.
     * The add-tag chip must still be rendered so the user can create a tag whose name does not
     * occur as a substring of an existing tag.
     */
    @Test
    fun addTagChipShownAndSelectableWhenNoExistingTagsMatch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)
        val addedTags = mutableListOf<String>()
        var confirmedTags = emptySet<String>()

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { checked, _ -> confirmedTags = checked },
                    allTags = TagsState.Loaded(listOf("chords", "hard", "hardcore")),
                    initialSelection = setOf("hard"),
                    title = "Tags",
                    confirmButtonText = "OK",
                    onAddTag = { addedTags.add(it) },
                )
            }
        }

        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")

        // The add-tag chip must be displayed even though no existing tags match "capacitor".
        composeTestRule
            .onNodeWithContentDescription(addTagDescription, useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_no_tags_found))
            .assertDoesNotExist()

        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsDisplayed()
            .performClick()

        assertThat(addedTags, equalTo(listOf("capacitor")))
        // The newly added tag should appear immediately as a selected chip even if the caller
        // does not mutate `allTags` (e.g. bulk edit tags in CardBrowserScreen).
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsDisplayed()
            .assertIsSelected()

        composeTestRule.onNodeWithText("OK").performClick()
        assertThat(confirmedTags, equalTo(setOf("hard", "capacitor")))
    }

    @Test
    fun addTagChipShownWhenAllTagsIsEmpty() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)
        val addedTags = mutableListOf<String>()
        var confirmedTags = emptySet<String>()

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { checked, _ -> confirmedTags = checked },
                    allTags = TagsState.Loaded(emptyList()),
                    initialSelection = emptySet(),
                    title = "Tags",
                    confirmButtonText = "OK",
                    onAddTag = { addedTags.add(it) },
                )
            }
        }

        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_no_tags_found))
            .assertIsDisplayed()

        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")

        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_no_tags_found))
            .assertDoesNotExist()
        composeTestRule
            .onNodeWithContentDescription(addTagDescription, useUnmergedTree = true)
            .assertIsDisplayed()

        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .performClick()

        assertThat(addedTags, equalTo(listOf("capacitor")))
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsDisplayed()
            .assertIsSelected()

        composeTestRule.onNodeWithText("OK").performClick()
        assertThat(confirmedTags, equalTo(setOf("capacitor")))
    }

    @Test
    fun newlyAddedTagCanBeUncheckedAndStaysVisibleWithoutDuplicateAddChip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)
        var confirmedTags = setOf("sentinel")

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { checked, _ -> confirmedTags = checked },
                    allTags = TagsState.Loaded(listOf("hard")),
                    initialSelection = emptySet(),
                    deckTags = setOf("hard"),
                    initialFilterByDeck = true,
                    showFilterByDeckToggle = true,
                    title = "Tags",
                    confirmButtonText = "OK",
                    onAddTag = {},
                )
            }
        }

        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .performClick()

        // Newly added tag is visible and selected even with the deck filter enabled.
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsDisplayed()
            .assertIsSelected()
            .performClick()

        // Unchecking keeps it visible so it can be re-selected if needed.
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsDisplayed()
            .assertIsNotSelected()

        // Searching for it again must not offer a duplicate "+ capacitor" chip.
        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")
        composeTestRule
            .onNode(hasContentDescription(addTagDescription), useUnmergedTree = true)
            .assertDoesNotExist()

        composeTestRule.onNodeWithText("OK").performClick()
        assertThat(confirmedTags, equalTo(emptySet()))
    }

    @Test
    fun newlyAddedTagNotDuplicatedWhenCallerRefreshesAllTags() {
        var tagsState by mutableStateOf<TagsState>(TagsState.Loaded(listOf("hard")))
        var confirmedTags = emptySet<String>()

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { checked, _ -> confirmedTags = checked },
                    allTags = tagsState,
                    initialSelection = emptySet(),
                    title = "Tags",
                    confirmButtonText = "OK",
                    onAddTag = { tag ->
                        val current = (tagsState as TagsState.Loaded).tags
                        tagsState = TagsState.Loaded((current + tag).sorted())
                    },
                )
            }
        }

        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .performClick()

        composeTestRule
            .onAllNodesWithText("capacitor")
            .assertCountEquals(1)
        composeTestRule
            .onNode(hasText("capacitor") and !hasSetTextAction())
            .assertIsSelected()

        composeTestRule.onNodeWithText("OK").performClick()
        assertThat(confirmedTags, equalTo(setOf("capacitor")))
    }

    @Test
    fun noTagsFoundShownWhenQueryHasNoMatchesAndAddingIsDisabled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val addTagDescription = context.getString(R.string.add_tag)

        composeTestRule.setContent {
            AnkiDroidTheme {
                TagsDialog(
                    onDismissRequest = {},
                    onConfirm = { _, _ -> },
                    allTags = TagsState.Loaded(listOf("chords", "hard")),
                    initialSelection = emptySet(),
                    title = "Filter by Tags",
                    confirmButtonText = "OK",
                    onAddTag = null,
                )
            }
        }

        composeTestRule.onNode(hasSetTextAction()).performTextInput("capacitor")

        composeTestRule
            .onNodeWithContentDescription(addTagDescription, useUnmergedTree = true)
            .assertDoesNotExist()
        composeTestRule
            .onNodeWithText(context.getString(R.string.card_browser_no_tags_found))
            .assertIsDisplayed()
    }
}
