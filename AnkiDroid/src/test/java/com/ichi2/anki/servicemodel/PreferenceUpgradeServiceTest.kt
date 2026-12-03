// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2021 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.servicemodel

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ichi2.anki.RobolectricTest
import com.ichi2.anki.cardviewer.GestureProcessor
import com.ichi2.anki.libanki.Consts
import com.ichi2.anki.noteeditor.CustomToolbarButton
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.servicelayer.PreferenceUpgradeService
import com.ichi2.anki.servicelayer.PreferenceUpgradeService.PreferenceUpgrade
import com.ichi2.anki.servicelayer.RemovedPreferences
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.settings.enums.MoreOptionsPosition
import com.ichi2.utils.HashUtil
import com.ichi2.utils.LanguageUtil
import org.hamcrest.CoreMatchers.equalTo
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.lessThan
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class PreferenceUpgradeServiceTest : RobolectricTest() {
    private lateinit var prefs: SharedPreferences

    @Before
    override fun setUp() {
        super.setUp()
        prefs = targetContext.sharedPrefs()
    }

    @Test
    fun first_app_load_performs_no_upgrades() {
        PreferenceUpgradeService.setPreferencesUpToDate(prefs)
        val result = PreferenceUpgradeService.upgradePreferences(prefs, 0)
        assertThat("no upgrade should have taken place", result, equalTo(false))
    }

    @Test
    fun preference_upgrade_leads_to_max_version_in_preferences() {
        val result = PreferenceUpgradeService.upgradePreferences(prefs, 0)
        assertThat("preferences were upgraded", result, equalTo(true))
        val version = PreferenceUpgrade.getPreferenceVersion(prefs)
        PreferenceUpgradeService.setPreferencesUpToDate(prefs)
        val secondVersion = PreferenceUpgrade.getPreferenceVersion(prefs)
        assertThat("setPreferencesUpToDate should not change the version", secondVersion, equalTo(version))
    }

    @Test
    fun two_upgrades_does_nothing() {
        val result = PreferenceUpgradeService.upgradePreferences(prefs, 0)
        assertThat("preferences were upgraded", result, equalTo(true))
        val secondResult = PreferenceUpgradeService.upgradePreferences(prefs, 0)
        assertThat("a second preference upgrade does nothing", secondResult, equalTo(false))
    }

    @Test
    fun each_version_code_is_distinct() {
        val codes = PreferenceUpgrade.getAllVersionIdentifiers().toList()
        assertThat("all version IDs should be distinct", codes.size, equalTo(codes.distinct().size))
    }

    @Test
    fun version_codes_do_not_decrease() {
        // in this test, we ensure that version codes are monotonically increasing.
        val codes = PreferenceUpgrade.getAllVersionIdentifiers()

        codes.zip(codes.drop(1)).forEach {
            assertThat(
                "versions should be increasing, but found (${it.first}) before (${it.second})",
                it.first,
                lessThan(it.second),
            )
        }
    }

    @Test
    fun one_version_code_per_nested_class() {
        val nestedClasses = PreferenceUpgrade::class.nestedClasses.filter { it.simpleName != "Companion" }
        val nestedClassCount = nestedClasses.size
        val upgradeCount = PreferenceUpgrade.getAllVersionIdentifiers().toList().size

        assertThat(
            "Different count of nested classes ($nestedClassCount) and upgrades ($upgradeCount). \n" +
                "nested classes:\n ${nestedClasses.joinToString("\n") { it.simpleName.toString() }}",
            nestedClassCount,
            equalTo(upgradeCount),
        )
    }

    @Test
    fun note_editor_toolbar_button_text() {
        // add two example toolbar buttons
        val buttons = HashUtil.hashSetInit<String>(2)

        var values = arrayOf("0", "<h1>", "</h1>")
        buttons.add(values.joinToString(Consts.FIELD_SEPARATOR))

        values = arrayOf("1", "<p>", "</p>")
        buttons.add(values.joinToString(Consts.FIELD_SEPARATOR))

        prefs.edit {
            putStringSet("note_editor_custom_buttons", buttons)
        }

        // now update it and check it
        PreferenceUpgrade.UpdateNoteEditorToolbarPrefs().performUpgrade(prefs)

        val set = prefs.getStringSet("note_editor_custom_buttons", HashUtil.hashSetInit<String>(0)) as Set<String?>
        val toolbarButtons = CustomToolbarButton.fromStringSet(set)

        assertEquals("Set size", 2, set.size)
        assertEquals("Toolbar buttons size", 2, toolbarButtons.size)

        assertEquals("Button text prefs", "1", toolbarButtons[0].buttonText)
        assertEquals("Button text prefs", "2", toolbarButtons[1].buttonText)
    }

    @Test
    fun day_and_night_themes() {
        // Plain and Dark
        prefs.edit {
            putString("dayTheme", "1")
            putString("nightTheme", "1")
            putBoolean("invertedColors", true)
        }
        PreferenceUpgrade.UpgradeDayAndNightThemes().performUpgrade(prefs)

        assertThat(prefs.getString("dayTheme", "0"), equalTo("2"))
        assertThat(prefs.getString("nightTheme", "0"), equalTo("4"))
        assertThat(prefs.contains("invertedColors"), equalTo(false))

        // Light and Black
        prefs.edit {
            putString("dayTheme", "0")
            putString("nightTheme", "0")
        }
        PreferenceUpgrade.UpgradeDayAndNightThemes().performUpgrade(prefs)

        assertThat(prefs.getString("dayTheme", "1"), equalTo("1"))
        assertThat(prefs.getString("nightTheme", "1"), equalTo("3"))
        assertThat(prefs.contains("invertedColors"), equalTo(false))
    }

    @Test
    fun `Fetch media pref's values are converted to 'always' if enabled and 'never' if disabled`() {
        // enabled -> always
        prefs.edit { putBoolean(RemovedPreferences.SYNC_FETCHES_MEDIA, true) }
        PreferenceUpgrade.UpgradeFetchMedia().performUpgrade(prefs)
        assertThat(prefs.getString("syncFetchMedia", null), equalTo("always"))

        // disabled -> never
        prefs.edit { putBoolean(RemovedPreferences.SYNC_FETCHES_MEDIA, false) }
        PreferenceUpgrade.UpgradeFetchMedia().performUpgrade(prefs)
        assertThat(prefs.getString("syncFetchMedia", null), equalTo("never"))
    }

    @Test
    fun `'More options in top app bar' becomes the 'More options' position`() {
        fun upgrade(oldValue: Boolean?): String? {
            prefs.edit {
                remove("moreOptionsPosition")
                if (oldValue == null) remove("moreOptionsInTopAppBar") else putBoolean("moreOptionsInTopAppBar", oldValue)
            }
            PreferenceUpgrade.UpgradeMoreOptionsInTopAppBar().performUpgrade(prefs)
            assertFalse(prefs.contains("moreOptionsInTopAppBar"))
            return prefs.getString("moreOptionsPosition", null)
        }

        assertThat(upgrade(oldValue = true), equalTo("top_app_bar"))
        assertThat(Prefs.moreOptionsPosition, equalTo(MoreOptionsPosition.TOP_APP_BAR))
        // Before the answer buttons was the only other option: leave the default
        assertThat(upgrade(oldValue = false), equalTo(null))
        assertThat(upgrade(oldValue = null), equalTo(null))
        assertThat(Prefs.moreOptionsPosition, equalTo(MoreOptionsPosition.START))
    }

    @Test
    fun `saved 'Enable gestures' value is cleared so the new default applies`() {
        prefs.edit { putBoolean(GestureProcessor.PREF_KEY, false) }

        PreferenceUpgrade.ResetGesturesEnabled().performUpgrade(prefs)

        assertFalse(prefs.contains(GestureProcessor.PREF_KEY))
        assertTrue(GestureProcessor.isEnabledIn(prefs))
    }

    @Test
    fun `Double tap timeout is converted correctly`() {
        fun testValue(
            oldValue: Int,
            expectedValue: Int,
        ) {
            prefs.edit { putInt("doubleTapTimeInterval", oldValue) }
            PreferenceUpgrade.UpgradeDoubleTapTimeout().performUpgrade(prefs)
            assertThat(prefs.getInt("doubleTapTimeout", -1), equalTo(expectedValue))
        }
        testValue(oldValue = 395, expectedValue = 400)
        testValue(oldValue = 25, expectedValue = 20)
        testValue(oldValue = 200, expectedValue = 200)
        testValue(oldValue = 0, expectedValue = 0)
        testValue(oldValue = 1350, expectedValue = 1000)
    }

    // ############################
    // ##### UpgradeAppLocale #####
    // ############################
    @Test
    fun `Language preference value is updated to use language tags`() {
        val upgradeAppLocale = PreferenceUpgrade.UpgradeAppLocale()
        for (languageTag in LanguageUtil.APP_LANGUAGES.values) {
            prefs.edit {
                putString("language", Locale.forLanguageTag(languageTag).toString())
            }
            upgradeAppLocale.performUpgrade(prefs)
            val correctLanguage = prefs.getString("language", null)
            assertThat(languageTag, equalTo(correctLanguage))
            // The following assertion broke when updating targetSdk from 33->34 / robolectric from 32->34
            // However, a manual verification on an API33 and API34 emulator worked as follows:
            // - call sites are in AnkiDroidApp to show different manuals *if* the manual is translated
            // - follow app use path: get help / using / ankidroid manual -> it should send you to English manual
            // - manual is translated in Japanese, so set app language preference to Japanese
            // - set app language back to english, verify it goes to english manual again
            // assertThat(LanguageUtil.getCurrentLocaleTag(), equalTo(languageTag))
        }
    }

    @Test
    fun `Language preference value is set to system default correctly if it hasn't been set`() {
        PreferenceUpgrade.UpgradeAppLocale().performUpgrade(prefs)

        assertNotNull(prefs.getString("language", null))
        assertThat(LanguageUtil.getCurrentLocaleTag(), equalTo(""))
    }

    @Test
    fun `Language preference value is set to system default correctly`() {
        prefs.edit { putString("language", "") }
        PreferenceUpgrade.UpgradeAppLocale().performUpgrade(prefs)

        assertThat(prefs.getString("language", null), equalTo(""))
        assertThat(LanguageUtil.getCurrentLocaleTag(), equalTo(""))
    }
}
