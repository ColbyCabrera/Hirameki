// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateTo
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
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
import androidx.compose.ui.draw.clipToBounds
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A [NavDisplay] whose predictive back gesture is drawn by [rememberPredictiveBackNavEntryDecorator].
 *
 * NavDisplay drops the leaving screen as soon as a gesture commits, so it listens to a private
 * dispatcher that only hears the result once the release has been animated.
 */
@Composable
fun <T : Any> PredictiveBackNavDisplay(
    entries: List<NavEntry<T>>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    transitionSpec: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform,
    popTransitionSpec: AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform,
    style: PredictiveBackStyle = PredictiveBackStyle.Window,
) {
    val sceneState =
        rememberSceneState(
            entries = entries,
            sceneStrategies = listOf(remember { SinglePaneSceneStrategy() }),
            onBack = onBack,
        )
    val navigationEventState = rememberNavigationEventState(sceneState)
    val motion =
        rememberPredictiveBackMotion(
            isBackEnabled = sceneState.previousScenes.isNotEmpty(),
            currentKeys = sceneState.currentScene.contentKeys(),
            previousKeys =
                sceneState.previousScenes
                    .lastOrNull()
                    ?.contentKeys()
                    .orEmpty(),
        )

    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides motion.navDisplayDispatcherOwner) {
        NavigationBackHandler(sceneState, navigationEventState, onBackCompleted = onBack)
    }
    CompositionLocalProvider(LocalPredictiveBackMotion provides motion, LocalPredictiveBackStyle provides style) {
        NavDisplay(
            sceneState = sceneState,
            navigationEventState = navigationEventState,
            modifier = modifier.clipToBounds(),
            transitionSpec = transitionSpec,
            popTransitionSpec = popTransitionSpec,
            predictivePopTransitionSpec = {
                ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished)
            },
        )
    }
}

private fun Scene<*>.contentKeys(): Set<Any> = entries.mapTo(HashSet()) { it.contentKey }

/** How [PredictiveBackNavDisplay] draws a back gesture. */
enum class PredictiveBackStyle {
    /** Like the system's animation between activities, for a display that fills the window. */
    Window,

    /** Shrinks only the leaving screen, for a display beside persistent chrome such as a navigation rail. */
    Pane,
}

internal val LocalPredictiveBackStyle = staticCompositionLocalOf { PredictiveBackStyle.Window }

internal val LocalPredictiveBackMotion = staticCompositionLocalOf<PredictiveBackMotion?> { null }

/** The screens taking part in a predictive back gesture, and how far the gesture has gone. */
@Stable
internal class PredictiveBackMotion(
    val navDisplayDispatcherOwner: NavigationEventDispatcherOwner,
) {
    var leavingKeys by mutableStateOf(emptySet<Any>())
        private set
    var revealedKeys by mutableStateOf(emptySet<Any>())
        private set

    /** Committed screens, hidden until NavDisplay removes them so they can't flash back. */
    var poppedKeys by mutableStateOf(emptySet<Any>())
        private set
    var swipeEdge by mutableIntStateOf(NavigationEvent.EDGE_LEFT)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var verticalDragPx by mutableFloatStateOf(0f)
        private set
    var commitSpatial by mutableFloatStateOf(0f)
        private set
    var commitEffects by mutableFloatStateOf(0f)
        private set

    private var startTouchY = 0f

    fun start(
        event: NavigationEvent,
        leavingKeys: Set<Any>,
        revealedKeys: Set<Any>,
    ) {
        this.leavingKeys = leavingKeys
        this.revealedKeys = revealedKeys
        swipeEdge = event.swipeEdge
        progress = event.progress
        verticalDragPx = 0f
        startTouchY = event.touchY
    }

    fun drag(event: NavigationEvent) {
        progress = event.progress
        verticalDragPx = event.touchY - startTouchY
    }

    /** Ends once the screen beneath reaches full size, cutting off any overshoot of the spatial spring. */
    suspend fun animateCommit(motionScheme: MotionScheme) {
        coroutineScope {
            launch { animate(0f, 1f, animationSpec = motionScheme.defaultEffectsSpec()) { value, _ -> commitEffects = value } }
            AnimationState(0f).animateTo(1f, motionScheme.defaultSpatialSpec()) {
                commitSpatial = value.coerceAtMost(1f)
                if (value >= 1f) cancelAnimation()
            }
        }
    }

    /** Ends when the screen first returns to rest, so the pixel-scale drag can't hold the release open. */
    suspend fun animateCancel(motionScheme: MotionScheme) {
        val startProgress = progress
        val startVerticalDragPx = verticalDragPx
        AnimationState(1f).animateTo(0f, motionScheme.defaultSpatialSpec()) {
            val remaining = value.coerceAtLeast(0f)
            progress = startProgress * remaining
            verticalDragPx = startVerticalDragPx * remaining
            if (value <= 0f) cancelAnimation()
        }
    }

    fun finishCommit() {
        poppedKeys = leavingKeys
        reset()
    }

    fun reset() {
        leavingKeys = emptySet()
        revealedKeys = emptySet()
        progress = 0f
        verticalDragPx = 0f
        commitSpatial = 0f
        commitEffects = 0f
    }

    fun showReenteredScreens(sceneKeys: Set<Any>) {
        if (poppedKeys.any { it in sceneKeys }) poppedKeys = poppedKeys - sceneKeys
    }
}

@Composable
private fun rememberPredictiveBackMotion(
    isBackEnabled: Boolean,
    currentKeys: Set<Any>,
    previousKeys: Set<Any>,
): PredictiveBackMotion {
    val dispatcher =
        checkNotNull(LocalNavigationEventDispatcherOwner.current) {
            "No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner"
        }.navigationEventDispatcher
    val scope = rememberCoroutineScope()
    val motionScheme = MaterialTheme.motionScheme
    val navDisplayDispatcher = remember { NavigationEventDispatcher() }
    val navDisplayInput =
        remember(navDisplayDispatcher) { DirectNavigationEventInput().also(navDisplayDispatcher::addInput) }
    val motion =
        remember(navDisplayDispatcher) {
            PredictiveBackMotion(
                object : NavigationEventDispatcherOwner {
                    override val navigationEventDispatcher = navDisplayDispatcher
                },
            )
        }
    val forwarder =
        remember(motion, navDisplayInput, scope) {
            PredictiveBackForwarder(motion, navDisplayInput, scope, motionScheme)
        }

    SideEffect {
        forwarder.isBackEnabled = isBackEnabled
        forwarder.motionScheme = motionScheme
        forwarder.updateSceneKeys(currentKeys, previousKeys)
    }
    // Disposed in reverse order, so the forwarder can still deliver an interrupted release.
    DisposableEffect(navDisplayDispatcher) { onDispose { navDisplayDispatcher.dispose() } }
    DisposableEffect(dispatcher, forwarder) {
        dispatcher.addHandler(forwarder)
        onDispose {
            forwarder.remove()
            forwarder.finishRelease()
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
    var motionScheme: MotionScheme,
) : NavigationEventHandler<NavigationEventInfo>(
        initialInfo = NavigationEventInfo.None,
        isBackEnabled = false,
        isForwardEnabled = false,
    ) {
    private sealed interface Phase {
        data object Idle : Phase

        data object Dragging : Phase

        /** A gesture that started before an earlier pop reached NavDisplay, so it can't be previewed. */
        data object Deferred : Phase

        class Releasing(
            val committed: Boolean,
            val job: Job,
        ) : Phase
    }

    private var phase: Phase = Phase.Idle
    private var currentKeys = emptySet<Any>()
    private var previousKeys = emptySet<Any>()

    fun updateSceneKeys(
        currentKeys: Set<Any>,
        previousKeys: Set<Any>,
    ) {
        val sceneChanged = this.currentKeys.isNotEmpty() && this.currentKeys != currentKeys
        this.currentKeys = currentKeys
        this.previousKeys = previousKeys
        motion.showReenteredScreens(currentKeys + previousKeys)
        if (sceneChanged && (phase == Phase.Dragging || phase is Phase.Releasing)) abandonGesture()
    }

    override fun onBackStarted(event: NavigationEvent) {
        if (finishRelease()) {
            phase = Phase.Deferred
            return
        }
        phase = Phase.Dragging
        motion.start(event, leavingKeys = currentKeys, revealedKeys = previousKeys)
        navDisplayInput.backStarted(event)
    }

    override fun onBackProgressed(event: NavigationEvent) {
        if (phase != Phase.Dragging) return
        motion.drag(event)
        navDisplayInput.backProgressed(event)
    }

    override fun onBackCancelled() {
        when (phase) {
            Phase.Dragging -> startRelease(committed = false)
            Phase.Deferred -> phase = Phase.Idle
            else -> Unit
        }
    }

    override fun onBackCompleted() {
        when (phase) {
            Phase.Dragging -> startRelease(committed = true)
            Phase.Deferred -> {
                phase = Phase.Idle
                popAfterNextFrame()
            }
            is Phase.Releasing -> if (finishRelease()) popAfterNextFrame() else navDisplayInput.backCompleted()
            Phase.Idle -> navDisplayInput.backCompleted()
        }
    }

    /** Ends a running release immediately. Returns whether it popped the back stack. */
    fun finishRelease(): Boolean {
        val release = phase as? Phase.Releasing ?: return false
        phase = Phase.Idle
        release.job.cancel()
        if (release.committed) {
            motion.finishCommit()
            navDisplayInput.backCompleted()
        } else {
            motion.reset()
            navDisplayInput.backCancelled()
        }
        return release.committed
    }

    private fun startRelease(committed: Boolean) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (committed) motion.animateCommit(motionScheme) else motion.animateCancel(motionScheme)
                finishRelease()
            }
        phase = Phase.Releasing(committed, job)
        job.start()
    }

    // NavDisplay needs a frame to recompose with the earlier pop before it can pop again.
    private fun popAfterNextFrame() {
        scope.launch {
            withFrameNanos { }
            navDisplayInput.backCompleted()
        }
    }

    private fun abandonGesture() {
        (phase as? Phase.Releasing)?.job?.cancel()
        phase = Phase.Idle
        motion.reset()
        navDisplayInput.backCancelled()
    }
}
