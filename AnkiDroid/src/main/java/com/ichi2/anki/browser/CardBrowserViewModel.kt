// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2023, 2026 David Allison <davidallisongithub@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Ashish Yadav <mailtoashish693@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 GuTS805 <alok020505@gmail.com>

package com.ichi2.anki.browser

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import androidx.annotation.CheckResult
import androidx.core.content.edit
import androidx.core.os.BundleCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import anki.collection.OpChanges
import anki.collection.OpChangesWithCount
import anki.config.ConfigKey
import anki.scheduler.CardAnswer.Rating
import anki.search.BrowserColumns
import anki.search.BrowserRow
import anki.search.searchNode
import com.ichi2.anki.AnkiDroidApp
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.DeckSpinnerSelection.Companion.ALL_DECKS_ID
import com.ichi2.anki.Flag
import com.ichi2.anki.R
import com.ichi2.anki.SnackbarMessageEvent
import com.ichi2.anki.browser.CardBrowserViewModel.ChangeMultiSelectMode.MultiSelectCause
import com.ichi2.anki.browser.CardBrowserViewModel.ChangeMultiSelectMode.SingleSelectCause
import com.ichi2.anki.browser.CardBrowserViewModel.ToggleSelectionState.SELECT_ALL
import com.ichi2.anki.browser.CardBrowserViewModel.ToggleSelectionState.SELECT_NONE
import com.ichi2.anki.browser.RepositionCardsRequest.RepositionData
import com.ichi2.anki.common.annotations.NeedsTest
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.dialogs.compose.DeckDialogType
import com.ichi2.anki.dialogs.compose.TagsState
import com.ichi2.anki.export.ExportDialogFragment.ExportType
import com.ichi2.anki.ioDispatcher
import com.ichi2.anki.launchCatchingIO
import com.ichi2.anki.libanki.Card
import com.ichi2.anki.libanki.CardId
import com.ichi2.anki.libanki.CardType
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.libanki.Decks
import com.ichi2.anki.libanki.QueueType
import com.ichi2.anki.libanki.QueueType.ManuallyBuried
import com.ichi2.anki.libanki.QueueType.SiblingBuried
import com.ichi2.anki.libanki.notesOfCards
import com.ichi2.anki.model.CardsOrNotes
import com.ichi2.anki.model.CardsOrNotes.CARDS
import com.ichi2.anki.model.CardsOrNotes.NOTES
import com.ichi2.anki.model.SelectableDeck
import com.ichi2.anki.model.SortType
import com.ichi2.anki.observability.ChangeManager
import com.ichi2.anki.observability.undoableOp
import com.ichi2.anki.pages.CardInfoDestination
import com.ichi2.anki.preferences.SharedPreferencesProvider
import com.ichi2.anki.progress.HasProgress
import com.ichi2.anki.progress.ProgressManager
import com.ichi2.anki.utils.ext.normalizeForSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.combineTransform
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flattenMerge
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import net.ankiweb.rsdroid.BackendException
import net.ankiweb.rsdroid.exceptions.BackendDeckIsFilteredException
import net.ankiweb.rsdroid.exceptions.BackendNotFoundException
import org.jetbrains.annotations.VisibleForTesting
import timber.log.Timber
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Collections
import kotlin.math.max
import kotlin.math.min

// TODO: move the tag computation to ViewModel

/**
 * ViewModel for [com.ichi2.anki.CardBrowser]
 *
 * @param lastDeckIdRepository returns the last selected ID. See [LastDeckIdRepository]
 * @param cacheDir Temporary location to store data too large to pass via intent
 * @param options Options passed to CardBrowser on startup
 * @param preferences Accessor for `SharedPreferences`
 * @param isFragmented `true` if a NoteEditor side panel is displayed (x-large displays)
 * @param manualInit test-only: defer `initCompleted` until `manualInit()` is called
 */
@NeedsTest("reverseDirectionFlow/sortTypeFlow are not updated on .launch { }")
@NeedsTest("columIndex1/2 config is not not updated on init")
@NeedsTest("13442: selected deck is not changed, as this affects the reviewer")
@NeedsTest("search is called after launch()")
class CardBrowserViewModel(
    private val lastDeckIdRepository: LastDeckIdRepository,
    private val cacheDir: File,
    private val options: CardBrowserLaunchOptions?,
    preferences: SharedPreferencesProvider,
    val isFragmented: Boolean,
    val savedStateHandle: SavedStateHandle,
    private val manualInit: Boolean = false,
) : ViewModel(),
    SharedPreferencesProvider by preferences,
    HasProgress<CardBrowserProgress> {
    override val progressManager = ProgressManager<CardBrowserProgress>()

    // TODO: abstract so we can use a `Context` and `pref_display_filenames_in_browser_key`
    val showMediaFilenames = sharedPrefs().getBoolean("card_browser_show_media_filenames", false)

    /** A job which ensures that parallel searches do not occur */
    var searchJob: Job? = null
        private set

    // temporary flow for refactoring - called when cards are cleared
    val flowOfCardsUpdated = MutableSharedFlow<Unit>()

    private val refreshTrigger =
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    fun notifyRefreshRequired() {
        refreshTrigger.tryEmit(Unit)
    }

    private val _browserRows = MutableStateFlow<List<BrowserRowWithId>>(emptyList())
    val browserRows: StateFlow<List<BrowserRowWithId>> = _browserRows

    val cards = BrowserRowCollection(CARDS, mutableListOf())

    private val _searchState = MutableStateFlow<SearchState>(SearchState.Initializing)
    val searchState: StateFlow<SearchState> = _searchState

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    val flowOfSearchTerms = MutableStateFlow("")

    val searchTerms: String
        get() = flowOfSearchTerms.value

    /** Tracks pending selection to restore - prevents subsequent searches from clearing it */
    private var pendingSelectionToRestore: List<CardOrNoteId>? = null

    @VisibleForTesting
    var restrictOnDeck: String = ""
        private set

    /** text in the search box (potentially unsubmitted) */
    // this does not currently bind to the value in the UI and is only used for posting
    val flowOfFilterQuery = MutableSharedFlow<String>()

    /**
     * Whether the browser is working in Cards mode or Notes mode.
     * default: [CARDS]
     * */
    private val flowOfCardsOrNotes = MutableStateFlow(CARDS)
    val cardsOrNotes get() = flowOfCardsOrNotes.value

    private val _sortTypeFlow = MutableStateFlow(SortType.NO_SORTING)
    val sortTypeFlow: StateFlow<SortType> = _sortTypeFlow
    val order get() = _sortTypeFlow.value

    private val reverseDirectionFlow = MutableStateFlow(ReverseDirection(isSortDescending = false))
    val isSortDescendingValue get() = reverseDirectionFlow.value.isSortDescending

    val isSortDescending: StateFlow<Boolean> =
        reverseDirectionFlow
            .map { it.isSortDescending }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setSortDescending(descending: Boolean) {
        if (reverseDirectionFlow.value.isSortDescending == descending) return
        reverseDirectionFlow.update { ReverseDirection(isSortDescending = descending) }

        launchSearchForCards()
    }

    /**
     * A map from column backend key to backend column definition
     *
     * @see [flowOfColumnHeadings]
     */
    private val flowOfAllColumns = MutableSharedFlow<Map<String, BrowserColumns.Column>>()

    val flowOfActiveColumns =
        MutableStateFlow(
            BrowserColumnCollection(
                listOf(
                    CardBrowserColumn.QUESTION,
                    CardBrowserColumn.ANSWER,
                ),
            ),
        )

    @get:VisibleForTesting
    val activeColumns
        get() = flowOfActiveColumns.value.columns

    val flowOfSearchQueryExpanded = MutableStateFlow(false)

    private val searchQueryInputFlow = MutableStateFlow<String?>(null)

    /** The query which is currently in the search box, potentially null. Only set when search box was open  */
    val tempSearchQuery get() = searchQueryInputFlow.value

    val flowOfIsTruncated: MutableStateFlow<Boolean> =
        MutableStateFlow(sharedPrefs().getBoolean("isTruncated", false))
    val isTruncated get() = flowOfIsTruncated.value

    var shouldIgnoreAccents: Boolean = false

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

    fun showRenameDeckDialog(
        deckId: DeckId,
        currentName: String,
    ) {
        _createDeckDialogState.value =
            CreateDeckDialogState.Visible(
                type = DeckDialogType.RENAME_DECK,
                titleResId = R.string.rename_deck,
                initialName = currentName,
                deckIdToRename = deckId,
            )
    }

    fun showCreateSubDeckDialog(parentId: DeckId) {
        _createDeckDialogState.value =
            CreateDeckDialogState.Visible(
                type = DeckDialogType.SUB_DECK,
                titleResId = R.string.create_subdeck,
                parentId = parentId,
            )
    }

    fun showCreateFilteredDeckDialog() {
        viewModelScope.launch {
            try {
                val initialName = withCol { sched.getOrCreateFilteredDeck(did = 0).name }
                _createDeckDialogState.value =
                    CreateDeckDialogState.Visible(
                        type = DeckDialogType.FILTERED_DECK,
                        titleResId = R.string.new_deck,
                        initialName = initialName,
                    )
            } catch (e: Exception) {
                Timber.w(e, "Failed to create filtered deck dialog")
                flowOfSnackbarMessage.emit(R.string.something_wrong)
            }
        }
    }

    fun dismissCreateDeckDialog() {
        _createDeckDialogState.value = CreateDeckDialogState.Hidden
    }

    // New Compose dialog states
    private val _showDeckSelectionDialog = MutableStateFlow(false)
    val showDeckSelectionDialog = _showDeckSelectionDialog.asStateFlow()

    private val _showSetDueDateDialog = MutableStateFlow(false)
    val showSetDueDateDialog = _showSetDueDateDialog.asStateFlow()

    private val _showForgetCardsDialog = MutableStateFlow(false)
    val showForgetCardsDialog = _showForgetCardsDialog.asStateFlow()

    private val _showGradeNowDialog = MutableStateFlow(false)
    val showGradeNowDialog = _showGradeNowDialog.asStateFlow()

    sealed interface RepositionDialogState {
        data object Hidden : RepositionDialogState

        data class Visible(
            val queueTop: Int,
            val queueBottom: Int,
            val random: Boolean,
            val shift: Boolean,
        ) : RepositionDialogState
    }

    private val _repositionDialogState =
        MutableStateFlow<RepositionDialogState>(RepositionDialogState.Hidden)
    val repositionDialogState = _repositionDialogState.asStateFlow()

    fun showDeckSelectionDialog(show: Boolean) {
        _showDeckSelectionDialog.value = show
    }

    fun showSetDueDateDialog(show: Boolean) {
        _showSetDueDateDialog.value = show
    }

    fun showForgetCardsDialog(show: Boolean) {
        _showForgetCardsDialog.value = show
    }

    fun showGradeNowDialog(show: Boolean) {
        _showGradeNowDialog.value = show
    }

    fun showRepositionDialog(state: RepositionDialogState) {
        _repositionDialogState.value = state
    }

    // Compose database operations
    fun forgetSelectedCards(
        restorePosition: Boolean,
        resetCounts: Boolean,
    ) {
        viewModelScope.launch {
            val cardsIds = queryAllSelectedCardIds()
            Timber.i(
                "forgetting %d cards, restorePosition = %b, resetCounts = %b",
                cardsIds.size,
                restorePosition,
                resetCounts,
            )
            try {
                undoableOp {
                    sched.forgetCards(
                        cardsIds,
                        restorePosition = restorePosition,
                        resetCounts = resetCounts,
                    )
                }
                Timber.d("forgot %d cards", cardsIds.size)
                val resources = AnkiDroidApp.instance.resources
                emitSnackbarMessage(
                    resources.getQuantityString(
                        R.plurals.reset_cards_dialog_acknowledge,
                        cardsIds.size,
                        cardsIds.size,
                    ),
                )
            } catch (e: Exception) {
                Timber.w(e, "Failed to forget cards")
                emitSnackbarMessage(AnkiDroidApp.instance.getString(R.string.something_wrong))
            }
        }
    }

    fun gradeSelectedCards(rating: Rating) {
        viewModelScope.launch {
            val ids = queryAllSelectedCardIds()
            if (!ids.any()) {
                Timber.w("no selected cards to grade")
                return@launch
            }
            Timber.d("Grading %d cards as %s", ids.size, rating.name)
            try {
                undoableOp { backend.gradeNow(ids, rating) }
                val resources = AnkiDroidApp.instance.resources
                emitSnackbarMessage(
                    TR.schedulingGradedCardsDone(ids.size),
                    resources.getString(R.string.undo),
                ) {
                    viewModelScope.launch {
                        undo()
                        launchSearchForCards()
                    }
                }
            } catch (e: Exception) {
                Timber.w(e, "Failed to grade cards")
                emitSnackbarMessage(AnkiDroidApp.instance.getString(R.string.something_wrong))
            }
        }
    }

    fun repositionSelectedCards(
        position: Int,
        step: Int,
        shuffle: Boolean,
        shift: Boolean,
    ) {
        viewModelScope.launch {
            try {
                val count =
                    repositionSelectedRows(
                        position = position,
                        step = step,
                        shuffle = shuffle,
                        shift = shift,
                    )
                emitSnackbarMessage(TR.browsingChangedNewPosition(count))
            } catch (e: Exception) {
                Timber.w(e, "Failed to reposition cards")
                emitSnackbarMessage(AnkiDroidApp.instance.getString(R.string.something_wrong))
            }
        }
    }

    suspend fun validateDeckName(
        name: String,
        dialogState: CreateDeckDialogState.Visible,
    ): DeckPickerViewModel.DeckNameError? =
        when {
            name.isBlank() -> null
            !Decks.isValidDeckName(
                getFullDeckName(
                    name,
                    dialogState,
                ),
            ) -> DeckPickerViewModel.DeckNameError.INVALID_NAME

            deckExists(name, dialogState) -> DeckPickerViewModel.DeckNameError.ALREADY_EXISTS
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
                            decks.newFiltered(name)
                        }
                    }
                }

                if (operationSucceeded) {
                    _createDeckDialogState.value = CreateDeckDialogState.Hidden
                    val messageResId =
                        when (state.type) {
                            DeckDialogType.RENAME_DECK -> R.string.deck_renamed
                            else -> R.string.deck_created
                        }
                    flowOfSnackbarMessage.emit(messageResId)
                } else {
                    // Keep dialog open and show error
                    flowOfSnackbarMessage.emit(R.string.something_wrong)
                }
            } catch (e: CancellationException) {
                throw e // Don't catch coroutine cancellation
            } catch (e: BackendDeckIsFilteredException) {
                val backendMsg = (e.localizedMessage ?: e.message).takeIf { !it.isNullOrBlank() }
                if (backendMsg != null) {
                    flowOfSnackbarString.emit(SnackbarMessageEvent(backendMsg))
                } else {
                    flowOfSnackbarMessage.emit(R.string.something_wrong)
                }
            } catch (e: Exception) {
                Timber.w(e, "Failed to create/rename deck")
                flowOfSnackbarMessage.emit(R.string.something_wrong)
            }
        }
    }

    private val _selectedRows: MutableSet<CardOrNoteId> =
        Collections.synchronizedSet(LinkedHashSet())

    // immutable accessor for _selectedRows
    val selectedRows: Set<CardOrNoteId> get() = _selectedRows

    val flowOfMultiSelectModeChanged =
        MutableStateFlow<ChangeMultiSelectMode>(
            ChangeMultiSelectMode.fromState(
                savedStateHandle[STATE_MULTISELECT] ?: false,
            ),
        )

    data class RowSelection(
        val rowId: CardOrNoteId,
        val topOffset: Int,
    )

    val isInMultiSelectMode
        get() = flowOfMultiSelectModeChanged.value.resultedInMultiSelect

    private val _flowOfSelectedRows = MutableStateFlow<Set<CardOrNoteId>>(emptySet())
    val flowOfSelectedRows: StateFlow<Set<CardOrNoteId>> = _flowOfSelectedRows

    val flowOfToggleSelectionState: StateFlow<ToggleSelectionState> =
        combine(flowOfSelectedRows, browserRows) { selected, all ->
            if (all.isEmpty() || selected.size < all.size) {
                SELECT_ALL
            } else {
                SELECT_NONE
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = SELECT_ALL,
        )

    val cardSelectionEventFlow = MutableSharedFlow<Unit>()

    /**
     * If cards are marked or flagged
     */
    val flowOfCardStateChanged = MutableSharedFlow<Unit>()

    /**
     * Opens a prompt for the user to input a saved search name
     *
     * The parameter is the 'searchTerms' to be used in the saved search
     */
    val flowOfSaveSearchNamePrompt = MutableSharedFlow<String>()

    val flowOfSnackbarMessage = MutableSharedFlow<Int>()

    val flowOfSnackbarString = MutableSharedFlow<SnackbarMessageEvent>()

    fun emitSnackbarMessage(
        message: String,
        actionLabel: String? = null,
        action: (() -> Unit)? = null,
    ) {
        viewModelScope.launch {
            flowOfSnackbarString.emit(SnackbarMessageEvent(message, actionLabel, action))
        }
    }

    val flowOfDeleteResult = MutableSharedFlow<Int>()

    var focusedRow: CardOrNoteId? = null
        set(value) {
            if (!isFragmented) return
            field = value
        }

    suspend fun queryAllSelectedCardIds() = BrowserRowCollection(this.cardsOrNotes, selectedRows.toMutableList()).queryCardIds()

    suspend fun queryAllSelectedNoteIds() = BrowserRowCollection(this.cardsOrNotes, selectedRows.toMutableList()).queryNoteIds()

    @VisibleForTesting
    internal suspend fun queryAllCardIds() = cards.queryCardIds()

    var lastSelectedId: CardOrNoteId? = null

    val lastDeckId: DeckId?
        get() = lastDeckIdRepository.lastDeckId

    suspend fun setSelectedDeck(deck: SelectableDeck) {
        val deckId =
            when (deck) {
                is SelectableDeck.AllDecks -> ALL_DECKS_ID
                is SelectableDeck.Deck -> deck.deckId
            }
        setSelectedDeckInternal(deckId)
    }

    private suspend fun setSelectedDeckInternal(deckId: DeckId) {
        Timber.i("setting deck: %d", deckId)
        lastDeckIdRepository.lastDeckId = deckId
        restrictOnDeck =
            if (deckId == ALL_DECKS_ID) {
                ""
            } else {
                withCol {
                    val deckName = decks.name(deckId)
                    // The backend escapes wildcards in deck names, except for a deck named exactly `_*`,
                    // which would otherwise act as a wildcard matching every deck.
                    if (deckName == "_*") {
                        """deck:\_\*"""
                    } else {
                        buildSearchString(searchNode { deck = deckName })
                    }
                }
            }
        flowOfDeckId.update { deckId }
    }

    private val flowOfDeckId = MutableStateFlow(lastDeckId)
    val deckId get() = flowOfDeckId.value

    val flowOfDeckSelection =
        flowOfDeckId.map { did ->
            when (did) {
                ALL_DECKS_ID -> return@map SelectableDeck.AllDecks
                null -> return@map null
                else -> return@map SelectableDeck.Deck.fromId(did)
            }
        }

    suspend fun queryCardInfoDestination(): CardInfoDestination? {
        val firstSelectedCard = selectedRows.firstOrNull()?.toCardIdOrNull(cardsOrNotes) ?: return null
        return CardInfoDestination(firstSelectedCard, TR.cardStatsCurrentCard(TR.qtMiscBrowse()))
    }

    /**
     * Converts a [CardOrNoteId] to a [CardId].
     *
     * This is not a trivial operation when in notes mode, as a database lookup is required.
     */
    suspend fun queryDataForCardEdit(id: CardOrNoteId): CardId? = id.toCardIdOrNull(cardsOrNotes)

    private suspend fun getInitialDeck(): SelectableDeck {
        val search =
            when (options) {
                is CardBrowserLaunchOptions.SearchQueryJs -> options.search
                is CardBrowserLaunchOptions.DeepLink -> options.search
                is CardBrowserLaunchOptions.SystemContextMenu -> options.search.toString()
                else -> null
            }
        val deckName = search?.let { extractDeckNameFromSearch(it) }
        if (deckName != null) {
            val did = withCol { decks.id(deckName) }
            if (did != 0L) {
                return SelectableDeck.Deck(deckId = did, name = deckName)
            }
        }

        val lastDeckId = lastDeckId
        if (lastDeckId == ALL_DECKS_ID) {
            return SelectableDeck.AllDecks
        }

        // If a valid value for last deck exists then use it, otherwise use libanki selected deck
        val idToUse =
            if (lastDeckId != null && withCol { decks.getLegacy(lastDeckId) != null }) {
                lastDeckId
            } else {
                withCol { decks.selected() }
            }

        return SelectableDeck.Deck(deckId = idToUse, name = withCol { decks.name(idToUse) })
    }

    /**
     * Return the deck name from a search string, if it exists.
     * e.g. "deck:hello" -> "hello"
     *      "deck:'hello'" -> "hello"
     *      "deck:\"hello\"" -> "hello"
     */
    private fun extractDeckNameFromSearch(search: String): String? {
        /*
        (?i) makes the match case-insensitive.
        \bdeck: ensures we match the whole word "deck:"
        \s* matches zero or more whitespace characters.
        The rest of the regex captures the deck name, which can be in one of three forms:
        1. "((?:\\.|[^"\\])*)" - A double-quoted string. It handles escaped quotes.
        2. '((?:\\.|[^'\\])*)' - A single-quoted string. It also handles escaped quotes.
        3. ([^\s)]+) - An unquoted string, which ends at the first space or closing parenthesis.
         */
        val regex = Regex("""(?i)\bdeck:\s*(?:"((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)'|([^\s)]+))""")
        val m = regex.find(search) ?: return null
        // The deck name is in one of the capturing groups.
        val raw = m.groups[1]?.value ?: m.groups[2]?.value ?: m.groups[3]?.value ?: return null
        // Finally, un-escape any quotes in the deck name.
        return raw.replace("\\\"", "\"").replace("\\'", "'")
    }

    val flowOfInitCompleted = MutableStateFlow(false)

    val flowOfColumnHeadings: StateFlow<List<ColumnHeading>> =
        combine(
            flowOfActiveColumns,
            flowOfCardsOrNotes,
            flowOfAllColumns,
        ) { activeColumns, cardsOrNotes, allColumns ->
            Timber.d("updated headings for %d columns", activeColumns.count)
            activeColumns.columns.map {
                ColumnHeading(
                    label = allColumns[it.ankiColumnKey]!!.getLabel(cardsOrNotes),
                    ankiColumnKey = it.ankiColumnKey,
                )
            }
            // stateIn is required for tests
        }.stateIn(viewModelScope, SharingStarted.Eagerly, initialValue = emptyList())

    /**
     * Whether the task launched from CardBrowserViewModel.init has completed.
     *
     * If `false`, we don't have the initial values to perform the first search
     */
    @get:VisibleForTesting
    val initCompleted get() = flowOfInitCompleted.value

    /**
     * A search should be triggered if these properties change
     */
    private val searchRequested = flowOf(flowOfCardsOrNotes, flowOfDeckId).flattenMerge()

    /**
     * Emits an item when:
     * * [initCompleted] is true
     * * A property which defines the search has been changed ([searchRequested])
     *
     * @see launchSearchForCards
     */
    private val performSearchFlow =
        flowOfInitCompleted.combineTransform(searchRequested) { init, _ ->
            if (!init) return@combineTransform
            emit(Unit)
        }

    /*
    sealed class TagsState {
        data object Loading : TagsState()
        data class Loaded(val tags: List<String>) : TagsState()
    }
     */

    private val _allTags = MutableStateFlow<TagsState>(TagsState.Loading)
    val allTags: StateFlow<TagsState> = _allTags

    private val _selectedTags = MutableStateFlow<Set<String>>(emptySet())
    val selectedTags: StateFlow<Set<String>> = _selectedTags

    private val _deckTags = MutableStateFlow<Set<String>>(emptySet())
    val deckTags: StateFlow<Set<String>> = _deckTags

    private val _filterTagsByDeck =
        MutableStateFlow(
            sharedPrefs().getBoolean("card_browser_filter_tags_by_deck", false),
        )
    val filterTagsByDeck: StateFlow<Boolean> = _filterTagsByDeck

    private var tagsLoading = false

    init {
        Timber.d("CardBrowserViewModel::init")

        var selectAllDecks = false
        when (options) {
            is CardBrowserLaunchOptions.SystemContextMenu -> {
                flowOfSearchTerms.value = options.search.toString()
            }

            is CardBrowserLaunchOptions.SearchQueryJs -> {
                flowOfSearchTerms.value = options.search
                selectAllDecks = options.allDecks
            }

            is CardBrowserLaunchOptions.DeepLink -> {
                flowOfSearchTerms.value = options.search
            }

            null -> {}
        }

        performSearchFlow
            .onEach {
                launchSearchForCards()
            }.launchIn(viewModelScope)

        refreshTrigger
            .onEach {
                launchSearchForCards(clearList = false)
            }.launchIn(viewModelScope)

        reverseDirectionFlow
            .ignoreValuesFromViewModelLaunch()
            .onEach { newValue -> withCol { newValue.updateConfig(config) } }
            .launchIn(viewModelScope)

        _sortTypeFlow
            .ignoreValuesFromViewModelLaunch()
            .onEach { sortType -> withCol { sortType.save(config, sharedPrefs()) } }
            .launchIn(viewModelScope)

        flowOfCardsOrNotes
            .onEach { cardsOrNotes ->
                Timber.d("loading columns for %s mode", cardsOrNotes)
                updateActiveColumns(BrowserColumnCollection.load(sharedPrefs(), cardsOrNotes))
            }.launchIn(viewModelScope)

        flowOfMultiSelectModeChanged
            .onEach {
                savedStateHandle[STATE_MULTISELECT] = it.resultedInMultiSelect
            }.launchIn(viewModelScope)

        viewModelScope.launch {
            shouldIgnoreAccents =
                withCol { config.getBool(ConfigKey.Bool.IGNORE_ACCENTS_IN_SEARCH) }

            val initialDeckId = if (selectAllDecks) SelectableDeck.AllDecks else getInitialDeck()
            // PERF: slightly inefficient if the source was lastDeckId
            setSelectedDeck(initialDeckId)
            refreshBackendColumns()

            val cardsOrNotes = withCol { CardsOrNotes.fromCollection(this) }
            flowOfCardsOrNotes.update { cardsOrNotes }

            withCol {
                _sortTypeFlow.update { SortType.fromCol(config, cardsOrNotes, sharedPrefs()) }
                reverseDirectionFlow.update { ReverseDirection.fromConfig(config) }
            }
            Timber.i("initCompleted")

            if (!manualInit) {
                // Restore selection state BEFORE setting initCompleted, so that any searches
                // triggered by performSearchFlow (which fires when flowOfInitCompleted becomes true)
                // also see the pending selection and don't call clearCardsList() to wipe it.
                val idsFile =
                    savedStateHandle.get<Bundle>(STATE_MULTISELECT_VALUES)?.let { bundle ->
                        BundleCompat.getParcelable(
                            bundle,
                            STATE_MULTISELECT_VALUES,
                            IdsFile::class.java,
                        )
                    }
                val ids = idsFile?.getIds()?.map { CardOrNoteId(it) } ?: emptyList()
                Timber.d("Restoring selection: %d ids found", ids.size)
                if (ids.isNotEmpty()) {
                    pendingSelectionToRestore = ids
                }
                // Setting initCompleted triggers performSearchFlow, which calls
                // launchSearchForCards(). That search will see pendingSelectionToRestore
                // and restore the selection. No explicit launchSearchForCards() call is
                // needed here — a second call would run after the first search consumes
                // pendingSelectionToRestore and would call clearCardsList(), wiping
                // the restored selection.
                flowOfInitCompleted.update { true }
            }
        }

        // use setSavedStateProvider as IdsFile writes to disk, so only write when necessary
        savedStateHandle.setSavedStateProvider(STATE_MULTISELECT_VALUES) {
            Timber.d("setSavedStateProvider executed")
            generateExpensiveSavedState()
        }
    }

    fun loadAllTags() {
        if (tagsLoading) {
            return
        }
        tagsLoading = true
        viewModelScope.launch {
            try {
                val tags = runCatching { withCol { tags.all().sorted() } }.getOrDefault(emptyList())
                _allTags.value = TagsState.Loaded(tags)
            } finally {
                tagsLoading = false
            }
        }
    }

    fun loadDeckTags() {
        viewModelScope.launch {
            try {
                // Query notes from the selected deck, not from current search results
                // This ensures the tag list reflects all tags in the deck regardless of active filters
                val noteIds =
                    when (val currentDeckId = deckId) {
                        null -> {
                            // No deck selected, return empty
                            emptyList()
                        }

                        ALL_DECKS_ID -> {
                            // If "All Decks" is selected, get all notes
                            withCol { findNotes("") }
                        }

                        else -> {
                            // Query all notes in the selected deck using the deck search operator
                            val deckName = withCol { decks.name(currentDeckId) }
                            val escapedDeckName = deckName.replace("\"", "\\\"")
                            withCol { findNotes("deck:\"$escapedDeckName\"") }
                        }
                    }

                // Collect all tags from the notes
                val tagsSet =
                    withCol {
                        noteIds.asSequence().flatMap { getNote(it).tags }.toSet()
                    }

                _deckTags.value = tagsSet
            } catch (e: Exception) {
                Timber.e(e, "Error loading deck tags")
                _deckTags.value = emptySet()
            }
        }
    }

    fun setFilterTagsByDeck(enabled: Boolean) {
        _filterTagsByDeck.value = enabled
        sharedPrefs().edit {
            putBoolean("card_browser_filter_tags_by_deck", enabled)
        }
    }

    @VisibleForTesting // far too complicated to mock setSavedStateProvider
    fun generateExpensiveSavedState() =
        Bundle().apply {
            putParcelable(
                STATE_MULTISELECT_VALUES,
                IdsFile(
                    cacheDir,
                    selectedRows.map { it.cardOrNoteId },
                    "multiselect-values",
                ),
            )
        }

    /**
     * Called if `onCreate` is called again, which may be due to the collection being reopened
     *
     * If this is the case, the backend has lost the active columns state, which is required for
     * [transformBrowserRow]
     */
    fun onReinit() {
        // this can occur after process death, if so, the ViewModel starts normally
        if (!initCompleted) return

        Timber.d("onReinit: executing")

        // we currently have no way to test whether setActiveBrowserColumns was called
        // so set it again. This needs to be done immediately to ensure that the RecyclerView
        // gets correct values when initialized
        CollectionManager
            .getBackend()
            .setActiveBrowserColumns(flowOfActiveColumns.value.backendKeys)

        // if the language has changed, the backend column labels may have changed
        viewModelScope.launch {
            refreshBackendColumns()
        }
    }

    /** Handles an update to the list of backend columns */
    private suspend fun refreshBackendColumns() {
        flowOfAllColumns.emit(withCol { allBrowserColumns() }.associateBy { it.key })
    }

    /** Handles an update of the visible columns */
    private suspend fun updateActiveColumns(columns: BrowserColumnCollection) {
        Timber.d("updating active columns")
        withCol { backend.setActiveBrowserColumns(columns.backendKeys) }
        flowOfActiveColumns.update { columns }
    }

    @VisibleForTesting
    fun manualInit() {
        require(manualInit) { "'manualInit' should be true" }
        flowOfInitCompleted.update { true }
        Timber.d("manualInit")
    }

    fun handleRowLongPress(rowSelection: RowSelection) =
        viewModelScope.launch {
            val id = rowSelection.rowId
            toggleRowSelection(rowSelection)
            focusedRow = id
        }

    /** Whether any rows are selected */
    fun hasSelectedAnyRows(): Boolean = selectedRows.isNotEmpty()

    /**
     * All the notes of the selected cards will be marked
     * If one or more card is unmarked, all will be marked,
     * otherwise, they will be unmarked
     */
    suspend fun toggleMark() {
        val cardIds = queryAllSelectedCardIds()
        if (cardIds.isEmpty()) {
            Timber.i("Not marking cards - nothing selected")
            return
        }
        undoableOp(this) {
            val noteIds = notesOfCards(cardIds)
            // if all notes are marked, remove the mark
            // if no notes are marked, add the mark
            // if there is a mix, enable the mark on all
            val wantMark = !noteIds.all { getNote(it).hasTag(this@undoableOp, "marked") }
            Timber.i("setting mark = %b for %d notes", wantMark, noteIds.size)
            if (wantMark) {
                tags.bulkAdd(noteIds, "marked")
            } else {
                tags.bulkRemove(noteIds, "marked")
            }
        }
        flowOfCardStateChanged.emit(Unit)
    }

    fun toggleMarkForSelectedRows() =
        viewModelScope.launch {
            if (!hasSelectedAnyRows()) {
                return@launch
            }
            val selectedBefore = selectedRows.map { RowSelection(it, 0) }
            toggleMark()
            refreshRowsByIds(selectedBefore)
        }

    private suspend fun refreshRowsByIds(ids: List<RowSelection>) =
        withCol {
            val updated = _browserRows.value.toMutableList()
            for (rowId in ids) {
                val newRow = backend.browserRowForId(rowId.rowId.cardOrNoteId)
                val index = updated.indexOfFirst { it.id == rowId.rowId }
                if (index != -1) updated[index] = BrowserRowWithId(newRow, rowId.rowId)
            }
            _browserRows.value = updated
        }

    fun setFlagForSelectedRows(flag: Flag) =
        viewModelScope.launch {
            if (!hasSelectedAnyRows()) {
                return@launch
            }
            val selectedBefore = selectedRows.map { RowSelection(it, 0) }
            val cardIds = queryAllSelectedCardIds()
            undoableOp<OpChanges> {
                setUserFlagForCards(cardIds, flag.code).changes
            }
            flowOfCardStateChanged.emit(Unit)
            refreshRowsByIds(selectedBefore)
        }

    /**
     * Deletes the selected notes,
     * @return the number of deleted notes
     */
    @NeedsTest("Deleting the focused row is properly handled;#18639")
    suspend fun deleteSelectedNotes(): Int {
        val deletedCount =
            progressManager.withProgress(message = CardBrowserProgress.DELETING_NOTES) {
                // PERF: use `undoableOp(this)` & notify CardBrowser of changes
                // this does a double search
                val cardIds = queryAllSelectedCardIds()
                // reset focused row if that row is about to be deleted
                if (focusedRow?.cardOrNoteId in cardIds) {
                    focusedRow = null
                }
                undoableOp { removeNotes(cardIds = cardIds) }.count.also {
                    endMultiSelectMode(SingleSelectCause.Other)
                    refreshSearch()
                }
            }
        // Emit outside withProgress so an unbuffered snackbar collector cannot hold progress Active.
        flowOfDeleteResult.emit(deletedCount)
        return deletedCount
    }

    fun setCardsOrNotes(newValue: CardsOrNotes) =
        viewModelScope.launch {
            Timber.i("setting mode to %s", newValue)
            withCol {
                // Change this to only change the preference on a state change
                newValue.saveToCollection(this)
            }
            flowOfCardsOrNotes.update { newValue }
            launchSearchForCards()
        }

    fun setTruncated(value: Boolean) {
        viewModelScope.launch {
            flowOfIsTruncated.emit(value)
            launchSearchForCards()
        }
        sharedPrefs().edit {
            putBoolean("isTruncated", value)
        }
    }

    fun setIgnoreAccents(value: Boolean) {
        Timber.d("Setting ignore accent in search to: $value")
        viewModelScope.launch {
            shouldIgnoreAccents = value
            withCol { config.setBool(ConfigKey.Bool.IGNORE_ACCENTS_IN_SEARCH, value) }
            launchSearchForCards()
        }
    }

    fun selectAll(): Job? {
        if (!_selectedRows.addAll(cards)) return null
        Timber.d("selecting all: %d item(s)", cards.size)
        return onAppendSelectedRows(MultiSelectCause.Other)
    }

    fun deselectAll() {
        selectNone()
        endMultiSelectMode(SingleSelectCause.Other)
    }

    fun selectNone(): Job? {
        if (_selectedRows.isEmpty()) return null
        Timber.d("selecting none")
        val removalReason =
            SingleSelectCause.Other.apply {
                this.previouslySelectedRowIds = _selectedRows.toSet()
            }
        _selectedRows.clear()
        return onRemoveSelectedRows(disableMultiSelectIfEmpty = false, reason = removalReason)
    }

    /**
     * If all rows are selected, select none, otherwise select all
     */
    fun toggleSelectAllOrNone(): Job? {
        Timber.i("Toggle select all / none")
        return when (flowOfToggleSelectionState.value) {
            SELECT_ALL -> selectAll()
            SELECT_NONE -> selectNone()
        }
    }

    fun toggleRowSelection(rowSelection: RowSelection): Job {
        val id = rowSelection.rowId
        var result: Job
        if (_selectedRows.contains(id)) {
            _selectedRows.remove(id)
            result = onRemoveSelectedRows(reason = SingleSelectCause.DeselectRow(rowSelection))
        } else {
            _selectedRows.add(id)
            result = onAppendSelectedRows(MultiSelectCause.RowSelected(rowSelection))
        }
        Timber.d("toggled selecting id '%s'; %d selected", id, selectedRowCount())
        lastSelectedId = id
        return result
    }

    @VisibleForTesting
    fun selectRowAtPosition(
        pos: Int,
        rowSelection: RowSelection,
    ) {
        if (_selectedRows.add(cards[pos])) {
            onAppendSelectedRows(MultiSelectCause.RowSelected(rowSelection))
        }
    }

    /** Selects rows by id. The ids are not confirmed to be in [cards] */
    private fun selectUnvalidatedRowIds(unvalidatedIds: List<CardOrNoteId>) {
        if (unvalidatedIds.isEmpty()) return

        val validCardOrNoteIds = cards.toSet()
        val ids = unvalidatedIds.filter { validCardOrNoteIds.contains(it) }
        Timber.d(
            "selecting %d rows (from %d unvalidated, %d valid in cards)",
            ids.size,
            unvalidatedIds.size,
            validCardOrNoteIds.size,
        )
        if (_selectedRows.addAll(ids)) {
            onAppendSelectedRows(MultiSelectCause.Other)
        }
    }

    fun selectRowsBetween(
        start: CardOrNoteId,
        end: CardOrNoteId,
    ) {
        val startPos = cards.indexOf(start)
        val endPos = cards.indexOf(end)

        selectRowsBetweenPositions(startPos, endPos)
    }

    /**
     * @throws BackendException if the row is deleted
     */
    fun transformBrowserRow(id: CardOrNoteId): Pair<BrowserRow, Boolean> {
        val row = CollectionManager.getBackend().browserRowForId(id.cardOrNoteId)
        val isSelected = selectedRows.contains(id)
        return Pair(row, isSelected)
    }

    /**
     * Selects the cards between [startPos] and [endPos]
     */
    fun selectRowsBetweenPositions(
        startPos: Int,
        endPos: Int,
    ) {
        val begin = min(startPos, endPos)
        val end = max(startPos, endPos)
        Timber.d("selecting indices between %d and %d", begin, end)
        val idsInRange = (begin..end).map { cards[it] }
        if (_selectedRows.addAll(idsInRange)) {
            onAppendSelectedRows(MultiSelectCause.Other)
        }
    }

    /** emits a new value in [flowOfSelectedRows] */
    private fun onAppendSelectedRows(reason: MultiSelectCause) =
        viewModelScope.launch {
            if (_selectedRows.any()) {
                flowOfMultiSelectModeChanged.value = reason
            }
            _flowOfSelectedRows.value = _selectedRows.toSet()
            Timber.d("refreshed selected rows")
        }

    private fun onRemoveSelectedRows(
        disableMultiSelectIfEmpty: Boolean = true,
        reason: SingleSelectCause,
    ) = viewModelScope.launch {
        if (!_selectedRows.any() && disableMultiSelectIfEmpty) {
            flowOfMultiSelectModeChanged.value = reason
        }
        _flowOfSelectedRows.value = _selectedRows.toSet()
        Timber.d("refreshed selected rows")
    }

    fun selectedRowCount(): Int = selectedRows.size

    fun hasSelectedAllDecks(): Boolean = lastDeckIdRepository.lastDeckId == ALL_DECKS_ID

    fun changeCardOrder(which: SortType) {
        val changeType =
            when {
                which != order -> ChangeCardOrder.OrderChange(which)
                // if the same element is selected again, reverse the order
                which != SortType.NO_SORTING -> ChangeCardOrder.DirectionChange
                else -> null
            } ?: return

        Timber.i("updating order: %s", changeType)

        when (changeType) {
            is ChangeCardOrder.OrderChange -> {
                _sortTypeFlow.update { which }
                reverseDirectionFlow.update { ReverseDirection(isSortDescending = false) }
                launchSearchForCards()
            }

            ChangeCardOrder.DirectionChange -> {
                reverseDirectionFlow.update { ReverseDirection(isSortDescending = !isSortDescendingValue) }
                cards.reverse()
                viewModelScope.launch { _searchState.emit(SearchState.Completed) }
            }
        }
    }

    /**
     * Updates the backend with a new collection of columns
     *
     * @param columns the new columns to use
     * @param cardsOrNotes the mode to update columns for. If this is the active mode, then flows
     *  will be updated with the new columns
     *
     * @return Whether the operation was successful (a valid list was provided, and it was a change)
     */
    @CheckResult
    fun updateActiveColumns(
        columns: List<CardBrowserColumn>,
        cardsOrNotes: CardsOrNotes,
    ): Boolean {
        if (columns.isEmpty()) {
            Timber.d("updateColumns: no columns")
            return false
        }
        if (activeColumns == columns) {
            Timber.d("updateColumns: no changes")
            return false
        }

        // update the backend with the new columns
        val columnCollection =
            BrowserColumnCollection.replace(sharedPrefs(), cardsOrNotes, columns).newColumns

        // A user can edit the non-active columns if they:
        // * Edit the cards/notes setting in the browser options
        // * Edit the visible columns
        // * Save the columns and discard the options changes
        val isEditingCurrentHeadings = cardsOrNotes == this.cardsOrNotes
        Timber.d("editing columns for current headings: %b", isEditingCurrentHeadings)

        if (isEditingCurrentHeadings) {
            viewModelScope.launch {
                updateActiveColumns(columnCollection)
            }
        }

        return true
    }

    /**
     * Toggles the 'suspend' state of the selected cards
     *
     * If all cards are suspended, unsuspend all
     * If no cards are suspended, suspend all
     * If there is a mix, suspend all
     *
     * Changes are handled by [ChangeManager]
     */
    fun toggleSuspendCards() =
        viewModelScope.launch {
            if (!hasSelectedAnyRows()) {
                return@launch
            }
            Timber.d("toggling selected cards suspend status")
            val cardIds = queryAllSelectedCardIds()

            undoableOp<OpChanges> {
                val wantUnsuspend = cardIds.all { getCard(it).queue == QueueType.Suspended }
                if (wantUnsuspend) {
                    sched.unsuspendCards(cardIds)
                } else {
                    sched.suspendCards(cardIds).changes
                }
            }
            Timber.d("finished 'toggleSuspendCards'")
        }

    /**
     * if all cards are buried, unbury all
     * if no cards are buried, bury all
     * if there is a mix, bury all
     *
     * if no cards are checked, do nothing
     *
     * @return Whether the operation was bury/unbury, and the number of affected cards.
     * `null` if nothing happened
     */
    suspend fun toggleBury(): BuryResult? {
        if (!hasSelectedAnyRows()) {
            Timber.w("no cards to bury")
            return null
        }

        // https://github.com/ankitects/anki/blob/074becc0cee1e9ae59be701ad6c26787f74b4594/qt/aqt/browser/browser.py#L896-L902
        fun Card.isBuried(): Boolean = queue == ManuallyBuried || queue == SiblingBuried

        val cardIds = queryAllSelectedCardIds()

        // this variable exists as `undoableOp` needs an OpChanges as return value
        var wasBuried: Boolean? = null
        undoableOp {
            // this differs from Anki Desktop which uses the first selected card to determine the
            // 'checked' status
            val wantUnbury = cardIds.all { getCard(it).isBuried() }

            wasBuried = !wantUnbury
            if (wantUnbury) {
                Timber.i("unburying %d cards", cardIds.size)
                sched.unburyCards(cardIds)
            } else {
                Timber.i("burying %d cards", cardIds.size)
                sched.buryCards(cardIds).changes
            }
        }
        return BuryResult(wasBuried = wasBuried!!, count = cardIds.size)
    }

    fun querySelectionExportData(): Pair<ExportType, List<Long>>? {
        if (!hasSelectedAnyRows()) return null
        return when (this.cardsOrNotes) {
            CARDS -> Pair(ExportType.Cards, selectedRows.map { it.cardOrNoteId })
            NOTES -> Pair(ExportType.Notes, selectedRows.map { it.cardOrNoteId })
        }
    }

    /**
     * Obtains data to be displayed to the user then sent to [repositionSelectedRows]
     */
    @NeedsTest("verify behavior for repositioning with 'Randomize order'")
    suspend fun prepareToRepositionCards(): RepositionCardsRequest {
        val selectedCardIds = queryAllSelectedCardIds()
        // Only new cards may be repositioned (If any non-new found show error dialog and return false)
        if (selectedCardIds.any { withCol { getCard(it).queue != QueueType.New } }) {
            return RepositionCardsRequest.ContainsNonNewCardsError
        }

        // query obtained from Anki Desktop
        // https://github.com/ankitects/anki/blob/1fb1cbbf85c48a54c05cb4442b1b424a529cac60/qt/aqt/operations/scheduling.py#L117
        try {
            return withCol {
                val (min, max) =
                    db
                        .query(
                            "select min(due), max(due) from cards where type=? and odid=0",
                            CardType.New.code,
                        ).use {
                            it.moveToNext()
                            Pair(max(0, it.getInt(0)), it.getInt(1))
                        }
                val defaults = sched.repositionDefaults()
                RepositionData(
                    min = min,
                    max = max,
                    random = defaults.random,
                    shift = defaults.shift,
                )
            }
        } catch (e: Exception) {
            Timber.w(e, "getting min/max position")
            return RepositionData(
                min = null,
                max = null,
            )
        }
    }

    /**
     * @see [com.ichi2.anki.libanki.sched.Scheduler.sortCards]
     * @return the number of cards which were repositioned
     */
    suspend fun repositionSelectedRows(
        position: Int,
        step: Int,
        shuffle: Boolean,
        shift: Boolean,
    ): Int {
        val ids = queryAllSelectedCardIds()
        Timber.d("repositioning %d cards to %d", ids.size, position)
        return undoableOp {
            sched.sortCards(cids = ids, position, step = step, shuffle = shuffle, shift = shift)
        }.count
    }

    /** Returns the number of rows of the current result set  */
    val rowCount: Int
        get() = cards.size

    fun getRowAtPosition(position: Int) = cards[position]

    private suspend fun updateSavedSearches(func: MutableMap<String, String>.() -> Unit): Map<String, String> {
        val filters = savedSearches().toMutableMap()
        func(filters)
        withCol { config.set("savedFilters", filters) }
        return filters
    }

    suspend fun savedSearches(): Map<String, String> = withCol { config.get("savedFilters") } ?: hashMapOf()

    suspend fun removeSavedSearch(searchName: String): Map<String, String> {
        Timber.d("removing user search")
        return updateSavedSearches {
            remove(searchName)
        }
    }

    @CheckResult
    suspend fun saveSearch(
        searchName: String,
        searchTerms: String,
    ): SaveSearchResult {
        Timber.d("saving user search")
        var alreadyExists = false
        updateSavedSearches {
            if (get(searchName) != null) {
                alreadyExists = true
            } else {
                set(searchName, searchTerms)
            }
        }
        return if (alreadyExists) SaveSearchResult.ALREADY_EXISTS else SaveSearchResult.SUCCESS
    }

    /** Ignores any values before [initCompleted] is set */
    private fun <T> Flow<T>.ignoreValuesFromViewModelLaunch(): Flow<T> = this.filter { initCompleted }

    private suspend fun setFilterQuery(filterQuery: String) {
        this.flowOfFilterQuery.emit(filterQuery)
        launchSearchForCards(filterQuery)
    }

    /**
     * Searches for all marked notes and replaces the current search results with these marked notes.
     */
    fun searchForMarkedNotes() =
        viewModelScope.launch {
            // only intended to be used if the user has no selection
            if (hasSelectedAnyRows()) return@launch
            setFilterQuery("tag:marked")
            expandSearchQuery()
        }

    /**
     * Searches for all suspended cards and replaces the current search results with these suspended cards.
     */
    fun searchForSuspendedCards() =
        viewModelScope.launch {
            // only intended to be used if the user has no selection
            if (hasSelectedAnyRows()) return@launch
            setFilterQuery("is:suspended")
            expandSearchQuery()
        }

    suspend fun setFlagFilter(flag: Flag) {
        Timber.i("filtering to flag: %s", flag)
        val flagSearchTerm = "flag:${flag.code}"
        val searchTerms =
            when {
                searchTerms.contains("flag:") ->
                    searchTerms.replaceFirst(
                        "flag:.".toRegex(),
                        flagSearchTerm,
                    )

                searchTerms.isNotEmpty() -> "$flagSearchTerm $searchTerms"
                else -> flagSearchTerm
            }
        setFilterQuery(searchTerms)
        expandSearchQuery()
    }

    private suspend fun queryOneCardIdPerNote(): List<CardId> = cards.queryOneCardIdPerRow()

    /** @return the index of the first checked card in [cards], or `null` if no cards are checked */
    private fun indexOfFirstCheckedCard(): Int? {
        val idToFind = selectedRows.firstOrNull() ?: return null
        return cards.indexOf(idToFind)
    }

    fun collapseSearchQuery() {
        searchQueryInputFlow.update { null }
        flowOfSearchQueryExpanded.update { false }
    }

    fun expandSearchQuery() {
        flowOfSearchQueryExpanded.update { true }
    }

    fun updateQueryText(newText: String) {
        searchQueryInputFlow.update { newText }
    }

    fun moveSelectedCardsToDeck(deckId: DeckId): Deferred<OpChangesWithCount> =
        viewModelScope.async {
            val selectedCardIds = queryAllSelectedCardIds()
            return@async undoableOp {
                setDeck(selectedCardIds, deckId)
            }
        }

    /**
     * Turn off [Multi-Select Mode][isInMultiSelectMode] and return to normal state
     */
    fun endMultiSelectMode(reason: SingleSelectCause) {
        reason.previouslySelectedRowIds = _selectedRows.toSet()
        _selectedRows.clear()
        flowOfMultiSelectModeChanged.value = reason
    }

    /**
     * @param forceRefresh if `true`, perform a search even if the search query is unchanged
     */
    fun launchSearchForCards(
        searchQuery: String,
        forceRefresh: Boolean = true,
    ) {
        if (!forceRefresh && searchTerms == searchQuery) {
            Timber.d("skipping duplicate search: forceRefresh is false")
            return
        }
        flowOfSearchTerms.value =
            if (shouldIgnoreAccents) {
                searchQuery.normalizeForSearch()
            } else {
                searchQuery
            }

        viewModelScope.launch {
            launchSearchForCards()
        }
    }

    /**
     * @param cardOrNoteIdsToSelect if the screen is reinitialized after destruction
     * restore these rows after the search is completed
     * @param clearList if `true`, the current card list is cleared before performing the search.
     * Set to `false` to preserve existing results during a refresh.
     */
    @NeedsTest("Invalid searches are handled. For instance: 'and'")
    fun launchSearchForCards(
        cardOrNoteIdsToSelect: List<CardOrNoteId> = emptyList(),
        clearList: Boolean = true,
    ) {
        if (!initCompleted) return

        viewModelScope.launch {
            val query: String =
                if (searchTerms.contains("deck:")) {
                    "($searchTerms)"
                } else {
                    if ("" != searchTerms) {
                        if (restrictOnDeck.isNotEmpty()) "$restrictOnDeck ($searchTerms)" else "($searchTerms)"
                    } else {
                        restrictOnDeck
                    }
                }

            // update the UI while we're searching
            // Capture and consume pending selection BEFORE launching IO block
            // This ensures that even if this search is canceled and another starts,
            // the selection will still be applied by the completing search
            val capturedPendingSelection = pendingSelectionToRestore
            val hasPendingSelection = capturedPendingSelection?.isNotEmpty() == true
            if (clearList) {
                if (hasPendingSelection) {
                    // Don't clear selection if we're restoring it
                    cards.reset()
                    _browserRows.value = emptyList()
                    flowOfCardsUpdated.emit(Unit)
                    // Don't consume yet - let the completer apply it
                } else {
                    clearCardsList()
                }
            }

            searchJob?.cancel()
            searchJob =
                launchCatchingIO(
                    errorMessageHandler = { error -> _searchState.emit(SearchState.Error(error)) },
                ) {
                    if (clearList) {
                        _searchState.emit(SearchState.Searching)
                    }
                    Timber.d("performing search: '%s'", query)
                    val newBrowserRows =
                        withCol {
                            val ids =
                                when (cardsOrNotes) {
                                    CARDS -> findCards(query, order.toSortOrder())
                                    NOTES -> findNotes(query, order.toSortOrder())
                                }
                            ids.map { id ->
                                BrowserRowWithId(
                                    browserRow = backend.browserRowForId(id),
                                    id = CardOrNoteId(id),
                                )
                            }
                        }
                    Timber.d("Search returned %d card(s)", newBrowserRows.size)

                    ensureActive()
                    _browserRows.value = newBrowserRows
                    this@CardBrowserViewModel.cards.replaceWith(
                        cardsOrNotes,
                        newBrowserRows.map { it.id },
                    )
                    _searchState.emit(SearchState.Completed)
                    // Apply pending selection if any, using the captured value.
                    // We use the captured value because another search may have started
                    // before this IO block completes.
                    val idsToSelect = capturedPendingSelection ?: cardOrNoteIdsToSelect
                    selectUnvalidatedRowIds(idsToSelect)

                    // Clear pending selection only if we consumed it (reference identity check
                    // ensures thread safety if multiple searches complete concurrently)
                    if (capturedPendingSelection != null && pendingSelectionToRestore === capturedPendingSelection) {
                        pendingSelectionToRestore = null
                    }
                }
        }
    }

    private fun refreshSearch() = launchSearchForCards()

    private suspend fun clearCardsList() {
        _selectedRows.clear()
        _flowOfSelectedRows.value = emptySet()
        cards.reset()
        _browserRows.value = emptyList()
        flowOfCardsUpdated.emit(Unit)
    }

    suspend fun queryCardIdAtPosition(index: Int): CardId = cards.queryCardIdsAt(index).first()

    /**
     * Obtains two lists of column headings with preview data
     * (preview uses the first row of data, if it exists)
     *
     * The two lists are:
     * (1): An ordered list of columns which is displayed to the user
     * (2): A list of columns which are available to display to the user
     */
    suspend fun previewColumnHeadings(cardsOrNotes: CardsOrNotes): Pair<List<ColumnWithSample>, List<ColumnWithSample>> {
        val currentColumns =
            when {
                // if we match, use the loaded the columns
                cardsOrNotes == this.cardsOrNotes -> activeColumns
                else -> BrowserColumnCollection.load(sharedPrefs(), cardsOrNotes).columns
            }

        val columnsWithSample = ColumnWithSample.loadSample(cards.firstOrNull(), cardsOrNotes)

        // we return this as two lists as 'currentColumns' uses the collection ordering
        return Pair(
            columnsWithSample
                .filter { currentColumns.contains(it.columnType) }
                .sortedBy { currentColumns.indexOf(it.columnType) },
            columnsWithSample.filter { !currentColumns.contains(it.columnType) },
        )
    }

    fun updateSelectedColumn(
        selectedColumn: ColumnHeading,
        newColumn: ColumnWithSample,
    ) = viewModelScope.launch {
        val replacementKey = selectedColumn.ankiColumnKey
        val replacements =
            activeColumns.toMutableList().apply {
                replaceAll { if (it.ankiColumnKey == replacementKey) newColumn.columnType else it }
            }
        updateActiveColumns(replacements, cardsOrNotes)
    }

    fun onCurrentNoteEdited() {
        Timber.i("Reloading search due to note edit")
        launchSearchForCards()
    }

    /** Opens the UI to save the current [tempSearchQuery] as a saved search */
    fun saveCurrentSearch() =
        viewModelScope.launch {
            val query = tempSearchQuery
            if (query.isNullOrEmpty()) {
                Timber.d("not prompting to saving search: no query")
                return@launch
            }
            flowOfSaveSearchNamePrompt.emit(query)
        }

    suspend fun getAvailableDecks(): List<SelectableDeck.Deck> =
        SelectableDeck.fromCollection(includeFiltered = false, skipEmptyDefault = true)

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun search(query: String) {
        setSearchQuery(query)
        expandSearchQuery()
        launchSearchForCards(query)
    }

    fun undo() =
        viewModelScope.launch {
            try {
                withCol {
                    undo()
                }
                refreshSearch()
            } catch (e: BackendException) {
                Timber.w(e, "Undo failed - likely empty stack")
                flowOfSnackbarMessage.emit(R.string.undo_empty)
            }
        }

    suspend fun queryPreviewIntentData(): PreviewIntentData =
        progressManager.withProgress {
            val hasSelection = selectedRows.isNotEmpty()
            val ids =
                if (hasSelection) {
                    queryAllSelectedCardIds()
                } else if (cardsOrNotes == CARDS) {
                    queryAllCardIds()
                } else {
                    queryOneCardIdPerNote()
                }
            val currentIndex = if (hasSelection) 0 else indexOfFirstCheckedCard() ?: 0
            val idsFile = withContext(ioDispatcher) { IdsFile(cacheDir, ids) }
            PreviewIntentData(currentIndex, idsFile)
        }

    fun filterByTags(tags: Set<String>) {
        _selectedTags.value = tags
        val tagsQuery =
            tags.joinToString(" OR ") {
                val escaped = it.replace("\"", "\\\"")
                """tag:"$escaped""""
            }
        search(tagsQuery)
    }

    fun updateTags(tags: List<String>) =
        viewModelScope.launch {
            val noteIds = queryAllSelectedNoteIds()
            undoableOp {
                this.tags.bulkUpdate(
                    noteIds = noteIds,
                    tags = tags.joinToString(" "),
                )
            }
            refreshSearch()
        }

    enum class TagStatus {
        CHECKED,
        UNCHECKED,
        INDETERMINATE,
    }

    suspend fun loadTagsForSelection(): Map<String, TagStatus> {
        val noteIds = queryAllSelectedNoteIds()
        if (noteIds.isEmpty()) return emptyMap()

        return withCol {
            val allTags = HashSet<String>()
            val tagCounts = HashMap<String, Int>()

            // Bulk fetch all tags for performance
            // We can't easily bulk fetch tags for arbitrary note IDs without a custom query,
            // so we'll iterate. For very large selections this might be slow,
            // but getting note objects is relatively fast.
            // A safer approach for massive selections would be a direct DB query,
            // but let's stick to the API for now.
            // Optimization: Use `findNotes` returns IDs, we have IDs.
            // We need tags.

            for (noteId in noteIds) {
                try {
                    val note = getNote(noteId)
                    for (tag in note.tags) {
                        allTags.add(tag)
                        tagCounts[tag] = (tagCounts[tag] ?: 0) + 1
                    }
                } catch (e: BackendNotFoundException) {
                    // Note was deleted between search and tag loading - safe to skip
                }
            }

            val count = noteIds.size
            allTags.associateWith { tag ->
                val tagCount = tagCounts[tag] ?: 0
                if (tagCount == count) {
                    TagStatus.CHECKED
                } else {
                    TagStatus.INDETERMINATE
                }
            }
        }
    }

    fun saveTagsForSelection(
        added: Set<String>,
        removed: Set<String>,
    ) = viewModelScope.launch {
        val noteIds = queryAllSelectedNoteIds()
        if (noteIds.isEmpty()) return@launch

        if (added.isNotEmpty()) {
            undoableOp {
                this.tags.bulkAdd(noteIds, added.joinToString(" "))
            }
        }
        if (removed.isNotEmpty()) {
            undoableOp {
                this.tags.bulkRemove(noteIds, removed.joinToString(" "))
            }
        }
        refreshSearch()
    }

    data class PreviewIntentData(
        val currentIndex: Int,
        val idsFile: IdsFile,
    )

    companion object {
        const val STATE_MULTISELECT = "multiselect"
        const val STATE_MULTISELECT_VALUES = "multiselect_values"

        fun factory(
            lastDeckIdRepository: LastDeckIdRepository,
            cacheDir: File,
            isFragmented: Boolean,
            preferencesProvider: SharedPreferencesProvider? = null,
            options: CardBrowserLaunchOptions?,
        ) = viewModelFactory {
            initializer {
                CardBrowserViewModel(
                    lastDeckIdRepository,
                    cacheDir,
                    options,
                    preferencesProvider ?: AnkiDroidApp.sharedPreferencesProvider,
                    isFragmented,
                    createSavedStateHandle(),
                )
            }
        }
    }

    enum class ToggleSelectionState {
        SELECT_ALL,
        SELECT_NONE,
    }

    /**
     * @param wasBuried `true` if all cards were buried, `false` if unburied
     * @param count the number of affected cards
     */
    data class BuryResult(
        val wasBuried: Boolean,
        val count: Int,
    )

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

    private sealed interface ChangeCardOrder {
        data class OrderChange(
            val sortType: SortType,
        ) : ChangeCardOrder

        data object DirectionChange : ChangeCardOrder
    }

    sealed class ChangeMultiSelectMode {
        val resultedInMultiSelect: Boolean
            get() =
                when (this) {
                    is MultiSelectCause -> true
                    is SingleSelectCause -> false
                }

        sealed class SingleSelectCause : ChangeMultiSelectMode() {
            data class DeselectRow(
                val selection: RowSelection,
            ) : SingleSelectCause()

            data object OpenNoteEditorActivity : SingleSelectCause()

            data object NavigateBack : SingleSelectCause()

            data object Other : SingleSelectCause()

            var previouslySelectedRowIds: Set<CardOrNoteId>? = null
        }

        sealed class MultiSelectCause : ChangeMultiSelectMode() {
            data class RowSelected(
                val selection: RowSelection,
            ) : MultiSelectCause()

            data object Other : MultiSelectCause()
        }

        companion object {
            fun fromState(inMultiSelectMode: Boolean): ChangeMultiSelectMode =
                if (inMultiSelectMode) {
                    MultiSelectCause.Other
                } else {
                    SingleSelectCause.Other
                }
        }
    }

    /** Whether [CardBrowserViewModel] is processing a search */
    sealed interface SearchState {
        /** The view is initializing */
        data object Initializing : SearchState

        /** A search is in progress */
        data object Searching : SearchState

        /** A search has been completed */
        data object Completed : SearchState

        /**
         * A search error, for instance:
         *
         * [net.ankiweb.rsdroid.BackendException.BackendSearchException]
         *
         * Invalid search: an `and` was found but it is not connecting two search terms.
         * If you want to search for the word itself, wrap it in double quotes: `"and"`.
         */
        data class Error(
            val error: String,
        ) : SearchState
    }
}

enum class SaveSearchResult {
    ALREADY_EXISTS,
    SUCCESS,
}

/** The operation [CardBrowserViewModel] is running, shown as a progress message by the UI. */
enum class CardBrowserProgress {
    DELETING_NOTES,
}

/**
 * Temporary file containing cards or note IDs to be passed in a Bundle.
 *
 * It avoids [android.os.TransactionTooLargeException] when passing a big amount of data.
 */
class IdsFile(
    path: String,
) : File(path),
    Parcelable {
    /**
     * @param directory parent directory of the file. Generally it should be the cache directory
     * @param ids ids to store
     */
    constructor(
        directory: File,
        ids: List<Long>,
        prefix: String = "ids",
    ) : this(path = createTempFile(prefix, ".tmp", directory).path) {
        DataOutputStream(FileOutputStream(this)).use { outputStream ->
            outputStream.writeInt(ids.size)
            for (id in ids) {
                outputStream.writeLong(id)
            }
        }
    }

    fun getIds(): List<Long> =
        DataInputStream(FileInputStream(this)).use { inputStream ->
            val size = inputStream.readInt()
            List(size) { inputStream.readLong() }
        }

    override fun describeContents(): Int = 0

    override fun writeToParcel(
        dest: Parcel,
        flags: Int,
    ) {
        dest.writeString(path)
    }

    companion object {
        @JvmField
        @Suppress("unused")
        val CREATOR =
            object : Parcelable.Creator<IdsFile> {
                override fun createFromParcel(source: Parcel?): IdsFile = IdsFile(source!!.readString()!!)

                override fun newArray(size: Int): Array<IdsFile> = arrayOf()
            }
    }
}

sealed class RepositionCardsRequest {
    /** Only new cards may be repositioned */
    data object ContainsNonNewCardsError : RepositionCardsRequest()

    /** Should contain queue top & bottom positions. Null on error */
    class RepositionData(
        val min: Int?,
        val max: Int?,
        val random: Boolean = false,
        val shift: Boolean = false,
    ) : RepositionCardsRequest() {
        val queueTop: Int?
        val queueBottom: Int?

        init {
            if (min != null && max != null) {
                // queue top: the lower of the two
                queueTop = min(min, max)
                queueBottom = max(min, max)
            } else {
                queueTop = null
                queueBottom = null
            }
        }

        fun toHumanReadableContent(): String? {
            if (queueTop == null || queueBottom == null) return null
            // ints are required for the translation
            return TR.browsingQueueTop(queueTop) + "\n" + TR.browsingQueueBottom(queueBottom)
        }
    }
}

fun BrowserColumns.Column.getLabel(cardsOrNotes: CardsOrNotes): String = if (cardsOrNotes == CARDS) cardsModeLabel else notesModeLabel

@Parcelize
data class ColumnHeading(
    val label: String,
    val ankiColumnKey: String,
) : Parcelable
