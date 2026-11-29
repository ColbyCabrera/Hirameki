// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.NavigationBackHandler
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SinglePaneSceneStrategy
import androidx.navigation3.scene.rememberNavigationEventState
import androidx.navigation3.scene.rememberSceneState
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A [NavDisplay] whose predictive back gesture finishes like the system's: once the finger lifts,
 * the leaving screen springs away (or back) before the pop reaches the back stack.
 *
 * NavDisplay alone ends a committed gesture over the share of its transition left at release, so
 * a full drag removes the leaving screen in a single frame. Here NavDisplay listens to a private
 * dispatcher that only hears "completed" or "cancelled" once [rememberPredictiveBackNavEntryDecorator]
 * has finished drawing the release.
 */
@Composable
fun <T : Any> PredictiveBackNavDisplay(
    entries: List<NavEntry<T>>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    transitionSpec: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform,
    popTransitionSpec: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform,
) {
    val sceneState =
        rememberSceneState(
            entries = entries,
            sceneStrategies = listOf(remember { SinglePaneSceneStrategy() }),
            onBack = onBack,
        )
    val navigationEventState = rememberNavigationEventState(sceneState)
    val motion = rememberPredictiveBackMotion(isBackEnabled = sceneState.currentScene.previousEntries.isNotEmpty())

    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides motion.navDisplayDispatcherOwner) {
        NavigationBackHandler(sceneState, navigationEventState, onBackCompleted = onBack)
    }
    CompositionLocalProvider(LocalPredictiveBackMotion provides motion) {
        NavDisplay(
            sceneState = sceneState,
            navigationEventState = navigationEventState,
            modifier = modifier,
            transitionSpec = transitionSpec,
            popTransitionSpec = popTransitionSpec,
            // The decorator draws the gesture, so NavDisplay only keeps the leaving screen composed.
            predictivePopTransitionSpec = {
                ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished)
            },
        )
    }
}

internal val LocalPredictiveBackMotion = staticCompositionLocalOf<PredictiveBackMotion?> { null }

/** The predictive back gesture as drawn: the drag, then the release animation that follows it. */
@Stable
internal class PredictiveBackMotion(
    val navDisplayDispatcherOwner: NavigationEventDispatcherOwner,
) {
    /** From the gesture starting until NavDisplay hears whether it completed. */
    var isActive by mutableStateOf(false)
        private set
    var swipeEdge by mutableIntStateOf(NavigationEvent.EDGE_LEFT)
        private set

    /** Gesture progress, sprung back to 0 when the gesture is cancelled. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** 0 to 1 as a committed gesture carries the leaving screen away. */
    var commit by mutableFloatStateOf(0f)
        private set

    /** Progress per second, so a flick leaves at the speed it was thrown. */
    private var velocity = 0f
    private var lastFrameTimeMillis = 0L

    fun start(event: NavigationEvent) {
        isActive = true
        swipeEdge = event.swipeEdge
        progress = event.progress
        commit = 0f
        velocity = 0f
        lastFrameTimeMillis = event.frameTimeMillis
    }

    fun update(event: NavigationEvent) {
        val elapsedMillis = event.frameTimeMillis - lastFrameTimeMillis
        if (elapsedMillis > 0) velocity = (event.progress - progress) * 1000f / elapsedMillis
        progress = event.progress
        lastFrameTimeMillis = event.frameTimeMillis
    }

    suspend fun animateCommit() {
        Animatable(commit).animateTo(1f, releaseSpring, initialVelocity = velocity.coerceIn(0f, MAX_RELEASE_VELOCITY)) {
            commit = value
        }
    }

    suspend fun animateCancel() {
        Animatable(progress).animateTo(0f, releaseSpring, initialVelocity = velocity.coerceIn(-MAX_RELEASE_VELOCITY, 0f)) {
            progress = value
        }
    }

    fun finish() {
        isActive = false
    }

    private companion object {
        const val MAX_RELEASE_VELOCITY = 8f
        val releaseSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    }
}

@Composable
private fun rememberPredictiveBackMotion(isBackEnabled: Boolean): PredictiveBackMotion {
    val dispatcher =
        checkNotNull(LocalNavigationEventDispatcherOwner.current) {
            "No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner"
        }.navigationEventDispatcher
    val scope = rememberCoroutineScope()
    val navDisplayDispatcher = remember { NavigationEventDispatcher() }
    val navDisplayInput = remember(navDisplayDispatcher) { DirectNavigationEventInput().also(navDisplayDispatcher::addInput) }
    val motion =
        remember(navDisplayDispatcher) {
            PredictiveBackMotion(
                object : NavigationEventDispatcherOwner {
                    override val navigationEventDispatcher = navDisplayDispatcher
                },
            )
        }
    val forwarder = remember(motion, navDisplayInput, scope) { PredictiveBackForwarder(motion, navDisplayInput, scope) }

    SideEffect { forwarder.isBackEnabled = isBackEnabled }
    // Disposed in reverse order, so the forwarder can still deliver an interrupted release.
    DisposableEffect(navDisplayDispatcher) { onDispose { navDisplayDispatcher.dispose() } }
    DisposableEffect(dispatcher, forwarder) {
        dispatcher.addHandler(forwarder)
        onDispose {
            forwarder.remove()
            forwarder.finishReleaseNow()
        }
    }
    return motion
}

/**
 * Takes NavDisplay's place on the window's dispatcher, passing the drag straight through and
 * holding back the result until [PredictiveBackMotion] has animated the release.
 */
private class PredictiveBackForwarder(
    private val motion: PredictiveBackMotion,
    private val navDisplayInput: DirectNavigationEventInput,
    private val scope: CoroutineScope,
) : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, isBackEnabled = false, isForwardEnabled = false) {
    private var isForwardingGesture = false

    /** Set while a gesture runs that started before an earlier pop reached NavDisplay. */
    private var isGestureDeferred = false
    private var release: Release? = null

    private class Release(
        val committed: Boolean,
        val job: Job,
    )

    override fun onBackStarted(event: NavigationEvent) {
        if (finishReleaseNow()) {
            // NavDisplay has not recomposed with the popped back stack yet, so this gesture
            // can't be previewed; it still pops once it completes.
            isGestureDeferred = true
            return
        }
        isForwardingGesture = true
        motion.start(event)
        navDisplayInput.backStarted(event)
    }

    override fun onBackProgressed(event: NavigationEvent) {
        if (!isForwardingGesture) return
        motion.update(event)
        navDisplayInput.backProgressed(event)
    }

    override fun onBackCancelled() {
        isGestureDeferred = false
        if (!isForwardingGesture) return
        isForwardingGesture = false
        startRelease(committed = false)
    }

    override fun onBackCompleted() {
        if (isForwardingGesture) {
            isForwardingGesture = false
            startRelease(committed = true)
            return
        }
        // A back press or key, or a gesture that started mid-release.
        if (finishReleaseNow() || isGestureDeferred) {
            isGestureDeferred = false
            scope.launch {
                withFrameNanos { }
                navDisplayInput.backCompleted()
            }
        } else {
            navDisplayInput.backCompleted()
        }
    }

    private fun startRelease(committed: Boolean) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (committed) motion.animateCommit() else motion.animateCancel()
                release?.let(::finishRelease)
            }
        release = Release(committed, job)
        job.start()
    }

    /** Ends a running release animation immediately. Returns whether it popped the back stack. */
    fun finishReleaseNow(): Boolean {
        val running = release ?: return false
        running.job.cancel()
        finishRelease(running)
        return running.committed
    }

    private fun finishRelease(running: Release) {
        release = null
        motion.finish()
        if (running.committed) navDisplayInput.backCompleted() else navDisplayInput.backCancelled()
    }
}
