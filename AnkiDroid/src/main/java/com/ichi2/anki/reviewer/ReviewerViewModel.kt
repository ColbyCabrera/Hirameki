// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2011 Kostas Spyropoulos <inigo.aldana@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2014 Bruno Romero de Azevedo <brunodea@inf.ufsm.br>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Brayan Oliveira <brayandso.dev@gmail.com>

package com.ichi2.anki.reviewer

import android.app.Application
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import anki.collection.OpChangesAfterUndo
import anki.scheduler.CardAnswer
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.R
import com.ichi2.anki.cardviewer.CardMediaPlayer
import com.ichi2.anki.cardviewer.CardSoundConfig
import com.ichi2.anki.cardviewer.MediaErrorBehavior
import com.ichi2.anki.cardviewer.MediaErrorListener
import com.ichi2.anki.cardviewer.SingleCardSide
import com.ichi2.anki.cardviewer.TypeAnswer
import com.ichi2.anki.dialogs.compose.TagsState
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.libanki.AvTag
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.libanki.CardId
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.Sound
import com.ichi2.anki.libanki.Tags
import com.ichi2.anki.libanki.TemplateManager.TemplateRenderContext.TemplateRenderOutput
import com.ichi2.anki.libanki.TtsPlayer
import com.ichi2.anki.libanki.sched.CurrentQueueState
import com.ichi2.anki.libanki.undoAvailable
import com.ichi2.anki.multimedia.expandSounds
import com.ichi2.anki.observability.undoableOp
import com.ichi2.anki.pages.PostRequestBridge
import com.ichi2.anki.pages.PostRequestHandler
import com.ichi2.anki.pages.PostRequestUri
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.previewer.bodyClassForCardOrd
import com.ichi2.anki.reviewer.card.CardDisplay
import com.ichi2.anki.servicelayer.NoteService
import com.ichi2.anki.utils.CollectionPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.ankiweb.rsdroid.BackendException
import timber.log.Timber
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

sealed class MediaError(
    open val message: String,
) {
    data class PlaybackError(
        val uri: Uri,
        override val message: String,
    ) : MediaError(message)

    data class TtsError(
        val error: TtsPlayer.TtsError,
        override val message: String,
    ) : MediaError(message)
}

sealed interface CardPhase {
    data object Loading : CardPhase

    data object Finished : CardPhase

    sealed interface Active : CardPhase {
        val cardDisplayIndex: Long
        val queue: CurrentQueueState
        val card: Card get() = queue.topCard
    }

    data class Question(
        override val cardDisplayIndex: Long,
        override val queue: CurrentQueueState,
    ) : Active

    data class Answer(
        override val cardDisplayIndex: Long,
        override val queue: CurrentQueueState,
    ) : Active
}

data class ReviewerState(
    val phase: CardPhase = CardPhase.Loading,
    val newCount: Int = 0,
    val learnCount: Int = 0,
    val reviewCount: Int = 0,
    val chosenAnswer: String = "",
    val answerFeedback: AnswerFeedback? = null,
    val questionHtml: String = "",
    val answerHtml: String = "",
    val bodyClass: String = "",
    val baseUrl: String = "",
    val nextTimes: List<String> = List(4) { "" },
    val showTypeInAnswer: Boolean = false,
    val typedAnswerIsNumber: Boolean = false,
    val typedAnswer: String = "",
    val isMarked: Boolean = false,
    val flag: Int = 0,
    val isMediaAutoplayEnabled: Boolean = false,
    val mediaDirectory: File? = null,
    val isWhiteboardEnabled: Boolean = false,
    val isVoicePlaybackEnabled: Boolean = false,
    val mediaError: MediaError? = null,
    val answerButtonsAppearance: AnswerButtonsAppearance = AnswerButtonsAppearance(),
) {
    val cardDisplayIndex: Long
        get() = (phase as? CardPhase.Active)?.cardDisplayIndex ?: 0L
    val isAnswerShown: Boolean
        get() = phase is CardPhase.Answer
    val isFinished: Boolean
        get() = phase is CardPhase.Finished
    val cardDisplay: CardDisplay
        get() = CardDisplay(cardDisplayIndex, isAnswerShown, questionHtml, answerHtml, bodyClass, baseUrl)
}

data class AnswerFeedback(
    val rating: CardAnswer.Rating,
    val id: String = UUID.randomUUID().toString(),
)

data class ReviewerJavascriptCommand(
    val id: Int,
    val script: String,
)

private const val MAX_PENDING_JAVASCRIPT_COMMANDS = 16

sealed class ReviewerEvent {
    object ShowAnswer : ReviewerEvent()

    data class RateCard(
        val rating: CardAnswer.Rating,
    ) : ReviewerEvent()

    object LoadInitialCard : ReviewerEvent()

    data class OnTypedAnswerChanged(
        val newText: String,
    ) : ReviewerEvent()

    object ToggleMark : ReviewerEvent()

    data class SetFlag(
        val flag: Int,
    ) : ReviewerEvent()

    data class LinkClicked(
        val url: String,
    ) : ReviewerEvent()

    data class PlayAudio(
        val side: String,
        val index: Int,
    ) : ReviewerEvent()

    object EditCard : ReviewerEvent()

    object BuryCard : ReviewerEvent()

    object SuspendCard : ReviewerEvent()

    object UnanswerCard : ReviewerEvent()

    object ReloadCard : ReviewerEvent()

    object Redo : ReviewerEvent()

    object ToggleWhiteboard : ReviewerEvent()

    data class OnWhiteboardStateChanged(
        val enabled: Boolean,
    ) : ReviewerEvent()

    object EditTags : ReviewerEvent()

    object DeleteNote : ReviewerEvent()

    object RescheduleCard : ReviewerEvent()

    object DismissSetDueDateDialog : ReviewerEvent()

    data class SetDueDateConfirmed(
        val count: Int,
    ) : ReviewerEvent()

    object ReplayMedia : ReviewerEvent()

    object ToggleVoicePlayback : ReviewerEvent()

    data class OnVoicePlaybackStateChanged(
        val enabled: Boolean,
    ) : ReviewerEvent()

    object DeckOptions : ReviewerEvent()

    object MediaErrorHandled : ReviewerEvent()

    object AnswerFeedbackShown : ReviewerEvent()

    object Undo : ReviewerEvent()

    /** Runs [script] in the card's WebView, e.g. to reveal a hint or run a user action. */
    data class RunCardScript(
        val script: String,
    ) : ReviewerEvent()
}

sealed class ReviewerEffect {
    data class NavigateToEditCard(
        val cardId: CardId,
    ) : ReviewerEffect()

    object NavigateToDeckPicker : ReviewerEffect()

    data class ShowSnackbar(
        val message: String,
    ) : ReviewerEffect()

    object PerformRedo : ReviewerEffect()

    object ToggleWhiteboard : ReviewerEffect()

    data class ShowDeleteNoteDialog(
        val card: Card,
    ) : ReviewerEffect()

    data class ReplayMedia(
        val card: Card,
    ) : ReviewerEffect()

    object ToggleVoicePlayback : ReviewerEffect()

    object NavigateToDeckOptions : ReviewerEffect()

    data class ShowTimeboxReachedDialog(
        val timebox: Collection.TimeboxReached,
    ) : ReviewerEffect()

    data class ShowMissingUserActionDialog(
        val actionNumber: String,
    ) : ReviewerEffect()
}

private val UNSIGNED_NUMBER = Regex("""\d+([.,]\d*)?""")

// Compose has no signed number keyboard, so a negative answer keeps the text keyboard, which has a minus key.
// fromHtml keeps line breaks and block boundaries as whitespace, so "1<br>2" is not read as "12".
internal fun isUnsignedNumber(answer: String?): Boolean =
    answer != null &&
        UNSIGNED_NUMBER.matches(HtmlCompat.fromHtml(answer, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim())

/**
 * Whether the backend refused an answer because the reviewer's queue state is out of date, rather
 * than because of a real fault. Nothing was recorded, so the recovery is to show the queue's current
 * top card.
 *
 * The backend has no typed error for these, so this matches the messages of rslib's
 * `scheduler/answering` ("card was modified") and `scheduler/queue` ("not at top of queue").
 * ReviewerViewModelTest checks both against the real backend, so a reworded message fails a test.
 */
internal fun BackendException.isStaleQueueAnswer(): Boolean {
    val text = message ?: return false
    return text.contains("card was modified", ignoreCase = true) ||
        text.contains("not at top of queue", ignoreCase = true)
}

class ReviewerViewModel(
    app: Application,
    private val dispatcher: CoroutineDispatcher = ioDispatcher,
) : AndroidViewModel(app),
    PostRequestHandler {
    var jsApi: com.ichi2.anki.AnkiDroidJsAPI? = null

    private val _state =
        MutableStateFlow(
            ReviewerState(answerButtonsAppearance = AnswerButtonsAppearance.fromPrefs()),
        )
    val state: StateFlow<ReviewerState> = _state.asStateFlow()

    internal val currentCard: Card?
        get() = (_state.value.phase as? CardPhase.Active)?.card

    internal val currentQueueState: CurrentQueueState?
        get() = (_state.value.phase as? CardPhase.Active)?.queue

    private val _effect = MutableSharedFlow<ReviewerEffect>(extraBufferCapacity = 64)
    val effect: SharedFlow<ReviewerEffect> = _effect.asSharedFlow()

    private val _evalCommand = MutableStateFlow<List<ReviewerJavascriptCommand>>(emptyList())
    val evalCommand: StateFlow<List<ReviewerJavascriptCommand>> = _evalCommand.asStateFlow()

    // Tags dialog state
    private val _tagsState = MutableStateFlow<TagsState>(TagsState.Loading)
    val tagsState: StateFlow<TagsState> = _tagsState.asStateFlow()

    private val _currentNoteTags = MutableStateFlow<Set<String>>(emptySet())
    val currentNoteTags: StateFlow<Set<String>> = _currentNoteTags.asStateFlow()

    private val _deckTags = MutableStateFlow<Set<String>>(emptySet())
    val deckTags: StateFlow<Set<String>> = _deckTags.asStateFlow()

    private val _filterByDeck = MutableStateFlow(true)
    val filterByDeck: StateFlow<Boolean> = _filterByDeck.asStateFlow()

    private val _showTagsDialog = MutableStateFlow(false)
    val showTagsDialog: StateFlow<Boolean> = _showTagsDialog.asStateFlow()

    private val _setDueDateCardId = MutableStateFlow<Long?>(null)
    val setDueDateCardId: StateFlow<Long?> = _setDueDateCardId.asStateFlow()

    private val _flowOfDeleteResult = MutableSharedFlow<Int>(extraBufferCapacity = 64)
    val flowOfDeleteResult: SharedFlow<Int> = _flowOfDeleteResult.asSharedFlow()
    private val nextJavascriptCommandId = AtomicInteger(0)
    internal val typeAnswer = TypeAnswer.createInstance(app.sharedPrefs())
    private val _autoAdvanceSignals = MutableSharedFlow<AutoAdvanceSignal>(extraBufferCapacity = 64)
    val autoAdvanceSignals: SharedFlow<AutoAdvanceSignal> = _autoAdvanceSignals.asSharedFlow()

    // Actor-only state (declared before init so UnconfinedTestDispatcher sees initialized values).
    private var nextDisplayIndex = 0L
    private var autoAdvanceWaitsForAudio = true

    internal val cardMediaPlayer: CardMediaPlayer =
        CardMediaPlayer(
            javascriptEvaluator = { script ->
                enqueueJavascriptCommand(script)
            },
            mediaErrorListener =
                object : MediaErrorListener {
                    override fun onError(uri: Uri): MediaErrorBehavior {
                        Timber.w("Error playing media: %s", uri)
                        val message = getApplication<Application>().getString(R.string.media_load_failed)
                        _state.update { it.copy(mediaError = MediaError.PlaybackError(uri, message)) }
                        return MediaErrorBehavior.CONTINUE_MEDIA
                    }

                    override fun onMediaPlayerError(
                        mp: MediaPlayer?,
                        which: Int,
                        extra: Int,
                        uri: Uri,
                    ): MediaErrorBehavior {
                        Timber.w("Error playing media: %s", uri)
                        val message = getApplication<Application>().getString(R.string.media_load_failed)
                        _state.update { it.copy(mediaError = MediaError.PlaybackError(uri, message)) }
                        return MediaErrorBehavior.CONTINUE_MEDIA
                    }

                    override fun onTtsError(
                        error: TtsPlayer.TtsError,
                        isAutomaticPlayback: Boolean,
                    ) {
                        Timber.w("TTS error: %s", error)
                        if (!isAutomaticPlayback) {
                            val message = getApplication<Application>().getString(R.string.tts_playback_failed)
                            _state.update { it.copy(mediaError = MediaError.TtsError(error, message)) }
                        }
                    }
                },
            dispatcher = dispatcher,
        ).apply {
            setOnMediaGroupCompletedWithTokenListener { playedSide, token ->
                val side = if (playedSide == CardSide.BOTH) CardSide.ANSWER else playedSide
                _autoAdvanceSignals.tryEmit(AutoAdvanceSignal.MediaFinished(side, token))
            }
        }

    /** Single FIFO queue serializing all card lifecycle mutations on [dispatcher]. */
    private val cardActions = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private fun enqueue(action: suspend () -> Unit) {
        cardActions.trySend(action)
    }

    private fun signalSideShown(
        side: CardSide,
        autoplaysMedia: Boolean,
        token: Long,
    ) {
        _autoAdvanceSignals.tryEmit(
            AutoAdvanceSignal.SideShown(
                side = side,
                waitsForMedia = autoplaysMedia && autoAdvanceWaitsForAudio,
                token = token,
            ),
        )
    }

    init {
        viewModelScope.launch(dispatcher) {
            for (action in cardActions) {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e, "Reviewer card action failed")
                }
            }
        }
        onEvent(ReviewerEvent.LoadInitialCard)
    }

    override fun onCleared() {
        cardMediaPlayer.close()
    }

    fun onJavascriptCommandConsumed(commandId: Int) {
        _evalCommand.update { commands ->
            commands.filterNot { it.id == commandId }
        }
    }

    private fun enqueueJavascriptCommand(script: String) {
        _evalCommand.update { commands ->
            (
                commands +
                    ReviewerJavascriptCommand(
                        nextJavascriptCommandId.incrementAndGet(),
                        script,
                    )
            ).takeLast(MAX_PENDING_JAVASCRIPT_COMMANDS)
        }
    }

    private fun clearPendingJavascriptCommands() {
        _evalCommand.value = emptyList()
    }

    override suspend fun handlePostRequest(
        uri: PostRequestUri,
        bytes: ByteArray,
    ): ByteArray =
        uri.backendMethodName?.let { path ->
            when {
                path.startsWith("jsapi/") -> {
                    val api =
                        checkNotNull(jsApi) { "jsApi must be set before handling jsapi/ requests" }
                    api.handleJsApiRequest(
                        path.substring("jsapi/".length),
                        bytes,
                        returnDefaultValues = false,
                    )
                }

                path == "i18nResources" -> withCol { i18nResourcesRaw(bytes) }
                else -> throw IllegalArgumentException("Unhandled Anki request: $uri")
            }
        } ?: uri.jsApiMethodName?.let { method ->
            val api =
                checkNotNull(jsApi) { "jsApi must be set before handling jsapi/ requests" }
            api.handleJsApiRequest(
                method,
                bytes,
                returnDefaultValues = false,
            )
        } ?: throw IllegalArgumentException("Unhandled POST request: $uri")

    /** Reloads answer bar settings from [Prefs] when [Reviewer] is recreated after Settings. */
    fun refreshAnswerButtonsAppearance() {
        val latest = AnswerButtonsAppearance.fromPrefs()
        _state.update {
            if (it.answerButtonsAppearance == latest) it else it.copy(answerButtonsAppearance = latest)
        }
    }

    fun onEvent(event: ReviewerEvent) {
        when (event) {
            is ReviewerEvent.ShowAnswer -> showAnswer()
            is ReviewerEvent.RateCard -> rateCard(event.rating)
            is ReviewerEvent.LoadInitialCard ->
                enqueue {
                    withCol { startTimebox() }
                    loadCard(forceNewPresentation = true)
                }

            is ReviewerEvent.OnTypedAnswerChanged -> onTypedAnswerChanged(event.newText)
            is ReviewerEvent.ToggleMark -> toggleMark()
            is ReviewerEvent.SetFlag -> setFlag(event.flag)
            is ReviewerEvent.LinkClicked -> linkClicked(event.url)
            is ReviewerEvent.PlayAudio -> playAudio(event.side, event.index)
            is ReviewerEvent.UnanswerCard -> unanswerCard()
            is ReviewerEvent.EditCard -> editCard()
            is ReviewerEvent.BuryCard -> buryCard()
            is ReviewerEvent.SuspendCard -> suspendCard()
            is ReviewerEvent.ReloadCard -> reloadCard()
            is ReviewerEvent.Redo -> redo()
            is ReviewerEvent.ToggleWhiteboard -> toggleWhiteboard()
            is ReviewerEvent.OnWhiteboardStateChanged -> onWhiteboardStateChanged(event.enabled)
            is ReviewerEvent.EditTags -> editTags()
            is ReviewerEvent.DeleteNote -> deleteNote()
            is ReviewerEvent.RescheduleCard -> rescheduleCard()
            is ReviewerEvent.DismissSetDueDateDialog -> dismissSetDueDateDialog()
            is ReviewerEvent.SetDueDateConfirmed -> setDueDateConfirmed(event.count)
            is ReviewerEvent.ReplayMedia -> replayMedia()
            is ReviewerEvent.ToggleVoicePlayback -> toggleVoicePlayback()
            is ReviewerEvent.OnVoicePlaybackStateChanged -> onVoicePlaybackStateChanged(event.enabled)
            is ReviewerEvent.DeckOptions -> deckOptions()
            is ReviewerEvent.MediaErrorHandled -> onMediaErrorHandled()
            is ReviewerEvent.AnswerFeedbackShown -> onAnswerFeedbackShown()
            is ReviewerEvent.Undo -> undoAction()
            is ReviewerEvent.RunCardScript -> enqueueJavascriptCommand(event.script)
        }
    }

    private fun onMediaErrorHandled() {
        _state.update { it.copy(mediaError = null) }
    }

    private fun deckOptions() {
        _effect.tryEmit(ReviewerEffect.NavigateToDeckOptions)
    }

    private fun onVoicePlaybackStateChanged(enabled: Boolean) {
        _state.update { it.copy(isVoicePlaybackEnabled = enabled) }
    }

    private fun toggleVoicePlayback() {
        _effect.tryEmit(ReviewerEffect.ToggleVoicePlayback)
    }

    private fun replayMedia() {
        val active = _state.value.phase as? CardPhase.Active ?: return
        val side = if (active is CardPhase.Answer) SingleCardSide.BACK else SingleCardSide.FRONT
        cardMediaPlayer.enqueueReplayAll(side, token = active.cardDisplayIndex)
    }

    private fun rescheduleCard() {
        val card = currentCard ?: return
        _setDueDateCardId.value = card.id
    }

    private fun dismissSetDueDateDialog() {
        _setDueDateCardId.value = null
    }

    private fun setDueDateConfirmed(count: Int) {
        val message = TR.schedulingSetDueDateDone(count)
        _effect.tryEmit(ReviewerEffect.ShowSnackbar(message))
        _setDueDateCardId.value = null
        reloadCard()
    }

    private fun deleteNote() {
        val card = currentCard ?: return
        _effect.tryEmit(ReviewerEffect.ShowDeleteNoteDialog(card))
    }

    fun confirmDeleteNote(cardId: CardId? = currentCard?.id) {
        val targetCardId = cardId ?: return
        enqueue {
            cardMediaPlayer.stop()
            val deletedCount =
                undoableOp(this@ReviewerViewModel) {
                    removeNotes(cardIds = listOf(targetCardId))
                }.count
            if (deletedCount > 0) {
                loadCard(forceNewPresentation = true)
                _flowOfDeleteResult.tryEmit(deletedCount)
            }
        }
    }

    fun undoDelete() {
        undoAction()
    }

    private fun undoAction() {
        enqueue {
            // undo() throws if there is nothing to undo, e.g. from a gesture bound to Undo
            val changes =
                undoableOp(this@ReviewerViewModel) {
                    if (undoAvailable()) undo() else OpChangesAfterUndo.getDefaultInstance()
                }
            if (changes.operation.isEmpty()) {
                _effect.tryEmit(ReviewerEffect.ShowSnackbar(TR.actionsNothingToUndo()))
                return@enqueue
            }
            loadCard(forceNewPresentation = true)
        }
    }

    private fun editTags() {
        currentCard ?: return
        viewModelScope.launch {
            loadTagsForCurrentCard()
            _showTagsDialog.value = true
        }
    }

    private suspend fun loadTagsForCurrentCard() {
        val card = currentCard ?: return
        _tagsState.value = TagsState.Loading

        withCol {
            val note = card.note(this)
            val allTags = this.tags.all().sorted()
            _currentNoteTags.value = note.tags.toSet()
            _tagsState.value = TagsState.Loaded(allTags)

            // Load tags specific to the current deck for filtering
            // Use findNotes with deck query for efficiency instead of iterating over all cards
            val deckName = this.decks.name(card.did)
            val escapedDeckName = deckName.replace("\"", "\\\"")
            val noteIds = this.findNotes("deck:\"$escapedDeckName\"")

            // Limit to 1000 notes to prevent extremely slow loads for massive decks
            val tagsInDeck = mutableSetOf<String>()
            for (noteId in noteIds.take(10000)) {
                val deckNote = this.getNote(noteId)
                tagsInDeck.addAll(deckNote.tags)
            }
            _deckTags.value = tagsInDeck
        }
    }

    fun setFilterByDeck(filterByDeck: Boolean) {
        _filterByDeck.value = filterByDeck
    }

    fun dismissTagsDialog() {
        _showTagsDialog.value = false
    }

    fun updateNoteTags(newTags: Set<String>) {
        val card = currentCard ?: return
        enqueue {
            withCol {
                val note = card.note(this)
                note.setTagsFromStr(this, newTags.joinToString(" "))
                updateNote(note)
            }
            _currentNoteTags.value = newTags
            _showTagsDialog.value = false
            // Reload card to update UI (e.g., marked state if "marked" tag changed)
            loadCard(forceNewPresentation = false)
        }
    }

    /**
     * Registers a new tag in the collection by expanding it in the tag hierarchy.
     * Ensures the tag exists and is expanded via [Tags.setCollapsed] using [withCol], then
     * refreshes the available tags without flashing [TagsState.Loading] or rescanning deck notes.
     * It does not directly attach the tag to the current note.
     */
    fun registerNewTag(tag: String) {
        viewModelScope.launch {
            val allTags =
                withCol {
                    this.tags.setCollapsed(tag, collapsed = false)
                    this.tags.all().sorted()
                }
            _tagsState.value = TagsState.Loaded(allTags)
        }
    }

    private fun onWhiteboardStateChanged(enabled: Boolean) {
        _state.update { it.copy(isWhiteboardEnabled = enabled) }
    }

    private fun toggleWhiteboard() {
        _effect.tryEmit(ReviewerEffect.ToggleWhiteboard)
    }

    private fun redo() {
        _effect.tryEmit(ReviewerEffect.PerformRedo)
    }

    private fun editCard() {
        val card = currentCard ?: return
        clearPendingJavascriptCommands()
        _effect.tryEmit(ReviewerEffect.NavigateToEditCard(card.id))
    }

    private fun linkClicked(url: String) {
        val match = Sound.AV_PLAYLINK_RE.find(url)
        if (match != null) {
            val (side, indexString) = match.destructured
            val index = indexString.toInt()
            onEvent(ReviewerEvent.PlayAudio(side, index))
            return
        }

        when {
            url.startsWith("videoended:") -> {
                onVideoFinished()
                return
            }

            url.startsWith("videopause:") -> {
                onVideoPaused()
                return
            }

            url.startsWith(MISSING_USER_ACTION_PREFIX) -> {
                val actionNumber = url.removePrefix(MISSING_USER_ACTION_PREFIX)
                _effect.tryEmit(ReviewerEffect.ShowMissingUserActionDialog(actionNumber))
                return
            }
        }

        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            // A card's link is arbitrary: no app may handle it (ActivityNotFoundException), or the
            // app which does may refuse us (SecurityException). Neither should close the reviewer.
            Timber.w(e, "Could not open card link %s", url)
            val message = getApplication<Application>().getString(R.string.activity_start_failed)
            _effect.tryEmit(ReviewerEffect.ShowSnackbar(message))
        }
    }

    fun onVideoFinished() = cardMediaPlayer.onVideoFinished()

    fun onVideoPaused() = cardMediaPlayer.onVideoPaused()

    private fun playAudio(
        side: String,
        index: Int,
    ) {
        if (_state.value.phase !is CardPhase.Active) return
        val cardSide =
            when (side) {
                "q" -> CardSide.QUESTION
                "a" -> CardSide.ANSWER
                else -> return
            }
        cardMediaPlayer.enqueuePlayAt(cardSide, index)
    }

    private fun reloadCard() = enqueue { loadCard(forceNewPresentation = false) }

    private fun onTypedAnswerChanged(newText: String) {
        _state.update { it.copy(typedAnswer = newText) }
    }

    /**
     * Refreshes the displayed card from the queue on the actor and suspends until complete.
     * Used by [com.ichi2.anki.Reviewer.updateCurrentCard] on external collection mutations; keeps
     * [ReviewerState.cardDisplayIndex] when the same card still leads the queue (#285).
     */
    internal suspend fun loadCardSuspend() {
        val done = CompletableDeferred<Unit>()
        val sent =
            cardActions.trySend {
                try {
                    loadCard(forceNewPresentation = false)
                    done.complete(Unit)
                } catch (e: Throwable) {
                    done.completeExceptionally(e)
                    throw e
                }
            }
        if (sent.isSuccess) {
            done.await()
        } else {
            done.cancel()
        }
    }

    private data class PreparedCard(
        val queue: CurrentQueueState,
        val questionHtml: String,
        val answerHtml: String,
        val questionAvTags: List<AvTag>,
        val answerAvTags: List<AvTag>,
        val soundConfig: CardSoundConfig,
        val isMarked: Boolean,
        val flag: Int,
        val mediaDirectory: File,
        val waitForAudio: Boolean,
    )

    private suspend fun loadCard(forceNewPresentation: Boolean) {
        val previousActive = _state.value.phase as? CardPhase.Active
        val showAudioPlayButtons = !CollectionPreferences.getHidePlayAudioButtons()
        val previousConfig = if (cardMediaPlayer.hasConfig) cardMediaPlayer.config else null

        val prepared =
            withCol {
                val queue = sched.currentQueueState() ?: return@withCol null
                val card = queue.topCard
                val note = card.note(this)
                typeAnswer.updateInfo(this, card, getApplication<Application>().resources)
                val renderOutput = card.renderOutput(this, reload = true)
                val questionHtml = typeAnswer.filterQuestion(renderOutput.questionText)
                val answerHtml = typeAnswer.filterAnswer(renderOutput.answerText)
                val autoPlay = card.autoplay(this)
                val soundConfig =
                    if (previousConfig != null && previousConfig.appliesTo(card) && autoPlay == previousConfig.autoplay) {
                        previousConfig
                    } else {
                        CardSoundConfig.create(this, card)
                    }
                PreparedCard(
                    queue = queue,
                    questionHtml = processHtml(questionHtml, renderOutput, this, showAudioPlayButtons),
                    answerHtml = processHtml(answerHtml, renderOutput, this, showAudioPlayButtons),
                    questionAvTags = renderOutput.questionAvTags,
                    answerAvTags = renderOutput.answerAvTags,
                    soundConfig = soundConfig,
                    isMarked = note.hasTag(this, "marked"),
                    flag = card.userFlag(),
                    mediaDirectory = media.dir,
                    waitForAudio = decks.configDictForDeckId(card.did).waitForAudio,
                )
            }

        if (prepared == null) {
            publishFinished()
            return
        }

        val queue = prepared.queue
        val card = queue.topCard
        // #285: if Set Due Date, note edits, or a newly due card changed which card leads the
        // queue, present the new leading card as a fresh card instead of keeping the old card.
        val isSameCardReload = !forceNewPresentation && previousActive?.card?.id == card.id
        if (isSameCardReload) {
            card.timerStarted = previousActive.card.timerStarted
        }
        // Keep in-flight question audio and auto-advance wait intact when a same-card refresh
        // (e.g. Reviewer.onCollectionLoaded right after init) finds unchanged Question media.
        val preservePlayback =
            isSameCardReload &&
                previousActive is CardPhase.Question &&
                cardMediaPlayer.hasSameMedia(
                    prepared.questionAvTags,
                    prepared.answerAvTags,
                    prepared.soundConfig,
                )

        clearPendingJavascriptCommands()
        val displayIndex = if (isSameCardReload) previousActive.cardDisplayIndex else ++nextDisplayIndex
        autoAdvanceWaitsForAudio = prepared.waitForAudio
        if (!preservePlayback) {
            cardMediaPlayer.setCardMedia(prepared.questionAvTags, prepared.answerAvTags, prepared.soundConfig)
        }

        _state.update {
            it.copy(
                phase = CardPhase.Question(displayIndex, queue),
                mediaError = null,
                newCount = queue.counts.new,
                learnCount = queue.counts.lrn,
                reviewCount = queue.counts.rev,
                questionHtml = prepared.questionHtml,
                answerHtml = prepared.answerHtml,
                bodyClass = bodyClassForCardOrd(card.ord, nightMode = false),
                baseUrl = PostRequestBridge.BASE_URL,
                showTypeInAnswer = typeAnswer.correct != null,
                typedAnswerIsNumber = isUnsignedNumber(typeAnswer.correct),
                nextTimes = List(4) { "" },
                chosenAnswer = "",
                typedAnswer = "",
                isMarked = prepared.isMarked,
                flag = prepared.flag,
                isMediaAutoplayEnabled = prepared.soundConfig.autoplay,
                mediaDirectory = prepared.mediaDirectory,
            )
        }

        queue.timeboxReached?.let { _effect.tryEmit(ReviewerEffect.ShowTimeboxReachedDialog(it)) }
        if (!preservePlayback) {
            signalSideShown(CardSide.QUESTION, autoplaysMedia = !isSameCardReload, token = displayIndex)
            if (!isSameCardReload) {
                cardMediaPlayer.enqueueAutoplay(CardSide.QUESTION, token = displayIndex)
            }
        }
    }

    private fun publishFinished() {
        val wasFinished = _state.value.phase is CardPhase.Finished
        cardMediaPlayer.stop()
        clearPendingJavascriptCommands()
        _state.update {
            it.copy(
                phase = CardPhase.Finished,
                newCount = 0,
                learnCount = 0,
                reviewCount = 0,
                nextTimes = List(4) { "" },
                chosenAnswer = "",
                typedAnswer = "",
                isMediaAutoplayEnabled = false,
            )
        }
        if (!wasFinished) {
            _effect.tryEmit(ReviewerEffect.NavigateToDeckPicker)
        }
    }

    private fun showAnswer() {
        val displayIndex = (_state.value.phase as? CardPhase.Question)?.cardDisplayIndex ?: return
        enqueue { showAnswerFor(displayIndex) }
    }

    private suspend fun showAnswerFor(displayIndex: Long) {
        val question =
            (_state.value.phase as? CardPhase.Question)?.takeIf { it.cardDisplayIndex == displayIndex }
                ?: return
        val showAudioPlayButtons = !CollectionPreferences.getHidePlayAudioButtons()
        val typedAnswer = _state.value.typedAnswer

        val (processedAnswerHtml, paddedLabels) =
            withCol {
                val labels = sched.describeNextStates(question.queue.states)
                typeAnswer.input = typedAnswer
                val renderOutput = question.card.renderOutput(this)
                val answerHtml = typeAnswer.filterAnswer(renderOutput.answerText)
                val html = processHtml(answerHtml, renderOutput, this, showAudioPlayButtons)
                html to (labels + List(4) { "" }).take(4)
            }

        _state.update {
            it.copy(
                phase = CardPhase.Answer(question.cardDisplayIndex, question.queue),
                answerHtml = processedAnswerHtml,
                nextTimes = paddedLabels,
            )
        }
        signalSideShown(CardSide.ANSWER, autoplaysMedia = true, token = displayIndex)
        cardMediaPlayer.enqueueAutoplay(CardSide.ANSWER, token = displayIndex)
    }

    private fun rateCard(rating: CardAnswer.Rating) {
        val displayIndex = (_state.value.phase as? CardPhase.Answer)?.cardDisplayIndex ?: return
        enqueue { rateCardFor(rating, displayIndex) }
    }

    private suspend fun rateCardFor(
        rating: CardAnswer.Rating,
        displayIndex: Long,
    ) {
        val answer =
            (_state.value.phase as? CardPhase.Answer)?.takeIf { it.cardDisplayIndex == displayIndex }
                ?: return
        var wasLeech = false
        try {
            withCol {
                sched.answerCard(answer.queue, rating).also {
                    wasLeech = sched.stateIsLeech(answer.queue.states.again)
                }
            }
        } catch (e: BackendException) {
            if (!e.isStaleQueueAnswer()) throw e
            // #143: the queue state was read before the app sat in the background. Past the day
            // cutoff, or once another card falls due, the backend refuses the answer. Uncaught,
            // this crashed the app, which then reopened on the deck list.
            Timber.w(e, "Answer refused for a stale queue; reloading")
            loadCard(forceNewPresentation = true)
            return
        }

        if (rating == CardAnswer.Rating.AGAIN && wasLeech) {
            val leechMessage: String =
                if (answer.card.queue.buriedOrSuspended()) {
                    getApplication<Application>().resources.getString(R.string.leech_suspend_notification)
                } else {
                    getApplication<Application>().resources.getString(R.string.leech_notification)
                }
            _effect.tryEmit(ReviewerEffect.ShowSnackbar(leechMessage))
        }

        _state.update { it.copy(answerFeedback = AnswerFeedback(rating)) }
        loadCard(forceNewPresentation = true)
    }

    private fun onAnswerFeedbackShown() {
        _state.update { it.copy(answerFeedback = null) }
    }

    private fun unanswerCard() {
        val displayIndex = (_state.value.phase as? CardPhase.Answer)?.cardDisplayIndex ?: return
        enqueue {
            val answer =
                (_state.value.phase as? CardPhase.Answer)?.takeIf { it.cardDisplayIndex == displayIndex }
                    ?: return@enqueue
            _state.update {
                it.copy(
                    phase = CardPhase.Question(answer.cardDisplayIndex, answer.queue),
                    nextTimes = List(4) { "" },
                    chosenAnswer = "",
                )
            }
            signalSideShown(CardSide.QUESTION, autoplaysMedia = false, token = displayIndex)
        }
    }

    private fun toggleMark() {
        val card = currentCard ?: return
        enqueue {
            val note = withCol { card.note(this) }
            try {
                NoteService.toggleMark(note, handler = this@ReviewerViewModel)
                val isMarked = NoteService.isMarked(note)
                if (currentCard?.id == card.id) {
                    _state.update { it.copy(isMarked = isMarked) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Timber.w(exception, "Failed to toggle note mark")
            }
        }
    }

    private fun setFlag(flag: Int) {
        val card = currentCard ?: return
        enqueue {
            // Update the in-memory card too: the JS API reads `cardFlag` from it
            card.setUserFlag(flag)
            withCol {
                setUserFlagForCards(listOf(card.id), flag)
            }
            val current = currentCard
            if (current?.id == card.id) {
                current.setUserFlag(flag)
                _state.update { it.copy(flag = flag) }
            }
        }
    }

    private fun buryCard() {
        val displayIndex = (_state.value.phase as? CardPhase.Active)?.cardDisplayIndex ?: return
        enqueue {
            val active =
                (_state.value.phase as? CardPhase.Active)?.takeIf { it.cardDisplayIndex == displayIndex }
                    ?: return@enqueue
            withCol { sched.buryCards(listOf(active.card.id)) }
            loadCard(forceNewPresentation = true)
        }
    }

    private fun suspendCard() {
        val displayIndex = (_state.value.phase as? CardPhase.Active)?.cardDisplayIndex ?: return
        enqueue {
            val active =
                (_state.value.phase as? CardPhase.Active)?.takeIf { it.cardDisplayIndex == displayIndex }
                    ?: return@enqueue
            withCol { sched.suspendCards(listOf(active.card.id)) }
            loadCard(forceNewPresentation = true)
        }
    }

    private fun processHtml(
        html: String,
        renderOutput: TemplateRenderOutput,
        collection: Collection,
        showAudioPlayButtons: Boolean,
    ): String {
        val escapedHtml = collection.media.escapeMediaFilenames(html)
        val processedHtml =
            expandSounds(
                content = escapedHtml,
                renderOutput = renderOutput,
                showAudioPlayButtons = showAudioPlayButtons,
                mediaDir = collection.media.dir,
                replayButtonContentDescription = getApplication<Application>().getString(R.string.replay_media),
            )
        return CardHtmlBuilder.wrapWithStyles(processedHtml, renderOutput.css)
    }

    companion object {
        fun factory(dispatcher: CoroutineDispatcher = ioDispatcher): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val application =
                        checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                    ReviewerViewModel(application, dispatcher)
                }
            }
    }
}
