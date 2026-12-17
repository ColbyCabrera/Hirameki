// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 Brayan Oliveira <brayandso.dev@gmail.com>

package com.ichi2.anki.reviewer.compose

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import anki.scheduler.CardAnswer
import com.ichi2.anim.ActivityTransitionAnimation
import com.ichi2.anki.AnkiActivity
import com.ichi2.anki.R
import com.ichi2.anki.browser.compose.SetDueDateDialog
import com.ichi2.anki.dialogs.compose.DeleteConfirmationDialog
import com.ichi2.anki.dialogs.compose.TagsDialog
import com.ichi2.anki.libanki.CardId
import com.ichi2.anki.noteeditor.NoteEditorLauncher
import com.ichi2.anki.pages.PostRequestBridge
import com.ichi2.anki.reviewer.AnswerFeedback
import com.ichi2.anki.reviewer.ReviewerEffect
import com.ichi2.anki.reviewer.ReviewerEvent
import com.ichi2.anki.reviewer.ReviewerState
import com.ichi2.anki.reviewer.ReviewerViewModel
import com.ichi2.anki.reviewer.VoicePlaybackViewModel
import com.ichi2.anki.scheduling.SetDueDateViewModel
import com.ichi2.anki.servicelayer.getFSRSStatus
import com.ichi2.anki.showThemedToast
import com.ichi2.anki.ui.windows.reviewer.whiteboard.ToolbarAlignment
import com.ichi2.anki.ui.windows.reviewer.whiteboard.WhiteboardViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.time.Duration.Companion.milliseconds

private val WhiteboardToolbarWidth = 56.dp

/** Space between the answer bar and the whiteboard toolbar above it. */
private val WhiteboardToolbarGap = 8.dp

/** Space between the answer bar and the voice playback toolbar above it. */
private val VoicePlaybackToolbarGap = 16.dp

/** Space between the answer bar and a snackbar above it. */
private val SnackbarGap = 16.dp

/** Space between the answer bar and the end of the card's content, once scrolled to the end. */
private val CardEndSpacing = 16.dp

/** Radius of the inverted corners where the card meets the reviewer's frame. */
private val CardFrameCornerRadius = 32.dp
private const val ANSWER_INDICATOR_DURATION = 1000L

// You can rename this class to be more descriptive
class InvertedTopCornersShape(
    private val cornerRadius: Dp,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cornerRadiusPx = with(density) { cornerRadius.toPx() }

        val path =
            Path().apply {
                // --- Top-Left Corner Path ---
                moveTo(0f, 0f) // Start at the top-left point
                lineTo(cornerRadiusPx, 0f) // Line to the start of the arc
                // Arc from (r, 0) down to (0, r)
                arcTo(
                    rect =
                        Rect(
                            left = 0f,
                            top = 0f,
                            right = 2 * cornerRadiusPx,
                            bottom = 2 * cornerRadiusPx,
                        ),
                    startAngleDegrees = 270f, // Top-center of the rect
                    sweepAngleDegrees = -90f, // Sweep counter-clockwise
                    forceMoveTo = false,
                )
                // lineTo(0f, 0f) is implicitly added by close()
                close() // Close the path, drawing a line from (0, r) back to (0, 0)

                // --- Top-Right Corner Path ---
                moveTo(size.width, 0f) // Start at the top-right point
                lineTo(size.width - cornerRadiusPx, 0f) // Line to the start of the arc
                // Arc from (width - r, 0) down to (width, r)
                arcTo(
                    rect =
                        Rect(
                            left = size.width - 2 * cornerRadiusPx,
                            top = 0f,
                            right = size.width,
                            bottom = 2 * cornerRadiusPx,
                        ),
                    startAngleDegrees = 270f, // Top-center of the rect
                    sweepAngleDegrees = 90f, // Sweep clockwise
                    forceMoveTo = false,
                )
                // lineTo(size.width, 0f) is implicitly added by close()
                close() // Close the path, drawing a line from (width, r) back to (width, 0)
            }
        return Outline.Generic(path)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewerContent(
    viewModel: ReviewerViewModel,
    whiteboardViewModel: WhiteboardViewModel?,
    voicePlaybackViewModel: VoicePlaybackViewModel?,
    onCardGesture: (CardTouchGesture) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    val scope = rememberCoroutineScope()
    var showBottomSheet by remember { mutableStateOf(false) }
    var showColorPickerDialog by remember { mutableStateOf(false) }
    var showBrushOptions by remember { mutableStateOf(false) }
    var showEraserOptions by remember { mutableStateOf(false) }
    var brushIndexToRemove by remember { mutableStateOf<Int?>(null) }
    var pendingDeleteCardId by rememberSaveable { mutableStateOf<CardId?>(null) }
    var missingUserActionNumber by rememberSaveable { mutableStateOf<String?>(null) }
    val appearance = state.answerButtonsAppearance
    var floatingBarHeight by remember { mutableIntStateOf(0) }
    var whiteboardToolbarHeight by remember { mutableIntStateOf(0) }
    val floatingBarHeightDp = with(LocalDensity.current) { floatingBarHeight.toDp() }
    val whiteboardToolbarHeightDp = with(LocalDensity.current) { whiteboardToolbarHeight.toDp() }
    val floatingBarClearance =
        if (appearance.isDocked) 0.dp else floatingBarHeightDp + FloatingToolbarDefaults.ScreenOffset
    val context = LocalContext.current
    val currentContext by rememberUpdatedState(context)
    val snackbarHostState = remember { SnackbarHostState() }
    val layoutDirection = LocalLayoutDirection.current
    val undoLabel = stringResource(R.string.undo)

    // Due date state
    val setDueDateCardId by viewModel.setDueDateCardId.collectAsStateWithLifecycle()

    // Tags dialog state
    val showTagsDialog by viewModel.showTagsDialog.collectAsStateWithLifecycle()
    val tagsState by viewModel.tagsState.collectAsStateWithLifecycle()
    val currentNoteTags by viewModel.currentNoteTags.collectAsStateWithLifecycle()
    val deckTags by viewModel.deckTags.collectAsStateWithLifecycle()
    val filterByDeck by viewModel.filterByDeck.collectAsStateWithLifecycle()
    val javascriptCommands by viewModel.evalCommand.collectAsStateWithLifecycle()
    val isVoicePlaybackVisible by voicePlaybackViewModel?.isVisible?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) }

    // Load whiteboard state when first enabled
    // Capture isDarkMode once to prevent re-loading state on system theme changes
    val currentDarkMode = isSystemInDarkTheme()
    val initialDarkMode by rememberSaveable { mutableStateOf(currentDarkMode) }
    LaunchedEffect(state.isWhiteboardEnabled, whiteboardViewModel) {
        if (state.isWhiteboardEnabled && whiteboardViewModel != null) {
            whiteboardViewModel.loadState(initialDarkMode)
        }
    }

    // Reset whiteboard and discard voice recordings on card transitions; guarded with
    // rememberSaveable to prevent wiping state on configuration changes (e.g. screen rotation)
    var lastHandledCardIndex by rememberSaveable { mutableLongStateOf(-1L) }
    LaunchedEffect(state.cardDisplayIndex) {
        if (lastHandledCardIndex != -1L && state.cardDisplayIndex != lastHandledCardIndex) {
            whiteboardViewModel?.reset()
            voicePlaybackViewModel?.discardRecording()
        }
        lastHandledCardIndex = state.cardDisplayIndex
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val editCardLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            scope.launch {
                lifecycleOwner.lifecycle.withResumed {
                    viewModel.onEvent(ReviewerEvent.ReloadCard)
                }
            }
        }

    LaunchedEffect(Unit) {
        viewModel.effect.collect { effect ->
            when (effect) {
                is ReviewerEffect.NavigateToEditCard -> {
                    val intent =
                        NoteEditorLauncher
                            .EditCard(
                                effect.cardId,
                                ActivityTransitionAnimation.Direction.FADE,
                            ).toIntent(currentContext)
                    editCardLauncher.launch(intent)
                }

                is ReviewerEffect.ShowSnackbar -> {
                    // Launch independently so a later effect doesn't cancel
                    // the suspending showSnackbar call
                    launch { snackbarHostState.showSnackbar(effect.message) }
                }

                is ReviewerEffect.ShowDeleteNoteDialog -> {
                    pendingDeleteCardId = effect.card.id
                }

                is ReviewerEffect.ShowMissingUserActionDialog -> {
                    missingUserActionNumber = effect.actionNumber
                }

                else -> {
                    // All other effects are handled by the Activity
                }
            }
        }
    }

    LaunchedEffect(state.mediaError) {
        state.mediaError?.let {
            snackbarHostState.showSnackbar(it.message)
            viewModel.onEvent(ReviewerEvent.MediaErrorHandled)
        }
    }

    LaunchedEffect(viewModel.flowOfDeleteResult) {
        viewModel.flowOfDeleteResult.collectLatest { count ->
            val message =
                currentContext.resources.getQuantityString(
                    R.plurals.card_browser_cards_deleted,
                    count,
                    count,
                )
            val result =
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.undoDelete()
            }
        }
    }

    pendingDeleteCardId?.let { id ->
        DeleteConfirmationDialog(
            quantity = 1,
            onDismissRequest = { pendingDeleteCardId = null },
            onConfirm = {
                viewModel.confirmDeleteNote(id)
                pendingDeleteCardId = null
            },
        )
    }

    missingUserActionNumber?.let { actionNumber ->
        MissingUserActionDialog(
            actionNumber = actionNumber,
            onDismissRequest = { missingUserActionNumber = null },
            onHelpClick = {
                missingUserActionNumber = null
                (currentContext as? AnkiActivity)?.openUrl(R.string.link_user_actions_help)
            },
        )
    }

    val answerBarState = state.toAnswerBarState()

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(snackbarHost = {
            SnackbarHost(
                snackbarHostState,
                modifier = Modifier.padding(bottom = floatingBarClearance + SnackbarGap),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                    actionColor = MaterialTheme.colorScheme.onSecondary,
                    dismissActionContentColor = MaterialTheme.colorScheme.onSecondary,
                )
            }
        }, topBar = {
            ReviewerTopBar(
                newCount = state.newCount,
                learnCount = state.learnCount,
                reviewCount = state.reviewCount,
                chosenAnswer = state.chosenAnswer,
                isMarked = state.isMarked,
                flag = state.flag,
                onToggleMark = { viewModel.onEvent(ReviewerEvent.ToggleMark) },
                onSetFlag = { viewModel.onEvent(ReviewerEvent.SetFlag(it)) },
                isAnswerShown = state.isAnswerShown,
                showMoreOptions = appearance.moreOptionsInTopAppBar,
                onMoreOptionsClick = { showBottomSheet = true },
            ) { viewModel.onEvent(ReviewerEvent.UnanswerCard) }
        }, bottomBar = {
            if (appearance.isDocked) {
                AnswerBar(
                    state = answerBarState,
                    appearance = appearance,
                    onShowAnswer = { viewModel.onEvent(ReviewerEvent.ShowAnswer) },
                    onRateCard = { viewModel.onEvent(ReviewerEvent.RateCard(it)) },
                    onTypedAnswerChanged = { viewModel.onEvent(ReviewerEvent.OnTypedAnswerChanged(it)) },
                    onMoreOptionsClick = { showBottomSheet = true },
                )
            }
        }) { paddingValues ->
            val bottomInset = paddingValues.calculateBottomPadding()
            val cardBottomPadding = if (appearance.isDocked) bottomInset else 0.dp
            val answerBarOverCard = if (appearance.isDocked) 0.dp else floatingBarClearance + bottomInset
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(
                            top = paddingValues.calculateTopPadding(),
                            start = paddingValues.calculateStartPadding(layoutDirection),
                            end = paddingValues.calculateEndPadding(layoutDirection),
                            bottom = cardBottomPadding,
                        ),
            ) {
                Box(
                    modifier = Modifier.background(MaterialTheme.colorScheme.background),
                ) {
                    val invertedTopCornersShape =
                        remember { InvertedTopCornersShape(cornerRadius = CardFrameCornerRadius) }

                    Surface(
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .zIndex(1F)
                                .height(100.dp)
                                .fillMaxWidth(),
                        shape = invertedTopCornersShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {}

                    val postRequestScope = rememberCoroutineScope()
                    val postRequestBridge =
                        remember(viewModel, postRequestScope) {
                            PostRequestBridge(viewModel, postRequestScope)
                        }

                    Flashcard(
                        display = state.cardDisplay,
                        isMediaAutoplayEnabled = state.isMediaAutoplayEnabled,
                        javascriptCommand = javascriptCommands.firstOrNull(),
                        onJavascriptCommandConsumed = viewModel::onJavascriptCommandConsumed,
                        onGesture = onCardGesture,
                        onLinkClick = {
                            viewModel.onEvent(ReviewerEvent.LinkClicked(it))
                        },
                        toolbarHeight = (answerBarOverCard + CardEndSpacing).value.toInt(),
                        isWebViewFocusableInTouchMode = viewModel.typeAnswer.useInputTag,
                        postRequestBridge = postRequestBridge,
                    )

                    // Whiteboard canvas and toolbar
                    if (state.isWhiteboardEnabled && whiteboardViewModel != null) {
                        val toolbarAlignment by whiteboardViewModel.toolbarAlignment.collectAsStateWithLifecycle()

                        // Canvas padding based on toolbar alignment
                        val canvasPadding =
                            when (toolbarAlignment) {
                                ToolbarAlignment.BOTTOM ->
                                    Modifier.padding(bottom = answerBarOverCard + WhiteboardToolbarGap + whiteboardToolbarHeightDp)
                                ToolbarAlignment.LEFT -> Modifier.padding(start = WhiteboardToolbarWidth)
                                ToolbarAlignment.RIGHT -> Modifier.padding(end = WhiteboardToolbarWidth)
                            }
                        WhiteboardCanvas(
                            viewModel = whiteboardViewModel,
                            modifier = canvasPadding,
                        )

                        // Toolbar positioning
                        val composeAlignment =
                            when (toolbarAlignment) {
                                ToolbarAlignment.BOTTOM -> Alignment.BottomCenter
                                ToolbarAlignment.LEFT -> Alignment.CenterStart
                                ToolbarAlignment.RIGHT -> Alignment.CenterEnd
                            }
                        val toolbarPadding =
                            when (toolbarAlignment) {
                                ToolbarAlignment.BOTTOM ->
                                    Modifier.padding(
                                        start = 16.dp,
                                        end = 16.dp,
                                        bottom = answerBarOverCard + WhiteboardToolbarGap,
                                    )

                                ToolbarAlignment.LEFT ->
                                    Modifier.padding(
                                        start = 8.dp,
                                    )

                                ToolbarAlignment.RIGHT ->
                                    Modifier.padding(
                                        end = 8.dp,
                                    )
                            }
                        WhiteboardToolbar(
                            viewModel = whiteboardViewModel,
                            onBrushClick = { _, index ->
                                if (whiteboardViewModel.activeBrushIndex.value == index && !whiteboardViewModel.isEraserActive.value) {
                                    showBrushOptions = true
                                } else {
                                    whiteboardViewModel.setActiveBrush(index)
                                }
                            },
                            onBrushLongClick = { index ->
                                if (whiteboardViewModel.brushes.value.size > 1) {
                                    brushIndexToRemove = index
                                }
                            },
                            onAddBrush = {
                                showColorPickerDialog = true
                            },
                            onEraserClick = {
                                if (whiteboardViewModel.isEraserActive.value) {
                                    showEraserOptions = true
                                } else {
                                    whiteboardViewModel.enableEraser()
                                }
                            },
                            modifier =
                                Modifier
                                    .align(composeAlignment)
                                    .then(toolbarPadding)
                                    .onSizeChanged { whiteboardToolbarHeight = it.height },
                        )
                    }

                    // Voice Playback Toolbar
                    if (isVoicePlaybackVisible && voicePlaybackViewModel != null) {
                        VoicePlaybackToolbar(
                            viewModel = voicePlaybackViewModel,
                            onToggleRecording = {
                                voicePlaybackViewModel.toggleRecording(currentContext)
                            },
                            onDismiss = {
                                viewModel.onEvent(ReviewerEvent.ToggleVoicePlayback)
                            },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = answerBarOverCard + VoicePlaybackToolbarGap),
                        )
                    }

                    if (appearance.isDocked) {
                        // The card ends above the docked bar: round its bottom corners into the frame
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .zIndex(1F)
                                    .height(CardFrameCornerRadius)
                                    .fillMaxWidth()
                                    .graphicsLayer { rotationZ = 180f }
                                    .background(MaterialTheme.colorScheme.surfaceContainer, invertedTopCornersShape),
                        )
                    } else {
                        AnswerBar(
                            state = answerBarState,
                            appearance = appearance,
                            onShowAnswer = { viewModel.onEvent(ReviewerEvent.ShowAnswer) },
                            onRateCard = { viewModel.onEvent(ReviewerEvent.RateCard(it)) },
                            onTypedAnswerChanged = { viewModel.onEvent(ReviewerEvent.OnTypedAnswerChanged(it)) },
                            onMoreOptionsClick = { showBottomSheet = true },
                            modifier =
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .offset(y = -FloatingToolbarDefaults.ScreenOffset)
                                    .padding(bottom = bottomInset)
                                    .onSizeChanged { floatingBarHeight = it.height },
                        )
                    }

                    AnswerIndicator(
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(end = 16.dp, top = 16.dp),
                        feedback = state.answerFeedback,
                        onDismissed = { viewModel.onEvent(ReviewerEvent.AnswerFeedbackShown) },
                    )
                }
            }
        }

        if (showBottomSheet) {
            ModalBottomSheet(
                onDismissRequest = {
                    showBottomSheet = false
                },
                sheetState = sheetState,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                val menuOptions =
                    remember(state.isWhiteboardEnabled, isVoicePlaybackVisible) {
                        listOf(
                            Triple(R.string.undo, Icons.AutoMirrored.Filled.Undo) {
                                viewModel.onEvent(ReviewerEvent.Undo)
                            },
                            Triple(
                                if (state.isWhiteboardEnabled) R.string.disable_whiteboard else R.string.enable_whiteboard,
                                Icons.Filled.Edit,
                            ) {
                                viewModel.onEvent(ReviewerEvent.ToggleWhiteboard)
                            },
                            Triple(R.string.cardeditor_title_edit_card, Icons.Filled.EditNote) {
                                viewModel.onEvent(ReviewerEvent.EditCard)
                            },
                            Triple(R.string.menu_edit_tags, Icons.AutoMirrored.Filled.Label) {
                                viewModel.onEvent(ReviewerEvent.EditTags)
                            },
                            Triple(R.string.menu_bury_card, Icons.Filled.VisibilityOff) {
                                viewModel.onEvent(ReviewerEvent.BuryCard)
                            },
                            Triple(R.string.menu_suspend_card, Icons.Filled.Pause) {
                                viewModel.onEvent(ReviewerEvent.SuspendCard)
                            },
                            Triple(R.string.menu_delete_note, Icons.Filled.Delete) {
                                viewModel.onEvent(ReviewerEvent.DeleteNote)
                            },
                            Triple(R.string.card_editor_reschedule_card, Icons.Filled.Schedule) {
                                viewModel.onEvent(ReviewerEvent.RescheduleCard)
                            },
                            Triple(R.string.replay_media, Icons.Filled.Replay) {
                                viewModel.onEvent(ReviewerEvent.ReplayMedia)
                            },
                            Triple(
                                if (isVoicePlaybackVisible) {
                                    R.string.menu_disable_voice_playback
                                } else {
                                    R.string.menu_enable_voice_playback
                                },
                                Icons.Filled.RecordVoiceOver,
                            ) {
                                viewModel.onEvent(ReviewerEvent.ToggleVoicePlayback)
                            },
                            Triple(R.string.deck_options, Icons.Filled.Tune) {
                                viewModel.onEvent(ReviewerEvent.DeckOptions)
                            },
                        )
                    }
                menuOptions.forEach { (textRes, icon, action) ->
                    ListItem(
                        leadingContent = { Icon(icon, contentDescription = null) },
                        modifier =
                            Modifier.clickable {
                                scope.launch { sheetState.hide() }.invokeOnCompletion {
                                    if (!sheetState.isVisible) {
                                        showBottomSheet = false
                                    }
                                }
                                action()
                            },
                    ) { Text(stringResource(textRes)) }
                }
            }
        }

        // Color picker dialog for adding new brush
        if (showColorPickerDialog && whiteboardViewModel != null) {
            val defaultColor by whiteboardViewModel.brushColor.collectAsStateWithLifecycle()

            ColorPickerDialog(
                defaultColor = defaultColor,
                showAlpha = true,
                onColorPicked = { color ->
                    whiteboardViewModel.addBrush(color)
                    showColorPickerDialog = false
                },
                onDismiss = { showColorPickerDialog = false },
            )
        }

        // Brush removal confirmation dialog
        if (brushIndexToRemove != null && whiteboardViewModel != null) {
            AlertDialog(
                onDismissRequest = { brushIndexToRemove = null },
                text = { Text(stringResource(R.string.whiteboard_remove_brush_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            brushIndexToRemove?.let { index ->
                                whiteboardViewModel.removeBrush(index)
                            }
                            brushIndexToRemove = null
                        },
                    ) {
                        Text(stringResource(R.string.dialog_remove))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { brushIndexToRemove = null }) {
                        Text(stringResource(R.string.dialog_cancel))
                    }
                },
            )
        }

        // Brush options dialog
        if (showBrushOptions && whiteboardViewModel != null) {
            BrushOptionsDialog(
                viewModel = whiteboardViewModel,
                onDismissRequest = { showBrushOptions = false },
            )
        }

        // Eraser options dialog
        if (showEraserOptions && whiteboardViewModel != null) {
            EraserOptionsDialog(
                viewModel = whiteboardViewModel,
                onDismissRequest = { showEraserOptions = false },
            )
        }

        // Set Due Date Dialog
        setDueDateCardId?.let { cardId ->
            val setDueDateViewModel = viewModel<SetDueDateViewModel>()
            LaunchedEffect(cardId) {
                val fsrsEnabled = getFSRSStatus() ?: false
                setDueDateViewModel.init(longArrayOf(cardId), fsrsEnabled)
            }

            SetDueDateDialog(
                viewModel = setDueDateViewModel,
                onHelpClicked = {
                    (currentContext as? AnkiActivity)?.openUrl(R.string.link_set_due_date_help)
                },
                onDismissRequest = { viewModel.onEvent(ReviewerEvent.DismissSetDueDateDialog) },
                onConfirm = {
                    val activity = currentContext as? AnkiActivity ?: return@SetDueDateDialog
                    scope.launch {
                        try {
                            val count = setDueDateViewModel.updateDueDateAsync().await()
                            if (count != null) {
                                viewModel.onEvent(ReviewerEvent.SetDueDateConfirmed(count))
                            } else {
                                Timber.w("unable to update due date")
                                showThemedToast(activity, R.string.something_wrong, true)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w(e, "unable to update due date")
                            showThemedToast(activity, R.string.something_wrong, true)
                        }
                    }
                },
            )
        }

        // Tags dialog
        if (showTagsDialog) {
            TagsDialog(
                onDismissRequest = { viewModel.dismissTagsDialog() },
                onConfirm = { checked, _ ->
                    viewModel.updateNoteTags(checked)
                },
                allTags = tagsState,
                initialSelection = currentNoteTags,
                deckTags = deckTags,
                initialFilterByDeck = filterByDeck,
                onFilterByDeckChanged = { viewModel.setFilterByDeck(it) },
                title = stringResource(R.string.card_details_tags),
                confirmButtonText = stringResource(R.string.dialog_ok),
                showFilterByDeckToggle = true,
                onAddTag = { viewModel.registerNewTag(it) },
            )
        }
    }
}

@Composable
fun AnswerIndicator(
    modifier: Modifier = Modifier,
    feedback: AnswerFeedback?,
    onDismissed: () -> Unit,
) {
    var lastFeedback by remember { mutableStateOf<AnswerFeedback?>(null) }
    val currentOnDismissed by rememberUpdatedState(onDismissed)

    LaunchedEffect(feedback) {
        if (feedback != null) {
            lastFeedback = feedback
            delay(ANSWER_INDICATOR_DURATION.milliseconds)
            currentOnDismissed()
        }
    }

    AnimatedVisibility(
        visible = feedback != null,
        enter = fadeIn(),
        exit = fadeOut(animationSpec = MaterialTheme.motionScheme.slowEffectsSpec()),
        modifier = modifier,
    ) {
        // Use the cached lastFeedback to avoid disappearing mid-animation
        lastFeedback?.let { current ->
            Surface(
                shape = MaterialTheme.shapes.extraExtraLarge,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ) {
                Text(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    text = stringResource(current.rating.toResId()),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private fun CardAnswer.Rating.toResId(): Int =
    when (this) {
        CardAnswer.Rating.AGAIN -> R.string.ease_button_again
        CardAnswer.Rating.HARD -> R.string.ease_button_hard
        CardAnswer.Rating.GOOD -> R.string.ease_button_good
        CardAnswer.Rating.EASY -> R.string.ease_button_easy
        else -> R.string.unknown_rating
    }

@Composable
internal fun MissingUserActionDialog(
    actionNumber: String,
    onDismissRequest: () -> Unit,
    onHelpClick: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(R.string.vague_error)) },
        text = { Text(text = stringResource(R.string.missing_user_action_dialog_message, actionNumber)) },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(R.string.dialog_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onHelpClick) {
                Text(text = stringResource(R.string.help))
            }
        },
    )
}

private fun ReviewerState.toAnswerBarState() =
    AnswerBarState(
        isAnswerShown = isAnswerShown,
        nextTimes = nextTimes,
        typeIn = if (showTypeInAnswer) TypeInAnswerState(typedAnswer = typedAnswer, isNumber = typedAnswerIsNumber) else null,
    )
