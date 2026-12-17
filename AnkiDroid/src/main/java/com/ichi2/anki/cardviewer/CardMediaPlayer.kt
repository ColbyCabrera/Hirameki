// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2021 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.cardviewer

import android.media.MediaPlayer
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.annotation.VisibleForTesting
import com.ichi2.anki.AbstractFlashcardViewer.Companion.getMediaBaseUrl
import com.ichi2.anki.AndroidTtsError
import com.ichi2.anki.AndroidTtsPlayer
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.CollectionHelper.getMediaDirectory
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.cardviewer.MediaErrorBehavior.CONTINUE_MEDIA
import com.ichi2.anki.cardviewer.MediaErrorBehavior.RETRY_MEDIA
import com.ichi2.anki.cardviewer.MediaErrorBehavior.STOP_MEDIA
import com.ichi2.anki.common.annotations.NeedsTest
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.libanki.AvTag
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.libanki.SoundOrVideoTag
import com.ichi2.anki.libanki.TTSTag
import com.ichi2.anki.libanki.TtsPlayer
import com.ichi2.anki.reviewer.CardSide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Handles the two ways an Anki card defines sound:
 * * Regular Sound (file-based, mp3 etc...): [SoundOrVideoTag]
 *   *  No docs for [sound:], but this handles Sound or Video with a reference to the file
 *   * `[sound:audio.mp3]` in a field
 *   * `[sound:video.mp4]` in a field
 *  * in the media directory.
 * * Text to Speech [TTSTag]
 *   * [docs][https://docs.ankiweb.net/templates/fields.html?highlight=tts#text-to-speech]
 *   * `{{tts en_GB:Front}}` on the card template
 *
 * This class combines the above concerns behind an "adapter" interface in order to simplify complexity.
 *
 * **Public interface**
 * * [playAllForSide]
 * * [replayAll]
 * * [playOne]
 * * [stop]
 * * [loadCardAvTags] - informs the class of whether we're on the front/back of a card
 *
 * @see AvTag
 *
 * [setOnMediaGroupCompletedListener] can be used to call
 * something when [playAllForSide] or [replayAll] completes
 */
@NeedsTest("Integration test: A video is autoplayed if it's the first media on a card")
@NeedsTest("A sound is played after a video finishes")
@NeedsTest("Pausing a video calls onMediaGroupCompleted")
class CardMediaPlayer : Closeable {
    private val soundTagPlayer: SoundTagPlayer
    private val ttsPlayer: Deferred<TtsPlayer>
    private val mediaErrorListener: MediaErrorListener
    private val dispatcher: CoroutineDispatcher
    private val scope: CoroutineScope

    @VisibleForTesting
    constructor(
        soundTagPlayer: SoundTagPlayer,
        ttsPlayer: Deferred<TtsPlayer>,
        mediaErrorListener: MediaErrorListener,
        dispatcher: CoroutineDispatcher = ioDispatcher,
    ) {
        this.soundTagPlayer = soundTagPlayer
        this.ttsPlayer = ttsPlayer
        this.mediaErrorListener = mediaErrorListener
        this.dispatcher = dispatcher
        this.scope = CoroutineScope(SupervisorJob() + dispatcher)
    }

    constructor(
        javascriptEvaluator: JavascriptEvaluator,
        mediaErrorListener: MediaErrorListener,
        dispatcher: CoroutineDispatcher = ioDispatcher,
    ) {
        this.mediaErrorListener = mediaErrorListener
        this.dispatcher = dispatcher
        this.scope = CoroutineScope(SupervisorJob() + dispatcher)
        this.soundTagPlayer =
            SoundTagPlayer(
                soundUriBase = getMediaBaseUrl(getMediaDirectory(AnkiDroidApp.instance)),
                videoPlayer = VideoPlayer(javascriptEvaluator),
            )
        this.ttsPlayer = scope.async { AndroidTtsPlayer.createInstance(scope) }
    }

    /** Serializes playbacks to avoid overloading the thread pool and a potential deadlock */
    private val playbackMutex = Mutex()
    private val playbackEpoch = AtomicLong(0L)

    private data class LoadedAvTags(
        val question: List<AvTag>,
        val answer: List<AvTag>,
    ) {
        fun forSide(side: CardSide): List<AvTag> =
            when (side) {
                CardSide.QUESTION -> question
                CardSide.ANSWER -> answer
                CardSide.BOTH -> question + answer
            }
    }

    @Volatile
    private var loadedAvTags: LoadedAvTags? = null

    @Volatile
    lateinit var config: CardSoundConfig
    val hasConfig: Boolean
        get() = this::config.isInitialized

    @Volatile
    var isEnabled: Boolean = true
        private set

    fun setEnabled(enabled: Boolean) {
        isEnabled = enabled
        if (!enabled) stop()
    }

    private val playAvTagsJobRef = AtomicReference<Job?>(null)

    @VisibleForTesting
    var playAvTagsJob: Job?
        get() = playAvTagsJobRef.get()
        set(value) {
            playAvTagsJobRef.set(value)
        }
    val isPlaying get() = playAvTagsJobRef.get() != null

    private var onMediaGroupCompleted: ((CardSide, Long) -> Unit)? = null

    fun setOnMediaGroupCompletedListener(listener: ((CardSide) -> Unit)?) {
        onMediaGroupCompleted = listener?.let { cb -> { side, _ -> cb(side) } }
    }

    fun setOnMediaGroupCompletedWithTokenListener(listener: ((CardSide, Long) -> Unit)?) {
        onMediaGroupCompleted = listener
    }

    /** Whether [loadedAvTags] and [config] already match the provided card media. */
    fun hasSameMedia(
        questionAvTags: List<AvTag>,
        answerAvTags: List<AvTag>,
        config: CardSoundConfig,
    ): Boolean =
        hasConfig &&
            loadedAvTags == LoadedAvTags(questionAvTags, answerAvTags) &&
            this.config.autoplay == config.autoplay &&
            this.config.replayQuestion == config.replayQuestion &&
            this.config.deckId == config.deckId

    /** Updates cached AV tags and sound config synchronously without blocking on collection I/O. */
    fun setCardMedia(
        questionAvTags: List<AvTag>,
        answerAvTags: List<AvTag>,
        config: CardSoundConfig,
    ) {
        stop()
        this.config = config
        this.loadedAvTags = LoadedAvTags(questionAvTags, answerAvTags)
    }

    suspend fun loadCardAvTags(card: Card) {
        Timber.i("loading av tags for card %d", card.id)
        stop()
        val renderOutput = withCol { card.renderOutput(this) }
        val autoPlay = withCol { card.autoplay(this) }
        this.loadedAvTags = LoadedAvTags(renderOutput.questionAvTags, renderOutput.answerAvTags)

        if (!this::config.isInitialized || !config.appliesTo(card) || (this::config.isInitialized && autoPlay != config.autoplay)) {
            config = withCol { CardSoundConfig.create(this@withCol, card) }
        }
    }

    /**
     * Ensures that [loadedAvTags] is initialized
     *
     * Does not affect playback if they are
     */
    suspend fun ensureAvTagsLoaded(card: Card) {
        if (loadedAvTags != null) return

        Timber.i("loading sounds for card %d", card.id)
        val renderOutput = withCol { card.renderOutput(this) }
        this.loadedAvTags = LoadedAvTags(renderOutput.questionAvTags, renderOutput.answerAvTags)

        if (!this::config.isInitialized || !config.appliesTo(card)) {
            config = withCol { CardSoundConfig.create(this@withCol, card) }
        }
    }

    suspend fun autoplayAllForSide(cardSide: CardSide) {
        playAllForSide(cardSide, isAutomaticPlayback = true)
    }

    /**
     * Starts automatic playback asynchronously without suspending the caller on prior playback
     * cancellation. Snapshots the current card's tags and bumps [playbackEpoch] synchronously so a
     * later [setCardMedia]/[loadCardAvTags]/[stop] cancels this request before it can play stale media.
     */
    fun enqueueAutoplay(
        cardSide: CardSide,
        token: Long = 0L,
    ) {
        if (!isEnabled || !hasConfig) return
        val avTagList = loadedAvTags?.forSide(cardSide) ?: return
        if (!config.autoplay) {
            onMediaGroupCompleted?.invoke(cardSide, token)
            return
        }
        val epoch = playbackEpoch.incrementAndGet()
        scope.launch {
            startPlayTags(avTagList, cardSide, isAutomaticPlayback = true, epoch = epoch, token = token)
        }
    }

    fun enqueueReplayAll(
        side: SingleCardSide,
        token: Long = 0L,
    ) {
        if (!isEnabled || !hasConfig) return
        val media = loadedAvTags ?: return
        val cardSide = sideForReplay(side)
        val avTagList = media.forSide(cardSide)
        val epoch = playbackEpoch.incrementAndGet()
        scope.launch {
            startPlayTags(avTagList, cardSide, isAutomaticPlayback = false, epoch = epoch, token = token)
        }
    }

    fun enqueuePlayAt(
        side: CardSide,
        index: Int,
        completionSide: CardSide? = null,
        token: Long = 0L,
    ) {
        if (!isEnabled) return
        val tag = loadedAvTags?.forSide(side)?.getOrNull(index) as? SoundOrVideoTag ?: return
        val epoch = playbackEpoch.incrementAndGet()
        scope.launch {
            startPlayOne(tag, epoch, completionSide, token)
        }
    }

    suspend fun playAllForSide(
        cardSide: CardSide,
        isAutomaticPlayback: Boolean,
        token: Long = 0L,
    ) {
        if (!isEnabled) return
        val avTagList = loadedAvTags?.forSide(cardSide) ?: return
        if (isAutomaticPlayback && !config.autoplay) {
            onMediaGroupCompleted?.invoke(cardSide, token)
            return
        }
        val epoch = playbackEpoch.incrementAndGet()
        startPlayTags(avTagList, cardSide, isAutomaticPlayback, epoch, token)
    }

    private suspend fun startPlayTags(
        avTagList: List<AvTag>,
        cardSide: CardSide,
        isAutomaticPlayback: Boolean,
        epoch: Long,
        token: Long,
    ) {
        playbackMutex.withLock {
            if (playbackEpoch.get() != epoch || !isEnabled) return
            playAvTagsJobRef.get()?.cancelAndJoin()
            if (playbackEpoch.get() != epoch || !isEnabled) return
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    if (playbackEpoch.get() != epoch || !isEnabled) return@launch
                    Timber.i("playing sounds for %s", cardSide)
                    playAllAvTagsInternal(avTagList, cardSide, isAutomaticPlayback, epoch, token)
                }
            playAvTagsJobRef.set(job)
            job.invokeOnCompletion { playAvTagsJobRef.compareAndSet(job, null) }
            job.start()
        }
    }

    suspend fun playOne(tag: AvTag) {
        if (!isEnabled) return
        val epoch = playbackEpoch.incrementAndGet()
        startPlayOne(tag, epoch)
    }

    private suspend fun startPlayOne(
        tag: AvTag,
        epoch: Long,
        completionSide: CardSide? = null,
        token: Long = 0L,
    ) {
        suspend fun play(tag: AvTag) = play(tag, isAutomaticPlayback = false)

        suspend fun retry() {
            try {
                play(tag)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "failed to replay media")
            }
        }

        playbackMutex.withLock {
            if (playbackEpoch.get() != epoch || !isEnabled) return
            playAvTagsJobRef.get()?.cancelAndJoin()
            if (playbackEpoch.get() != epoch || !isEnabled) return
            Timber.i("playing one AV Tag")

            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    if (playbackEpoch.get() != epoch || !isEnabled) return@launch
                    try {
                        play(tag)
                    } catch (e: MediaException) {
                        when (e.continuationBehavior) {
                            RETRY_MEDIA -> retry()
                            CONTINUE_MEDIA, STOP_MEDIA -> { }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "Exception playing AV Tag")
                    } finally {
                        // Resolve any auto-advance wait on the shown side if this tap superseded autoplay
                        if (completionSide != null && playbackEpoch.get() == epoch && isEnabled) {
                            onMediaGroupCompleted?.invoke(completionSide, token)
                        }
                    }
                    Timber.v("completed playing one AV Tag")
                }
            playAvTagsJobRef.set(job)
            job.invokeOnCompletion { playAvTagsJobRef.compareAndSet(job, null) }
            job.start()
        }
    }

    fun stop() {
        playbackEpoch.incrementAndGet()
        if (isPlaying) Timber.i("stopping playing all AV tags")
        playAvTagsJobRef.get()?.cancel()
        soundTagPlayer.stop()
    }

    override fun close() {
        soundTagPlayer.release()
        try {
            if (ttsPlayer.isCompleted) {
                ttsPlayer.getCompleted().close()
            } else {
                ttsPlayer.cancel()
            }
        } catch (e: Exception) {
            Timber.i(e, "ttsPlayer close()")
        }
        scope.cancel()
    }

    /**
     * Plays all [avTagList] items sequentially for [cardSide].
     */
    private suspend fun playAllAvTagsInternal(
        avTagList: List<AvTag>,
        cardSide: CardSide,
        isAutomaticPlayback: Boolean,
        epoch: Long,
        token: Long,
    ) {
        if (!isEnabled) return

        try {
            for ((index, avTag) in avTagList.withIndex()) {
                if (playbackEpoch.get() != epoch || !isEnabled) return
                Timber.d("playing AV Tag %d/%d", index + 1, avTagList.size)
                if (!play(avTag, isAutomaticPlayback)) {
                    Timber.d("stopping AV Tag playback early")
                    return
                }
            }
        } finally {
            // Notify completion only when this playback was not superseded or disabled (e.g. Replay / mute)
            if (playbackEpoch.get() == epoch && isEnabled) {
                onMediaGroupCompleted?.invoke(cardSide, token)
            }
        }
    }

    /**
     * Plays the provided [tag] and returns whether playback should continue
     * @return whether playback should continue: `true`: continue, `false`: stop playback
     */
    private suspend fun play(
        tag: AvTag,
        isAutomaticPlayback: Boolean,
    ): Boolean =
        withContext(dispatcher) {
            suspend fun play() {
                ensureActive()
                when (tag) {
                    is SoundOrVideoTag -> soundTagPlayer.play(tag, mediaErrorListener)
                    is TTSTag -> {
                        awaitTtsPlayer(isAutomaticPlayback)?.play(tag)?.error?.let {
                            mediaErrorListener.onTtsError(it, isAutomaticPlayback)
                        }
                    }
                }
                ensureActive()
            }

            try {
                play()
            } catch (e: MediaException) {
                when (e.continuationBehavior) {
                    STOP_MEDIA -> return@withContext false
                    CONTINUE_MEDIA -> return@withContext true
                    RETRY_MEDIA -> {
                        try {
                            Timber.i("retrying media")
                            play()
                            Timber.i("retry succeeded")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w(e, "retry media failed")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Unexpected media exception. Continuing")
            }
            return@withContext true
        }

    /** Whether the provided side has available media */
    fun hasMedia(displayAnswer: Boolean): Boolean = loadedAvTags?.let { if (displayAnswer) it.answer.any() else it.question.any() } ?: false

    private fun sideForReplay(side: SingleCardSide): CardSide =
        when (side) {
            SingleCardSide.BACK -> if (config.replayQuestion) CardSide.BOTH else CardSide.ANSWER
            SingleCardSide.FRONT -> CardSide.QUESTION
        }

    /**
     * Replays all sounds for [side], calling [onMediaGroupCompleted] when completed
     */
    suspend fun replayAll(side: SingleCardSide) = playAllForSide(sideForReplay(side), isAutomaticPlayback = false)

    private suspend fun awaitTtsPlayer(isAutomaticPlayback: Boolean): TtsPlayer? {
        val player =
            withTimeoutOrNull(TTS_PLAYER_TIMEOUT_MS) {
                ttsPlayer.await()
            }
        if (player == null) {
            Timber.v("timeout waiting for TTS Player")
            val error = AndroidTtsError.InitTimeout
            mediaErrorListener.onTtsError(error, isAutomaticPlayback)
        }
        return player
    }

    @NeedsTest("finish moves to next sound")
    fun onVideoFinished() {
        soundTagPlayer.videoPlayer.onVideoFinished()
    }

    @NeedsTest("pause starts automatic answer")
    fun onVideoPaused() {
        Timber.i("video paused")
        soundTagPlayer.videoPlayer.onVideoPaused()
    }

    companion object {
        private const val TTS_PLAYER_TIMEOUT_MS = 2_500L
    }
}

interface MediaErrorListener {
    @CheckResult
    fun onError(uri: Uri): MediaErrorBehavior

    @CheckResult
    fun onMediaPlayerError(
        mp: MediaPlayer?,
        which: Int,
        extra: Int,
        uri: Uri,
    ): MediaErrorBehavior

    fun onTtsError(
        error: TtsPlayer.TtsError,
        isAutomaticPlayback: Boolean,
    )
}

enum class MediaErrorBehavior {
    /** Stop playing media */
    STOP_MEDIA,

    /** Continue to the next media (if any) */
    CONTINUE_MEDIA,

    /** Retry the current media */
    RETRY_MEDIA,
}

/** An exception thrown when playing a sound, and how to continue playing sounds */
class MediaException : Exception {
    val continuationBehavior: MediaErrorBehavior
    constructor(errorHandling: MediaErrorBehavior) : super() {
        this.continuationBehavior = errorHandling
    }
    constructor(errorHandling: MediaErrorBehavior, exception: Exception) : super(exception) {
        this.continuationBehavior = errorHandling
    }
}
