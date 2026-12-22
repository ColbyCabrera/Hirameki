// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.deckpicker.compose

import android.content.Intent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import com.ichi2.anki.CardBrowser
import com.ichi2.anki.ConflictResolution
import com.ichi2.anki.R
import com.ichi2.anki.SyncIconState
import com.ichi2.anki.browser.CardBrowserActionHandler
import com.ichi2.anki.browser.CardBrowserViewModel
import com.ichi2.anki.deckpicker.DeckListState
import com.ichi2.anki.deckpicker.DeckPickerComposeEffect
import com.ichi2.anki.deckpicker.DeckPickerViewModel
import com.ichi2.anki.deckpicker.DeckSelectionResult
import com.ichi2.anki.deckpicker.DeckSelectionType
import com.ichi2.anki.deckpicker.DisplayDeckNode
import com.ichi2.anki.deckpicker.StartupState
import com.ichi2.anki.dialogs.compose.AnalyticsOptInDialog
import com.ichi2.anki.dialogs.compose.BackupNoSpaceLeftDialog
import com.ichi2.anki.dialogs.compose.ConfirmDeleteDeckDialog
import com.ichi2.anki.dialogs.compose.CreateDeckDialog
import com.ichi2.anki.dialogs.compose.ErrorDialog
import com.ichi2.anki.dialogs.compose.LoginToAnkiWebDialog
import com.ichi2.anki.dialogs.compose.NetworkErrorDialog
import com.ichi2.anki.dialogs.compose.NoSpaceLeftDialog
import com.ichi2.anki.dialogs.customstudy.CustomStudyDialog
import com.ichi2.anki.navigation.CardBrowserScreen
import com.ichi2.anki.navigation.CongratsScreen
import com.ichi2.anki.navigation.ContributeScreen
import com.ichi2.anki.navigation.DeckPickerScreen
import com.ichi2.anki.navigation.HelpScreen
import com.ichi2.anki.navigation.ManageNoteTypesDestination
import com.ichi2.anki.navigation.Navigator
import com.ichi2.anki.navigation.PredictiveBackNavDisplay
import com.ichi2.anki.navigation.PredictiveBackStyle
import com.ichi2.anki.navigation.StatisticsDestination
import com.ichi2.anki.navigation.toEntries
import com.ichi2.anki.notetype.compose.ManageNoteTypesRoute
import com.ichi2.anki.pages.StatisticsScreen
import com.ichi2.anki.preferences.PreferencesActivity
import com.ichi2.anki.ui.compose.LocalNetworkPermissionDialogState
import com.ichi2.anki.ui.compose.LocalNetworkPermissionPermanentlyDeniedDialog
import com.ichi2.anki.ui.compose.LocalNetworkPermissionRationaleDialog
import com.ichi2.anki.ui.compose.components.LoadingIndicator
import com.ichi2.anki.ui.compose.contribute.ContributeScreen
import com.ichi2.anki.ui.compose.help.HelpScreen
import com.ichi2.anki.ui.compose.navigation.AnkiNavigationRail
import com.ichi2.anki.ui.compose.navigation.AppNavigationItem
import kotlinx.coroutines.launch
import com.ichi2.anki.ui.compose.CongratsScreen as CongratsComposable

/**
 * Snapshot of the UI state consumed by [DeckPickerWithDrawer].
 */
private data class DeckPickerDrawerState(
    val fragmented: Boolean,
    val deckListState: DeckListState,
    val isSyncing: Boolean,
    val searchQuery: String,
    val studyOptionsData: StudyOptionsData?,
    val requestSearchFocus: Boolean,
    val snackbarHostState: SnackbarHostState,
    val syncState: SyncIconState,
    val drawerState: DrawerState,
)

/**
 * Actions available from the deck picker drawer and its child components.
 *
 * Some actions appear as duplicate pairs (e.g., `onDeckOptions`/`onDeckOptionsItemSelected`,
 * `onRebuild`/`onRebuildDeck`). This is intentional for different UI contexts:
 * - The first variant (e.g., `onRebuild`) is used in the **deck row context menu**, where
 *   the action receives a `DisplayDeckNode` and the caller extracts the deck ID.
 * - The second variant (e.g., `onRebuildDeck`) is used in the **StudyOptions panel**, where
 *   the deck ID is passed directly as a `Long`.
 *
 * Both variants ultimately invoke the same underlying operation.
 *
 * @property onDeckOptions Opens deck options from deck row context menu
 * @property onDeckOptionsItemSelected Opens deck options from StudyOptions panel
 * @property onRebuild Rebuilds filtered deck from deck row context menu
 * @property onEmpty Empties filtered deck from deck row context menu
 * @property onRebuildDeck Rebuilds filtered deck from StudyOptions panel
 * @property onEmptyDeck Empties filtered deck from StudyOptions panel
 */
private data class DeckPickerDrawerActions(
    val onSync: () -> Unit,
    val onSearchQueryChanged: (String) -> Unit,
    val onDeckClick: (DisplayDeckNode) -> Unit,
    val onExpandClick: (DisplayDeckNode) -> Unit,
    val onAddNote: () -> Unit,
    val onAddDeck: () -> Unit,
    val onAddSharedDeck: () -> Unit,
    val onAddFilteredDeck: () -> Unit,
    val onCheckDatabase: () -> Unit,
    val onCreateSubdeck: (Long) -> Unit,
    val onDeckOptions: (Long) -> Unit,
    val onDeckOptionsItemSelected: (Long) -> Unit,
    val onRename: (Long) -> Unit,
    val onExportDeck: (Long) -> Unit,
    val onDelete: (Long) -> Unit,
    val onRebuild: (Long) -> Unit,
    val onEmpty: (Long) -> Unit,
    val onStartStudy: () -> Unit,
    val onRebuildDeck: (Long) -> Unit,
    val onEmptyDeck: (Long) -> Unit,
    val onCustomStudy: (Long) -> Unit,
    val onUnbury: (Long) -> Unit,
    val onSearchFocusRequested: () -> Unit,
    val onNavigationItemClick: (AppNavigationItem) -> Unit,
    val onNavigationIconClick: () -> Unit,
    val onImport: () -> Unit,
    val onExport: () -> Unit,
    val onDeleteEmptyCards: () -> Unit,
    val onManageNoteTypes: () -> Unit,
)

private val RAIL_SECONDARY_ROUTES =
    setOf<NavKey>(
        StatisticsDestination,
        HelpScreen,
        ContributeScreen,
    )

/**
 * Maps the active Navigation 3 route and top-level stack to the highlighted [AppNavigationItem]
 * in the persistent tablet navigation rail.
 */
internal fun selectedNavigationItemForRoute(
    currentRoute: NavKey?,
    topLevelRoute: NavKey,
): AppNavigationItem =
    when (currentRoute) {
        CardBrowserScreen -> AppNavigationItem.CardBrowser
        StatisticsDestination -> AppNavigationItem.Statistics
        HelpScreen -> AppNavigationItem.Help
        ContributeScreen -> AppNavigationItem.Support
        else -> if (topLevelRoute == CardBrowserScreen) AppNavigationItem.CardBrowser else AppNavigationItem.Decks
    }

/**
 * Top-level navigation host for the deck picker Compose experience.
 *
 * This owns the navigation graph for the deck picker, tablet card browser, statistics/help flows,
 * and note-type management screen while delegating business state to [DeckPickerViewModel].
 *
 * @param cardBrowserViewModel Provides the tablet card browser's view model. Only invoked once
 * [CardBrowserScreen] is composed: creating the view model starts a card search.
 * @param actionHandler Provides the tablet card browser's actions, under the same conditions.
 * @param fragmented Whether the deck picker is currently shown in the split tablet layout.
 */
@Composable
fun DeckPickerNavHost(
    navigator: Navigator,
    viewModel: DeckPickerViewModel,
    cardBrowserViewModel: () -> CardBrowserViewModel,
    actionHandler: () -> CardBrowserActionHandler,
    fragmented: Boolean,
    onLaunchIntent: (Intent) -> Unit,
    onAddNote: () -> Unit,
    onAddSharedDeck: () -> Unit,
    onAddFilteredDeck: () -> Unit,
    onShowDialogFragment: (DialogFragment) -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    val context = LocalContext.current
    val fragmentActivity = context as? FragmentActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    // Keep latest host bindings in remembered State holders because Nav3 caches entries by
    // backStack.toList() and does not re-invoke entryProvider on unrelated recompositions.
    val currentNavigator by rememberUpdatedState(navigator)
    val currentViewModel by rememberUpdatedState(viewModel)
    val currentCardBrowserViewModel by rememberUpdatedState(cardBrowserViewModel)
    val currentActionHandler by rememberUpdatedState(actionHandler)
    val currentFragmented by rememberUpdatedState(fragmented)
    val currentOnLaunchIntent by rememberUpdatedState(onLaunchIntent)
    val currentOnAddNote by rememberUpdatedState(onAddNote)
    val currentOnAddSharedDeck by rememberUpdatedState(onAddSharedDeck)
    val currentOnAddFilteredDeck by rememberUpdatedState(onAddFilteredDeck)
    val currentOnShowDialogFragment by rememberUpdatedState(onShowDialogFragment)
    val currentOnImport by rememberUpdatedState(onImport)
    val currentOnExport by rememberUpdatedState(onExport)

    SetupFlows(
        viewModel = viewModel,
        snackbarHostState = snackbarHostState,
        lifecycle = lifecycleOwner.lifecycle,
        onNavigateToCongrats = { deckId -> currentNavigator.navigate(CongratsScreen(deckId)) },
        onNavigateToManageNoteTypes = { currentNavigator.navigate(ManageNoteTypesDestination) },
    )

    DisposableEffect(fragmentActivity, lifecycleOwner) {
        fragmentActivity?.supportFragmentManager?.setFragmentResultListener(
            CustomStudyDialog.CustomStudyAction.REQUEST_KEY,
            lifecycleOwner,
        ) { _, bundle ->
            val action = CustomStudyDialog.CustomStudyAction.fromBundle(bundle)
            when (action) {
                CustomStudyDialog.CustomStudyAction.CUSTOM_STUDY_SESSION -> {
                    currentNavigator.popIf<CongratsScreen>()
                    // Replicate DeckPicker.kt behavior: update list and open study options
                    currentViewModel.updateDeckList()
                    if (!currentFragmented) {
                        currentViewModel.openStudyOptionsActivity()
                    }
                }

                CustomStudyDialog.CustomStudyAction.EXTEND_STUDY_LIMITS -> {
                    currentNavigator.popIf<CongratsScreen>()
                    currentViewModel.updateDeckList()
                }
            }
        }
        onDispose {
            fragmentActivity?.supportFragmentManager?.clearFragmentResultListener(
                CustomStudyDialog.CustomStudyAction.REQUEST_KEY,
            )
        }
    }

    LaunchedEffect(fragmented, navigator) {
        if (!fragmented && navigator.state.topLevelRoute == CardBrowserScreen) {
            navigator.navigate(DeckPickerScreen, resetToRoot = true)
        }
    }

    val applicationContext = context.applicationContext
    val handleNavigationItem: (AppNavigationItem) -> Unit = { item ->
        when (item) {
            AppNavigationItem.Decks -> {
                currentNavigator.navigate(DeckPickerScreen, resetToRoot = true)
            }

            AppNavigationItem.CardBrowser -> {
                if (currentFragmented) {
                    currentNavigator.popIf { it in RAIL_SECONDARY_ROUTES }
                    currentNavigator.navigate(CardBrowserScreen)
                } else {
                    currentOnLaunchIntent(
                        Intent(
                            applicationContext,
                            CardBrowser::class.java,
                        ),
                    )
                }
            }

            AppNavigationItem.Statistics -> {
                currentNavigator.navigate(DeckPickerScreen, resetToRoot = true)
                currentNavigator.navigate(StatisticsDestination)
            }

            AppNavigationItem.Settings -> {
                currentOnLaunchIntent(PreferencesActivity.getIntent(applicationContext))
            }

            AppNavigationItem.Help -> {
                currentNavigator.navigate(DeckPickerScreen, resetToRoot = true)
                currentNavigator.navigate(HelpScreen)
            }

            AppNavigationItem.Support -> {
                currentNavigator.navigate(DeckPickerScreen, resetToRoot = true)
                currentNavigator.navigate(ContributeScreen)
            }
        }
    }

    val entryProvider =
        entryProvider {
            entry<DeckPickerScreen> {
                DeckPickerMainContent(
                    viewModel = currentViewModel,
                    snackbarHostState = snackbarHostState,
                    fragmented = currentFragmented,
                    onAddNote = currentOnAddNote,
                    onAddSharedDeck = currentOnAddSharedDeck,
                    onAddFilteredDeck = currentOnAddFilteredDeck,
                    onImport = currentOnImport,
                    onExport = currentOnExport,
                    onNavigationItemClick = handleNavigationItem,
                    onNavigateToManageNoteTypes = { currentNavigator.navigate(ManageNoteTypesDestination) },
                )
            }

            entry<CardBrowserScreen> {
                DeckPickerTabletCardBrowser(
                    cardBrowserViewModel = currentCardBrowserViewModel(),
                    actionHandler = currentActionHandler(),
                    onNavigateToDecks = { currentNavigator.navigate(DeckPickerScreen, resetToRoot = true) },
                    onAddFilteredDeck = currentOnAddFilteredDeck,
                    onAddNote = currentOnAddNote,
                    onShowDialogFragment = currentOnShowDialogFragment,
                )
            }

            entry<HelpScreen> {
                HelpScreen(onNavigateUp = { currentNavigator.goBack() })
            }

            entry<ContributeScreen> {
                ContributeScreen(onNavigateUp = { currentNavigator.goBack() })
            }

            entry<CongratsScreen> { key ->
                val timeUntilNextDay by currentViewModel.flowOfTimeUntilNextDay.collectAsStateWithLifecycle()
                CongratsComposable(
                    onNavigateUp = { currentNavigator.goBack() },
                    onDeckOptions = { currentViewModel.openDeckOptions(key.deckId) },
                    onCustomStudy = { currentViewModel.showCustomStudyDialog(key.deckId) },
                    timeUntilNextDay = timeUntilNextDay,
                )
            }

            entry<StatisticsDestination> {
                StatisticsScreen(onNavigateUp = { currentNavigator.goBack() })
            }

            entry<ManageNoteTypesDestination> {
                ManageNoteTypesRoute(onNavigateUp = { currentNavigator.goBack() })
            }
        }

    val motionScheme = MaterialTheme.motionScheme
    // Keep NavDisplay in a stable Row slot across fragmented toggles so resizing does not reset
    // entry decorators or in-flight transitions.
    Row(modifier = Modifier.fillMaxSize()) {
        if (fragmented) {
            AnkiNavigationRail(
                selectedItem =
                    selectedNavigationItemForRoute(
                        currentRoute = navigator.currentRoute,
                        topLevelRoute = navigator.state.topLevelRoute,
                    ),
                onNavigate = handleNavigationItem,
            )
        }
        PredictiveBackNavDisplay(
            entries = navigator.state.toEntries(entryProvider),
            onBack = { navigator.goBack() },
            modifier = Modifier.weight(1f),
            transitionSpec = {
                // The screen underneath stays opaque, so a back swipe mid-push never reveals a faded screen.
                fadeIn(motionScheme.fastEffectsSpec()) togetherWith ExitTransition.KeepUntilTransitionsFinished
            },
            popTransitionSpec = {
                EnterTransition.None togetherWith fadeOut(motionScheme.fastEffectsSpec())
            },
            style = if (fragmented) PredictiveBackStyle.Pane else PredictiveBackStyle.Window,
        )
    }
}

/**
 * Shown in place of [DeckPickerNavHost] while the collection can't be used.
 *
 * Progress is only shown while startup is running. Afterwards, whatever closed the collection or
 * needs the user to act shows its own UI above this.
 */
@Composable
fun DeckPickerLoadingScreen(
    startupState: StartupState,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (startupState) {
            StartupState.Loading -> LoadingIndicator()
            // Ready: a restore, import or sync closed the collection, and shows its own progress
            StartupState.Ready, is StartupState.NeedsPermissions, is StartupState.Failed -> {}
        }
    }
}

/**
 * Deck picker dialogs. Hosted beside [DeckPickerNavHost] so they appear on every route, such as when
 * the tablet card browser asks for a new filtered deck, and while the collection is closed.
 *
 * @param canUseCollection Whether to show the dialogs which read the collection
 */
@Composable
fun DeckPickerDialogs(
    viewModel: DeckPickerViewModel,
    canUseCollection: Boolean,
    onLoginToAnkiWeb: () -> Unit,
    onLocalNetworkPermissionRequest: (ConflictResolution?) -> Unit,
    onFinish: () -> Unit,
) {
    val syncDialogState by viewModel.syncDialogState.collectAsStateWithLifecycle()
    val showLoginToAnkiWebDialog by viewModel.showLoginToAnkiWebDialog.collectAsStateWithLifecycle()
    val showNetworkErrorDialog by viewModel.showNetworkErrorDialog.collectAsStateWithLifecycle()
    val createDeckDialogState by viewModel.createDeckDialogState.collectAsStateWithLifecycle()
    val showNoSpaceLeftDialog by viewModel.showNoSpaceLeftDialog.collectAsStateWithLifecycle()
    val showBackupNoSpaceLeftDialog by viewModel.showBackupNoSpaceLeftDialog.collectAsStateWithLifecycle()
    val showAnalyticsOptInDialog by viewModel.showAnalyticsOptInDialog.collectAsStateWithLifecycle()
    val showDeleteDeckConfirmation by viewModel.showDeleteDeckConfirmation.collectAsStateWithLifecycle()
    val localNetworkPermissionDialogState by viewModel.localNetworkPermissionDialogState.collectAsStateWithLifecycle()

    val errorMessageState = viewModel.onError.collectAsStateWithLifecycle(initialValue = null)
    var errorMessage by remember(errorMessageState.value) { mutableStateOf(errorMessageState.value) }
    errorMessage?.let { message ->
        ErrorDialog(
            errorMessage = message,
            onDismissRequest = { errorMessage = null },
        )
    }

    localNetworkPermissionDialogState?.let { dialogState ->
        when (dialogState) {
            is LocalNetworkPermissionDialogState.Rationale ->
                LocalNetworkPermissionRationaleDialog(
                    endpoint = dialogState.endpoint,
                    onContinue = {
                        viewModel.dismissLocalNetworkPermissionDialog()
                        onLocalNetworkPermissionRequest(dialogState.conflict)
                    },
                    onDismiss = { viewModel.dismissLocalNetworkPermissionDialog() },
                )

            is LocalNetworkPermissionDialogState.PermanentlyDenied ->
                LocalNetworkPermissionPermanentlyDeniedDialog(
                    endpoint = dialogState.endpoint,
                    onDismiss = { viewModel.dismissLocalNetworkPermissionDialog() },
                )
        }
    }

    if (showLoginToAnkiWebDialog) {
        LoginToAnkiWebDialog(
            onDismissRequest = { viewModel.setShowLoginToAnkiWebDialog(false) },
            onLoginClick = {
                viewModel.setShowLoginToAnkiWebDialog(false)
                onLoginToAnkiWeb()
            },
        )
    }

    if (showNetworkErrorDialog) {
        NetworkErrorDialog(
            onDismissRequest = { viewModel.setShowNetworkErrorDialog(false) },
            onRetry = {
                viewModel.setShowNetworkErrorDialog(false)
                viewModel.sync()
            },
        )
    }

    syncDialogState?.let {
        DeckPickerProgressDialog(
            title = it.title,
            message = it.message,
            onCancel = it.onCancel,
        )
    }

    if (showNoSpaceLeftDialog) {
        NoSpaceLeftDialog(
            onDismissRequest = { viewModel.setShowNoSpaceLeftDialog(false) },
        )
    }

    showBackupNoSpaceLeftDialog?.let { space ->
        BackupNoSpaceLeftDialog(
            space = space,
            onConfirm = {
                viewModel.setShowBackupNoSpaceLeftDialog(null)
                onFinish()
            },
        )
    }

    if (showAnalyticsOptInDialog) {
        AnalyticsOptInDialog(
            onDismissRequest = { viewModel.setShowAnalyticsOptInDialog(false) },
            onConfirm = { optIn ->
                viewModel.setAnalyticsOptIn(optIn)
            },
        )
    }

    if (!canUseCollection) return

    when (val state = createDeckDialogState) {
        is DeckPickerViewModel.CreateDeckDialogState.Visible -> {
            CreateDeckDialog(
                onDismissRequest = { viewModel.dismissCreateDeckDialog() },
                onConfirm = { name -> viewModel.createDeck(name, state) },
                dialogType = state.type,
                title = stringResource(state.titleResId),
                initialDeckName = state.initialName,
                validateDeckName = { viewModel.validateDeckName(it, state) },
            )
        }

        DeckPickerViewModel.CreateDeckDialogState.Hidden -> {}
    }

    showDeleteDeckConfirmation?.let { state ->
        ConfirmDeleteDeckDialog(
            deckName = state.deckName,
            totalCards = state.totalCards,
            isFiltered = state.isFiltered,
            onDismissRequest = { viewModel.dismissDeleteDeckConfirmation() },
            onConfirm = {
                viewModel.deleteDeck(state.deckId)
                viewModel.dismissDeleteDeckConfirmation()
            },
        )
    }
}

/**
 * Bridges deck picker state from [DeckPickerViewModel] into the drawer-based UI shell.
 *
 * This is the composition boundary where activity callbacks, navigator actions, and
 * collected flows are translated into the simple state/action objects consumed by the screen layer.
 */
@Composable
private fun DeckPickerMainContent(
    viewModel: DeckPickerViewModel,
    snackbarHostState: SnackbarHostState,
    fragmented: Boolean,
    onAddNote: () -> Unit,
    onAddSharedDeck: () -> Unit,
    onAddFilteredDeck: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onNavigationItemClick: (AppNavigationItem) -> Unit,
    onNavigateToManageNoteTypes: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()

    // Refresh deck counts when DeckPickerScreen returns to the foreground after in-graph routes
    // (such as ManageNoteTypesRoute or tablet CardBrowser) that do not pause/resume the Activity.
    LifecycleResumeEffect(viewModel) {
        viewModel.updateDeckList()
        onPauseOrDispose {}
    }
    val deckListState by viewModel.deckListState.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    var searchQuery by remember { mutableStateOf("") }
    // The ViewModel outlives the query. Without this, a leftover filter hides decks with no visible cause
    LaunchedEffect(viewModel) { viewModel.updateDeckFilter(searchQuery) }
    var requestSearchFocus by remember { mutableStateOf(false) }
    val studyOptionsData by viewModel.studyOptionsData.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val deckPickerDrawerActions =
        DeckPickerDrawerActions(
            onSync = { viewModel.sync() },
            onSearchQueryChanged = {
                searchQuery = it
                viewModel.updateDeckFilter(it)
            },
            onDeckClick = { deck ->
                viewModel.onDeckSelected(deck.did, DeckSelectionType.DEFAULT)
            },
            onExpandClick = { deck -> viewModel.toggleDeckExpand(deck.did) },
            onAddNote = onAddNote,
            onAddDeck = { viewModel.showCreateDeckDialog() },
            onAddSharedDeck = onAddSharedDeck,
            onAddFilteredDeck = onAddFilteredDeck,
            onCheckDatabase = { viewModel.checkDatabase() },
            onCreateSubdeck = { viewModel.showCreateSubdeckDialog(it) },
            onDeckOptions = { viewModel.openDeckOptions(it) },
            onDeckOptionsItemSelected = { viewModel.openDeckOptions(it) },
            onRename = { viewModel.showRenameDeckDialog(it) },
            onExportDeck = { viewModel.exportDeck(it) },
            onDelete = { deckId -> viewModel.showDeleteDeckConfirmation(deckId) },
            onRebuild = { viewModel.rebuildFilteredDeck(it) },
            onEmpty = { viewModel.emptyFilteredDeck(it) },
            onStartStudy = { viewModel.openReviewer() },
            onRebuildDeck = { viewModel.rebuildFilteredDeck(it) },
            onEmptyDeck = { viewModel.emptyFilteredDeck(it) },
            onCustomStudy = { viewModel.showCustomStudyDialog(it) },
            onUnbury = { viewModel.unburyDeck(it) },
            onSearchFocusRequested = { requestSearchFocus = false },
            onNavigationItemClick = { item ->
                coroutineScope.launch {
                    drawerState.close()
                    onNavigationItemClick(item)
                }
            },
            onNavigationIconClick = {
                coroutineScope.launch { drawerState.open() }
            },
            onImport = onImport,
            onExport = onExport,
            onDeleteEmptyCards = { viewModel.showEmptyCardsDialog() },
            onManageNoteTypes = onNavigateToManageNoteTypes,
        )

    val deckPickerDrawerState =
        DeckPickerDrawerState(
            fragmented = fragmented,
            deckListState = deckListState,
            isSyncing = isSyncing,
            searchQuery = searchQuery,
            studyOptionsData = studyOptionsData,
            requestSearchFocus = requestSearchFocus,
            snackbarHostState = snackbarHostState,
            syncState = syncState,
            drawerState = drawerState,
        )

    DeckPickerWithDrawer(state = deckPickerDrawerState, actions = deckPickerDrawerActions)
}

/**
 * Wraps [DeckPickerScreen] in a modal navigation drawer on compact screens and adapts drawer-level
 * actions into the row, FAB, and overflow action models used by the screen.
 *
 * In [DeckPickerDrawerState.fragmented] mode, top-level navigation is handled by the persistent
 * [AnkiNavigationRail] at host scope, so the modal drawer is omitted.
 */
@Composable
private fun DeckPickerWithDrawer(
    state: DeckPickerDrawerState,
    actions: DeckPickerDrawerActions,
) {
    if (state.fragmented) {
        DeckPickerScreenContent(state = state, actions = actions)
    } else {
        ModalNavigationDrawer(
            drawerState = state.drawerState,
            gesturesEnabled = true,
            drawerContent = {
                ModalDrawerSheet(
                    drawerState = state.drawerState,
                    modifier = Modifier.width(310.dp),
                ) {
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(WindowInsets.statusBars.asPaddingValues())
                            .padding(NavigationDrawerItemDefaults.ItemPadding),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.displayLargeEmphasized,
                            modifier =
                                Modifier.padding(
                                    start = 8.dp,
                                    bottom = 24.dp,
                                ),
                        )
                        AppNavigationItem.entries.forEach { item ->
                            if (item == AppNavigationItem.Settings) {
                                HorizontalDivider(
                                    modifier =
                                        Modifier
                                            .padding(vertical = 12.dp)
                                            .clip(RoundedCornerShape(12.dp)),
                                    thickness = 3.dp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
                                )
                            }
                            NavigationDrawerItem(
                                icon = { Icon(painterResource(item.icon), contentDescription = null) },
                                label = { Text(stringResource(item.labelResId)) },
                                selected = item == AppNavigationItem.Decks,
                                onClick = { actions.onNavigationItemClick(item) },
                            )
                        }
                    }
                }
            },
        ) {
            DeckPickerScreenContent(state = state, actions = actions)
        }
    }
}

@Composable
private fun DeckPickerScreenContent(
    state: DeckPickerDrawerState,
    actions: DeckPickerDrawerActions,
) {
    DeckPickerScreen(
        fragmented = state.fragmented,
        deckListState = state.deckListState,
        isSyncing = state.isSyncing,
        onRefresh = actions.onSync,
        searchQuery = state.searchQuery,
        onSearchQueryChanged = actions.onSearchQueryChanged,
        deckRowActions =
            DeckRowActions(
                onDeckClick = actions.onDeckClick,
                onExpandClick = actions.onExpandClick,
                onDeckOptions = { deck -> actions.onDeckOptions(deck.did) },
                onRename = { deck -> actions.onRename(deck.did) },
                onCustomStudy = { deck -> actions.onCustomStudy(deck.did) },
                onUnbury = { deck -> actions.onUnbury(deck.did) },
                onExportDeck = { deck -> actions.onExportDeck(deck.did) },
                onDelete = { deck -> actions.onDelete(deck.did) },
                onRebuild = { deck -> actions.onRebuild(deck.did) },
                onEmpty = { deck -> actions.onEmpty(deck.did) },
                onCreateSubdeck = { deck -> actions.onCreateSubdeck(deck.did) },
            ),
        fabActions =
            FabActions(
                onAddNote = actions.onAddNote,
                onAddDeck = actions.onAddDeck,
                onAddSharedDeck = actions.onAddSharedDeck,
                onAddFilteredDeck = actions.onAddFilteredDeck,
                onImport = actions.onImport,
            ),
        moreOptionsMenuActions =
            MoreOptionsMenuActions(
                onDeleteEmptyCards = actions.onDeleteEmptyCards,
                onCheckDatabase = actions.onCheckDatabase,
                onExport = actions.onExport,
                onManageNoteTypes = actions.onManageNoteTypes,
            ),
        onNavigationIconClick = actions.onNavigationIconClick,
        onStartStudy = actions.onStartStudy,
        onCustomStudy = actions.onCustomStudy,
        studyOptionsData = state.studyOptionsData,
        requestSearchFocus = state.requestSearchFocus,
        onSearchFocusRequested = actions.onSearchFocusRequested,
        snackbarHostState = state.snackbarHostState,
        syncState = state.syncState,
    )
}

/**
 * Collects one-shot flows that must be handled from Compose rather than from the view model.
 *
 * Snackbar presentation and navigation side effects live here because they require Compose runtime
 * state such as [SnackbarHostState] and host-level navigation callbacks.
 */
@Composable
private fun SetupFlows(
    viewModel: DeckPickerViewModel,
    snackbarHostState: SnackbarHostState,
    lifecycle: Lifecycle,
    onNavigateToCongrats: (Long) -> Unit,
    onNavigateToManageNoteTypes: () -> Unit,
) {
    val applicationContext = LocalContext.current.applicationContext
    val currentOnNavigateToCongrats by rememberUpdatedState(onNavigateToCongrats)
    val currentOnNavigateToManageNoteTypes by rememberUpdatedState(onNavigateToManageNoteTypes)

    LaunchedEffect(viewModel, snackbarHostState, lifecycle) {
        viewModel.composeEffects.flowWithLifecycle(lifecycle).collect { effect ->
            launch {
                when (effect) {
                    is DeckPickerComposeEffect.ShowUndoSnackbar -> {
                        showUndoSnackbar(
                            snackbarHostState,
                            effect.message,
                            applicationContext.getString(R.string.undo),
                        ) { viewModel.undo() }
                    }

                    is DeckPickerComposeEffect.ShowSnackbar -> {
                        snackbarHostState.showSnackbar(
                            applicationContext.getString(effect.messageResId),
                            duration = SnackbarDuration.Short,
                        )
                    }

                    is DeckPickerComposeEffect.ShowSnackbarMessage -> {
                        snackbarHostState.showSnackbar(
                            effect.message,
                            duration = SnackbarDuration.Short,
                        )
                    }

                    is DeckPickerComposeEffect.HandleDeckSelection -> {
                        when (val result = effect.result) {
                            is DeckSelectionResult.HasCardsToStudy -> {
                                when (result.selectionType) {
                                    DeckSelectionType.DEFAULT -> viewModel.openReviewer()
                                    DeckSelectionType.SHOW_STUDY_OPTIONS -> viewModel.openStudyOptionsActivity()
                                    DeckSelectionType.SKIP_STUDY_OPTIONS -> viewModel.openReviewer()
                                }
                            }

                            is DeckSelectionResult.Empty -> {
                                val snackbarResult =
                                    snackbarHostState.showSnackbar(
                                        message = applicationContext.getString(R.string.empty_deck),
                                        actionLabel = applicationContext.getString(R.string.menu_add),
                                        duration = SnackbarDuration.Short,
                                    )
                                if (snackbarResult == SnackbarResult.ActionPerformed) {
                                    viewModel.addNote(result.deckId, true)
                                }
                            }

                            is DeckSelectionResult.NoCardsToStudy -> {
                                currentOnNavigateToCongrats(result.deckId)
                            }
                        }
                    }

                    DeckPickerComposeEffect.NavigateToManageNoteTypes -> {
                        currentOnNavigateToManageNoteTypes()
                    }
                }
            }
        }
    }
}

/**
 * Shows an undo snackbar and invokes [onUndo] only when the action is pressed.
 */
private suspend fun showUndoSnackbar(
    snackbarHostState: SnackbarHostState,
    message: String,
    undoLabel: String,
    onUndo: () -> Unit,
) {
    val result =
        snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
    if (result == SnackbarResult.ActionPerformed) {
        onUndo()
    }
}
