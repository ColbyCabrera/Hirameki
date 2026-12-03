// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialTheme.motionScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import anki.scheduler.CardAnswer
import com.ichi2.anki.reviewer.AnswerButtonsAppearance
import com.ichi2.anki.settings.enums.AnswerButtonsLayout
import com.ichi2.anki.settings.enums.MoreOptionsPosition
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme

/*
 * The study screen's answer bar: a floating toolbar drawn over the card, or a full-bleed docked
 * bar (1×4 row or 2×2 grid) in the Scaffold's bottomBar slot.
 */

private object AnswerBarConstants {
    val FloatingColumnSpacing = 12.dp
    val FloatingTextFieldHorizontalPadding = 24.dp
    val FloatingTextFieldMaxWidth = 480.dp
    val DockedContentHorizontalPadding = 16.dp

    /** FilledIconButton adds 4dp around its 40dp container inside its 48dp touch target, so 12dp aligns the container at 16dp. */
    val DockedIconEdgePadding = 12.dp
    val DockedContentVerticalPadding = 8.dp
    val DockedControlsSpacing = 4.dp
    val DockedColumnSpacing = 10.dp

    /** Caps the docked controls on tablets and landscape phones so buttons don't stretch edge to edge. */
    val DockedRowMaxWidth = 600.dp
    val DockedGridMaxWidth = 520.dp

    /** Matches Material 3's compact window height threshold: below this (phone landscape, short split-screen) 2×2 collapses to 1×4. */
    val GridMinWindowHeight = 480.dp
}

/** What the answer bar shows. Built from the reviewer's state by the screen. */
@Immutable
data class AnswerBarState(
    val isAnswerShown: Boolean,
    val nextTimes: List<String>,
    /** `null` if the card has no type-in field. */
    val typeIn: TypeInAnswerState? = null,
)

@Immutable
data class TypeInAnswerState(
    val typedAnswer: String,
    val isNumber: Boolean,
)

/**
 * The study screen's answer bar, rendered according to [AnswerButtonsAppearance.layout].
 *
 * - [AnswerButtonsLayout.FLOATING]: floats over the card; the caller positions it and keeps card
 *   content clear of it.
 * - [AnswerButtonsLayout.DOCKED] / [AnswerButtonsLayout.DOCKED_GRID]: sits in the Scaffold's
 *   `bottomBar` slot and handles navigation bar, display cutout, and keyboard insets itself.
 */
@Composable
fun AnswerBar(
    state: AnswerBarState,
    appearance: AnswerButtonsAppearance,
    onShowAnswer: () -> Unit,
    onRateCard: (CardAnswer.Rating) -> Unit,
    onTypedAnswerChanged: (String) -> Unit,
    onMoreOptionsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (appearance.isDocked) {
        DockedAnswerBar(
            state = state,
            appearance = appearance,
            onShowAnswer = onShowAnswer,
            onRateCard = onRateCard,
            onTypedAnswerChanged = onTypedAnswerChanged,
            onMoreOptionsClick = onMoreOptionsClick,
            modifier = modifier,
        )
    } else {
        FloatingAnswerBar(
            state = state,
            appearance = appearance,
            onShowAnswer = onShowAnswer,
            onRateCard = onRateCard,
            onTypedAnswerChanged = onTypedAnswerChanged,
            onMoreOptionsClick = onMoreOptionsClick,
            modifier = modifier,
        )
    }
}

@Composable
private fun FloatingAnswerBar(
    state: AnswerBarState,
    appearance: AnswerButtonsAppearance,
    onShowAnswer: () -> Unit,
    onRateCard: (CardAnswer.Rating) -> Unit,
    onTypedAnswerChanged: (String) -> Unit,
    onMoreOptionsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AnswerBarConstants.FloatingColumnSpacing),
    ) {
        state.typeIn?.let { typeIn ->
            TypeInAnswerField(
                typedAnswer = typeIn.typedAnswer,
                isNumber = typeIn.isNumber,
                onTypedAnswerChanged = onTypedAnswerChanged,
                isAnswerShown = state.isAnswerShown,
                onShowAnswer = onShowAnswer,
                modifier =
                    Modifier
                        .padding(horizontal = AnswerBarConstants.FloatingTextFieldHorizontalPadding)
                        .widthIn(max = AnswerBarConstants.FloatingTextFieldMaxWidth)
                        .fillMaxWidth(),
            )
        }
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (appearance.moreOptionsPosition == MoreOptionsPosition.START) {
                    MoreOptionsButton(onMoreOptionsClick)
                }
                Box(
                    modifier = Modifier.animateContentSize(motionScheme.fastSpatialSpec()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!state.isAnswerShown) {
                        FloatingShowAnswerButton(
                            widened = appearance.moreOptionsInTopAppBar,
                            onShowAnswer = onShowAnswer,
                        )
                    } else {
                        FloatingRatingButtons(
                            nextTimes = state.nextTimes,
                            showBadges = appearance.showBadges,
                            badgesInside = appearance.moreOptionsInTopAppBar,
                            colorize = appearance.colorize,
                            onRateCard = onRateCard,
                        )
                    }
                }
                if (appearance.moreOptionsPosition == MoreOptionsPosition.END) {
                    MoreOptionsButton(onMoreOptionsClick)
                }
            }
        }
    }
}

/**
 * Full-bleed docked bottom bar matching the reviewer's `surfaceContainer` frame. On wide screens
 * the controls stay centered within a readable max width; in compact-height windows (such as phone
 * landscape) the 2×2 grid automatically collapses to a single 1×4 row so the card keeps room.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DockedAnswerBar(
    state: AnswerBarState,
    appearance: AnswerButtonsAppearance,
    onShowAnswer: () -> Unit,
    onRateCard: (CardAnswer.Rating) -> Unit,
    onTypedAnswerChanged: (String) -> Unit,
    onMoreOptionsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val useGrid = appearance.isDockedGrid && windowHeight >= AnswerBarConstants.GridMinWindowHeight
    val maxWidth = if (useGrid) AnswerBarConstants.DockedGridMaxWidth else AnswerBarConstants.DockedRowMaxWidth
    val effectsSpec = motionScheme.fastEffectsSpec<Float>()
    // Hide the answer buttons while typing into a type-in field with the soft keyboard open so the
    // card stays visible (especially in landscape and 2×2 mode).
    val hideControlsForIme = WindowInsets.isImeVisible && state.typeIn != null && !state.isAnswerShown
    // Union avoids double bottom padding when the IME is visible above the navigation bar
    val bottomBarInsets = BottomAppBarDefaults.windowInsets
    val cutoutInsets = WindowInsets.displayCutout
    val imeInsets = WindowInsets.ime
    val barInsets =
        remember(bottomBarInsets, cutoutInsets, imeInsets) {
            bottomBarInsets
                .union(cutoutInsets.only(WindowInsetsSides.Horizontal))
                .union(imeInsets)
        }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(barInsets)
                    .padding(vertical = AnswerBarConstants.DockedContentVerticalPadding),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AnswerBarConstants.DockedColumnSpacing),
            ) {
                state.typeIn?.let { typeIn ->
                    TypeInAnswerField(
                        typedAnswer = typeIn.typedAnswer,
                        isNumber = typeIn.isNumber,
                        onTypedAnswerChanged = onTypedAnswerChanged,
                        isAnswerShown = state.isAnswerShown,
                        onShowAnswer = onShowAnswer,
                        showSubmitButton = hideControlsForIme,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = AnswerBarConstants.DockedContentHorizontalPadding),
                    )
                }
                if (!hideControlsForIme) {
                    val startPadding =
                        if (appearance.moreOptionsPosition == MoreOptionsPosition.START) {
                            AnswerBarConstants.DockedIconEdgePadding
                        } else {
                            AnswerBarConstants.DockedContentHorizontalPadding
                        }
                    val endPadding =
                        if (appearance.moreOptionsPosition == MoreOptionsPosition.END) {
                            AnswerBarConstants.DockedIconEdgePadding
                        } else {
                            AnswerBarConstants.DockedContentHorizontalPadding
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(start = startPadding, end = endPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AnswerBarConstants.DockedControlsSpacing),
                    ) {
                        if (appearance.moreOptionsPosition == MoreOptionsPosition.START) {
                            MoreOptionsButton(onMoreOptionsClick, tonalContainer = true)
                        }
                        AnimatedContent(
                            targetState = state.isAnswerShown,
                            modifier = Modifier.weight(1f),
                            transitionSpec = {
                                fadeIn(effectsSpec) togetherWith fadeOut(effectsSpec)
                            },
                            contentAlignment = Alignment.Center,
                            label = "DockedAnswerControls",
                        ) { isAnswerShown ->
                            if (!isAnswerShown) {
                                DockedShowAnswerButton(
                                    isGrid = useGrid,
                                    showLabels = appearance.showBadges,
                                    onShowAnswer = onShowAnswer,
                                )
                            } else {
                                DockedRatingButtons(
                                    nextTimes = state.nextTimes,
                                    showLabels = appearance.showBadges,
                                    colorize = appearance.colorize,
                                    isGrid = useGrid,
                                    onRateCard = onRateCard,
                                )
                            }
                        }
                        if (appearance.moreOptionsPosition == MoreOptionsPosition.END) {
                            MoreOptionsButton(onMoreOptionsClick, tonalContainer = true)
                        }
                    }
                }
            }
        }
    }
}

// ****************************************** Previews ****************************************** //

private val previewNextTimes = listOf("1m", "2d", "4d", "7d")

@Composable
private fun AnswerBarPreview(
    state: AnswerBarState,
    appearance: AnswerButtonsAppearance = AnswerButtonsAppearance(),
) {
    AnkiDroidTheme {
        AnswerBar(
            state = state,
            appearance = appearance,
            onShowAnswer = {},
            onRateCard = {},
            onTypedAnswerChanged = {},
            onMoreOptionsClick = {},
        )
    }
}

@Preview(name = "Floating: Show Answer", showBackground = true)
@Composable
private fun FloatingShowAnswerPreview() = AnswerBarPreview(AnswerBarState(isAnswerShown = false, nextTimes = emptyList()))

@Preview(name = "Floating: Rating Buttons", showBackground = true)
@Composable
private fun FloatingRatingPreview() = AnswerBarPreview(AnswerBarState(isAnswerShown = true, nextTimes = previewNextTimes))

@Preview(name = "Docked: Show Answer", showBackground = true)
@Composable
private fun DockedShowAnswerPreview() =
    AnswerBarPreview(
        AnswerBarState(isAnswerShown = false, nextTimes = emptyList()),
        AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED),
    )

@Preview(name = "Docked: Rating Buttons", showBackground = true)
@Composable
private fun DockedRatingPreview() =
    AnswerBarPreview(
        AnswerBarState(isAnswerShown = true, nextTimes = previewNextTimes),
        AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED, moreOptionsPosition = MoreOptionsPosition.END, colorize = true),
    )

@Preview(name = "Docked 2x2: Show Answer", showBackground = true, widthDp = 411, heightDp = 914)
@Composable
private fun DockedGridShowAnswerPreview() =
    AnswerBarPreview(
        AnswerBarState(isAnswerShown = false, nextTimes = emptyList()),
        AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED_GRID),
    )

@Preview(name = "Docked 2x2: Rating Buttons", showBackground = true, widthDp = 411, heightDp = 914)
@Composable
private fun DockedGridRatingPreview() =
    AnswerBarPreview(
        AnswerBarState(isAnswerShown = true, nextTimes = previewNextTimes),
        AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED_GRID, colorize = true),
    )

@Preview(name = "Docked: Tablet Width", showBackground = true, widthDp = 1000, heightDp = 800)
@Composable
private fun DockedTabletPreview() =
    AnswerBarPreview(
        AnswerBarState(isAnswerShown = true, nextTimes = previewNextTimes),
        AnswerButtonsAppearance(layout = AnswerButtonsLayout.DOCKED, colorize = true),
    )
