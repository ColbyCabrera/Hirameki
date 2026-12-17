// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2023 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.cardviewer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.annotation.CheckResult
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.libanki.SoundOrVideoTag
import com.ichi2.anki.multimedia.getTagType
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Player for (`[sound:...]`): [SoundOrVideoTag]  */
class SoundTagPlayer(
    private val soundUriBase: String,
    val videoPlayer: VideoPlayer,
) {
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var isReleased = false
    private val releaseLock = Any()

    // MediaPlayer callbacks require a looper-backed thread, and MediaPlayer access must stay
    // on the same thread that created the instance.
    private val mediaPlayerThread =
        HandlerThread("SoundTagPlayer").apply {
            start()
        }
    private val mediaPlayerHandler = Handler(mediaPlayerThread.looper)

    private val music =
        AudioAttributes
            .Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .build()

    /**
     * AudioManager to request/release audio focus
     */
    private var audioManager: AudioManager =
        AnkiDroidApp.instance.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // the same instance of an AudioFocusRequest must be used to cancel focus
    private val audioFocusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(music)
            .build()
    }

    /**
     * @throws MediaException if the file does not exist, or if media playing fails
     * @param mediaErrorListener handles a sound error and returns how to continue playing sounds
     */
    suspend fun play(
        tag: SoundOrVideoTag,
        mediaErrorListener: MediaErrorListener?,
    ) {
        val tagType = tag.getType()
        suspendCancellableCoroutine { continuation ->
            Timber.d("Playing SoundOrVideoTag")
            when (tagType) {
                SoundOrVideoTag.Type.AUDIO ->
                    postToMediaPlayerThread(continuation) {
                        playSound(continuation, tag, mediaErrorListener)
                    }

                SoundOrVideoTag.Type.VIDEO -> playVideo(continuation, tag)
            }
        }
    }

    @VisibleForTesting(otherwise = VisibleForTesting.NONE)
    fun playVideo(
        continuation: CancellableContinuation<Unit>,
        tag: SoundOrVideoTag,
    ) {
        Timber.d("Playing video")
        videoPlayer.playVideo(continuation, tag)
    }

    private fun playSound(
        continuation: CancellableContinuation<Unit>,
        tag: SoundOrVideoTag,
        mediaErrorListener: MediaErrorListener?,
    ) {
        requireNewMediaPlayer().apply {
            continuation.invokeOnCancellation {
                Timber.i("stopping MediaPlayer due to cancellation")
                this@SoundTagPlayer.stop()
            }
            setOnCompletionListener {
                Timber.v("finished playing SoundOrVideoTag successfully")
                abandonAudioFocus()
                // guard against a potential issue: task cancellation
                if (!continuation.isCompleted) {
                    continuation.resume(Unit)
                }
            }
            val tagUri = tag.filename.toUri()
            val soundUri =
                if (tagUri.scheme != null) {
                    tagUri
                } else {
                    (soundUriBase + Uri.encode(tag.filename)).toUri()
                }
            setAudioAttributes(music)
            setOnErrorListener { mp, what, extra ->
                Timber.w("Media error %d", what)
                abandonAudioFocus()
                val continuationBehavior =
                    mediaErrorListener?.onMediaPlayerError(mp, what, extra, soundUri)
                        ?: MediaErrorBehavior.CONTINUE_MEDIA
                // 15103: setOnErrorListener can be invoked after task cancellation
                if (!continuation.isCompleted) {
                    continuation.resumeWithException(MediaException(continuationBehavior))
                }
                true // do not call onCompletionListen
            }

            try {
                awaitSetDataSource(soundUri.toString())
            } catch (e: Exception) {
                if (continuation.isCompleted) {
                    return
                }
                val continuationBehavior =
                    mediaErrorListener?.onError(soundUri) ?: MediaErrorBehavior.CONTINUE_MEDIA
                val exception = MediaException(continuationBehavior, e)
                return continuation.resumeWithException(exception)
            }

            if (continuation.isCompleted) {
                return
            }

            if (requestAudioFocus() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                if (continuation.isCompleted) {
                    abandonAudioFocus()
                    return
                }
                Timber.d("starting sound tag")
                start()
            } else {
                Timber.d("unable to get audio focus, cancelling work")
                if (!continuation.isCompleted) {
                    continuation.cancel()
                }
            }
        }
    }

    /**
     * Releases the media players.
     */
    fun release() {
        runOnMediaPlayerThreadBlocking {
            Timber.d("Releasing sounds and abandoning audio focus")
            mediaPlayer?.let {
                // Required to remove warning: "mediaplayer went away with unhandled events"
                // https://stackoverflow.com/questions/9609479/android-mediaplayer-went-away-with-unhandled-events
                it.reset()
                it.release()
                mediaPlayer = null
            }
            abandonAudioFocus()
            isReleased = true
        }

        synchronized(releaseLock) {
            if (mediaPlayerThread.isAlive) {
                mediaPlayerThread.quitSafely()
            }
        }
    }

    fun stop() {
        postOnMediaPlayerThread {
            try {
                mediaPlayer?.stop()
            } catch (e: Exception) {
                Timber.w(e, "stopSounds()")
            }
            abandonAudioFocus()
        }
    }

    /**
     * Produces a usable [MediaPlayer], either creating a new instance or resetting the current
     * instance
     */
    private fun requireNewMediaPlayer(): MediaPlayer {
        if (mediaPlayer == null) {
            Timber.d("Creating media player for playback")
            // PERF: see if this is slow, maybe move to a task on instantiation
            mediaPlayer = MediaPlayer()
        } else {
            Timber.d("Resetting media for playback")
            mediaPlayer!!.reset()
        }
        return mediaPlayer!!
    }

    /**
     * @throws IllegalStateException if the sound player is in an invalid state
     * @throws java.io.FileNotFoundException file is not found
     * @throws java.io.IOException: Prepare failed.: status=0x1
     */
    private fun MediaPlayer.awaitSetDataSource(uri: String) {
        setDataSource(uri)
        prepare()
    }

    @CheckResult
    private fun requestAudioFocus(): Int {
        Timber.d("Requesting audio focus")
        return audioManager.requestAudioFocus(audioFocusRequest)
    }

    private fun abandonAudioFocus(): Int {
        Timber.d("Abandoning audio focus")
        return audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }

    private fun postToMediaPlayerThread(
        continuation: CancellableContinuation<Unit>,
        action: () -> Unit,
    ) {
        if (Looper.myLooper() == mediaPlayerHandler.looper) {
            if (isReleased) {
                if (!continuation.isCompleted) {
                    continuation.resumeWithException(IllegalStateException("SoundTagPlayer released"))
                }
                return
            }

            action()
            return
        }

        val isPosted =
            synchronized(releaseLock) {
                if (isReleased) {
                    false
                } else {
                    mediaPlayerHandler.post {
                        if (isReleased) {
                            if (!continuation.isCompleted) {
                                continuation.resumeWithException(IllegalStateException("SoundTagPlayer released"))
                            }
                            return@post
                        }

                        action()
                    }
                }
            }

        if (!isPosted) {
            if (!continuation.isCompleted) {
                val exception =
                    if (isReleased) {
                        IllegalStateException("SoundTagPlayer released")
                    } else {
                        IllegalStateException("SoundTagPlayer thread unavailable")
                    }
                continuation.resumeWithException(exception)
            }
        }
    }

    /**
     * Posts [action] onto the single FIFO media thread without blocking the caller.
     * Any subsequent play posted to [mediaPlayerHandler] is guaranteed to run after [action].
     */
    private fun postOnMediaPlayerThread(action: () -> Unit) {
        if (isReleased) return
        if (Looper.myLooper() == mediaPlayerHandler.looper) {
            action()
            return
        }
        synchronized(releaseLock) {
            if (isReleased) return
            mediaPlayerHandler.post {
                if (!isReleased) action()
            }
        }
    }

    private fun runOnMediaPlayerThreadBlocking(action: () -> Unit) {
        if (isReleased) {
            return
        }

        if (Looper.myLooper() == mediaPlayerHandler.looper) {
            if (isReleased) {
                return
            }

            action()
            return
        }

        val completionLatch = CountDownLatch(1)
        var failure: Throwable? = null
        val isPosted =
            synchronized(releaseLock) {
                if (isReleased) {
                    false
                } else {
                    mediaPlayerHandler.post {
                        try {
                            if (isReleased) {
                                return@post
                            }

                            action()
                        } catch (e: Throwable) {
                            failure = e
                        } finally {
                            completionLatch.countDown()
                        }
                    }
                }
            }

        if (!isPosted) {
            check(isReleased) { "SoundTagPlayer thread unavailable" }
            return
        }

        var interrupted = false
        while (true) {
            try {
                completionLatch.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
        failure?.let { throw it }
    }
}

suspend fun SoundOrVideoTag.getType(): SoundOrVideoTag.Type = getTagType(withCol { media.dir })
