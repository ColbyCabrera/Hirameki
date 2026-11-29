// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A [NavDisplay] whose predictive back gesture matches the system cross-activity animation:
 * while held, the leaving screen shrinks into a rounded card over the dimmed screen beneath;
 * when released, Material springs finish the commit (receding and fading in place) or snap the
 * card back on cancel before the pop reaches the back stack.
 *
 * NavDisplay alone ends a committed gesture over only the remaining fraction of its single
 * seekable transition (so releasing near progress 1 removes the leaving screen in one frame).
 * Here NavDisplay listens to a private dispatcher that hears "completed" or "cancelled" once
 * [rememberPredictiveBackNavEntryDecorator] finishes animating the release.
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
    val currentKeys = sceneState.currentScene.entries.mapTo(HashSet()) { it.contentKey }
    val previousKeys =
        sceneState.previousScenes
            .lastOrNull()
            ?.entries
            ?.mapTo(HashSet()) { it.contentKey }
            .orEmpty()
    val motion =
        rememberPredictiveBackMotion(
            isBackEnabled = sceneState.previousScenes.isNotEmpty(),
            currentKeys = currentKeys,
            previousKeys = previousKeys,
        )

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
            // The decorator draws the gesture, so NavDisplay only keeps both scenes composed.
            predictivePopTransitionSpec = {
                ContentTransform(EnterTransition.None, ExitTransition.KeepUntilTransitionsFinished)
            },
        )
    }
}

internal val LocalPredictiveBackMotion = staticCompositionLocalOf<PredictiveBackMotion?> { null }

/**
 * Shared state for an active Nav3 predictive back gesture.
 *
 * Roles are identified explicitly by entry [NavEntry.contentKey] (captured from `sceneState` when
 * the gesture begins), never inferred from `AnimatedContent`'s `EnterExitState`. That guarantees an
 * interrupted push transition can never misclassify the revealed screen as leaving.
 */
@Stable
internal class PredictiveBackMotion(
    val navDisplayDispatcherOwner: NavigationEventDispatcherOwner,
) {
    /** Entry keys for the screen currently being swiped away (held or animating release). */
    var leavingKeys by mutableStateOf<Set<Any>>(emptySet())
        private set

    /** Entry keys for the screen revealed underneath during the gesture. */
    var revealedKeys by mutableStateOf<Set<Any>>(emptySet())
        private set

    /**
     * Entry keys that have finished their commit exit animation and are waiting for NavDisplay to
     * unmount them after the pop. Keeps them at alpha = 0 so they never flash back for a frame.
     */
    var poppedKeys by mutableStateOf<Set<Any>>(emptySet())
        private set

    var swipeEdge by mutableIntStateOf(NavigationEvent.EDGE_LEFT)
        private set

    /** Gesture progress during drag, sprung back to 0 when cancelled. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** Vertical drag offset in pixels from the starting touch point, sprung back to 0 on cancel. */
    var verticalDeltaPx by mutableFloatStateOf(0f)
        private set

    /** 0 to 1 spatial spring progress on commit (gentle in-place scale recede and corner rounding). */
    var commitSpatial by mutableFloatStateOf(0f)
        private set

    /** 0 to 1 effects spring progress on commit (crisp alpha fade and scrim lift). */
    var commitEffects by mutableFloatStateOf(0f)
        private set

    /** Progress per second, so a quick flick finishes snappily with release momentum. */
    private var velocity = 0f
    private var startTouchY = 0f
    private var lastFrameTimeMillis = 0L

    fun start(
        event: NavigationEvent,
        leavingKeys: Set<Any>,
        revealedKeys: Set<Any>,
    ) {
        this.leavingKeys = leavingKeys
        this.revealedKeys = revealedKeys
        poppedKeys = poppedKeys - leavingKeys - revealedKeys
        swipeEdge = event.swipeEdge
        progress = event.progress
        startTouchY = event.touchY
        verticalDeltaPx = 0f
        commitSpatial = 0f
        commitEffects = 0f
        velocity = 0f
        lastFrameTimeMillis = event.frameTimeMillis
    }

    fun update(event: NavigationEvent) {
        val elapsedMillis = event.frameTimeMillis - lastFrameTimeMillis
        if (elapsedMillis > 0) {
            velocity = (event.progress - progress) * 1000f / elapsedMillis
        }
        progress = event.progress
        if (startTouchY > 0f && event.touchY > 0f) {
            verticalDeltaPx = event.touchY - startTouchY
        }
        lastFrameTimeMillis = event.frameTimeMillis
    }

    suspend fun animateCommit(
        spatialSpec: FiniteAnimationSpec<Float>,
        effectsSpec: FiniteAnimationSpec<Float>,
    ) {
        val releaseVelocity = velocity.coerceIn(0f, MAX_RELEASE_VELOCITY)
        coroutineScope {
            launch {
                Animatable(commitSpatial).animateTo(
                    targetValue = 1f,
                    animationSpec = spatialSpec,
                    initialVelocity = releaseVelocity,
                ) {
                    commitSpatial = value
                }
            }
            launch {
                Animatable(commitEffects).animateTo(
                    targetValue = 1f,
                    animationSpec = effectsSpec,
                    initialVelocity = releaseVelocity,
                ) {
                    commitEffects = value
                }
            }
        }
    }

    suspend fun animateCancel(spatialSpec: FiniteAnimationSpec<Float>) {
        val releaseVelocity = velocity.coerceIn(-MAX_RELEASE_VELOCITY, 0f)
        coroutineScope {
            launch {
                Animatable(progress).animateTo(
                    targetValue = 0f,
                    animationSpec = spatialSpec,
                    initialVelocity = releaseVelocity,
                ) {
                    progress = value
                }
            }
            if (verticalDeltaPx != 0f) {
                launch {
                    Animatable(verticalDeltaPx).animateTo(
                        targetValue = 0f,
                        animationSpec = spatialSpec,
                    ) {
                        verticalDeltaPx = value
                    }
                }
            }
        }
    }

    fun completeCommit() {
        poppedKeys = poppedKeys + leavingKeys
        resetActiveGesture()
    }

    fun completeCancel() {
        resetActiveGesture()
    }

    fun onEntryDisposed(key: Any) {
        if (key in poppedKeys) {
            poppedKeys = poppedKeys - key
        }
    }

    fun clearPoppedIfCurrent(currentKeys: Set<Any>) {
        if (poppedKeys.isNotEmpty() && poppedKeys.any { it in currentKeys }) {
            poppedKeys = poppedKeys - currentKeys
        }
    }

    private fun resetActiveGesture() {
        leavingKeys = emptySet()
        revealedKeys = emptySet()
        progress = 0f
        verticalDeltaPx = 0f
        commitSpatial = 0f
        commitEffects = 0f
        velocity = 0f
        startTouchY = 0f
    }

    private companion object {
        const val MAX_RELEASE_VELOCITY = 8f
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
    val commitEffectsSpec = remember(motionScheme) { motionScheme.defaultEffectsSpec<Float>() }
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
    val forwarder =
        remember(motion, navDisplayInput, scope) {
            PredictiveBackForwarder(motion, navDisplayInput, scope)
        }

    SideEffect {
        forwarder.isBackEnabled = isBackEnabled
        forwarder.updateSceneKeys(currentKeys = currentKeys, previousKeys = previousKeys)
        forwarder.commitEffectsSpec = commitEffectsSpec
        motion.clearPoppedIfCurrent(currentKeys)
    }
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
    private var currentKeys: Set<Any> = emptySet()
    private var previousKeys: Set<Any> = emptySet()
    var commitEffectsSpec: FiniteAnimationSpec<Float> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = COMMIT_EFFECTS_FALLBACK_STIFFNESS)

    private var isForwardingGesture = false

    /** Set while a gesture runs that started before an earlier pop reached NavDisplay. */
    private var isGestureDeferred = false
    private var release: Release? = null

    private class Release(
        val committed: Boolean,
        val job: Job,
    )

    fun updateSceneKeys(
        currentKeys: Set<Any>,
        previousKeys: Set<Any>,
    ) {
        val sceneChangedExternally = this.currentKeys.isNotEmpty() && this.currentKeys != currentKeys
        this.currentKeys = currentKeys
        this.previousKeys = previousKeys
        if (sceneChangedExternally && (isForwardingGesture || release != null)) {
            abortGesture()
        }
    }

    private fun abortGesture() {
        release?.job?.cancel()
        release = null
        isForwardingGesture = false
        isGestureDeferred = false
        motion.completeCancel()
        navDisplayInput.backCancelled()
    }

    override fun onBackStarted(event: NavigationEvent) {
        if (finishReleaseNow()) {
            // NavDisplay has not recomposed with the popped back stack yet, so this gesture
            // can't be previewed; it still pops once it completes.
            isGestureDeferred = true
            return
        }
        isForwardingGesture = true
        motion.start(event = event, leavingKeys = currentKeys, revealedKeys = previousKeys)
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
        val effectsSpec = commitEffectsSpec
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (committed) {
                    motion.animateCommit(spatialSpec = CommitSpatialSpec, effectsSpec = effectsSpec)
                } else {
                    motion.animateCancel(spatialSpec = CancelSpatialSpec)
                }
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
        if (running.committed) {
            motion.completeCommit()
            navDisplayInput.backCompleted()
        } else {
            motion.completeCancel()
            navDisplayInput.backCancelled()
        }
    }

    private companion object {
        const val COMMIT_EFFECTS_FALLBACK_STIFFNESS = 1600f

        /** Critically-damped spatial spring aligned with the commit fade (~175ms), zero overshoot. */
        val CommitSpatialSpec =
            spring<Float>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = 1400f,
            )

        /** Snappy critically-damped spring back to full-screen rest on cancel (~235ms). */
        val CancelSpatialSpec =
            spring<Float>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = 800f,
            )
    }
}
