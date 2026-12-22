// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2024 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Nishant <nishantbhandari0019@gmail.com>

package com.ichi2.anki.deckpicker

import android.os.Build
import android.os.Bundle
import androidx.annotation.CheckResult
import androidx.annotation.StringRes
import androidx.core.os.BundleCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import anki.backend.backendError
import anki.card_rendering.EmptyCardsReport
import anki.collection.Progress
import anki.decks.SetDeckCollapsedRequest
import anki.i18n.GeneratedTranslations
import anki.sync.SyncAuth
import anki.sync.SyncCollectionResponse
import anki.sync.SyncStatusResponse
import anki.sync.syncAuth
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.CardBrowser
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.CollectionManager.withOpenColOrNull
import com.ichi2.anki.ConflictResolution
import com.ichi2.anki.DeckPicker
import com.ichi2.anki.InitialActivity
import com.ichi2.anki.PermissionSet
import com.ichi2.anki.ProgressContext
import com.ichi2.anki.R
import com.ichi2.anki.SyncBackend
import com.ichi2.anki.SyncIconState
import com.ichi2.anki.SyncStatusResult
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.configureRenderingMode
import com.ichi2.anki.deckpicker.compose.StudyOptionsData
import com.ichi2.anki.dialogs.compose.DeckDialogType
import com.ichi2.anki.getEndpoint
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.isCollectionTooLargeException
import com.ichi2.anki.isLocalNetworkSyncBlocked
import com.ichi2.anki.isLoggedIn
import com.ichi2.anki.launchCatching
import com.ichi2.anki.libanki.CardId
import com.ichi2.anki.libanki.Consts
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.Decks
import com.ichi2.anki.libanki.QueueType.ManuallyBuried
import com.ichi2.anki.libanki.QueueType.SiblingBuried
import com.ichi2.anki.libanki.sched.DeckNode
import com.ichi2.anki.libanki.sched.Scheduler
import com.ichi2.anki.libanki.utils.extend
import com.ichi2.anki.millisecondsSinceLastSync
import com.ichi2.anki.noteeditor.NoteEditorLauncher
import com.ichi2.anki.observability.ChangeManager.notifySubscribersAllValuesChanged
import com.ichi2.anki.observability.undoableOp
import com.ichi2.anki.pages.DeckOptionsDestination
import com.ichi2.anki.performBackupInBackground
import com.ichi2.anki.savedSyncAuth
import com.ichi2.anki.setLastSyncTimeToNow
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.shouldFetchMedia
import com.ichi2.anki.showSimpleNotification
import com.ichi2.anki.syncAuth
import com.ichi2.anki.undoAndGetSnackbarMessage
import com.ichi2.anki.updateLogin
import com.ichi2.anki.utils.Destination
import com.ichi2.anki.worker.SyncMediaWorker
import com.ichi2.utils.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.ankiweb.rsdroid.RustCleanup
import net.ankiweb.rsdroid.exceptions.BackendDeckIsFilteredException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import net.ankiweb.rsdroid.exceptions.BackendSyncException
import timber.log.Timber
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * ViewModel for the [DeckPicker]
 */
class DeckPickerViewModel(
    savedStateHandle: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _syncPhase = MutableStateFlow(savedStateHandle.restoreSyncPhase())

    /**
     * The foreground sync, which runs in [viewModelScope] so it survives activity recreation.
     *
     * @see sync
     */
    val syncPhase: StateFlow<SyncPhase> = _syncPhase.asStateFlow()

    val isSyncing: StateFlow<Boolean> =
        syncPhase
            .map { it is SyncPhase.Running }
            .stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = false)

    init {
        // read when the state is saved, so it can't differ from the phase
        savedStateHandle.setSavedStateProvider(SYNC_PHASE_KEY) {
            Bundle().apply { putParcelable(SYNC_PHASE_KEY, _syncPhase.value as? SyncPhase.Prompt) }
        }
    }

    private var syncJob: Job? = null
    private var autoSyncJob: Job? = null

    /**
     * Whether the user is looking at [DeckPicker], or will be once it is recreated. Decides if the
     * result of a sync is shown in the app or in a notification.
     */
    var isInForeground: Boolean = false

    /** Set once [DeckPicker]'s startup sequence reaches post-startup hooks (`onFinishedStartup`). */
    var hasCompletedStartup: Boolean = false

    /**
     * Timestamp (ms) of the last automatic sync attempt, separate from [Prefs.lastSyncTime]
     * (which tracks successful syncs for the 7-day backup prompt).
     */
    var lastAutoSyncAttemptMs: Long = 0L

    /**
     * Whether the user logged in to sync and that sync hasn't started yet. Kept here as startup may
     * still be running when the login ends, and the activity may be recreated before it finishes.
     */
    var isLoginSyncPending: Boolean = false

    private val _startupState = MutableStateFlow<StartupState>(StartupState.Loading)

    /** @see handleStartup */
    val startupState: StateFlow<StartupState> = _startupState.asStateFlow()

    private val pendingStartupResult = MutableStateFlow<StartupState?>(null)

    /**
     * The outcome of the latest startup check, until [DeckPicker] claims it with [consumeStartupResult].
     *
     * Separate from [startupState], which keeps its value: requesting permissions or showing the
     * startup dialogs must happen once per check, rather than on each resume.
     */
    val startupResults: Flow<StartupState> = pendingStartupResult.filterNotNull()

    /** Whether [DeckPicker] has yet to act on the outcome of the latest startup check */
    val hasPendingStartupResult: Boolean
        get() = pendingStartupResult.value != null

    private var startupJob: Job? = null

    private val flowOfDeckDueTree = MutableStateFlow<DeckNode?>(null)

    /** Decks that contain buried cards */
    private val flowOfBuriedDecks = MutableStateFlow<Set<DeckId>>(emptySet())

    private val _syncState = MutableStateFlow(SyncIconState.Normal)
    val syncState: StateFlow<SyncIconState> = _syncState.asStateFlow()

    private val _studyOptionsData = MutableStateFlow<StudyOptionsData?>(null)
    val studyOptionsData: StateFlow<StudyOptionsData?> = _studyOptionsData.asStateFlow()

    private val _showNoSpaceLeftDialog = MutableStateFlow(false)
    val showNoSpaceLeftDialog: StateFlow<Boolean> = _showNoSpaceLeftDialog.asStateFlow()

    private val _showBackupNoSpaceLeftDialog = MutableStateFlow<Long?>(null)
    val showBackupNoSpaceLeftDialog: StateFlow<Long?> = _showBackupNoSpaceLeftDialog.asStateFlow()

    private val _showAnalyticsOptInDialog = MutableStateFlow(false)
    val showAnalyticsOptInDialog: StateFlow<Boolean> = _showAnalyticsOptInDialog.asStateFlow()

    data class DeleteDeckConfirmationState(
        val deckId: DeckId,
        val deckName: String,
        val totalCards: Int,
        val isFiltered: Boolean,
    )

    private val _showDeleteDeckConfirmation = MutableStateFlow<DeleteDeckConfirmationState?>(null)
    val showDeleteDeckConfirmation: StateFlow<DeleteDeckConfirmationState?> =
        _showDeleteDeckConfirmation.asStateFlow()

    fun setShowNoSpaceLeftDialog(show: Boolean) {
        _showNoSpaceLeftDialog.value = show
    }

    fun setShowBackupNoSpaceLeftDialog(space: Long?) {
        _showBackupNoSpaceLeftDialog.value = space
    }

    fun setShowAnalyticsOptInDialog(show: Boolean) {
        _showAnalyticsOptInDialog.value = show
    }

    fun setAnalyticsOptIn(enabled: Boolean) {
        com.ichi2.anki.analytics.UsageAnalytics.isEnabled = enabled
        _showAnalyticsOptInDialog.value = false
    }

    fun showDeleteDeckConfirmation(deckId: DeckId) =
        viewModelScope.launch {
            try {
                val (deckName, totalCards, isFilteredDeck) =
                    withCol {
                        val deck = decks.getLegacy(deckId) ?: return@withCol null
                        Triple(
                            decks.name(deckId),
                            decks.cardCount(deckId, includeSubdecks = true),
                            deck.isFiltered,
                        )
                    } ?: return@launch
                _showDeleteDeckConfirmation.value =
                    DeleteDeckConfirmationState(
                        deckId = deckId,
                        deckName = deckName,
                        totalCards = totalCards,
                        isFiltered = isFilteredDeck,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to load properties for deleting deck %d", deckId)
            }
        }

    fun dismissDeleteDeckConfirmation() {
        _showDeleteDeckConfirmation.value = null
    }

    /** The root of the tree displaying all decks */
    var dueTree: DeckNode?
        get() = flowOfDeckDueTree.value
        private set(value) {
            flowOfDeckDueTree.value = value
        }

    /** User filter of the deck list. Shown as a search in the UI */
    private val flowOfCurrentDeckFilter = MutableStateFlow("")

    // Declared before init because it is used by the startup collector during object construction.
    val flowOfDecksReloaded = MutableSharedFlow<Unit>()

    /**
     * Keep track of which deck was last given focus in the deck list. If we find that this value
     * has changed between deck list refreshes, we need to recenter the deck list to the new current
     * deck.
     */
    val flowOfFocusedDeck = MutableStateFlow<DeckId?>(null)

    val flowOfCurrentDeckId = MutableStateFlow(1L)

    var focusedDeck: DeckId?
        get() = flowOfFocusedDeck.value
        set(value) {
            flowOfFocusedDeck.value = value
            if (value != null) flowOfCurrentDeckId.value = value
        }

    init {
        viewModelScope.launch {
            combine(
                flowOfFocusedDeck,
                flowOfDecksReloaded.onStart { emit(Unit) },
            ) { deckId, _ -> deckId }.collectLatest { deckId ->
                _studyOptionsData.value =
                    if (deckId != null) {
                        selectAndLoadStudyOptions(deckId)
                    } else {
                        null
                    }
            }
        }
    }

    private suspend fun selectAndLoadStudyOptions(deckId: DeckId): StudyOptionsData? {
        return try {
            withCol {
                decks.select(deckId)
                val deck = decks.getLegacy(deckId) ?: return@withCol null
                val counts = sched.counts()
                var buriedNew = 0
                var buriedLearning = 0
                var buriedReview = 0
                val tree = sched.deckDueTree(deckId)
                if (tree != null) {
                    buriedNew = tree.newCount - counts.new
                    buriedLearning = tree.learnCount - counts.lrn
                    buriedReview = tree.reviewCount - counts.rev
                }
                StudyOptionsData(
                    deckId = deckId,
                    deckName = deck.getString("name"),
                    deckDescription = deck.description,
                    newCount = counts.new,
                    lrnCount = counts.lrn,
                    revCount = counts.rev,
                    buriedNew = buriedNew,
                    buriedLrn = buriedLearning,
                    buriedRev = buriedReview,
                    totalNewCards = sched.totalNewForCurrentDeck(),
                    totalCards =
                        decks.cardCount(
                            deckId,
                            includeSubdecks = true,
                        ),
                    isFiltered = deck.isFiltered,
                    haveBuried = sched.haveBuried(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to load study options for deck %d", deckId)
            null
        }
    }

    /**
     * Used if the Deck Due Tree is mutated
     */
    private val flowOfRefreshDeckList = MutableSharedFlow<Unit>()

    val flowOfDestination = MutableSharedFlow<Destination>()

    /**
     * One-shot UI effects handled by [DeckPicker].
     *
     * Uses [Channel.BUFFERED] so events wait for the Activity collector instead of being dropped
     * when there is a brief gap in collection, such as during recreation.
     *
     * @see DeckPickerEffect for all possible Activity effects
     */
    private val _effects = Channel<DeckPickerEffect>(Channel.BUFFERED)
    val effects: Flow<DeckPickerEffect> = _effects.receiveAsFlow()

    /**
     * One-shot UI effects handled by Compose.
     *
     * Kept separate from [effects] so Compose and the Activity do not compete for the same event.
     *
     * @see DeckPickerComposeEffect for all possible Compose effects
     */
    private val _composeEffects = Channel<DeckPickerComposeEffect>(Channel.BUFFERED)
    val composeEffects: Flow<DeckPickerComposeEffect> = _composeEffects.receiveAsFlow()

    /** Public API for external callers to show a snackbar via the Compose effects channel */
    suspend fun showSnackbar(message: String) {
        _composeEffects.send(DeckPickerComposeEffect.ShowSnackbarMessage(message))
    }

    private val _errors = Channel<String>(Channel.BUFFERED)

    /** Messages of failed operations. Buffered, so an error isn't lost if [DeckPicker] is stopped */
    val errors: Flow<String> = _errors.receiveAsFlow()

    private fun launchCatchingIO(block: suspend CoroutineScope.() -> Unit): Job =
        viewModelScope.launchCatching(ioDispatcher, errorMessageHandler = { _errors.send(it) }, block = block)

    var loadDeckCounts: Job? = null
        private set

    private var refreshSyncStateJob: Job? = null

    /**
     * Tracks the scheduler version for which the upgrade dialog was last shown,
     * to avoid repeatedly prompting the user for the same collection version.
     */
    private var schedulerUpgradeDialogShownForVersion: Long? = null

    val flowOfPromptUserToUpdateScheduler = MutableSharedFlow<Unit>()

    val flowOfCollectionHasNoCards = MutableStateFlow(true)

    // Eagerly shared: must be declared after the flows it combines
    val deckListState: StateFlow<DeckListState> =
        combine(
            combine(flowOfDeckDueTree, flowOfRefreshDeckList.onStart { emit(Unit) }) { tree, _ -> tree },
            flowOfCollectionHasNoCards,
            flowOfCurrentDeckFilter,
            flowOfBuriedDecks,
            flowOfCurrentDeckId,
        ) { tree, noCards, filter, buriedDecks, currentDeckId ->
            when {
                tree == null -> DeckListState.Loading
                tree.onlyHasDefaultDeck() && noCards -> DeckListState.NewCollection
                else ->
                    DeckListState.Loaded(
                        decks = tree.filterAndFlattenDisplay(filter, currentDeckId, buriedDecks),
                        hasSubDecks = tree.children.any { it.children.any() },
                    )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = DeckListState.Loading)

    val flowOfCardsDue =
        combine(flowOfDeckDueTree, deckListState) { tree, deckList ->
            if (tree == null || deckList !is DeckListState.Loaded) return@combine null
            tree.newCount + tree.revCount + tree.lrnCount
        }

    /** Studied N cards in 0 seconds today */
    val flowOfStudiedTodayStats = MutableStateFlow("")

    private val _flowOfTimeUntilNextDay = MutableStateFlow(0L)
    val flowOfTimeUntilNextDay: StateFlow<Long> = _flowOfTimeUntilNextDay.asStateFlow()

    private val _createDeckDialogState =
        MutableStateFlow<CreateDeckDialogState>(
            CreateDeckDialogState.Hidden,
        )

    val createDeckDialogState: StateFlow<CreateDeckDialogState> =
        _createDeckDialogState.asStateFlow()

    fun showCreateDeckDialog() {
        _createDeckDialogState.value =
            CreateDeckDialogState.Visible(
                type = DeckDialogType.DECK,
                titleResId = R.string.new_deck,
            )
    }

    fun showCreateSubdeckDialog(parentId: DeckId) {
        _createDeckDialogState.value =
            CreateDeckDialogState.Visible(
                type = DeckDialogType.SUB_DECK,
                titleResId = R.string.create_subdeck,
                parentId = parentId,
            )
    }

    fun showCreateFilteredDeckDialog() {
        _createDeckDialogState.value =
            CreateDeckDialogState.Visible(
                type = DeckDialogType.FILTERED_DECK,
                titleResId = R.string.new_dynamic_deck,
            )
    }

    fun showRenameDeckDialog(deckId: DeckId) =
        viewModelScope.launch {
            try {
                val currentName = withCol { decks.getLegacy(deckId)?.name }
                if (currentName.isNullOrBlank()) {
                    Timber.w("Deck not found for rename dialog: %d", deckId)
                    return@launch
                }

                _createDeckDialogState.value =
                    CreateDeckDialogState.Visible(
                        type = DeckDialogType.RENAME_DECK,
                        titleResId = R.string.rename_deck,
                        initialName = currentName,
                        deckIdToRename = deckId,
                    )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to load deck %d for rename dialog", deckId)
            }
        }

    fun dismissCreateDeckDialog() {
        _createDeckDialogState.value = CreateDeckDialogState.Hidden
    }

    enum class DeckNameError {
        INVALID_NAME,
        ALREADY_EXISTS,
    }

    suspend fun validateDeckName(
        name: String,
        dialogState: CreateDeckDialogState.Visible,
    ): DeckNameError? =
        when {
            name.isBlank() -> null
            !Decks.isValidDeckName(getFullDeckName(name, dialogState)) -> DeckNameError.INVALID_NAME
            deckExists(name, dialogState) -> DeckNameError.ALREADY_EXISTS
            else -> null
        }

    private suspend fun deckExists(
        name: String,
        state: CreateDeckDialogState.Visible,
    ): Boolean {
        val fullName = getFullDeckName(name, state)
        val existingDeck = withCol { decks.byName(fullName) }

        // No deck with this name exists
        if (existingDeck == null) return false

        // Allow renaming a deck to itself (same deck ID)
        if (state.type == DeckDialogType.RENAME_DECK && state.deckIdToRename != null) {
            val existingDeckId = existingDeck.getLong("id")
            if (existingDeckId == state.deckIdToRename) {
                return false
            }
        }

        return true
    }

    private suspend fun getFullDeckName(
        name: String,
        state: CreateDeckDialogState.Visible,
    ): String {
        return when (state.type) {
            DeckDialogType.SUB_DECK -> {
                val parentId = state.parentId ?: return name
                withCol { decks.getSubdeckName(parentId, name) } ?: name
            }

            else -> name
        }
    }

    fun createDeck(
        name: String,
        state: CreateDeckDialogState.Visible,
    ) {
        viewModelScope.launch {
            try {
                var operationSucceeded = true
                var newFilteredDeckId: DeckId? = null
                withCol {
                    when (state.type) {
                        DeckDialogType.DECK -> decks.id(name)
                        DeckDialogType.SUB_DECK -> {
                            val parentId = state.parentId
                            if (parentId != null) {
                                decks.getSubdeckName(parentId, name)?.let { fullName ->
                                    decks.id(fullName)
                                } ?: run {
                                    Timber.w("Failed to get subdeck name for parent %d", parentId)
                                    operationSucceeded = false
                                }
                            } else {
                                Timber.w("SUB_DECK dialog opened without parentId")
                                operationSucceeded = false
                            }
                        }

                        DeckDialogType.RENAME_DECK -> {
                            // Use lookup-only (not get-or-create) to avoid accidentally creating a deck
                            val deckId =
                                state.deckIdToRename ?: decks
                                    .byName(state.initialName)
                                    ?.getLong("id")
                            if (deckId != null) {
                                decks.getLegacy(deckId)?.let {
                                    decks.rename(it, name)
                                } ?: run {
                                    Timber.w(
                                        "Deck no longer exists for rename: %s",
                                        state.initialName,
                                    )
                                    operationSucceeded = false
                                }
                            } else {
                                Timber.w("Deck not found for rename: %s", state.initialName)
                                operationSucceeded = false
                            }
                        }

                        DeckDialogType.FILTERED_DECK -> {
                            newFilteredDeckId = decks.newFiltered(name)
                        }
                    }
                }

                if (operationSucceeded) {
                    _createDeckDialogState.value = CreateDeckDialogState.Hidden
                    if (newFilteredDeckId != null) {
                        openDeckOptions(newFilteredDeckId, isFiltered = true)
                    } else {
                        updateDeckList()
                        val messageResId =
                            when (state.type) {
                                DeckDialogType.RENAME_DECK -> R.string.deck_renamed
                                else -> R.string.deck_created
                            }
                        _composeEffects.send(DeckPickerComposeEffect.ShowSnackbar(messageResId))
                    }
                } else {
                    // Keep dialog open and show error
                    _composeEffects.send(DeckPickerComposeEffect.ShowSnackbar(R.string.something_wrong))
                }
            } catch (e: CancellationException) {
                throw e // Don't catch coroutine cancellation
            } catch (e: BackendDeckIsFilteredException) {
                _composeEffects.send(
                    DeckPickerComposeEffect.ShowSnackbarMessage(
                        e.localizedMessage ?: e.message.orEmpty(),
                    ),
                )
            } catch (e: Exception) {
                Timber.w(e, "Failed to create/rename deck")
                _composeEffects.send(DeckPickerComposeEffect.ShowSnackbar(R.string.something_wrong))
            }
        }
    }

    fun onDeckSelected(
        deckId: DeckId,
        selectionType: DeckSelectionType,
    ) = viewModelScope.launch {
        val result =
            withCol {
                decks.select(deckId)
                CardBrowser.clearLastDeckId()
                focusedDeck = deckId
                val deck = dueTree?.find(deckId)
                if (deck != null && deck.hasCardsReadyToStudy()) {
                    DeckSelectionResult.HasCardsToStudy(selectionType)
                } else {
                    val isEmpty = deck?.all { decks.isEmpty(it.did) } ?: true
                    if (isEmpty) {
                        DeckSelectionResult.Empty(deckId)
                    } else {
                        _flowOfTimeUntilNextDay.value = calculateTimeUntilNextDay(sched)
                        DeckSelectionResult.NoCardsToStudy(deckId)
                    }
                }
            }
        _composeEffects.send(DeckPickerComposeEffect.HandleDeckSelection(result))
    }

    /**
     * Deletes the provided deck, child decks, and all cards inside.
     *
     * @param did ID of the deck to delete
     */
    fun deleteDeck(did: DeckId) =
        viewModelScope.launch {
            var followUpEffect: DeckPickerComposeEffect
            try {
                val deckName = withCol { decks.getLegacy(did)?.name }
                if (deckName == null) {
                    Timber.w("Deck %d not found for deletion", did)
                    followUpEffect = DeckPickerComposeEffect.ShowSnackbar(R.string.something_wrong)
                } else {
                    val changes = undoableOp { decks.remove(listOf(did)) }
                    // Capture the undo step so we can merge any subsequent backend
                    // operations (e.g. deck selection) into this single undo entry.
                    val undoStep = withCol { undoStatus().lastStep }
                    // After deletion: decks.current() reverts to Default, necessitating `focusedDeck`
                    // to match and avoid unnecessary scrolls in `renderPage()`.
                    focusedDeck = Consts.DEFAULT_DECK_ID
                    updateDeckList()
                    // Merge any undo entries created by deck selection (triggered by
                    // focusedDeck assignment above) so that "Undo" restores the deleted
                    // deck, not an intermediate setCurrentDeck operation.
                    withCol { mergeUndoEntries(undoStep) }

                    val deletionResult =
                        DeckDeletionResult(deckName = deckName, cardsDeleted = changes.count)
                    followUpEffect =
                        DeckPickerComposeEffect.ShowUndoSnackbar(deletionResult.toHumanReadableString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to delete deck %d", did)
                followUpEffect = DeckPickerComposeEffect.ShowSnackbar(R.string.something_wrong)
            }
            _composeEffects.send(followUpEffect)
        }

    /**
     * Removes cards in [report] from the collection.
     *
     * @param report a report about the empty cards found
     * @param preserveNotes If `true`, and a note in [report] would be removed,
     * retain the first card
     */
    fun deleteEmptyCards(
        report: EmptyCardsReport,
        preserveNotes: Boolean,
    ) = viewModelScope.launch {
        // https://github.com/ankitects/anki/blob/39e293b27d36318e00131fd10144755eec8d1922/qt/aqt/emptycards.py#L98-L109
        val toDelete = mutableListOf<CardId>()

        for (note in report.notesList) {
            if (preserveNotes && note.willDeleteNote) {
                // leave first card
                toDelete.extend(note.cardIdsList.drop(1))
            } else {
                toDelete.extend(note.cardIdsList)
            }
        }
        val result = undoableOp { removeCardsAndOrphanedNotes(toDelete) }
        updateDeckList()
        val emptyResult = EmptyCardsResult(cardsDeleted = result.count)
        _composeEffects.send(DeckPickerComposeEffect.ShowUndoSnackbar(emptyResult.toHumanReadableString()))
    }

    // TODO: move withProgress to the ViewModel, so we don't return 'Job'
    fun emptyFilteredDeck(deckId: DeckId): Job =
        viewModelScope.launch {
            Timber.i("empty filtered deck %s", deckId)
            withCol {
                decks.select(deckId)
            }
            undoableOp { sched.emptyFilteredDeck(decks.selected()) }
            updateDeckList()
        }

    fun rebuildFilteredDeck(deckId: DeckId): Job =
        viewModelScope.launch {
            Timber.i("rebuild filtered deck %s", deckId)
            _effects.send(DeckPickerEffect.RebuildFilteredDeck(deckId))
        }

    // region Foreground sync

    /**
     * Requests a foreground sync, unless one is running or a prompt must be answered first.
     *
     * Starts it, or moves [syncPhase] to what the user must do before that. This doesn't need the
     * collection to be open: a one-way sync is offered if it can't be opened.
     *
     * @param conflict which collection to keep, if the user has chosen it
     */
    fun sync(conflict: ConflictResolution? = null) {
        // a manual sync supersedes an automatic one, which may still wait for the sync status
        autoSyncJob?.cancel()
        requestSync(conflict, mediaUsn = null)
    }

    /**
     * Cancels the running sync, if any.
     *
     * [syncPhase] remains [SyncPhase.Running] until the backend has stopped: the collection is
     * closed during a one-way sync.
     */
    fun cancelSync() {
        Timber.i("Cancelling foreground sync")
        syncJob?.cancel()
    }

    /** Closes the current prompt without syncing */
    fun dismissSyncPrompt() = _syncPhase.update { if (it is SyncPhase.Prompt) SyncPhase.Idle else it }

    /** The user chose to continue in [SyncPhase.AwaitingMeteredConfirmation] */
    fun confirmMeteredSync() {
        val phase = _syncPhase.value as? SyncPhase.AwaitingMeteredConfirmation ?: return
        startSync(phase, SyncRequest(conflict = null, syncMedia = phase.syncMedia))
    }

    /** The user toggled 'Don't show again' in [SyncPhase.AwaitingMeteredConfirmation] */
    fun setAlwaysAllowMeteredSync(allow: Boolean) {
        Prefs.allowSyncOnMeteredConnections = allow
        _syncPhase.update { if (it is SyncPhase.AwaitingMeteredConfirmation) it.copy(alwaysAllowChecked = allow) else it }
    }

    /** The user chose which collection to keep in [SyncPhase.AwaitingConflictChoice] */
    fun chooseConflictResolution(resolution: ConflictResolution) =
        _syncPhase.update {
            if (it is SyncPhase.AwaitingConflictChoice) SyncPhase.ConfirmingConflictReplace(resolution, it.mediaUsn) else it
        }

    /** The user confirmed the replacement in [SyncPhase.ConfirmingConflictReplace] */
    fun confirmConflictReplace() {
        val phase = _syncPhase.value as? SyncPhase.ConfirmingConflictReplace ?: return
        requestSync(phase.resolution, phase.mediaUsn)
    }

    /** The user chose to check the database in [SyncPhase.CollectionTooLarge] */
    fun checkTooLargeCollection() {
        val phase = _syncPhase.value as? SyncPhase.CollectionTooLarge ?: return
        if (!_syncPhase.compareAndSet(phase, SyncPhase.Idle)) return
        launchCatchingIO { _effects.send(DeckPickerEffect.RunDatabaseCheck) }
    }

    /**
     * The user chose to continue in [SyncPhase.AwaitingLocalNetworkRationale].
     *
     * @return whether to open the system's prompt, followed by [onLocalNetworkPermissionResult]
     */
    fun openLocalNetworkPermissionPrompt(): Boolean {
        val phase = _syncPhase.value as? SyncPhase.AwaitingLocalNetworkRationale ?: return false
        return _syncPhase.compareAndSet(
            phase,
            SyncPhase.LocalNetworkPermissionPromptOpen(phase.conflict, phase.mediaUsn),
        )
    }

    /** @param canAskAgain whether the system will show its prompt again */
    fun onLocalNetworkPermissionResult(
        granted: Boolean,
        canAskAgain: Boolean,
    ) {
        val phase = _syncPhase.value as? SyncPhase.LocalNetworkPermissionPromptOpen ?: return
        when {
            granted -> requestSync(phase.conflict, phase.mediaUsn)
            canAskAgain -> _syncPhase.compareAndSet(phase, SyncPhase.Idle)
            else -> _syncPhase.compareAndSet(phase, SyncPhase.LocalNetworkPermanentlyDenied(getEndpoint()))
        }
    }

    /** @param mediaUsn see [SyncPhase.AwaitingConflictChoice.mediaUsn] */
    private data class SyncRequest(
        val conflict: ConflictResolution?,
        val syncMedia: Boolean,
        val mediaUsn: Int? = null,
    )

    private fun requestSync(
        conflict: ConflictResolution?,
        mediaUsn: Int?,
    ) {
        val phase = _syncPhase.value
        if (!phase.canStartSync(conflict)) {
            Timber.w("Ignoring sync request: %s", phase)
            return
        }
        if (!isLoggedIn()) {
            Timber.w("User not logged in")
            _syncPhase.compareAndSet(phase, SyncPhase.NeedsLogin)
            return
        }

        launchCatchingIO { _effects.send(DeckPickerEffect.RequestNotificationPermission) }

        val syncMedia = shouldFetchMedia()
        val endpoint = getEndpoint()
        when {
            // Android 17+: custom sync servers on the LAN need ACCESS_LOCAL_NETWORK.
            isLocalNetworkSyncBlocked(AnkiDroidApp.instance, endpoint, Prefs.isCustomSyncEnabled) ->
                _syncPhase.compareAndSet(phase, SyncPhase.AwaitingLocalNetworkRationale(endpoint, conflict, mediaUsn))

            // Warn the user in case the connection is metered
            conflict == null && !Prefs.allowSyncOnMeteredConnections && NetworkUtils.isActiveNetworkMetered() ->
                _syncPhase.compareAndSet(phase, SyncPhase.AwaitingMeteredConfirmation(syncMedia))

            else -> startSync(phase, SyncRequest(conflict, syncMedia, mediaUsn))
        }
    }

    /** Starts the sync if [syncPhase] is still [expected] */
    private fun startSync(
        expected: SyncPhase,
        request: SyncRequest,
    ) {
        val running =
            when (request.conflict) {
                // input is blocked before the first suspension point: the collection is about to close
                ConflictResolution.FULL_DOWNLOAD -> SyncPhase.Running(SyncKind.FullDownload, blockInput = true)
                ConflictResolution.FULL_UPLOAD -> SyncPhase.Running(SyncKind.FullUpload, blockInput = true)
                null -> SyncPhase.Running(SyncKind.Normal)
            }
        if (!_syncPhase.compareAndSet(expected, running)) {
            Timber.w("Sync phase changed: ignoring request")
            return
        }

        // Lazy: otherwise, the sync could complete before syncJob is set
        val job =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                val nextPhase =
                    try {
                        runSync(request)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _effects.send(DeckPickerEffect.HandleException(e))
                        SyncPhase.Idle
                    }
                _syncPhase.update { if (it is SyncPhase.Running) nextPhase else it }
            }
        syncJob = job
        job.invokeOnCompletion { cause ->
            // a newer sync owns the phase
            if (syncJob !== job) return@invokeOnCompletion
            syncJob = null
            // Cancelled, possibly before it started. Otherwise, the next phase was set above
            _syncPhase.update { if (it is SyncPhase.Running) SyncPhase.Idle else it }
            if (cause is CancellationException) onSyncCancelled()
        }
        job.start()
    }

    /** The sync may have completed just before it was cancelled */
    private fun onSyncCancelled() {
        Timber.i("Foreground sync cancelled")
        // no-op if the ViewModel was cleared
        viewModelScope.launch {
            withOpenColOrNull { notetypes.clearCache() }
            notifySubscribersAllValuesChanged(this@DeckPickerViewModel)
            updateDeckList()
        }
    }

    /**
     * @return the phase which follows the sync. It must not be set here, as the phase must be
     * [SyncPhase.Running] until the sync has cleaned up.
     */
    private suspend fun runSync(request: SyncRequest): SyncPhase {
        val auth = withContext(ioDispatcher) { syncAuth() } ?: return SyncPhase.NeedsLogin
        return try {
            when (request.conflict) {
                ConflictResolution.FULL_DOWNLOAD -> runFullSync(auth, SyncKind.FullDownload, request.mediaUsn)
                ConflictResolution.FULL_UPLOAD -> runFullSync(auth, SyncKind.FullUpload, request.mediaUsn)
                null -> runNormalSync(auth, request.syncMedia)
            }
        } catch (e: BackendSyncException.BackendSyncAuthFailedException) {
            // auth failed; log out
            updateLogin("", "")
            throw e
        } catch (e: BackendSyncException) {
            if (!e.isCollectionTooLargeException()) throw e
            SyncPhase.CollectionTooLarge(e.localizedMessage)
        } catch (e: BackendNetworkException) {
            Timber.w(e, "Network error during sync")
            updateDeckList()
            SyncPhase.NetworkError
        }
    }

    private suspend fun runNormalSync(
        auth: SyncAuth,
        syncMedia: Boolean,
    ): SyncPhase {
        Timber.i("Sync: Normal collection sync")
        // Checked first so repeated syncs stay quiet if there is nothing to sync
        val hasChanges =
            when (val status = SyncBackend.status(auth, respectFailureBackoff = false)) {
                is SyncStatusResult.Success -> status.response.required != SyncStatusResponse.Required.NO_CHANGES

                SyncStatusResult.SkippedSyncActive,
                SyncStatusResult.SkippedFailureBackoff,
                -> true

                is SyncStatusResult.Failed -> {
                    Timber.e(status.error, "Failed to get sync status")
                    true
                }
            }
        val showDialog = hasChanges || millisecondsSinceLastSync() > SYNC_DIALOG_MINIMUM_INTERVAL.inWholeMilliseconds

        val output =
            withSyncProgress(
                kind = SyncKind.Normal,
                title = AnkiDroidApp.appResources.getString(R.string.syncing),
                showDialog = showDialog,
                formatProgress = { if (hasNormalSync()) "${normalSync.added}\n${normalSync.removed}" else null },
            ) {
                // media is synced by SyncMediaWorker
                SyncBackend.syncCollection(auth, syncMedia = false)
            }

        val newAuth =
            if (output.hasNewEndpoint() && output.newEndpoint.isNotEmpty()) {
                Timber.i("sync endpoint updated")
                Prefs.currentSyncUri = output.newEndpoint
                syncAuth {
                    hkey = auth.hkey
                    endpoint = output.newEndpoint
                }
            } else {
                auth
            }
        val mediaUsn = if (syncMedia) output.serverMediaUsn else null

        Timber.i("sync result: ${output.required}")
        return when (output.required) {
            // a successful sync returns this value
            SyncCollectionResponse.ChangesRequired.NO_CHANGES -> {
                // The server has the changes: record that, even if the user cancels now
                withContext(NonCancellable) {
                    // scheduler version may have changed
                    withCol { _loadScheduler() }
                    if (hasChanges) {
                        reportSyncCompleted(
                            if (syncMedia) R.string.col_synced_media_in_background else R.string.sync_database_acknowledge,
                            output.serverMessage,
                        )
                    }
                    if (syncMedia) {
                        SyncMediaWorker.start(AnkiDroidApp.instance, newAuth)
                    }
                    onCollectionSynced()
                }
                SyncPhase.Idle
            }

            SyncCollectionResponse.ChangesRequired.FULL_DOWNLOAD -> runFullSync(newAuth, SyncKind.FullDownload, mediaUsn)

            SyncCollectionResponse.ChangesRequired.FULL_UPLOAD -> runFullSync(newAuth, SyncKind.FullUpload, mediaUsn)

            SyncCollectionResponse.ChangesRequired.FULL_SYNC -> SyncPhase.AwaitingConflictChoice(mediaUsn)

            SyncCollectionResponse.ChangesRequired.NORMAL_SYNC,
            SyncCollectionResponse.ChangesRequired.UNRECOGNIZED,
            null,
            -> {
                Timber.e("Unexpected sync status: ${output.required}")
                throw BackendNetworkException(backendError {})
            }
        }
    }

    private suspend fun runFullSync(
        auth: SyncAuth,
        kind: SyncKind,
        mediaUsn: Int?,
    ): SyncPhase {
        Timber.i("Sync: %s requested", kind)
        val isUpload = kind == SyncKind.FullUpload
        val formatAmount = ProgressContext.ofBytes(AnkiDroidApp.instance).formatAmount
        withSyncProgress(
            kind = kind,
            title = withContext(ioDispatcher) { if (isUpload) TR.syncUploadingToAnkiweb() else TR.syncDownloadingFromAnkiweb() },
            showDialog = true,
            formatProgress = {
                if (hasFullSync() && fullSync.total > 0) {
                    formatAmount(ProgressContext.Amount(fullSync.transferred.toLong(), fullSync.total.toLong()))
                } else {
                    null
                }
            },
        ) {
            SyncBackend.fullUploadOrDownload(auth, upload = isUpload, serverUsn = mediaUsn)
        }
        Timber.i("%s completed", kind)
        withContext(NonCancellable) {
            if (mediaUsn != null) {
                SyncMediaWorker.start(AnkiDroidApp.instance, auth)
            }
            reportSyncCompleted(
                if (isUpload) R.string.sync_log_uploading_message else R.string.backup_one_way_sync_from_server,
                serverMessage = "",
            )
            onCollectionSynced()
        }
        return SyncPhase.Idle
    }

    private suspend fun onCollectionSynced() {
        withCol { notetypes.clearCache() }
        notifySubscribersAllValuesChanged(this@DeckPickerViewModel)
        setLastSyncTimeToNow()
        updateDeckList()
    }

    /**
     * Runs [block], which must sync the collection, updating the progress in [syncPhase].
     *
     * @param showDialog Whether to show a dialog, if [block] takes longer than [PROGRESS_DIALOG_DELAY].
     * It remains open if a sync which already shows it continues as a different [kind]
     * @param formatProgress the message to display, or `null` if there is no new one
     */
    private suspend fun <T> withSyncProgress(
        kind: SyncKind,
        title: String,
        showDialog: Boolean,
        formatProgress: Progress.() -> String?,
        block: suspend () -> T,
    ): T =
        coroutineScope {
            updateRunning { copy(kind = kind, title = title, message = "", blockInput = kind != SyncKind.Normal) }
            val progressJob =
                launch {
                    if (!showDialog) return@launch
                    launch {
                        delay(PROGRESS_DIALOG_DELAY)
                        updateRunning { copy(showProgressDialog = true) }
                    }
                    monitorSyncProgress(formatProgress)
                }
            try {
                block()
            } finally {
                progressJob.cancel()
            }
        }

    private suspend fun monitorSyncProgress(formatProgress: Progress.() -> String?) {
        try {
            val backend = withContext(ioDispatcher) { CollectionManager.getBackend() }
            while (true) {
                val message = withContext(ioDispatcher) { backend.latestProgress() }.formatProgress()
                if (message != null) updateRunning { copy(message = message) }
                delay(PROGRESS_POLL_INTERVAL)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // failing to report progress must not fail the sync
            Timber.w(e, "Failed to monitor sync progress")
        }
    }

    /** Updates the progress, unless the sync has ended: this must not replace the phase which follows it */
    private fun updateRunning(update: SyncPhase.Running.() -> SyncPhase.Running) =
        _syncPhase.update { if (it is SyncPhase.Running) it.update() else it }

    /**
     * Shows the result of a sync in the app, or in a notification if the user isn't looking at it.
     *
     * The notification can't be sent as an effect, which would only be handled once the user returns.
     */
    private suspend fun reportSyncCompleted(
        @StringRes messageResId: Int,
        serverMessage: String?,
    ) = when {
        !isInForeground ->
            AnkiDroidApp.instance.showSimpleNotification(
                title = AnkiDroidApp.appResources.getString(R.string.app_name),
                message = AnkiDroidApp.appResources.getString(messageResId),
                channel = com.ichi2.anki.Channel.SYNC,
            )

        serverMessage.isNullOrEmpty() -> _composeEffects.send(DeckPickerComposeEffect.ShowSnackbar(messageResId))

        else -> _effects.send(DeckPickerEffect.ShowSyncMessage(messageResId, serverMessage))
    }

    // endregion

    // region Automatic sync

    /** Performs an automatic sync once startup is complete, or suggests a backup if there's no need */
    fun autoSyncOnStartup() {
        if (autoSyncJob?.isActive == true) return
        launchAutoSync {
            if (!automaticSync()) _effects.send(DeckPickerEffect.ShowBackupPrompt)
        }
    }

    fun autoSyncOnResume() {
        if (!hasCompletedStartup || autoSyncJob?.isActive == true || !canAttemptAutoSync()) return
        launchAutoSync { automaticSync() }
    }

    private fun launchAutoSync(block: suspend () -> Unit) {
        autoSyncJob =
            viewModelScope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _effects.send(DeckPickerEffect.HandleException(e))
                }
            }
    }

    private fun hasAutoSyncIntervalPassed(): Boolean {
        val lastAttemptOrSuccess = maxOf(Prefs.lastSyncTime, lastAutoSyncAttemptMs)
        return TimeManager.time.intTimeMS() - lastAttemptOrSuccess > AUTO_SYNC_MINIMUM_INTERVAL.inWholeMilliseconds
    }

    private fun canAttemptAutoSync(): Boolean {
        val reasonToSkip =
            when {
                syncPhase.value !is SyncPhase.Idle -> "sync phase is ${syncPhase.value}"
                isLoginSyncPending -> "refreshState will sync"
                !Prefs.isAutoSyncEnabled -> "not enabled"
                !Prefs.allowSyncOnMeteredConnections && NetworkUtils.isActiveNetworkMetered() ->
                    "blocked by metered connection"
                // Auto-sync never prompts: skip LAN custom endpoints silently when the grant
                // is missing. The user learns about it at the next foreground sync.
                isLocalNetworkSyncBlocked(AnkiDroidApp.instance, getEndpoint(), Prefs.isCustomSyncEnabled) ->
                    "blocked by missing local network permission"
                !NetworkUtils.isOnline -> "offline"
                !hasAutoSyncIntervalPassed() -> "interval not passed"
                !isLoggedIn() -> "not logged in"
                else -> return true
            }
        Timber.d("autoSync: %s", reasonToSkip)
        return false
    }

    /**
     * Performs a foreground sync if the conditions are met, e.g. user is logged in, there are
     * changes, and auto sync is enabled.
     *
     * @return whether a sync was requested
     */
    private suspend fun automaticSync(): Boolean {
        if (!canAttemptAutoSync()) return false

        val auth = withContext(ioDispatcher) { syncAuth() } ?: return false
        lastAutoSyncAttemptMs = TimeManager.time.intTimeMS()

        val hasChanges =
            when (val statusResult = SyncBackend.status(auth, respectFailureBackoff = true)) {
                is SyncStatusResult.Success ->
                    when (statusResult.response.required) {
                        SyncStatusResponse.Required.NO_CHANGES,
                        SyncStatusResponse.Required.UNRECOGNIZED,
                        null,
                        -> false

                        SyncStatusResponse.Required.FULL_SYNC,
                        SyncStatusResponse.Required.NORMAL_SYNC,
                        -> true
                    }

                SyncStatusResult.SkippedSyncActive -> {
                    Timber.d("autoSync: skipped while sync active")
                    return false
                }

                SyncStatusResult.SkippedFailureBackoff -> {
                    Timber.d("autoSync: skipped due to status failure backoff")
                    return false
                }

                is SyncStatusResult.Failed -> {
                    Timber.w(statusResult.error, "autoSync: failed to get sync status")
                    return false
                }
            }

        // A sync or prompt may have started during the request
        if (syncPhase.value !is SyncPhase.Idle) {
            Timber.d("autoSync: sync phase changed to %s", syncPhase.value)
            return false
        }

        // The user may have logged out or switched accounts while awaiting status
        val currentAuth = if (isLoggedIn()) savedSyncAuth() else null
        if (currentAuth == null || currentAuth.hkey != auth.hkey || currentAuth.endpoint != auth.endpoint) {
            Timber.d("autoSync: account changed during status check")
            return false
        }

        if (!hasChanges) {
            Timber.d("autoSync: no collection changes to sync. Syncing media if set")
            if (shouldFetchMedia()) {
                SyncMediaWorker.start(AnkiDroidApp.instance, auth)
            }
            setLastSyncTimeToNow()
            return false
        }

        Timber.i("autoSync: starting foreground")
        // not sync(), which would cancel this job
        requestSync(conflict = null, mediaUsn = null)
        return true
    }

    // endregion

    fun undo() =
        launchCatchingIO {
            val message = undoAndGetSnackbarMessage()
            updateDeckList()
            _composeEffects.send(DeckPickerComposeEffect.ShowSnackbarMessage(message))
        }

    fun openReviewer() =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.NavigateToReviewer)
        }

    fun openStudyOptionsActivity() =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.NavigateToStudyOptions)
        }

    fun exportDeck(deckId: DeckId) =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.ShowExportDialog(deckId))
        }

    fun showCustomStudyDialog(deckId: DeckId) =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.ShowCustomStudyDialog(deckId))
        }

    fun checkDatabase() =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.CheckDatabase)
        }

    fun showEmptyCardsDialog() =
        launchCatchingIO {
            _effects.send(DeckPickerEffect.ShowEmptyCardsDialog)
        }

    fun addNote(
        deckId: DeckId?,
        setAsCurrent: Boolean,
    ) = launchCatchingIO {
        if (deckId != null && setAsCurrent) {
            withCol { decks.select(deckId) }
        }
        flowOfDestination.emit(NoteEditorLauncher.AddNote(deckId))
    }

    /**
     * Opens the Manage Note Types screen via the Navigation 3 graph.
     */
    fun openManageNoteTypes() = launchCatchingIO { _composeEffects.send(DeckPickerComposeEffect.NavigateToManageNoteTypes) }

    /**
     * Opens study options for the provided deck
     *
     * @param deckId Deck to open options for
     * @param isFiltered (optional) optimization for when we know the deck is filtered
     */
    fun openDeckOptions(
        deckId: DeckId,
        isFiltered: Boolean? = null,
    ) = launchCatchingIO {
        // open cram options if filtered deck, otherwise open regular options
        val filtered = isFiltered ?: withCol { decks.isFiltered(deckId) }
        flowOfDestination.emit(DeckOptionsDestination(deckId = deckId, isFiltered = filtered))
    }

    fun unburyDeck(deckId: DeckId) =
        launchCatchingIO {
            undoableOp { sched.unburyDeck(deckId) }
            updateDeckList()
        }

    /**
     * Launch an asynchronous task to rebuild the deck list and recalculate the deck counts. Use this
     * after any change to a deck (e.g., rename, importing, add/delete) that needs to be reflected
     * in the deck list.
     *
     * This method also triggers an update for the widget to reflect the newly calculated counts.
     */
    @RustCleanup("backup with 5 minute timer, instead of deck list refresh")
    fun updateDeckList(): Job {
        Timber.d("updateDeckList")
        return reloadDeckCounts(triggerBackup = true)
    }

    fun reloadDeckCounts(triggerBackup: Boolean = false): Job {
        loadDeckCounts?.cancel()
        val loadDeckCounts =
            viewModelScope.launch {
                Timber.d("Refreshing deck list")
                // published inside the collection call, so a tree read before a collapse can't be shown after it
                val loaded =
                    withOpenColOrNull {
                        val buriedDecks =
                            db
                                .queryLongList(
                                    "SELECT DISTINCT did FROM cards WHERE queue IN (${SiblingBuried.code}, ${ManuallyBuried.code})",
                                ).toSet()
                        val tree = sched.deckDueTree()
                        // The tree goes last: on the first load, it is what takes [deckListState] out of Loading
                        flowOfCollectionHasNoCards.value = isEmpty
                        flowOfBuriedDecks.value = buriedDecks
                        dueTree = tree
                        true
                    } ?: return@launch

                check(loaded)
                ensureActive()

                if (triggerBackup && Build.FINGERPRINT != "robolectric") {
                    // uses user's desktop settings to determine whether a backup
                    // actually happens
                    launchCatchingIO { performBackupInBackground() }
                }

                launchRefreshSyncState()

                // Read together, so the refresh only queues for the collection twice
                val dayState =
                    withOpenColOrNull {
                        DayState(
                            // Backend returns studiedToday() with newlines for HTML formatting, so we replace them with spaces.
                            studiedToday = sched.studiedToday().replace("\n", " "),
                            timeUntilNextDay = calculateTimeUntilNextDay(sched),
                            schedulerVersion = config.get("schedVer") as? Long ?: 1L,
                            currentDeckId = decks.current().id,
                        )
                    } ?: return@launch
                ensureActive()

                flowOfStudiedTodayStats.value = dayState.studiedToday
                _flowOfTimeUntilNextDay.value = dayState.timeUntilNextDay

                /**
                 * Checks the current scheduler version and prompts the upgrade dialog if using the legacy version.
                 * Ensures the dialog is only shown once per collection load, even if [updateDeckList()] is called multiple times.
                 */
                if (dayState.schedulerVersion == 1L && schedulerUpgradeDialogShownForVersion != 1L) {
                    schedulerUpgradeDialogShownForVersion = 1L
                    flowOfPromptUserToUpdateScheduler.emit(Unit)
                } else {
                    schedulerUpgradeDialogShownForVersion = dayState.schedulerVersion
                }

                // TODO: This is in the wrong place
                // current deck may have changed
                focusedDeck = dayState.currentDeckId

                flowOfDecksReloaded.emit(Unit)
            }
        this.loadDeckCounts = loadDeckCounts
        return loadDeckCounts
    }

    /** Collection state read by [reloadDeckCounts] once the deck list has been published */
    private data class DayState(
        val studiedToday: String,
        val timeUntilNextDay: Long,
        val schedulerVersion: Long,
        val currentDeckId: DeckId,
    )

    private fun launchRefreshSyncState(): Job {
        refreshSyncStateJob?.takeIf { it.isActive }?.let { return it }
        return viewModelScope
            .launch {
                refreshSyncState()
            }.also { refreshSyncStateJob = it }
    }

    suspend fun refreshSyncState() {
        fetchSyncIconState()?.let { _syncState.value = it }
    }

    private suspend fun fetchSyncIconState(): SyncIconState? {
        if (!Prefs.displaySyncStatus) return SyncIconState.Normal
        val auth = withContext(ioDispatcher) { syncAuth() } ?: return SyncIconState.NotLoggedIn
        return when (val result = SyncBackend.status(auth, respectFailureBackoff = true, dispatcher = ioDispatcher)) {
            is SyncStatusResult.Success -> {
                val output = result.response
                if (output.hasNewEndpoint() && output.newEndpoint.isNotEmpty()) {
                    Prefs.currentSyncUri = output.newEndpoint
                }
                when (val required = output.required) {
                    SyncStatusResponse.Required.NO_CHANGES -> SyncIconState.Normal
                    SyncStatusResponse.Required.NORMAL_SYNC -> SyncIconState.PendingChanges
                    SyncStatusResponse.Required.FULL_SYNC -> SyncIconState.OneWay
                    SyncStatusResponse.Required.UNRECOGNIZED, null -> {
                        Timber.w("Unexpected sync status response: %s. Defaulting to Normal.", required)
                        SyncIconState.Normal
                    }
                }
            }

            SyncStatusResult.SkippedSyncActive,
            SyncStatusResult.SkippedFailureBackoff,
            -> null

            is SyncStatusResult.Failed -> {
                if (result.error !is BackendNetworkException) {
                    Timber.d(result.error, "error obtaining sync status: collection likely closed")
                }
                SyncIconState.Normal
            }
        }
    }

    fun updateDeckFilter(filterText: String) {
        Timber.d("filter: %s", filterText)
        flowOfCurrentDeckFilter.value = filterText
    }

    fun toggleDeckExpand(deckId: DeckId) =
        viewModelScope.launch {
            withCol {
                dueTree?.find(deckId)?.run {
                    val collapse = !collapsed
                    decks.setCollapsed(did, collapse, SetDeckCollapsedRequest.Scope.REVIEWER)
                    collapsed = collapse
                }
            }
            flowOfRefreshDeckList.emit(Unit)
        }

    sealed class CreateDeckDialogState {
        data object Hidden : CreateDeckDialogState()

        data class Visible(
            val type: DeckDialogType,
            val titleResId: Int,
            val initialName: String = "",
            val parentId: DeckId? = null,
            val deckIdToRename: DeckId? = null,
        ) : CreateDeckDialogState()
    }

    /**
     * Starts the check which decides what [DeckPicker] shows, updating [startupState].
     *
     * Requests the storage permission if it is missing. Otherwise the collection is opened in the
     * background: this waits for the collection queue, which a sync on an unresponsive server can
     * hold for minutes.
     *
     * Call this each time the activity is created: the collection may have been closed or replaced
     * while this ViewModel survived.
     */
    fun handleStartup(environment: AnkiDroidEnvironment) {
        resetStartup()
        if (!environment.hasRequiredPermissions()) {
            Timber.i("${this.javaClass.simpleName}: postponing startup code - permission screen shown")
            onStartupChecked(StartupState.NeedsPermissions(environment.requiredPermissions))
            return
        }

        Timber.d("handleStartup: Continuing after permission granted")
        // the decks may belong to a collection which was replaced
        if (!CollectionManager.isCollectionOpenFlow.value) dueTree = null
        startupJob =
            viewModelScope.launch {
                val failure =
                    withContext(ioDispatcher) {
                        InitialActivity.getStartupFailureType(environment::initializeAnkiDroidFolder)
                    }
                ensureActive()

                if (failure != null) {
                    onStartupChecked(StartupState.Failed(failure))
                    awaitCollectionReopened()
                    // The startup dialogs and automatic sync are left for the next launch: they could
                    // interfere with the recovery which opened the collection
                    Timber.i("Collection opened after startup failed")
                    pendingStartupResult.value = null
                    _startupState.value = StartupState.Ready
                    return@launch
                }

                configureRenderingMode()
                onStartupChecked(StartupState.Ready)
            }
    }

    /** Returns to [StartupState.Loading], until the next call to [handleStartup] */
    fun resetStartup() {
        startupJob?.cancel()
        hasCompletedStartup = false
        pendingStartupResult.value = null
        _startupState.value = StartupState.Loading
    }

    private fun onStartupChecked(result: StartupState) {
        Timber.d("onStartupChecked: %s", result)
        _startupState.value = result
        pendingStartupResult.value = result
    }

    /** @return `true` if [result] is current, and the caller is the first to act on it */
    fun consumeStartupResult(result: StartupState): Boolean = pendingStartupResult.compareAndSet(result, null)

    /** Waits for the collection to open, such as by restoring a backup after startup failed */
    private suspend fun awaitCollectionReopened() {
        CollectionManager.isCollectionOpenFlow.first { isOpen -> !isOpen }
        CollectionManager.isCollectionOpenFlow.first { isOpen -> isOpen }
    }

    /**
     * Calculates the time in milliseconds until the next Anki day rollover.
     * @param sched The scheduler to get the day cutoff from
     * @return Time in milliseconds until next day, or 0 if already past cutoff
     */
    private fun calculateTimeUntilNextDay(sched: Scheduler): Long =
        (sched.dayCutoff * 1000 - TimeManager.time.intTimeMS()).coerceAtLeast(0L)

    interface AnkiDroidEnvironment {
        fun hasRequiredPermissions(): Boolean

        val requiredPermissions: PermissionSet

        fun initializeAnkiDroidFolder(): Boolean
    }

    companion object {
        private const val SYNC_PHASE_KEY = "syncPhase"

        private val PROGRESS_DIALOG_DELAY = 600.milliseconds
        private val PROGRESS_POLL_INTERVAL = 100.milliseconds

        /** A sync without changes only shows its progress if the last one was longer ago than this */
        private val SYNC_DIALOG_MINIMUM_INTERVAL = 5.seconds

        private val AUTO_SYNC_MINIMUM_INTERVAL = 10.minutes

        private fun SavedStateHandle.restoreSyncPhase(): SyncPhase {
            val state = get<Bundle>(SYNC_PHASE_KEY) ?: return SyncPhase.Idle
            state.classLoader = SyncPhase::class.java.classLoader
            return BundleCompat.getParcelable(state, SYNC_PHASE_KEY, SyncPhase.Prompt::class.java) ?: SyncPhase.Idle
        }
    }
}

/** Progress of the check run by [DeckPickerViewModel.handleStartup] */
sealed interface StartupState {
    /** The check is running */
    data object Loading : StartupState

    /** The collection can't be accessed until the user grants [requiredPermissions] */
    data class NeedsPermissions(
        val requiredPermissions: PermissionSet,
    ) : StartupState

    /**
     * The app failed to start and is probably unusable (e.g. No disk space/DB corrupt)
     *
     * @see InitialActivity.StartupFailure
     */
    data class Failed(
        val failure: InitialActivity.StartupFailure,
    ) : StartupState

    /** The collection was opened. It may be closed afterwards: see [CollectionManager.isCollectionOpenFlow] */
    data object Ready : StartupState
}

/** Contents of the deck list */
sealed interface DeckListState {
    /** The decks haven't been read from the collection yet */
    data object Loading : DeckListState

    /** The collection only has an empty default deck */
    data object NewCollection : DeckListState

    /** @param decks the visible decks. Empty if no deck matches the user's search */
    data class Loaded(
        val decks: List<DisplayDeckNode>,
        val hasSubDecks: Boolean,
    ) : DeckListState
}

/** Result of [DeckPickerViewModel.deleteDeck] */
data class DeckDeletionResult(
    val deckName: String,
    val cardsDeleted: Int,
) {
    /**
     * @see GeneratedTranslations.browsingCardsDeletedWithDeckname
     */
    // TODO: Somewhat questionable meaning: {count} cards deleted from {deck_name}.
    @CheckResult
    fun toHumanReadableString() =
        TR.browsingCardsDeletedWithDeckname(
            count = cardsDeleted,
            deckName = deckName,
        )
}

/** Result of [DeckPickerViewModel.deleteEmptyCards] */
data class EmptyCardsResult(
    val cardsDeleted: Int,
) {
    /**
     * @see GeneratedTranslations.emptyCardsDeletedCount */
    @CheckResult
    fun toHumanReadableString() = TR.emptyCardsDeletedCount(cardsDeleted)
}

/**
 * A one-shot side effect emitted by [DeckPickerViewModel] and consumed by Compose.
 *
 * Keeping Compose-only effects separate avoids competing collectors on the Activity effect stream.
 */
sealed class DeckPickerComposeEffect {
    /** Show a snackbar with an undo action */
    data class ShowUndoSnackbar(
        val message: String,
    ) : DeckPickerComposeEffect()

    /** Show a simple snackbar from a string resource ID */
    data class ShowSnackbar(
        val messageResId: Int,
    ) : DeckPickerComposeEffect()

    /** Show a simple snackbar from a string message */
    data class ShowSnackbarMessage(
        val message: String,
    ) : DeckPickerComposeEffect()

    /** Handle the result of a deck selection (study, empty, congrats) */
    data class HandleDeckSelection(
        val result: DeckSelectionResult,
    ) : DeckPickerComposeEffect()

    /** Navigate to the in-graph Manage Note Types screen */
    data object NavigateToManageNoteTypes : DeckPickerComposeEffect()
}

/**
 * A one-shot side effect emitted by [DeckPickerViewModel] and consumed by [DeckPicker].
 */
sealed class DeckPickerEffect {
    /** Ask to post notifications, which report the progress and result of a sync */
    data object RequestNotificationPermission : DeckPickerEffect()

    /** Show the message which the server sent with the result of a sync */
    data class ShowSyncMessage(
        val titleResId: Int,
        val message: String,
    ) : DeckPickerEffect()

    /** Handle an unexpected [exception], such as a corrupt collection, as if [DeckPicker] threw it */
    data class HandleException(
        val exception: Exception,
    ) : DeckPickerEffect()

    /** Suggest a backup, if it's due. Sent if there was nothing to sync on startup */
    data object ShowBackupPrompt : DeckPickerEffect()

    /** Open the reviewer for the current/selected deck */
    data object NavigateToReviewer : DeckPickerEffect()

    /** Open the study options activity */
    data object NavigateToStudyOptions : DeckPickerEffect()

    /** Show the export options dialog for the given deck */
    data class ShowExportDialog(
        val deckId: DeckId,
    ) : DeckPickerEffect()

    /** Show custom study dialog */
    data class ShowCustomStudyDialog(
        val deckId: DeckId,
    ) : DeckPickerEffect()

    /** Rebuild a filtered deck */
    data class RebuildFilteredDeck(
        val deckId: DeckId,
    ) : DeckPickerEffect()

    /** Ask whether to check the database */
    data object CheckDatabase : DeckPickerEffect()

    /** Check the database. The user has already confirmed this */
    data object RunDatabaseCheck : DeckPickerEffect()

    /** Show the empty cards dialog */
    data object ShowEmptyCardsDialog : DeckPickerEffect()
}
