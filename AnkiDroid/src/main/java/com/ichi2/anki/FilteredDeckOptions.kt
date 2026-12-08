// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2009 Casey Link <unnamedrambler@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2012 Norbert Nagold <norbert.nagold@gmail.com>
// SPDX-FileCopyrightText: 2026 David Allison <62114487+david-allison@users.noreply.github.com>

@file:Suppress("DEPRECATION") // #3625 android.preference deprecation

package com.ichi2.anki

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.preference.CheckBoxPreference
import android.preference.EditTextPreference
import android.preference.ListPreference
import android.preference.Preference
import android.preference.PreferenceCategory
import androidx.annotation.CheckResult
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import anki.decks.Deck
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.analytics.UsageAnalytics
import com.ichi2.anki.common.annotations.NeedsTest
import com.ichi2.anki.common.utils.ext.stringIterable
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.toDisplayString
import com.ichi2.preferences.StepsPreference.Companion.convertFromJSON
import com.ichi2.preferences.StepsPreference.Companion.convertToJSON
import com.ichi2.themes.Themes
import com.ichi2.ui.AppCompatPreferenceActivity
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber

/** Available items for 'Cards selected by' */
private typealias CardSelectionOrder = Deck.Filtered.SearchTerm.Order

@NeedsTest("construction + onCreate - do this after converting to fragment-based preferences.")
class FilteredDeckOptions :
    AppCompatPreferenceActivity<FilteredDeckOptions.DeckPreferenceHack>(),
    SharedPreferences.OnSharedPreferenceChangeListener {
    private var allowCommit = true

    // TODO: not anymore used in libanki?
    private val dynExamples =
        arrayOf(
            null,
            "{'search'=\"is:new\", 'resched'=False, 'steps'=\"1\", 'order'=5}",
            "{'search'=\"added:1\", 'resched'=False, 'steps'=\"1\", 'order'=5}",
            "{'search'=\"rated:1:1\", 'order'=4}",
            "{'search'=\"prop:due<=2\", 'order'=6}",
            "{'search'=\"is:due tag:TAG\", 'order'=6}",
            "{'search'=\"is:due\", 'order'=3}",
            "{'search'=\"\", 'steps'=\"1 10 20\", 'order'=0}",
        )

    inner class DeckPreferenceHack : AppCompatPreferenceActivity<DeckPreferenceHack>.AbstractPreferenceHack() {
        var secondFilter = false

        override fun cacheValues() {
            Timber.d("cacheValues()")
            val ar = deck.getJSONArray("terms").getJSONArray(0)
            secondFilter = deck.getJSONArray("terms").length() > 1
            val ar2: JSONArray?
            values["search"] = ar.getString(0)
            values["limit"] = ar.getString(1)
            values["order"] = ar.getString(2)
            if (secondFilter) {
                ar2 = deck.getJSONArray("terms").getJSONArray(1)
                values["search_2"] = ar2.getString(0)
                values["limit_2"] = ar2.getString(1)
                values["order_2"] = ar2.getString(2)
            }
            val delays = deck.optJSONArray("delays")
            if (delays != null) {
                values["steps"] = convertFromJSON(delays)
                values["stepsOn"] = java.lang.Boolean.toString(true)
            } else {
                values["steps"] = "1 10"
                values["stepsOn"] = java.lang.Boolean.toString(false)
            }
            values["resched"] = java.lang.Boolean.toString(deck.getBoolean("resched"))
            values["previewAgainSecs"] = deck.getString("previewAgainSecs")
            values["previewHardSecs"] = deck.getString("previewHardSecs")
            values["previewGoodSecs"] = deck.getString("previewGoodSecs")
        }

        inner class Editor : AppCompatPreferenceActivity<DeckPreferenceHack>.AbstractPreferenceHack.Editor() {
            private fun Any?.toBoundedIntOrCurrent(
                current: Int,
                min: Int,
                max: Int = 99999,
            ): Int {
                val parsed =
                    when (this) {
                        is Int -> this
                        is String -> this.toIntOrNull()
                        else -> this?.toString()?.toIntOrNull()
                    } ?: return current
                return parsed.coerceIn(min, max)
            }

            override fun commit(): Boolean {
                Timber.d("commit() changes back to database")
                for ((key, value) in update.valueSet()) {
                    Timber.i("Change value for key '%s': %s", key, value)
                    val ar = deck.getJSONArray("terms")
                    if (pref.secondFilter) {
                        when (key) {
                            "search_2" -> {
                                ar.getJSONArray(1).put(0, value)
                            }

                            "limit_2" -> {
                                val secondFilter = ar.getJSONArray(1)
                                secondFilter.put(
                                    1,
                                    value.toBoundedIntOrCurrent(secondFilter.optInt(1, 20), min = 1),
                                )
                            }

                            "order_2" -> {
                                ar.getJSONArray(1).put(2, (value as String).toInt())
                            }
                        }
                    }
                    when (key) {
                        "search" -> {
                            ar.getJSONArray(0).put(0, value)
                        }

                        "limit" -> {
                            val firstFilter = ar.getJSONArray(0)
                            firstFilter.put(
                                1,
                                value.toBoundedIntOrCurrent(firstFilter.optInt(1, 20), min = 1),
                            )
                        }

                        "order" -> {
                            ar.getJSONArray(0).put(2, (value as String).toInt())
                        }

                        "resched" -> {
                            deck.put("resched", value)
                        }

                        "previewAgainSecs" -> {
                            deck.put(
                                "previewAgainSecs",
                                value.toBoundedIntOrCurrent(
                                    deck.optInt("previewAgainSecs", 1),
                                    min = 1,
                                ),
                            )
                        }

                        "previewHardSecs" -> {
                            deck.put(
                                "previewHardSecs",
                                value.toBoundedIntOrCurrent(
                                    deck.optInt("previewHardSecs", 0),
                                    min = 0,
                                ),
                            )
                        }

                        "previewGoodSecs" -> {
                            deck.put(
                                "previewGoodSecs",
                                value.toBoundedIntOrCurrent(
                                    deck.optInt("previewGoodSecs", 0),
                                    min = 0,
                                ),
                            )
                        }

                        "stepsOn" -> {
                            val on = value as Boolean
                            if (on) {
                                val steps = convertToJSON(values["steps"]!!)
                                if (steps!!.length() > 0) {
                                    deck.put("delays", steps)
                                }
                            } else {
                                deck.put("delays", JSONObject.NULL)
                            }
                        }

                        "steps" -> {
                            deck.put("delays", convertToJSON((value as String)))
                        }

                        "preset" -> {
                            val i: Int = (value as String).toInt()
                            if (i > 0) {
                                val presetValues = JSONObject(dynExamples[i]!!)
                                val arr = presetValues.names() ?: continue
                                for (name in arr.stringIterable()) {
                                    if ("steps" == name) {
                                        update.put("stepsOn", true)
                                    }
                                    if ("resched" == name) {
                                        update.put(name, presetValues.getBoolean(name))
                                        values[name] =
                                            java.lang.Boolean.toString(presetValues.getBoolean(name))
                                    } else {
                                        update.put(name, presetValues.getString(name))
                                        values[name] = presetValues.getString(name)
                                    }
                                }
                                update.put("preset", "0")
                                commit()
                            }
                        }
                    }
                }

                // save deck
                try {
                    col.decks.save(deck)
                } catch (e: RuntimeException) {
                    Timber.e(e, "RuntimeException on saving deck")
                    CrashReportService.sendExceptionReport(e, "FilteredDeckOptionsSaveDeck")
                    setResult(DeckPicker.RESULT_DB_ERROR)
                    finish()
                }

                // make sure we refresh the parent cached values
                cacheValues()
                updateSummaries()

                // and update any listeners
                for (listener in listeners) {
                    listener.onSharedPreferenceChanged(this@DeckPreferenceHack, null)
                }
                return true
            }
        }

        override fun edit(): Editor = Editor()

        init {
            cacheValues()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        Themes.setTheme(this)
        Themes.setLegacyActionBar(this)
        super.onCreate(savedInstanceState)
        UsageAnalytics.sendAnalyticsScreenView(this)
        if (!isColInitialized()) {
            return
        }
        val extras = intent.extras
        deck = if (extras != null && extras.containsKey(EXTRAS_DECK_ID)) {
            col.decks.getLegacy(extras.getLong(EXTRAS_DECK_ID))
        } else {
            null
        } ?: col.decks.current()
        registerExternalStorageListener()
        if (deck.isNormal) {
            Timber.w("Deck is not a dyn deck")
            finish()
            return
        } else {
            pref = DeckPreferenceHack()
            pref.registerOnSharedPreferenceChangeListener(this)
            extras?.getString(EXTRAS_SEARCH)?.let { search ->
                pref.edit {
                    putString(EXTRAS_SEARCH, search)
                }
            }
            addPreferences(col)
            buildLists()
            updateSummaries()
        }

        // Set the activity title to include the name of the deck
        var title = resources.getString(R.string.deckpreferences_title)
        if (title.contains("XXX")) {
            title =
                try {
                    title.replace("XXX", deck.getString("name"))
                } catch (e: JSONException) {
                    Timber.w(e)
                    title.replace("XXX", "???")
                }
        }
        this.title = title

        // Add a home button to the actionbar
        supportActionBar?.setHomeButtonEnabled(true)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    @Suppress("deprecation") // Tracked as #5019 on GitHub: addPreferencesFromResource
    private fun addPreferences(col: Collection) {
        addPreferencesFromResource(R.xml.cram_deck_options)
        if (col.schedVer() != 1) {
            Timber.d("sched v2: removing filtered deck custom study steps")
            // getPreferenceScreen.removePreference didn't return true, so remove from the category
            setupSecondFilterListener()
            setupPreviewDelaysListener()
            val category = findPreference("studyOptions") as PreferenceCategory
            removePreference(category, "stepsOn")
            removePreference(category, "steps")
        }
    }

    @Suppress("deprecation") // Tracked as #5019 on GitHub: findPreference
    private fun removePreference(category: PreferenceCategory?, key: String) {
        val preference = findPreference(key)
        if (category == null || preference == null) {
            Timber.w("Failed to remove preference '%s'", key)
            return
        }
        val result = category.removePreference(preference)
        if (!result) {
            Timber.w("Failed to remove preference '%s'", key)
        }
    }

    override fun closeWithResult() {
        if (prefChanged) {
            // Rebuild the filtered deck if a setting has changed
            try {
                col.sched.rebuildFilteredDeck(deck.getLong("id"))
            } catch (e: JSONException) {
                Timber.e(e)
            }
        }
        finish()
    }

    @Suppress("deprecation") // conversion to fragments tracked in GitHub as #5019
    override fun updateSummaries() {
        allowCommit = false
        // for all text preferences, set summary as current database value
        val keys: Set<String> = pref.values.keys
        for (key in keys) {
            val pref = findPreference(key)
            val value: String? =
                if (pref == null) {
                    continue
                } else if (pref is CheckBoxPreference) {
                    continue
                } else if (pref is ListPreference) {
                    val entry = pref.entry
                    entry?.toString() ?: ""
                } else {
                    this.pref.getString(key, "")
                }
            // update value for EditTexts
            if (pref is EditTextPreference) {
                pref.text = value
            }
            // update summary
            if (!this.pref.summaries.containsKey(key)) {
                val s = pref.summary
                this.pref.summaries[key] = if (s != null) pref.summary.toString() else null
            }
            val summ = this.pref.summaries[key]
            if (summ != null && summ.contains("XXX")) {
                pref.summary = summ.replace("XXX", value!!)
            } else {
                pref.summary = value
            }
        }
        allowCommit = true
    }

    @Suppress("deprecation") // Tracked as #5019 on GitHub
    private fun buildLists() {
        val fsrsEnabled = col.config.get<Boolean>("fsrs") ?: false
        val selectionOrderValues = availableSelectionOrders(fsrsEnabled)

        val displayStrings = selectionOrderValues.map { it.toDisplayString(TR) }.toTypedArray()
        val values = selectionOrderValues.map { it.number.toString() }.toTypedArray()

        val orderPref = findPreference("order") as ListPreference
        val order2Pref = findPreference("order_2") as ListPreference

        orderPref.entries = displayStrings
        orderPref.entryValues = values
        order2Pref.entries = displayStrings
        order2Pref.entryValues = values

        orderPref.value =
            resolveSelectionOrder(
                pref.getString("order", CardSelectionOrder.OLDEST_REVIEWED_FIRST.number.toString()),
                selectionOrderValues,
            ).number.toString()

        if (pref.secondFilter) {
            order2Pref.value =
                resolveSelectionOrder(
                    pref.getString("order_2", CardSelectionOrder.ADDED.number.toString()),
                    selectionOrderValues,
                ).number.toString()
        }
    }

    @Suppress("deprecation")
    private fun setupSecondFilterListener() {
        val secondFilterSign = findPreference("filterSecond") as CheckBoxPreference
        val secondFilter = findPreference("secondFilter") as PreferenceCategory
        if (pref.secondFilter) {
            secondFilter.isEnabled = true
            secondFilterSign.isChecked = true
        }
        secondFilterSign.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, newValue: Any? ->
                if (newValue !is Boolean) {
                    return@OnPreferenceChangeListener true
                }
                if (!newValue) {
                    deck.getJSONArray("terms").remove(1)
                    secondFilter.isEnabled = false
                } else {
                    secondFilter.isEnabled = true
                    /**Link to the defaults used in AnkiDesktop
                     * <https://github.com/ankitects/anki/blob/1b15069b248a8f86f9bd4b3c66a9bfeab8dfb2b8/qt/aqt/filtered_deck.py#L148-L149>
                     */
                    val narr = JSONArray(listOf("", 20, 5))
                    deck.getJSONArray("terms").put(1, narr)
                    val newOrderPrefSecond = findPreference("order_2") as ListPreference
                    newOrderPrefSecond.value = CardSelectionOrder.ADDED.number.toString()
                }
                true
            }
    }

    @Suppress("deprecation")
    private fun setupPreviewDelaysListener() {
        val reschedPref =
            findPreference(getString(R.string.filtered_deck_resched_key)) as CheckBoxPreference
        val delaysPrefCategory =
            findPreference(getString(R.string.filtered_deck_previewDelays_key)) as PreferenceCategory
        delaysPrefCategory.isEnabled = !reschedPref.isChecked
        reschedPref.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _: Preference?, newValue: Any? ->
                if (newValue !is Boolean) {
                    return@OnPreferenceChangeListener true
                }
                delaysPrefCategory.isEnabled = !newValue
                true
            }
    }

    companion object {
        private const val EXTRAS_DECK_ID = "did"
        private const val EXTRAS_SEARCH = "search"

        private val FSRS_ONLY_ORDERS =
            setOf(
                CardSelectionOrder.RETRIEVABILITY_ASCENDING,
                CardSelectionOrder.RETRIEVABILITY_DESCENDING,
            )

        @VisibleForTesting
        internal fun availableSelectionOrders(fsrsEnabled: Boolean): List<Deck.Filtered.SearchTerm.Order> =
            CardSelectionOrder.entries.filter { order ->
                order != CardSelectionOrder.UNRECOGNIZED && (fsrsEnabled || order !in FSRS_ONLY_ORDERS)
            }

        @VisibleForTesting
        internal fun resolveSelectionOrder(
            savedOrder: String?,
            availableOrders: List<Deck.Filtered.SearchTerm.Order>,
        ): Deck.Filtered.SearchTerm.Order {
            val parsedOrder = savedOrder?.toIntOrNull()?.let { CardSelectionOrder.forNumber(it) }
            return parsedOrder?.takeIf { it in availableOrders } ?: CardSelectionOrder.RANDOM
        }

        @CheckResult
        fun getIntent(
            context: Context,
            deckId: DeckId?,
            searchTerms: String? = null,
        ) = Intent(context, FilteredDeckOptions::class.java).apply {
            deckId?.let { putExtra(EXTRAS_DECK_ID, it) }
            searchTerms?.let { putExtra(EXTRAS_SEARCH, it) }
        }
    }
}
