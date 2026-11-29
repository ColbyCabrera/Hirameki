// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import android.view.RoundedCorner
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEvent

/**
 * Draws a predictive back gesture the way the system animates leaving an activity: the screen
 * shrinks away from the swiped edge with corners matching the display, then slides off and fades
 * when the gesture commits, or settles back when it is cancelled.
 *
 * Only takes effect inside [PredictiveBackNavDisplay], which supplies the gesture's motion.
 */
@Composable
fun rememberPredictiveBackNavEntryDecorator(): NavEntryDecorator<NavKey> =
    remember {
        NavEntryDecorator { entry -> PredictiveBackContainer { entry.Content() } }
    }

private const val MIN_SCALE = 0.9f

/** Share of the width the leaving screen travels while it fades out on commit. */
private const val COMMIT_SLIDE = 0.2f

// Dims the screen being revealed so the leaving screen's edges stand out, even when both share
// the same dark background.
private const val REVEAL_SCRIM_ALPHA = 0.4f
private val EdgeMargin = 8.dp
private val FallbackCornerRadius = 28.dp

/** Material's predictive back easing, applied to the raw gesture progress. */
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private enum class GestureRole { NONE, LEAVING, REVEALED }

@Composable
private fun PredictiveBackContainer(content: @Composable () -> Unit) {
    val motion = LocalPredictiveBackMotion.current
    val transition = LocalNavAnimatedContentScope.current.transition
    var role by remember { mutableStateOf(GestureRole.NONE) }

    // Latched until this entry's transition settles, so the leaving screen stays hidden after
    // the release while NavDisplay removes it.
    LaunchedEffect(transition, motion) {
        if (motion == null) return@LaunchedEffect
        snapshotFlow { Triple(motion.isActive, transition.currentState, transition.targetState) }
            .collect { (active, current, target) ->
                role =
                    when {
                        current == target -> GestureRole.NONE
                        !active -> role
                        target == EnterExitState.PostExit -> GestureRole.LEAVING
                        current == EnterExitState.PreEnter -> GestureRole.REVEALED
                        else -> role
                    }
            }
    }

    val cornerRadiusPx = displayCornerRadiusPx()
    val edgeMarginPx = with(LocalDensity.current) { EdgeMargin.toPx() }

    Box(
        modifier =
            Modifier
                .graphicsLayer {
                    if (role != GestureRole.LEAVING || motion == null) return@graphicsLayer
                    val drag = PredictiveBackEasing.transform(motion.progress.coerceIn(0f, 1f))
                    val commit = motion.commit
                    // A 3-button back preview has no edge, so the screen shrinks in place.
                    val direction =
                        when (motion.swipeEdge) {
                            NavigationEvent.EDGE_LEFT -> 1f
                            NavigationEvent.EDGE_RIGHT -> -1f
                            else -> 0f
                        }
                    val maxShift = (size.width / 20f - edgeMarginPx).coerceAtLeast(0f)

                    scaleX = lerp(1f, MIN_SCALE, drag)
                    scaleY = scaleX
                    translationX = direction * (maxShift * drag + size.width * COMMIT_SLIDE * commit)
                    alpha = 1f - commit
                    shape = RoundedCornerShape(cornerRadiusPx * drag)
                    clip = true
                }.drawWithContent {
                    drawContent()
                    if (role != GestureRole.REVEALED || motion == null) return@drawWithContent
                    val drag = PredictiveBackEasing.transform(motion.progress.coerceIn(0f, 1f))
                    drawRect(Color.Black, alpha = REVEAL_SCRIM_ALPHA * drag * (1f - motion.commit))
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
