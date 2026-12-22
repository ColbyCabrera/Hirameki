// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2011 Kostas Spyropoulos <inigo.aldana@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2014 Bruno Romero de Azevedo <brunodea@inf.ufsm.br>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Parcelable
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.platform.ComposeView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import anki.collection.OpChanges
import anki.scheduler.CardAnswer.Rating
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.ichi2.anim.ActivityTransitionAnimation.getInverseTransition
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.cardviewer.CardMediaPlayer
import com.ichi2.anki.cardviewer.Gesture
import com.ichi2.anki.cardviewer.HardwareInputProcessor
import com.ichi2.anki.cardviewer.ViewerCommand
import com.ichi2.anki.common.annotations.NeedsTest
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.libanki.CardId
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.sched.CurrentQueueState
import com.ichi2.anki.noteeditor.NoteEditorLauncher
import com.ichi2.anki.pages.CardInfoDestination
import com.ichi2.anki.pages.CongratsPage
import com.ichi2.anki.pages.DeckOptions
import com.ichi2.anki.preferences.sharedPrefs
import com.ichi2.anki.reviewer.AutoAdvanceSignalHandler
import com.ichi2.anki.reviewer.AutomaticAnswerAction
import com.ichi2.anki.reviewer.CardSide
import com.ichi2.anki.reviewer.CommandRoute
import com.ichi2.anki.reviewer.FullScreenMode.Companion.isFullScreenReview
import com.ichi2.anki.reviewer.ReviewerConstants
import com.ichi2.anki.reviewer.ReviewerEffect
import com.ichi2.anki.reviewer.ReviewerEvent
import com.ichi2.anki.reviewer.ReviewerUi
import com.ichi2.anki.reviewer.ReviewerViewModel
import com.ichi2.anki.reviewer.VoicePlaybackViewModel
import com.ichi2.anki.reviewer.WhiteboardController
import com.ichi2.anki.reviewer.compose.CardTouchGesture
import com.ichi2.anki.reviewer.compose.onCardTouchGesture
import com.ichi2.anki.reviewer.route
import com.ichi2.anki.snackbar.showSnackbar
import com.ichi2.anki.ui.compose.theme.AnkiDroidTheme
import com.ichi2.anki.ui.windows.reviewer.whiteboard.WhiteboardViewModel
import com.ichi2.utils.Permissions.canRecordAudio
import com.ichi2.utils.cancelable
import com.ichi2.utils.message
import com.ichi2.utils.negativeButton
import com.ichi2.utils.positiveButton
import com.ichi2.utils.show
import com.ichi2.utils.title
import com.ichi2.widget.WidgetStatus.updateInBackground
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.coroutines.resume

open class Reviewer :
    AbstractFlashcardViewer(),
    ReviewerUi {
    override var currentCard: Card?
        get() = viewModel.currentCard
        set(value) {
            super.currentCard = value
        }

    private val queueState: CurrentQueueState?
        get() = viewModel.currentQueueState

    // Whiteboard controller
    @VisibleForTesting
    internal lateinit var whiteboardController: WhiteboardController
    private val whiteboardViewModel: WhiteboardViewModel by viewModels {
        WhiteboardViewModel.factory(sharedPrefs())
    }

    @VisibleForTesting
    internal val voicePlaybackViewModel: VoicePlaybackViewModel by viewModels()

    private val hardwareInputProcessor = HardwareInputProcessor(this) { shownCardSide }
    private lateinit var addNoteLauncher: ActivityResultLauncher<Intent>
    private var pendingReloadJob: Job? = null
    private var voicePlaybackUserToggled = false

    @VisibleForTesting
    internal val viewModel: ReviewerViewModel by viewModels {
        ReviewerViewModel.factory(initialDeckId = extractDeckIdFromIntent())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (showedActivityFailedScreen(savedInstanceState)) {
            return
        }
        addNoteLauncher =
            registerForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
                FlashCardViewerResultCallback(),
            )
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val composeView = ComposeView(this)
        val coordinatorLayout =
            CoordinatorLayout(this).apply {
                id = R.id.root_layout
                isFocusableInTouchMode = true
                addView(
                    composeView,
                    android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        setContentView(coordinatorLayout)

        if (!ensureStoragePermissions()) {
            return
        }

        registerReceiver()

        viewModel.jsApi = jsApi
        viewModel.refreshAnswerButtonsAppearance()
        whiteboardController = WhiteboardController(this, whiteboardViewModel, viewModel)

        composeView.setContent {
            AnkiDroidTheme {
                com.ichi2.anki.reviewer.compose.ReviewerContent(
                    viewModel = viewModel,
                    whiteboardViewModel = whiteboardViewModel,
                    voicePlaybackViewModel = voicePlaybackViewModel,
                    onCardGesture = ::onCardTouchGesture,
                )
            }
        }

        // Apply deck auto-advance settings before collecting SideShown / MediaFinished signals
        lifecycleScope.launch {
            viewModel.state
                .map { it.autoAdvanceSettings }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { automaticAnswer.updateSettings(it) }
        }

        lifecycleScope.launch {
            viewModel.state
                .map { it.isFinished }
                .distinctUntilChanged()
                .collect { isFinished ->
                    if (isFinished) {
                        closeReviewer(RESULT_NO_MORE_CARDS)
                        if (intent.getBooleanExtra(EXTRA_STARTED_WITH_SHORTCUT, false)) {
                            CongratsPage.display(this@Reviewer)
                        }
                    }
                }
        }

        lifecycleScope.launch {
            viewModel.state
                .map { it.deckId }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { deckId ->
                    whiteboardController.loadForDeck(deckId)
                    val isMicToolbarEnabled =
                        withContext(ioDispatcher) { MetaDB.getMicToolbarState(this@Reviewer, deckId) }
                    if (isMicToolbarEnabled && !voicePlaybackUserToggled) {
                        voicePlaybackViewModel.setVisible(true)
                    }
                }
        }

        val autoAdvanceSignalHandler = AutoAdvanceSignalHandler { automaticAnswer }
        lifecycleScope.launch {
            viewModel.autoAdvanceSignals.collect(autoAdvanceSignalHandler::handle)
        }

        lifecycleScope.launch {
            viewModel.effect.collect { effect ->
                when (effect) {
                    is ReviewerEffect.NavigateToEditCard -> {
                        // Handled in Compose
                    }
                    is ReviewerEffect.ShowSnackbar -> {
                        // Handled in Compose
                    }
                    is ReviewerEffect.PerformRedo -> redo()
                    is ReviewerEffect.ToggleWhiteboard -> toggleWhiteboard()
                    is ReviewerEffect.ShowDeleteNoteDialog -> {
                        // Handled in Compose via ViewModel-backed delete dialog state
                    }
                    is ReviewerEffect.ShowMissingUserActionDialog -> {
                        // Handled in Compose
                    }
                    is ReviewerEffect.ShowTimeboxReachedDialog -> {
                        dealWithTimeBox(effect.timebox)
                    }
                    is ReviewerEffect.ToggleVoicePlayback -> {
                        if (!canRecordAudio(this@Reviewer)) {
                            Timber.i("requesting 'RECORD_AUDIO' permission")
                            ActivityCompat.requestPermissions(
                                this@Reviewer,
                                arrayOf(Manifest.permission.RECORD_AUDIO),
                                ReviewerConstants.REQUEST_AUDIO_PERMISSION,
                            )
                        } else {
                            voicePlaybackUserToggled = true
                            val isNowVisible = !voicePlaybackViewModel.isVisible.value
                            voicePlaybackViewModel.setVisible(isNowVisible)
                            lifecycleScope.launch(ioDispatcher) {
                                val deckId = viewModel.state.value.deckId ?: withCol { decks.selected() }
                                MetaDB.storeMicToolbarState(this@Reviewer, deckId, isNowVisible)
                            }
                        }
                    }
                    is ReviewerEffect.NavigateToDeckOptions -> {
                        lifecycleScope.launch {
                            val deckId = viewModel.state.value.deckId ?: withCol { decks.selected() }
                            deckOptionsLauncher.launch(DeckOptions.getIntent(this@Reviewer, deckId))
                        }
                    }
                }
            }
        }

        // #231: a focused WebView or control would take the D-pad and Space before the key bindings
        lifecycleScope.launch {
            viewModel.state
                .map { it.cardDisplayIndex to it.isAnswerShown }
                .distinctUntilChanged()
                .collect { focusDefaultLayout() }
        }
    }

    private fun extractDeckIdFromIntent(): DeckId? {
        if (Intent.ACTION_VIEW != intent.action) return null
        val extras = intent.extras ?: return null
        if (!extras.containsKey(EXTRA_DECK_ID)) return null
        val did = extras.getLong(EXTRA_DECK_ID, Long.MIN_VALUE)
        Timber.d("extractDeckIdFromIntent() with deckId = %d", did)
        return did.takeIf { it != Long.MIN_VALUE }
    }

    private fun reloadWhenResumed() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            pendingReloadJob?.cancel()
            pendingReloadJob = null
            viewModel.onEvent(ReviewerEvent.ReloadCard)
            return
        }
        if (pendingReloadJob?.isActive == true) return
        pendingReloadJob =
            lifecycleScope.launch {
                lifecycle.withResumed {
                    pendingReloadJob = null
                    viewModel.onEvent(ReviewerEvent.ReloadCard)
                }
            }
    }

    /** #185: a tap, double tap or swipe on the Compose card, mapped through the gesture settings. */
    internal fun onCardTouchGesture(gesture: CardTouchGesture) {
        gestureProcessor.onCardTouchGesture(gesture)
    }

    /** The Compose reviewer tracks the shown side in its ViewModel, not in `displayAnswer`. */
    override val shownCardSide: CardSide
        get() = CardSide.fromAnswer(viewModel.state.value.isAnswerShown)

    override val legacyDisplayDrivesAutomaticAnswer = false

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        if (!isTextEditorFocused && hardwareInputProcessor.onKeyDown(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean =
        hardwareInputProcessor.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)

    override fun editTags() {
        viewModel.onEvent(ReviewerEvent.EditTags)
    }

    public override fun fitsSystemWindows(): Boolean = !fullscreenMode.isFullScreenReview()

    fun redo() {
        launchCatchingTask { redoAndShowSnackbar(ReviewerConstants.ACTION_SNACKBAR_DURATION_MS) }
    }

    public override fun toggleWhiteboard() {
        Timber.d(
            "toggleWhiteboard() called, isInitialized: %s",
            ::whiteboardController.isInitialized,
        )
        if (::whiteboardController.isInitialized) {
            whiteboardController.toggle()
        } else {
            Timber.w("toggleWhiteboard() called but whiteboardController not initialized")
        }
    }

    public override fun toggleEraser() {
        if (::whiteboardController.isInitialized) {
            whiteboardController.toggleEraser()
        }
    }

    public override fun clearWhiteboard() {
        if (::whiteboardController.isInitialized) {
            whiteboardController.clear()
        }
    }

    public override fun changeWhiteboardPenColor() {
        if (::whiteboardController.isInitialized) {
            whiteboardController.changePenColor()
        }
    }

    override fun replayVoice() {
        if (!voicePlaybackViewModel.isVisible.value) {
            voicePlaybackUserToggled = true
            voicePlaybackViewModel.setVisible(true)
        }
        if (voicePlaybackViewModel.hasRecording) {
            voicePlaybackViewModel.playRecording()
        }
    }

    override fun recordVoice() {
        if (!voicePlaybackViewModel.isVisible.value) {
            voicePlaybackUserToggled = true
            voicePlaybackViewModel.setVisible(true)
        }
        voicePlaybackViewModel.startRecordingIfIdle(this)
    }

    override fun saveRecording() {
        voicePlaybackViewModel.stopAndSaveRecording()
    }

    override fun closeReviewer(result: Int) {
        // Stop any pending recording
        voicePlaybackViewModel.stopAndSaveRecording()
        // Discard the recording (which deletes the temp file)
        voicePlaybackViewModel.discardRecording()
        super.closeReviewer(result)
    }

    override fun opExecuted(
        changes: OpChanges,
        handler: Any?,
    ) {
        if (handler === viewModel) {
            return
        }
        reloadWhenResumed()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == ReviewerConstants.REQUEST_AUDIO_PERMISSION &&
            permissions.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            // Audio permission granted, start recording
            voicePlaybackViewModel.toggleRecording(this)
        }
    }

    fun addNote(fromGesture: Gesture? = null) {
        val animation = getAnimationTransitionFromGesture(fromGesture)
        val inverseAnimation = getInverseTransition(animation)
        Timber.i("launching 'add note'")
        val intent = NoteEditorLauncher.AddNoteFromReviewer(inverseAnimation).toIntent(this)
        addNoteLauncher.launch(intent)
    }

    @NeedsTest("Starting animation from swipe is inverse to the finishing one")
    protected fun openCardInfo(fromGesture: Gesture? = null) {
        if (currentCard == null) {
            showSnackbar(
                getString(R.string.multimedia_editor_something_wrong),
                Snackbar.LENGTH_SHORT,
            )
            return
        }
        Timber.i("opening card info")
        val intent =
            CardInfoDestination(
                currentCard!!.id,
                TR.cardStatsCurrentCard(TR.decksStudy()),
            ).toIntent(this)
        val animation = getAnimationTransitionFromGesture(fromGesture)
        intent.putExtra(FINISH_ANIMATION_EXTRA, getInverseTransition(animation) as Parcelable)
        startActivityWithAnimation(intent, animation)
    }

    override fun canAccessScheduler(): Boolean = true

    @VisibleForTesting(otherwise = VisibleForTesting.PROTECTED)
    public override fun performReload() {
        reloadWhenResumed()
    }

    override fun automaticShowAnswer() {
        if (shownCardSide == CardSide.ANSWER) return
        viewModel.onEvent(ReviewerEvent.ShowAnswer)
    }

    override fun automaticShowQuestion(action: AutomaticAnswerAction) {
        if (shownCardSide == CardSide.QUESTION) return
        // explicitly do not call super
        action.execute(this)
    }

    override fun restorePreferences(): SharedPreferences {
        val preferences = super.restorePreferences()
        hardwareInputProcessor.init(preferences)
        return preferences
    }

    private suspend fun dealWithTimeBox(timebox: Collection.TimeboxReached) {
        val nCards = timebox.reps
        val nMins = timebox.secs / 60
        val mins = resources.getQuantityString(R.plurals.in_minutes, nMins, nMins)
        val timeboxMessage =
            resources.getQuantityString(R.plurals.timebox_reached, nCards, nCards, mins)
        suspendCancellableCoroutine { coroutines ->
            Timber.i("Showing timebox reached dialog")
            MaterialAlertDialogBuilder(this).show {
                title(R.string.timebox_reached_title)
                message(text = timeboxMessage)
                positiveButton(R.string.dialog_continue) {
                    coroutines.resume(Unit)
                }
                negativeButton(text = TR.studyingFinish()) {
                    coroutines.resume(Unit)
                    finish()
                }
                cancelable(true)
                setOnCancelListener {
                    coroutines.resume(Unit)
                }
            }
        }
    }

    override fun flipOrAnswerCard(cardOrdinal: Rating) {
        if (viewModel.state.value.isAnswerShown) {
            viewModel.onEvent(ReviewerEvent.RateCard(cardOrdinal))
        } else {
            viewModel.onEvent(ReviewerEvent.ShowAnswer)
        }
    }

    override fun answerCard(rating: Rating) {
        viewModel.onEvent(ReviewerEvent.RateCard(rating))
    }

    @VisibleForTesting
    override fun displayCardAnswer() {
        viewModel.onEvent(ReviewerEvent.ShowAnswer)
    }

    override fun onStop() {
        super.onStop()
        // updating the widget would open a closed collection
        if (!isFinishing && CollectionManager.isCollectionOpenFlow.value) {
            updateInBackground(this)
        }
    }

    override fun getCardMediaPlayers(): List<CardMediaPlayer> = super.getCardMediaPlayers() + viewModel.cardMediaPlayer

    override fun executeCommand(
        which: ViewerCommand,
        fromGesture: Gesture?,
    ): Boolean {
        // #185: the legacy handlers draw into a card WebView the Compose reviewer doesn't have,
        // so commands affecting the card go through the ViewModel.
        when (val route = which.route(viewModel.state.value)) {
            is CommandRoute.Send -> {
                Timber.i("Reviewer:: executing %s (gesture: %s)", which, fromGesture)
                viewModel.onEvent(route.event)
                return true
            }
            CommandRoute.NotApplicable -> return false
            CommandRoute.Unrouted -> {}
        }

        when (which) {
            ViewerCommand.REDO -> {
                redo()
                return true
            }

            ViewerCommand.ADD_NOTE -> {
                addNote(fromGesture)
                return true
            }

            ViewerCommand.CARD_INFO -> {
                openCardInfo(fromGesture)
                return true
            }

            ViewerCommand.TOGGLE_AUTO_ADVANCE -> {
                toggleAutoAdvance()
                return true
            }

            else -> return super.executeCommand(which, fromGesture)
        }
    }

    private fun toggleAutoAdvance() {
        if (automaticAnswer.isDisabled) {
            Timber.i("Re-enabling auto advance")
            automaticAnswer.reEnable(shownCardSide == CardSide.ANSWER)
            showSnackbar(TR.actionsAutoAdvanceActivated())
        } else {
            Timber.i("Disabling auto advance")
            automaticAnswer.disable()
            showSnackbar(TR.actionsAutoAdvanceDeactivated())
        }
    }

    override val currentCardId: CardId?
        get() = currentCard?.id

    override fun getCardDataForJsApi(): AnkiDroidJsAPI.CardDataForJsApi {
        val cardDataForJsAPI =
            AnkiDroidJsAPI.CardDataForJsApi().apply {
                newCardCount = queueState?.counts?.new ?: -1
                lrnCardCount = queueState?.counts?.lrn ?: -1
                revCardCount = queueState?.counts?.rev ?: -1
                if (currentCard != null) {
                    val s = getColUnsafe.sched
                    nextTime1 = s.nextIvlStr(currentCard!!, Rating.AGAIN)
                    nextTime2 = s.nextIvlStr(currentCard!!, Rating.HARD)
                    nextTime3 = s.nextIvlStr(currentCard!!, Rating.GOOD)
                    nextTime4 = s.nextIvlStr(currentCard!!, Rating.EASY)
                } else {
                    nextTime1 = ""
                    nextTime2 = ""
                    nextTime3 = ""
                    nextTime4 = ""
                }
                eta = 0
            }
        return cardDataForJsAPI
    }

    companion object {
        /**
         * Bundle key for the deck id to review.
         */
        const val EXTRA_DECK_ID = "deckId"

        fun getIntent(context: Context): Intent = Intent(context, Reviewer::class.java)
    }
}
