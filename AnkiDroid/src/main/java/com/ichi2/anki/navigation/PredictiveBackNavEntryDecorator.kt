// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import android.view.RoundedCorner
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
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
import androidx.compose.ui.graphics.Shape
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
import kotlin.math.abs
import kotlin.math.sign

/**
 * Draws [PredictiveBackNavDisplay]'s gesture. In [PredictiveBackStyle.Window] it matches the system's
 * back animation between activities: the leaving screen shrinks into a card over a smaller, dimmed
 * card of the screen beneath, which grows back to full screen when the gesture commits. In
 * [PredictiveBackStyle.Pane] only the leaving screen shrinks, over the dimmed screen beneath.
 */
@Composable
fun rememberPredictiveBackNavEntryDecorator(): NavEntryDecorator<NavKey> =
    remember {
        NavEntryDecorator { entry -> PredictiveBackContainer(entry.contentKey) { entry.Content() } }
    }

private const val HELD_SCALE = 0.85f
private const val COMMITTED_SCALE = 0.8f
private const val PANE_HELD_SCALE = 0.9f
private const val PANE_COMMITTED_SCALE = 0.85f
private const val REVEALED_START_SCALE = 0.9f
private const val REVEALED_HELD_SCALE = 0.8f

/** Share of the width the revealed card sits toward the start side, whichever edge is swiped. */
private const val REVEALED_OFFSET = 0.24f
private const val REVEAL_SCRIM_ALPHA = 0.2f
private val EdgeMargin = 8.dp
private val CardCornerRadius = 28.dp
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
    val style = LocalPredictiveBackStyle.current
    val gestureBackground = MaterialTheme.colorScheme.surface
    val displayCornerRadiusPx = displayCornerRadiusPx()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val geometry =
        remember(style, displayCornerRadiusPx, density, layoutDirection) {
            CardGeometry(
                style = style,
                displayShape = RoundedCornerShape(displayCornerRadiusPx),
                cardCornerRadiusPx = with(density) { CardCornerRadius.toPx() },
                edgeMarginPx = with(density) { EdgeMargin.toPx() },
                startSide = if (layoutDirection == LayoutDirection.Ltr) -1f else 1f,
            )
        }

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
                        in motion.leavingKeys -> drawAsLeavingCard(motion, geometry)
                        in motion.revealedKeys -> if (style == PredictiveBackStyle.Window) drawAsRevealedCard(motion, geometry)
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

private class CardGeometry(
    val style: PredictiveBackStyle,
    val displayShape: Shape,
    val cardCornerRadiusPx: Float,
    val edgeMarginPx: Float,
    val startSide: Float,
) {
    val heldScale = if (style == PredictiveBackStyle.Window) HELD_SCALE else PANE_HELD_SCALE
    val committedScale = if (style == PredictiveBackStyle.Window) COMMITTED_SCALE else PANE_COMMITTED_SCALE
}

private fun PredictiveBackMotion.leavingScale(geometry: CardGeometry): Float =
    lerp(lerp(1f, geometry.heldScale, drag), geometry.committedScale, commitSpatial)

private fun GraphicsLayerScope.drawAsLeavingCard(
    motion: PredictiveBackMotion,
    geometry: CardGeometry,
) {
    val scale = motion.leavingScale(geometry)
    val maxShiftX = (size.width * (1f - geometry.heldScale) / 2f - geometry.edgeMarginPx).coerceAtLeast(0f)
    val shiftDirection =
        when (geometry.style) {
            // Never slides over the revealed card on the start side; a swipe toward it only shrinks the card.
            PredictiveBackStyle.Window -> if (motion.awayFromEdge == -geometry.startSide) -geometry.startSide else 0f
            PredictiveBackStyle.Pane -> motion.awayFromEdge
        }

    scaleX = scale
    scaleY = scale
    translationX = shiftDirection * maxShiftX * motion.drag
    translationY = verticalFollow(motion, geometry)
    alpha = 1f - motion.commitEffects
    shape =
        when (geometry.style) {
            PredictiveBackStyle.Window -> geometry.displayShape
            // Squares off at full size, where the pane's inner corners meet the rail.
            PredictiveBackStyle.Pane ->
                RoundedCornerShape(geometry.cardCornerRadiusPx * ((1f - scale) / (1f - geometry.heldScale)).coerceAtMost(1f))
        }
    clip = true
}

private fun GraphicsLayerScope.drawAsRevealedCard(
    motion: PredictiveBackMotion,
    geometry: CardGeometry,
) {
    val uncommitted = 1f - motion.commitSpatial
    scaleX = lerp(lerp(REVEALED_START_SCALE, REVEALED_HELD_SCALE, motion.drag), 1f, motion.commitSpatial)
    scaleY = scaleX
    translationX = geometry.startSide * size.width * REVEALED_OFFSET * uncommitted
    translationY = verticalFollow(motion, geometry) * uncommitted
    shape = geometry.displayShape
    clip = true
}

/** Follows the thumb vertically, easing out as the leaving card nears the top or bottom edge. */
private fun GraphicsLayerScope.verticalFollow(
    motion: PredictiveBackMotion,
    geometry: CardGeometry,
): Float {
    if (size.height <= 0f) return 0f
    val room = (size.height * (1f - motion.leavingScale(geometry)) / 2f - geometry.edgeMarginPx).coerceAtLeast(0f)
    val reach = (abs(motion.verticalDragPx) / (size.height / 2f)).coerceAtMost(1f)
    return sign(motion.verticalDragPx) * room * LinearOutSlowInEasing.transform(reach)
}

@Composable
private fun displayCornerRadiusPx(): Float {
    val view = LocalView.current
    val fallback = with(LocalDensity.current) { CardCornerRadius.toPx() }
    return remember(view, fallback) {
        view.rootWindowInsets
            ?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
            ?.radius
            ?.takeIf { it > 0 }
            ?.toFloat()
            ?: fallback
    }
}
