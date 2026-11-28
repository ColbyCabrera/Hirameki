// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 David Allison <62114487+david-allison@users.noreply.github.com>

@file:Suppress("DEPRECATION") // FilteredDeckOptions uses legacy android.preference.ListPreference

package com.ichi2.anki

import android.annotation.SuppressLint
import android.preference.ListPreference
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import anki.decks.Deck.Filtered.SearchTerm.Order
import anki.decks.DeckKt.FilteredKt.searchTerm
import anki.decks.DeckKt.filtered
import anki.decks.filteredDeckForUpdate
import com.ichi2.anki.libanki.DeckId
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class FilteredDeckOptionsOrderTest : RobolectricTest() {
    private val fsrsOnly = listOf(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING)

    @Test
    fun `retrievability orders are hidden without FSRS`() {
        col.config.set("fsrs", false)
        val activity = open(createFilteredDeck(Order.OLDEST_REVIEWED_FIRST, Order.ADDED))

        for (pref in activity.orderPrefs()) {
            val values = pref.entryValues.map { it.toString() }
            assertTrue(Order.RELATIVE_OVERDUENESS.value() in values)
            fsrsOnly.forEach { assertFalse(it.value() in values) }
        }
    }

    @Test
    fun `saved retrievability orders become random without FSRS`() {
        col.config.set("fsrs", true)
        val did = createFilteredDeck(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING)
        col.config.set("fsrs", false)

        val activity = open(did)
        activity.orderPrefs().forEach { assertEquals(Order.RANDOM.value(), it.value) }

        close(activity)
        assertEquals(listOf(Order.RANDOM, Order.RANDOM), searchOrders(did))
    }

    @Test
    fun `retrievability orders are kept with FSRS`() {
        col.config.set("fsrs", true)
        val did = createFilteredDeck(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING)

        close(open(did))
        assertEquals(fsrsOnly, searchOrders(did))
    }

    private fun Order.value() = number.toString()

    private fun FilteredDeckOptions.orderPrefs() = listOf("order", "order_2").map { findPreference(it) as ListPreference }

    private fun searchOrders(did: DeckId) =
        col.sched
            .getOrCreateFilteredDeck(did)
            .config.searchTermsList
            .map { it.order }

    private fun open(did: DeckId): FilteredDeckOptions {
        val controller =
            Robolectric
                .buildActivity(FilteredDeckOptions::class.java, FilteredDeckOptions.getIntent(targetContext, did))
                .setup()
        saveControllerForCleanup(controller)
        return controller.get()
    }

    private fun close(activity: FilteredDeckOptions) {
        activity.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        assertTrue(activity.isFinishing)
    }

    @SuppressLint("CheckResult")
    private fun createFilteredDeck(
        first: Order,
        second: Order,
    ): DeckId {
        val orders = listOf(first, second)
        orders.indices.forEach { col.setUserFlagForCards(addBasicNote("Front $it").cardIds(col), it + 1) }
        val input =
            filteredDeckForUpdate {
                name = "Filtered"
                config =
                    filtered {
                        reschedule = true
                        orders.forEachIndexed { i, termOrder ->
                            searchTerms.add(
                                searchTerm {
                                    search = "flag:${i + 1}"
                                    limit = 5
                                    order = termOrder
                                },
                            )
                        }
                    }
            }
        return col.sched.addOrUpdateFilteredDeck(input).id
    }
}
