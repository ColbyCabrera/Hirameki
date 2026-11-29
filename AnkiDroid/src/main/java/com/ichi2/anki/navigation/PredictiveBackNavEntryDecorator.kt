// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import android.view.RoundedCorner
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.NavigationEvent

/**
 * Draws [PredictiveBackNavDisplay]'s gesture like the system's back animation between activities:
 * the leaving screen shrinks into a card over a smaller, dimmed card of the screen beneath, which
 * grows back to full screen when the gesture commits.
 */
@Composable
fun rememberPredictiveBackNavEntryDecorator(): NavEntryDecorator<NavKey> =
    remember {
        NavEntryDecorator { entry -> PredictiveBackContainer(entry.contentKey) { entry.Content() } }
    }

private const val HELD_SCALE = 0.85f
private const val COMMITTED_SCALE = 0.8f
private const val REVEALED_HELD_SCALE = 0.8f

// Share of the width the revealed card sits toward the start side once fully dragged. It travels
// there with the thumb, from either side.
private const val REVEALED_HELD_OFFSET = 0.24f
private const val REVEALED_TRAVEL = 0.16f
private const val REVEAL_SCRIM_ALPHA = 0.2f
private val EdgeMargin = 8.dp
private val MaxVerticalShift = 24.dp
private val FallbackCornerRadius = 28.dp
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private val PredictiveBackMotion.drag: Float
    get() = PredictiveBackEasing.transform(progress.coerceIn(0f, 1f))

private val PredictiveBackMotion.revealScrimAlpha: Float
    get() = REVEAL_SCRIM_ALPHA * (1f - commitEffects)

private val PredictiveBackMotion.awayFromEdge: Float
    get() =
        when (swipeEdge) {
            NavigationEvent.EDGE_LEFT -> 1f
            NavigationEvent.EDGE_RIGHT -> -1f
            else -> 0f
        }

@Composable
private fun PredictiveBackContainer(
    entryKey: Any,
    content: @Composable () -> Unit,
) {
    val motion = LocalPredictiveBackMotion.current ?: return content()
    val gestureBackground = MaterialTheme.colorScheme.surface
    val cornerRadiusPx = displayCornerRadiusPx()
    val density = LocalDensity.current
    val startSide = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val edgeMarginPx = with(density) { EdgeMargin.toPx() }
    val maxVerticalShiftPx = with(density) { MaxVerticalShift.toPx() }

    Box(
        modifier =
            Modifier
                .drawBehind {
                    if (entryKey in motion.revealedKeys) {
                        drawRect(gestureBackground)
                        drawRect(Color.Black, alpha = motion.revealScrimAlpha)
                    }
                }.graphicsLayer {
                    when (entryKey) {
                        in motion.poppedKeys -> alpha = 0f
                        in motion.leavingKeys ->
                            drawAsLeavingCard(motion, cornerRadiusPx, edgeMarginPx, maxVerticalShiftPx, startSide)
                        in motion.revealedKeys -> drawAsRevealedCard(motion, cornerRadiusPx, startSide)
                    }
                }.drawWithContent {
                    drawContent()
                    if (entryKey in motion.revealedKeys) drawRect(Color.Black, alpha = motion.revealScrimAlpha)
                },
        propagateMinConstraints = true,
    ) {
        content()
    }
}

private fun GraphicsLayerScope.drawAsLeavingCard(
    motion: PredictiveBackMotion,
    cornerRadiusPx: Float,
    edgeMarginPx: Float,
    maxVerticalShiftPx: Float,
    startSide: Float,
) {
    val drag = motion.drag
    val maxShiftX = (size.width * (1f - HELD_SCALE) / 2f - edgeMarginPx).coerceAtLeast(0f)
    val maxShiftY = (size.height * (1f - HELD_SCALE) / 2f - edgeMarginPx).coerceIn(0f, maxVerticalShiftPx)
    val verticalFraction = if (size.height > 0f) (motion.verticalDragPx / (size.height / 2f)).coerceIn(-1f, 1f) else 0f

    scaleX = lerp(lerp(1f, HELD_SCALE, drag), COMMITTED_SCALE, motion.commitSpatial)
    scaleY = scaleX
    // Never slides over the revealed card on the start side; a swipe toward it only shrinks the card.
    val towardEnd = if (motion.awayFromEdge == -startSide) -startSide else 0f
    translationX = towardEnd * maxShiftX * drag
    translationY = maxShiftY * verticalFraction * drag
    alpha = 1f - motion.commitEffects
    shape = RoundedCornerShape(cornerRadiusPx * maxOf(drag, motion.commitSpatial))
    clip = true
}

private fun GraphicsLayerScope.drawAsRevealedCard(
    motion: PredictiveBackMotion,
    cornerRadiusPx: Float,
    startSide: Float,
) {
    val drag = motion.drag
    val commit = motion.commitSpatial
    val offsetAtStart = REVEALED_HELD_OFFSET - motion.awayFromEdge * startSide * REVEALED_TRAVEL
    val towardStart = lerp(lerp(offsetAtStart, REVEALED_HELD_OFFSET, drag), 0f, commit)
    scaleX = lerp(lerp(1f, REVEALED_HELD_SCALE, drag), 1f, commit)
    scaleY = scaleX
    translationX = startSide * size.width * towardStart
    shape = RoundedCornerShape(cornerRadiusPx * drag * (1f - commit))
    clip = true
}

@Composable
private fun displayCornerRadiusPx(): Float {
    val view = LocalView.current
    val fallback = with(LocalDensity.current) { FallbackCornerRadius.toPx() }
    return remember(view, fallback) {
        view.rootWindowInsets
            ?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
            ?.radius
            ?.takeIf { it > 0 }
            ?.toFloat()
            ?: fallback
    }
}
