// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Ashish Yadav <48384865+criticalAY@users.noreply.github.com>

package com.ichi2.anki

import androidx.appcompat.app.AlertDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.backend.backendError
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.dialogs.BackupPromptDialog
import com.ichi2.anki.dialogs.DatabaseErrorDialog.DatabaseErrorDialogType
import com.ichi2.anki.dialogs.SimpleMessageDialog
import com.ichi2.anki.dialogs.utils.performPositiveClick
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.settings.Prefs
import com.ichi2.testutils.BackupManagerTestUtilities
import com.ichi2.testutils.MockSyncBackend
import net.ankiweb.rsdroid.exceptions.BackendSyncException
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class DatabaseCheckSummaryTest : RobolectricTest() {
    /** Controls the Compose clock: otherwise the screens' endless animations keep the looper busy */
    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Before
    fun allowTheDeckPickerToOpen() {
        getPreferences().edit { putBoolean(IntroductionActivity.INTRODUCTION_SLIDES_SHOWN, true) }
        BackupManagerTestUtilities.setupSpaceForBackup(targetContext)
        targetContext.sharedPrefs().edit { putBoolean(BackupPromptDialog.BACKUP_PROMPT_DISABLED, true) }
    }

    @After
    fun resetMocks() {
        BackupManagerTestUtilities.reset()
        MockSyncBackend.uninstall()
    }

    @Test
    fun `confirming a database check keeps its summary on screen`() =
        assertSummaryShownAfterStartingCheck {
            showDatabaseErrorDialog(DatabaseErrorDialogType.DIALOG_CONFIRM_DATABASE_CHECK)
            advanceRobolectricLooper()
            assertIs<AlertDialog>(ShadowDialog.getLatestDialog()).performPositiveClick()
        }

    @Test
    fun `checking the database from a collection too large to sync keeps its summary on screen`() {
        Prefs.hkey = "test-hkey"
        Prefs.allowSyncOnMeteredConnections = true
        MockSyncBackend.install()
        MockSyncBackend.mockSync {
            throw BackendSyncException(backendError { message = TR.syncUploadTooLarge("300.14 MB > 300.00 MB") })
        }
        assertSummaryShownAfterStartingCheck {
            sync()
            composeTestRule.onNodeWithText(getString(R.string.check_db)).performClick()
        }
    }

    private fun assertSummaryShownAfterStartingCheck(startCheck: DeckPicker.() -> Unit) {
        addDeck("Deck")
        val picker = startRegularActivity<DeckPicker>()
        picker.startCheck()
        advanceRobolectricLooper()

        assertTrue(
            picker.supportFragmentManager.fragments
                .filterIsInstance<SimpleMessageDialog>()
                .any { it.dialog?.isShowing == true },
            "The database check summary was dismissed with the dialog that started the check",
        )
    }
}
