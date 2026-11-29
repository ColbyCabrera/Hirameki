// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import android.view.RoundedCorner
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Draws a predictive back gesture the way the system animates leaving an activity: the screen
 * shrinks away from the swiped edge with corners matching the display, then slides off when the
 * gesture commits, or settles back when it is cancelled.
 *
 * Pair with [systemPredictivePopTransitionSpec], which hands the motion to this decorator.
 */
@Composable
fun rememberPredictiveBackNavEntryDecorator(): NavEntryDecorator<NavKey> =
    remember {
        NavEntryDecorator { entry -> PredictiveBackContainer { entry.Content() } }
    }

/**
 * Keeps the leaving entry on screen without NavDisplay's own scale and fade, so
 * [rememberPredictiveBackNavEntryDecorator] can draw the gesture instead.
 */
fun <T : Any> systemPredictivePopTransitionSpec(): AnimatedContentTransitionScope<Scene<T>>.(Int) -> ContentTransform =
    { ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished) }

// NavDisplay finishes a released gesture over the remaining share of this, so it sets how long
// the commit slide and the cancel settle take.
private const val GESTURE_DURATION_MILLIS = 500
private const val MIN_SCALE = 0.9f

// Dims the screen being revealed so the leaving screen's edges stand out, even when both share
// the same dark background.
private const val REVEAL_SCRIM_ALPHA = 0.4f
private val EdgeMargin = 8.dp
private val FallbackCornerRadius = 28.dp

/** Material's predictive back easing, applied to the raw gesture progress. */
private val PredictiveBackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

private val idleGesture = MutableStateFlow<NavigationEventTransitionState>(NavigationEventTransitionState.Idle)

private enum class GestureRole { NONE, LEAVING, REVEALED }

private class PredictiveBackGesture {
    var role by mutableStateOf(GestureRole.NONE)
    var swipeEdge by mutableIntStateOf(NavigationEvent.EDGE_LEFT)
    var heldProgress by mutableFloatStateOf(0f)

    /** Gesture progress when the finger lifted; `null` while the gesture is still held. */
    var releaseProgress by mutableStateOf<Float?>(null)

    /**
     * Splits [fraction] into how far the gesture was dragged and how far a commit has run.
     * After release, a committed gesture runs the fraction up and a cancelled one runs it back down.
     */
    fun phase(fraction: Float): GesturePhase {
        val release = releaseProgress
        if (release == null || release >= 1f || fraction <= release) {
            return GesturePhase(PredictiveBackEasing.transform(fraction.coerceIn(0f, 1f)), commit = 0f)
        }
        val commit = ((fraction - release) / (1f - release)).coerceIn(0f, 1f)
        return GesturePhase(PredictiveBackEasing.transform(release), commit)
    }
}

private data class GesturePhase(
    val drag: Float,
    val commit: Float,
)

@Composable
private fun PredictiveBackContainer(content: @Composable () -> Unit) {
    val transition = LocalNavAnimatedContentScope.current.transition
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val gestureFlow = dispatcher?.transitionState ?: idleGesture
    val gestureInProgress = gestureFlow.collectAsState().value is NavigationEventTransitionState.InProgress
    val gesture = remember { PredictiveBackGesture() }
    val animateWithGesture = gestureInProgress || gesture.role != GestureRole.NONE

    // NavDisplay seeks this transition to the gesture progress, then finishes it over its total
    // duration, so a linear animation spanning that duration reads back the seek fraction.
    // Plain navigation snaps instead, leaving NavDisplay's own timing untouched.
    val leaveFraction by transition.animateGestureFraction(animateWithGesture) { it == EnterExitState.PostExit }
    val revealFraction by transition.animateGestureFraction(animateWithGesture) { it != EnterExitState.PreEnter }

    LaunchedEffect(transition, gestureFlow, gesture) {
        snapshotFlow {
            GestureSnapshot(
                gesture = gestureFlow.value,
                leaving = transition.targetState == EnterExitState.PostExit,
                revealed = transition.currentState == EnterExitState.PreEnter,
                settled = transition.currentState == transition.targetState,
            )
        }.collect { snapshot ->
            val held = snapshot.gesture as? NavigationEventTransitionState.InProgress
            when {
                held != null && (snapshot.leaving || snapshot.revealed) -> {
                    gesture.role = if (snapshot.leaving) GestureRole.LEAVING else GestureRole.REVEALED
                    gesture.swipeEdge = held.latestEvent.swipeEdge
                    gesture.heldProgress = held.latestEvent.progress
                    gesture.releaseProgress = null
                }
                gesture.role == GestureRole.NONE -> Unit
                snapshot.settled -> {
                    gesture.role = GestureRole.NONE
                    gesture.releaseProgress = null
                }
                held == null && gesture.releaseProgress == null -> gesture.releaseProgress = gesture.heldProgress
            }
        }
    }

    val cornerRadiusPx = displayCornerRadiusPx()
    val edgeMarginPx = with(LocalDensity.current) { EdgeMargin.toPx() }

    Box(
        modifier =
            Modifier
                .graphicsLayer {
                    if (gesture.role != GestureRole.LEAVING) return@graphicsLayer
                    val (drag, commit) = gesture.phase(leaveFraction)
                    val direction = if (gesture.swipeEdge == NavigationEvent.EDGE_RIGHT) -1f else 1f
                    val maxShift = (size.width / 20f - edgeMarginPx).coerceAtLeast(0f)

                    scaleX = lerp(1f, MIN_SCALE, drag)
                    scaleY = scaleX
                    translationX = direction * (maxShift * drag + size.width * commit)
                    alpha = 1f - commit
                    shape = RoundedCornerShape(cornerRadiusPx * drag)
                    clip = true
                }.drawWithContent {
                    drawContent()
                    if (gesture.role != GestureRole.REVEALED) return@drawWithContent
                    val (drag, commit) = gesture.phase(revealFraction)
                    drawRect(Color.Black, alpha = REVEAL_SCRIM_ALPHA * drag * (1f - commit))
                },
        propagateMinConstraints = true,
    ) {
        content()
    }
}

/** 0 to 1 across this entry's transition, following NavDisplay's seek while [followGesture]. */
@Composable
private fun Transition<EnterExitState>.animateGestureFraction(
    followGesture: Boolean,
    isEnd: (EnterExitState) -> Boolean,
): State<Float> =
    animateFloat(
        transitionSpec = { if (followGesture) tween(GESTURE_DURATION_MILLIS, easing = LinearEasing) else snap() },
        label = "predictiveBackFraction",
    ) { state -> if (isEnd(state)) 1f else 0f }

private data class GestureSnapshot(
    val gesture: NavigationEventTransitionState,
    val leaving: Boolean,
    val revealed: Boolean,
    val settled: Boolean,
)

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
