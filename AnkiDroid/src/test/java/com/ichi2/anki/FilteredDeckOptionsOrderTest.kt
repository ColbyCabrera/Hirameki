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
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.toDisplayString
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class FilteredDeckOptionsOrderTest : RobolectricTest() {
    @Test
    fun `availableSelectionOrders excludes retrievability orders when FSRS is disabled`() {
        val orders = FilteredDeckOptions.availableSelectionOrders(fsrsEnabled = false)

        assertFalse(Order.UNRECOGNIZED in orders)
        assertFalse(Order.RETRIEVABILITY_ASCENDING in orders)
        assertFalse(Order.RETRIEVABILITY_DESCENDING in orders)
        assertTrue(Order.RANDOM in orders)
        assertTrue(Order.RELATIVE_OVERDUENESS in orders)
        assertEquals(
            Order.entries.size - 3,
            orders.size,
        )
    }

    @Test
    fun `availableSelectionOrders includes retrievability orders when FSRS is enabled`() {
        val orders = FilteredDeckOptions.availableSelectionOrders(fsrsEnabled = true)

        assertFalse(Order.UNRECOGNIZED in orders)
        assertTrue(Order.RETRIEVABILITY_ASCENDING in orders)
        assertTrue(Order.RETRIEVABILITY_DESCENDING in orders)
        assertTrue(Order.RELATIVE_OVERDUENESS in orders)
        assertEquals(
            Order.entries.size - 1,
            orders.size,
        )
    }

    @Test
    fun `resolveSelectionOrder falls back to random for invalid or hidden orders`() {
        val withoutFsrs = FilteredDeckOptions.availableSelectionOrders(fsrsEnabled = false)
        val withFsrs = FilteredDeckOptions.availableSelectionOrders(fsrsEnabled = true)

        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder(Order.RETRIEVABILITY_ASCENDING.number.toString(), withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder(Order.RETRIEVABILITY_DESCENDING.number.toString(), withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder(null, withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder("", withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder("not-a-number", withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder("-1", withoutFsrs),
        )
        assertEquals(
            Order.RANDOM,
            FilteredDeckOptions.resolveSelectionOrder("999", withoutFsrs),
        )
        assertEquals(
            Order.RELATIVE_OVERDUENESS,
            FilteredDeckOptions.resolveSelectionOrder(Order.RELATIVE_OVERDUENESS.number.toString(), withoutFsrs),
        )
        assertEquals(
            Order.RETRIEVABILITY_ASCENDING,
            FilteredDeckOptions.resolveSelectionOrder(Order.RETRIEVABILITY_ASCENDING.number.toString(), withFsrs),
        )
        assertEquals(
            Order.RETRIEVABILITY_DESCENDING,
            FilteredDeckOptions.resolveSelectionOrder(Order.RETRIEVABILITY_DESCENDING.number.toString(), withFsrs),
        )
    }

    @Test
    fun `retrievability orders are hidden without FSRS`() {
        col.config.set("fsrs", false)
        val did = createTestFilteredDeck()
        val activity = startFilteredDeckOptions(did)

        val orderPref = activity.findPreference("order") as ListPreference
        val order2Pref = activity.findPreference("order_2") as ListPreference

        val ascLabel = Order.RETRIEVABILITY_ASCENDING.toDisplayString(TR)
        val descLabel = Order.RETRIEVABILITY_DESCENDING.toDisplayString(TR)
        val ascValue = Order.RETRIEVABILITY_ASCENDING.number.toString()
        val descValue = Order.RETRIEVABILITY_DESCENDING.number.toString()

        for (pref in listOf(orderPref, order2Pref)) {
            val entries = pref.entries.map { it.toString() }
            val entryValues = pref.entryValues.map { it.toString() }
            assertFalse(ascLabel in entries)
            assertFalse(descLabel in entries)
            assertFalse(ascValue in entryValues)
            assertFalse(descValue in entryValues)
        }
    }

    @Test
    fun `saved retrievability orders fall back to random without FSRS`() {
        col.config.set("fsrs", true)
        val did = createTestFilteredDeck(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING)
        col.config.set("fsrs", false)

        val activity = startFilteredDeckOptions(did)
        val orderPref = activity.findPreference("order") as ListPreference
        val order2Pref = activity.findPreference("order_2") as ListPreference
        val randomLabel = Order.RANDOM.toDisplayString(TR)
        val randomValue = Order.RANDOM.number.toString()

        assertEquals(randomValue, orderPref.value)
        assertEquals(randomLabel, orderPref.entry.toString())
        assertEquals(randomLabel, orderPref.summary.toString())

        assertEquals(randomValue, order2Pref.value)
        assertEquals(randomLabel, order2Pref.entry.toString())
        assertEquals(randomLabel, order2Pref.summary.toString())

        closeFilteredDeckOptions(activity)

        val terms =
            col.sched
                .getOrCreateFilteredDeck(did)
                .config
                .searchTermsList
        assertEquals(listOf(Order.RANDOM, Order.RANDOM), terms.map { it.order })
    }

    @Test
    fun `retrievability orders survive editing with FSRS enabled`() {
        col.config.set("fsrs", true)
        val did = createTestFilteredDeck(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING)

        val activity = startFilteredDeckOptions(did)
        val orderPref = activity.findPreference("order") as ListPreference
        val order2Pref = activity.findPreference("order_2") as ListPreference

        assertEquals(Order.RETRIEVABILITY_ASCENDING.number.toString(), orderPref.value)
        assertEquals(Order.RETRIEVABILITY_ASCENDING.toDisplayString(TR), orderPref.entry.toString())
        assertEquals(Order.RETRIEVABILITY_DESCENDING.number.toString(), order2Pref.value)
        assertEquals(Order.RETRIEVABILITY_DESCENDING.toDisplayString(TR), order2Pref.entry.toString())

        closeFilteredDeckOptions(activity)

        val terms =
            col.sched
                .getOrCreateFilteredDeck(did)
                .config
                .searchTermsList
        assertEquals(
            listOf(Order.RETRIEVABILITY_ASCENDING, Order.RETRIEVABILITY_DESCENDING),
            terms.map { it.order },
        )
    }

    @Test
    fun `relative overdueness keeps its enum value when FSRS orders are hidden`() {
        col.config.set("fsrs", false)
        val did = createTestFilteredDeck()
        val relativeOverduenessValue = Order.RELATIVE_OVERDUENESS.number.toString()

        val activity = startFilteredDeckOptions(did)
        val orderPref = activity.findPreference("order") as ListPreference
        val order2Pref = activity.findPreference("order_2") as ListPreference

        assertTrue(relativeOverduenessValue in orderPref.entryValues.map { it.toString() })
        assertTrue(relativeOverduenessValue in order2Pref.entryValues.map { it.toString() })

        orderPref.value = relativeOverduenessValue
        order2Pref.value = relativeOverduenessValue
        closeFilteredDeckOptions(activity)

        val terms =
            col.sched
                .getOrCreateFilteredDeck(did)
                .config
                .searchTermsList
        assertEquals(
            listOf(Order.RELATIVE_OVERDUENESS, Order.RELATIVE_OVERDUENESS),
            terms.map { it.order },
        )

        val reopened = startFilteredDeckOptions(did)
        val reopenedOrderPref = reopened.findPreference("order") as ListPreference
        val reopenedOrder2Pref = reopened.findPreference("order_2") as ListPreference
        assertEquals(relativeOverduenessValue, reopenedOrderPref.value)
        assertEquals(Order.RELATIVE_OVERDUENESS.toDisplayString(TR), reopenedOrderPref.entry.toString())
        assertEquals(relativeOverduenessValue, reopenedOrder2Pref.value)
        assertEquals(Order.RELATIVE_OVERDUENESS.toDisplayString(TR), reopenedOrder2Pref.entry.toString())
    }

    private fun closeFilteredDeckOptions(activity: FilteredDeckOptions) {
        activity.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        assertTrue(activity.isFinishing)
    }

    private fun startFilteredDeckOptions(did: DeckId): FilteredDeckOptions {
        val intent = FilteredDeckOptions.getIntent(targetContext, did)
        val controller =
            Robolectric
                .buildActivity(FilteredDeckOptions::class.java, intent)
                .create()
                .start()
                .resume()
                .visible()
        saveControllerForCleanup(controller)
        return controller.get()
    }

    @SuppressLint("CheckResult")
    private fun createTestFilteredDeck(
        firstOrder: Order = Order.OLDEST_REVIEWED_FIRST,
        secondOrder: Order = Order.ADDED,
    ): DeckId {
        val redNote = addBasicNote("Front 1", "Back 1")
        val orangeNote = addBasicNote("Front 2", "Back 2")
        col.setUserFlagForCards(redNote.cardIds(col), Flag.RED.code)
        col.setUserFlagForCards(orangeNote.cardIds(col), Flag.ORANGE.code)
        val input =
            filteredDeckForUpdate {
                id = 0
                name = "Filtered Test Deck"
                config =
                    filtered {
                        reschedule = true
                        searchTerms.add(
                            searchTerm {
                                search = "flag:1"
                                limit = 5
                                order = firstOrder
                            },
                        )
                        searchTerms.add(
                            searchTerm {
                                search = "flag:2"
                                limit = 5
                                order = secondOrder
                            },
                        )
                    }
            }
        return col.sched.addOrUpdateFilteredDeck(input).id
    }
}
