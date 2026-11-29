// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import android.view.RoundedCorner
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.NavigationEvent

/**
 * Draws a predictive back gesture matching Android's system cross-activity animation: while held,
 * the leaving screen shrinks away from the swiped edge with corners matching the display while
 * dimming the screen beneath; on commit, it scales down gently in place and fades out cleanly;
 * on cancel, it springs back to full-screen rest.
 *
 * Only takes effect inside [PredictiveBackNavDisplay], which supplies the gesture's motion.
 */
@Composable
fun rememberPredictiveBackNavEntryDecorator(): NavEntryDecorator<NavKey> =
    remember {
        NavEntryDecorator { entry -> PredictiveBackContainer(entry.contentKey) { entry.Content() } }
    }

internal const val MIN_DRAG_SCALE = 0.9f
internal const val COMMIT_TARGET_SCALE = 0.84f

// Dims the screen being revealed so the leaving screen's rounded edges stand out on dark themes.
private const val REVEAL_SCRIM_ALPHA = 0.38f
private val EdgeMargin = 8.dp
private val MaxVerticalShift = 24.dp
private val FallbackCornerRadius = 28.dp

/** Material's predictive back easing, applied to the raw gesture progress. */
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

internal data class LeavingCardTransform(
    val scale: Float,
    val translationX: Float,
    val translationY: Float,
    val alpha: Float,
    val cornerRadiusPx: Float,
)

internal fun computeLeavingCardTransform(
    size: Size,
    swipeEdge: Int,
    progress: Float,
    verticalDeltaPx: Float,
    commitSpatial: Float,
    commitEffects: Float,
    cornerRadiusPx: Float,
    edgeMarginPx: Float,
    maxVerticalShiftPx: Float,
): LeavingCardTransform {
    val drag = PredictiveBackEasing.transform(progress.coerceIn(0f, 1f))
    val spatial = commitSpatial.coerceIn(0f, 1f)
    val effects = commitEffects.coerceIn(0f, 1f)

    // A 3-button back preview has no edge, so the screen shrinks in place.
    val direction =
        when (swipeEdge) {
            NavigationEvent.EDGE_LEFT -> 1f
            NavigationEvent.EDGE_RIGHT -> -1f
            else -> 0f
        }
    val maxShiftX = (size.width * (1f - MIN_DRAG_SCALE) / 2f - edgeMarginPx).coerceAtLeast(0f)
    val maxShiftY =
        minOf(
            (size.height * (1f - MIN_DRAG_SCALE) / 2f - edgeMarginPx).coerceAtLeast(0f),
            maxVerticalShiftPx,
        )
    val verticalFraction =
        if (size.height > 0f) {
            (verticalDeltaPx / (size.height * 0.5f)).coerceIn(-1f, 1f)
        } else {
            0f
        }

    val heldScale = lerp(1f, MIN_DRAG_SCALE, drag)
    val currentScale = lerp(heldScale, COMMIT_TARGET_SCALE, spatial)
    val cornerFraction = maxOf(drag, spatial)

    return LeavingCardTransform(
        scale = currentScale,
        translationX = direction * maxShiftX * drag,
        translationY = maxShiftY * verticalFraction * drag,
        alpha = 1f - effects,
        cornerRadiusPx = cornerRadiusPx * cornerFraction,
    )
}

@Composable
private fun PredictiveBackContainer(
    entryKey: Any,
    content: @Composable () -> Unit,
) {
    val motion = LocalPredictiveBackMotion.current
    if (motion == null) {
        content()
        return
    }

    DisposableEffect(motion, entryKey) {
        onDispose { motion.onEntryDisposed(entryKey) }
    }

    val cornerRadiusPx = displayCornerRadiusPx()
    val density = LocalDensity.current
    val edgeMarginPx = with(density) { EdgeMargin.toPx() }
    val maxVerticalShiftPx = with(density) { MaxVerticalShift.toPx() }

    Box(
        modifier =
            Modifier
                .graphicsLayer {
                    when {
                        entryKey in motion.poppedKeys -> {
                            alpha = 0f
                        }
                        entryKey in motion.leavingKeys -> {
                            val transform =
                                computeLeavingCardTransform(
                                    size = size,
                                    swipeEdge = motion.swipeEdge,
                                    progress = motion.progress,
                                    verticalDeltaPx = motion.verticalDeltaPx,
                                    commitSpatial = motion.commitSpatial,
                                    commitEffects = motion.commitEffects,
                                    cornerRadiusPx = cornerRadiusPx,
                                    edgeMarginPx = edgeMarginPx,
                                    maxVerticalShiftPx = maxVerticalShiftPx,
                                )
                            scaleX = transform.scale
                            scaleY = transform.scale
                            translationX = transform.translationX
                            translationY = transform.translationY
                            alpha = transform.alpha
                            if (transform.cornerRadiusPx > 0f) {
                                shape = RoundedCornerShape(transform.cornerRadiusPx)
                                clip = true
                            }
                        }
                    }
                }.drawWithContent {
                    drawContent()
                    if (entryKey !in motion.revealedKeys) return@drawWithContent
                    val drag = PredictiveBackEasing.transform(motion.progress.coerceIn(0f, 1f))
                    val scrimAlpha = REVEAL_SCRIM_ALPHA * drag * (1f - motion.commitEffects.coerceIn(0f, 1f))
                    if (scrimAlpha > 0f) {
                        drawRect(Color.Black, alpha = scrimAlpha)
                    }
                },
        propagateMinConstraints = true,
    ) {
        content()
    }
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
