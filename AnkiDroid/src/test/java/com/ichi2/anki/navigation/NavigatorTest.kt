// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NavigatorTest {
    private fun createNavigator(
        startRoute: NavKey = DeckPickerScreen,
        topLevelRoutes: Set<NavKey> = setOf(DeckPickerScreen),
    ): Pair<NavigationState, Navigator> {
        val state =
            NavigationState(
                startRoute = startRoute,
                topLevelRoute = mutableStateOf(startRoute),
                backStacks = topLevelRoutes.associateWith { NavBackStack(it) },
            )
        return state to Navigator(state)
    }

    @Test
    fun `navigate deduplicates within stack and distinguishes parameterized args`() {
        val (state, navigator) = createNavigator()

        navigator.navigate(HelpScreen)
        navigator.navigate(HelpScreen)
        navigator.navigate(ContributeScreen)
        navigator.navigate(HelpScreen)
        navigator.navigate(CongratsScreen(deckId = 1L))
        navigator.navigate(CongratsScreen(deckId = 2L))
        navigator.navigate(CongratsScreen(deckId = 2L))

        assertEquals(
            listOf<NavKey>(
                DeckPickerScreen,
                ContributeScreen,
                HelpScreen,
                CongratsScreen(1L),
                CongratsScreen(2L),
            ),
            state.backStacks[DeckPickerScreen]?.toList(),
        )
        assertEquals(CongratsScreen(2L), navigator.currentRoute)
    }

    @Test
    fun `navigate deduplicates non-top-level route across stacks to keep contentKeys unique`() {
        val (state, navigator) =
            createNavigator(
                topLevelRoutes = setOf(DeckPickerScreen, StatisticsDestination),
            )

        navigator.navigate(HelpScreen)
        navigator.navigate(StatisticsDestination)
        navigator.navigate(HelpScreen)

        assertEquals(listOf<NavKey>(DeckPickerScreen), state.backStacks[DeckPickerScreen]?.toList())
        assertEquals(listOf<NavKey>(StatisticsDestination, HelpScreen), state.backStacks[StatisticsDestination]?.toList())
        assertEquals(HelpScreen, navigator.currentRoute)
    }

    @Test
    fun `navigate switches top-level stacks preserving history and resets to root on reselect or resetToRoot`() {
        val (state, navigator) =
            createNavigator(
                topLevelRoutes = setOf(DeckPickerScreen, StatisticsDestination),
            )

        navigator.navigate(HelpScreen)
        navigator.navigate(StatisticsDestination)
        navigator.navigate(ContributeScreen)
        assertEquals(listOf<NavKey>(DeckPickerScreen, HelpScreen), state.backStacks[DeckPickerScreen]?.toList())
        assertEquals(listOf<NavKey>(StatisticsDestination, ContributeScreen), state.backStacks[StatisticsDestination]?.toList())

        // Switching without reset preserves child history
        navigator.navigate(DeckPickerScreen)
        assertEquals(HelpScreen, navigator.currentRoute)

        // Reselecting active top-level route pops back to its root
        navigator.navigate(DeckPickerScreen)
        assertEquals(listOf<NavKey>(DeckPickerScreen), state.backStacks[DeckPickerScreen]?.toList())

        // Explicit resetToRoot switches stack and clears child history in one step
        navigator.navigate(StatisticsDestination, resetToRoot = true)
        assertEquals(StatisticsDestination, state.topLevelRoute)
        assertEquals(listOf<NavKey>(StatisticsDestination), state.backStacks[StatisticsDestination]?.toList())
    }

    @Test
    fun `goBack pops child routes then returns from non-start top-level stack to start route`() {
        val (state, navigator) =
            createNavigator(
                topLevelRoutes = setOf(DeckPickerScreen, StatisticsDestination),
            )

        navigator.navigate(StatisticsDestination)
        navigator.navigate(HelpScreen)

        navigator.goBack()
        assertEquals(StatisticsDestination, navigator.currentRoute)

        navigator.goBack()
        assertEquals(DeckPickerScreen, state.topLevelRoute)
        assertEquals(DeckPickerScreen, navigator.currentRoute)

        // Calling goBack at start root is a safe no-op
        navigator.goBack()
        assertEquals(listOf<NavKey>(DeckPickerScreen), state.backStacks[DeckPickerScreen]?.toList())
    }

    @Test
    fun `navigate and goBack handle empty or missing stacks safely`() {
        val emptyState =
            NavigationState(
                startRoute = DeckPickerScreen,
                topLevelRoute = mutableStateOf(DeckPickerScreen),
                backStacks = mapOf(DeckPickerScreen to NavBackStack()),
            )
        val emptyNavigator = Navigator(emptyState)
        assertNull(emptyNavigator.currentRoute)
        emptyNavigator.goBack()
        assertNull(emptyNavigator.currentRoute)

        val missingStackState =
            NavigationState(
                startRoute = DeckPickerScreen,
                topLevelRoute = mutableStateOf(StatisticsDestination),
                backStacks = mapOf(DeckPickerScreen to NavBackStack(DeckPickerScreen)),
            )
        val fallbackNavigator = Navigator(missingStackState)
        fallbackNavigator.goBack()
        assertEquals(DeckPickerScreen, missingStackState.topLevelRoute)

        missingStackState.topLevelRoute = StatisticsDestination
        fallbackNavigator.navigate(HelpScreen)
        assertEquals(DeckPickerScreen, missingStackState.topLevelRoute)
        assertEquals(listOf<NavKey>(DeckPickerScreen, HelpScreen), missingStackState.backStacks[DeckPickerScreen]?.toList())
    }

    @Test
    fun `popIf pops only when current route matches`() {
        val (_, navigator) = createNavigator()

        navigator.navigate(CongratsScreen(deckId = 7L))

        assertFalse(navigator.popIf<HelpScreen>())
        assertEquals(CongratsScreen(deckId = 7L), navigator.currentRoute)

        assertTrue(navigator.popIf<CongratsScreen>())
        assertEquals(DeckPickerScreen, navigator.currentRoute)
        assertFalse(navigator.popIf<CongratsScreen>())
    }
}
