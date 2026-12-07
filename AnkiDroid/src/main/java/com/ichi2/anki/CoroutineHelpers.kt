// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2022 Ankitects Pty Ltd <https://apps.ankiweb.net>
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>
// SPDX-FileCopyrightText: Copyright (c) 2026 David Allison <davidallisongithub@gmail.com>

package com.ichi2.anki

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.net.Uri
import android.text.format.Formatter
import android.view.WindowManager.BadTokenException
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.viewModelScope
import anki.collection.Progress
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ichi2.anki.CollectionManager.TR
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.CrashReportData.Companion.throwIfDialogUnusable
import com.ichi2.anki.CrashReportData.Companion.toCrashReportData
import com.ichi2.anki.CrashReportData.HelpAction
import com.ichi2.anki.CrashReportData.HelpAction.AnkiBackendLink
import com.ichi2.anki.CrashReportData.HelpAction.OpenAdvancedSettings
import com.ichi2.anki.CrashReportData.HelpAction.OpenCheckDatabase
import com.ichi2.anki.CrashReportData.HelpAction.OpenDeckOptions
import com.ichi2.anki.backend.DatabaseCorruption
import com.ichi2.anki.common.annotations.UseContextParameter
import com.ichi2.anki.dialogs.DatabaseErrorDialog
import com.ichi2.anki.dialogs.DatabaseErrorDialog.DatabaseErrorDialogType
import com.ichi2.anki.dialogs.compose.ProgressDialogFragment
import com.ichi2.anki.dialogs.showDatabaseErrorDialogInDeckPicker
import com.ichi2.anki.exception.CollectionLockedException
import com.ichi2.anki.exception.StorageAccessException
import com.ichi2.anki.libanki.Collection
import com.ichi2.anki.pages.DeckOptionsDestination
import com.ichi2.anki.preferences.AdvancedSettingsFragment
import com.ichi2.anki.preferences.PreferencesActivity
import com.ichi2.anki.progress.blockTouches
import com.ichi2.anki.progress.unblockTouches
import com.ichi2.anki.snackbar.canProperlyShowSnackbars
import com.ichi2.anki.snackbar.showSnackbar
import com.ichi2.anki.utils.openUrl
import com.ichi2.utils.create
import com.ichi2.utils.message
import com.ichi2.utils.negativeButton
import com.ichi2.utils.neutralButton
import com.ichi2.utils.positiveButton
import com.ichi2.utils.setupEnterKeyHandler
import com.ichi2.utils.show
import com.ichi2.utils.title
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.ankiweb.rsdroid.Backend
import net.ankiweb.rsdroid.BackendException
import net.ankiweb.rsdroid.BackendException.BackendDbException.BackendDbCorruptException
import net.ankiweb.rsdroid.exceptions.BackendInterruptedException
import net.ankiweb.rsdroid.exceptions.BackendInvalidInputException
import net.ankiweb.rsdroid.exceptions.BackendNetworkException
import net.ankiweb.rsdroid.exceptions.BackendNotFoundException
import net.ankiweb.rsdroid.exceptions.BackendSyncException
import org.jetbrains.annotations.VisibleForTesting
import timber.log.Timber
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val COROUTINE_HELPERS_STACK_CLASS_PREFIX = "com.ichi2.anki.CoroutineHelpersKt"

/** Overridable reference to [Dispatchers.IO]. Useful if tests can't use it */
// COULD_BE_BETTER: this shouldn't be necessary, but TestClass::runWith needs it
@VisibleForTesting
var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

/** Whether [showError] should throw an exception on failure */
@VisibleForTesting
var throwOnShowError = false

/**
 * Runs a suspend function that catches any uncaught errors and reports them to the user.
 * Errors from the backend contain localized text that is often suitable to show to the user as-is.
 * Other errors should ideally be handled in the block.
 */
fun CoroutineScope.launchCatching(
    context: CoroutineContext = EmptyCoroutineContext,
    errorMessageHandler: suspend (String) -> Unit,
    block: suspend CoroutineScope.() -> Unit,
): Job =
    launch(context) {
        try {
            block()
        } catch (cancellationException: CancellationException) {
            // CancellationException should be re-thrown to propagate it to the parent coroutine
            throw cancellationException
        } catch (backendException: BackendException) {
            Timber.w(backendException)
            val message = backendException.localizedMessage ?: backendException.toString()
            errorMessageHandler.invoke(message)
        } catch (exception: Exception) {
            Timber.w(exception)
            errorMessageHandler.invoke(exception.toString())
        }
    }

interface OnErrorListener {
    val onError: MutableSharedFlow<String>
}

fun <T> T.launchCatchingIO(block: suspend T.() -> Unit): Job where T : ViewModel, T : OnErrorListener =
    viewModelScope.launchCatching(
        ioDispatcher,
        { onError.emit(it) },
        { block() },
    )

fun <T> T.launchCatchingIO(
    errorMessageHandler: suspend (String) -> Unit,
    block: suspend CoroutineScope.() -> Unit,
): Job where T : ViewModel =
    viewModelScope.launchCatching(
        ioDispatcher,
        errorMessageHandler,
    ) { block() }

fun <T> CoroutineScope.asyncIO(block: suspend CoroutineScope.() -> T): Deferred<T> = async(ioDispatcher, block = block)

fun <T> ViewModel.asyncIO(block: suspend CoroutineScope.() -> T): Deferred<T> = viewModelScope.asyncIO(block)

/**
 * Runs a suspend function that catches any uncaught errors and reports them to the user.
 * Errors from the backend contain localized text that is often suitable to show to the user as-is.
 * Other errors should ideally be handled in the block.
 *
 * TODO: `Throwable.getLocalizedMessage()` might be null, and `BackendException` constructor
 *   accepts a null message, so `exc.localizedMessage!!` is probably dangerous.
 *   If not, add a comment explaining why, or refactor to have a method that returns
 *   a non-null localized message.
 */
suspend fun <T> FragmentActivity.runCatching(
    errorMessage: String? = null,
    skipCrashReport: ((Exception) -> Boolean)? = null,
    block: suspend () -> T?,
): T? {
    // appends the pre-coroutine stack to the error message. Example:
    // at com.ichi2.anki.CoroutineHelpersKt.launchCatchingTask(CoroutineHelpers.kt:188)
    // at com.ichi2.anki.CoroutineHelpersKt.launchCatchingTask$default(CoroutineHelpers.kt:184)
    // at com.ichi2.anki.BackendBackupsKt.performBackupInBackground(BackendBackups.kt:26)
    //  This is only performed in DEBUG mode to reduce performance impact
    val callerTrace =
        if (BuildConfig.DEBUG) {
            Thread
                .currentThread()
                .stackTrace
                .dropWhile { frame ->
                    frame.className == Thread::class.java.name ||
                        frame.className.startsWith(COROUTINE_HELPERS_STACK_CLASS_PREFIX)
                }.joinToString(prefix = "\tat ", separator = "\n\tat ")
        } else {
            null
        }

    try {
        return block()
    } catch (exc: Exception) {
        if (skipCrashReport?.invoke(exc) == true) {
            Timber.i("Showing error dialog but not sending a crash report.")
            showError(exc.localizedMessage ?: exc.toString(), exc.toCrashReportData(this, reportException = false))
            return null
        }
        when (exc) {
            is CancellationException -> {
                throw exc // CancellationException should be re-thrown to propagate it to the parent coroutine
            }

            is BackendInterruptedException -> {
                Timber.w(exc, errorMessage)
                exc.localizedMessage?.let {
                    // Only show snackbar if activity is still valid and has the required view
                    if (!isFinishing && !isDestroyed && canProperlyShowSnackbars()) {
                        showSnackbar(it)
                    } else {
                        val reasons =
                            buildList {
                                if (isFinishing) add("isFinishing")
                                if (isDestroyed) add("isDestroyed")
                                if (!canProperlyShowSnackbars()) add("!canProperlyShowSnackbars()")
                            }
                        Timber.i("Cannot show snackbar due to: ${reasons.joinToString(", ")}")
                    }
                }
            }

            is BackendNetworkException, is BackendSyncException, is StorageAccessException, is CollectionLockedException -> {
                // these exceptions do not generate worthwhile crash reports
                Timber.i("Showing error dialog but not sending a crash report.")
                showError(
                    exc.localizedMessage ?: exc.toString(),
                    exc.toCrashReportData(this, reportException = false),
                )
            }

            // must precede `is BackendException`: BackendDbCorruptException is a subclass
            is SQLiteDatabaseCorruptException, is BackendDbCorruptException -> {
                Timber.e(exc, errorMessage)
                DatabaseCorruption.onCorruptionDetected()
                if (callerTrace != null) Timber.e(callerTrace)
                if (this is AnkiActivity) {
                    // the recovery steps run in the Deck Picker: opened from other screens
                    showDatabaseErrorDialogInDeckPicker(
                        errorDialogType = DatabaseErrorDialogType.DIALOG_LOAD_FAILED,
                        exceptionData = DatabaseErrorDialog.CustomExceptionData.fromException(exc),
                    )
                } else {
                    showError(exc.localizedMessage ?: exc.toString(), exc.toCrashReportData(this))
                }
            }

            is BackendException -> {
                Timber.e(exc, errorMessage)
                if (callerTrace != null) Timber.e(callerTrace)
                showError(exc.localizedMessage ?: exc.toString(), exc.toCrashReportData(this))
            }

            else -> {
                Timber.e(exc, errorMessage)
                if (callerTrace != null) Timber.e(callerTrace)
                showError(exc)
            }
        }
    }
    return null
}

/**
 * Launch a job that catches any uncaught errors and reports them to the user.
 * Errors from the backend contain localized text that is often suitable to show to the user as-is.
 * Other errors should ideally be handled in the block.
 */
fun FragmentActivity.launchCatchingTask(
    errorMessage: String? = null,
    skipCrashReport: ((Exception) -> Boolean)? = null,
    block: suspend CoroutineScope.() -> Unit,
): Job =
    lifecycle.coroutineScope.launch {
        runCatching(errorMessage, skipCrashReport = skipCrashReport) { block() }
    }

/**
 * Launch a job that catches any uncaught errors and reports them to the user.
 * Errors from the backend contain localized text that is often suitable to show to the user as-is.
 * Other errors should ideally be handled in the block.
 */
fun <T> FragmentActivity.asyncCatching(
    errorMessage: String? = null,
    skipCrashReport: ((Exception) -> Boolean)? = null,
    block: suspend CoroutineScope.() -> T,
): Deferred<T?> =
    lifecycle.coroutineScope.async {
        runCatching(errorMessage, skipCrashReport = skipCrashReport) { block() }
    }

/** See [FragmentActivity.launchCatchingTask] */
fun Fragment.launchCatchingTask(
    errorMessage: String? = null,
    skipCrashReport: ((Exception) -> Boolean)? = null,
    block: suspend CoroutineScope.() -> Unit,
): Job =
    lifecycle.coroutineScope.launch {
        requireActivity().runCatching(errorMessage, skipCrashReport = skipCrashReport) { block() }
    }

/**
 * Displays an error dialog with title 'Error' and provided [message].
 * May report the error when the dialog is dismissed
 *
 * @param message Message to display to user
 * @param crashReportData Crash report data which may be reported when the dialog is dismissed.
 */
fun Context.showError(
    message: String,
    crashReportData: CrashReportData?,
) {
    crashReportData.throwIfDialogUnusable(message)

    Timber.i("Error dialog displayed")

    val helpAction = crashReportData?.helpAction?.takeIf { it.canExecute(this) }

    try {
        MaterialAlertDialogBuilder(this)
            .create {
                title(R.string.vague_error)
                message(text = message)
                positiveButton(R.string.dialog_ok)
                helpAction?.let { neutralButton(it.buttonTextRes()) }
                if (crashReportData?.reportableException == true) {
                    Timber.w("sending crash report on close")
                    setOnDismissListener { crashReportData.sendCrashReport() }
                }
            }.apply {
                // set up the help link. Link is non-null if neutralButton exists.
                setOnShowListener {
                    neutralButton?.setOnClickListener {
                        lifecycle.coroutineScope.launch {
                            val shouldDismiss =
                                helpAction!!.execute(context = context)
                            if (shouldDismiss) {
                                dismiss()
                            }
                        }
                    }
                }
                setupEnterKeyHandler()
                show()
            }
    } catch (ex: BadTokenException) {
        // issue 12718: activity provided by `context` was not running
        Timber.w(ex, "unable to display error dialog")
        crashReportData?.sendCrashReport()
    }
}

/** The dialog's [Context] is wrapped (e.g. ContextThemeWrapper); walk the chain to find the activity. */
internal tailrec fun Context.findAnkiActivity(): AnkiActivity? =
    when (this) {
        is AnkiActivity -> this
        is ContextWrapper -> baseContext.findAnkiActivity()
        else -> null
    }

/**
 * `false` hides the help button when the action cannot run from [context].
 */
fun HelpAction.canExecute(context: Context): Boolean =
    when (this) {
        OpenCheckDatabase -> context.findAnkiActivity() != null
        is AnkiBackendLink, OpenDeckOptions, OpenAdvancedSettings -> true
    }

/**
 * @return Whether the dialog should be dismissed
 */
suspend fun HelpAction.execute(context: Context): Boolean {
    when (this) {
        is AnkiBackendLink -> {
            context.openUrl(this.link)
            return false
        }

        OpenDeckOptions -> {
            // if we're in the error dialog, we have no context of the deck which caused the exception
            // assume it's the current deck
            val openCurrentDeckOptions = DeckOptionsDestination.fromCurrentDeck()
            context.startActivity(openCurrentDeckOptions.toIntent(context))
            // dismiss the dialog - the user should have resolved the issue
            return true
        }

        OpenAdvancedSettings -> {
            Timber.i("Opening 'Advanced settings'")
            context.startActivity(PreferencesActivity.getIntent(context, AdvancedSettingsFragment::class))
            // dismiss the dialog - the user should have resolved the issue
            return true
        }

        OpenCheckDatabase -> {
            Timber.i("Opening 'Check Database'")
            context.findAnkiActivity()?.showDatabaseErrorDialogInDeckPicker(
                errorDialogType = DatabaseErrorDialogType.DIALOG_CONFIRM_DATABASE_CHECK,
            )
            return true
        }
    }
}

/**
 * Text for the neutral button which triggers [HelpAction.execute].
 *
 * @return [R.string.settings] for actions which open settings, [R.string.check_db] for
 * database checks, [R.string.help] otherwise.
 */
@StringRes
fun HelpAction.buttonTextRes(): Int =
    when (this) {
        is AnkiBackendLink, OpenDeckOptions -> R.string.help
        OpenAdvancedSettings -> R.string.settings
        OpenCheckDatabase -> R.string.check_db
    }

/** In most cases, you'll want [AnkiActivity.withProgress]
 * instead. This lower-level routine can be used to integrate your own
 * progress UI.
 */
suspend fun <T> Backend.withProgress(
    progressContext: ProgressContext = ProgressContext(),
    extractProgress: ProgressContext.() -> Unit,
    updateUi: ProgressContext.() -> Unit,
    block: suspend CoroutineScope.() -> T,
): T =
    coroutineScope {
        val monitor =
            launch {
                progressContext.monitorProgress(this@withProgress, extractProgress, updateUi)
            }
        try {
            block()
        } finally {
            monitor.cancel()
        }
    }

/**
 * Run the provided operation, showing a progress window until it completes.
 * Progress info is polled from the backend.
 *
 * Starts the progress dialog after 600ms so that quick operations don't just show
 * flashes of a dialog.
 */
suspend fun <T> FragmentActivity.withProgress(
    progressContext: ProgressContext = ProgressContext(),
    extractProgress: ProgressContext.() -> Unit,
    onCancel: ((Backend) -> Unit)? = { it.setWantsAbort() },
    @StringRes manualCancelButton: Int? = null,
    op: suspend () -> T,
): T {
    val backend = CollectionManager.getBackend()
    return withProgressDialog(
        context = this@withProgress,
        onCancel =
            if (onCancel != null) {
                fun() {
                    onCancel(backend)
                }
            } else {
                null
            },
        manualCancelButton = manualCancelButton,
    ) { dialog ->
        backend.withProgress(
            progressContext = progressContext,
            extractProgress = extractProgress,
            updateUi = { updateDialog(dialog) },
        ) {
            op()
        }
    }
}

/**
 * Run the provided operation, showing a progress window with the provided
 * message until the operation completes.
 *
 * Starts the progress dialog after 600ms so that quick operations don't just show
 * flashes of a dialog.
 */
suspend fun <T> FragmentActivity.withProgress(
    message: String = resources.getString(R.string.dialog_processing),
    op: suspend () -> T,
): T =
    withProgressDialog(
        context = this@withProgress,
        onCancel = null,
    ) { dialog ->
        dialog.setMessage(message)
        op()
    }

/** @see withProgress(String, ...) */
suspend fun <T> Fragment.withProgress(
    message: String = getString(R.string.dialog_processing),
    block: suspend () -> T,
): T = requireActivity().withProgress(message, block)

/** @see withProgress(String, ...) */
suspend fun <T> FragmentActivity.withProgress(
    @StringRes messageId: Int,
    block: suspend () -> T,
): T = withProgress(resources.getString(messageId), block)

/** @see withProgress(String, ...) */
suspend fun <T> Fragment.withProgress(
    @StringRes messageId: Int,
    block: suspend () -> T,
): T = requireActivity().withProgress(messageId, block)

suspend fun <T> withProgressDialog(
    context: FragmentActivity,
    onCancel: (() -> Unit)?,
    delayMillis: Long = 600,
    @StringRes manualCancelButton: Int? = null,
    op: suspend (ProgressDialogControl) -> T,
): T =
    coroutineScope {
        val dialog =
            ProgressDialogFragment().apply {
                setOnCancel(onCancel)
                manualCancelButton?.let { setCancelButton(it) }
            }
        val control =
            object : ProgressDialogControl {
                override fun setMessage(message: CharSequence) {
                    dialog.message = message.toString()
                }
            }
        // disable taps immediately
        context.window.blockTouches()
        // reveal the dialog after 600ms
        var dialogIsOurs = false
        val dialogJob =
            launch {
                delay(delayMillis.milliseconds)
                if (!AnkiDroidApp.instance.progressDialogShown) {
                    Timber.i(
                        """Displaying progress dialog: ${delayMillis}ms elapsed; 
                |cancellable: ${onCancel != null}; 
                |manualCancel: ${manualCancelButton != null}
                |
                        """.trimMargin(),
                    )
                    dialog.show(context.supportFragmentManager, "progress_dialog")
                    AnkiDroidApp.instance.progressDialogShown = true
                    dialogIsOurs = true
                } else {
                    Timber.w(
                        """A progress dialog is already displayed, not displaying progress dialog: 
                |cancellable: ${onCancel != null}; 
                |manualCancel: ${manualCancelButton != null}
                |
                        """.trimMargin(),
                    )
                }
            }
        try {
            op(control)
        } finally {
            withContext(NonCancellable) {
                dialogJob.cancelAndJoin()
                if (dialog.isAdded || dialog.isVisible) {
                    try {
                        dialog.dismissAllowingStateLoss()
                    } catch (e: Exception) {
                        Timber.w(e, "failed to dismiss progress dialog")
                    }
                }
                context.window.unblockTouches()
                if (dialogIsOurs) {
                    AnkiDroidApp.instance.progressDialogShown = false
                }
            }
        }
    }

/**
 * Poll the backend for progress info every 100ms until cancelled by caller.
 * Calls extractProgress() to gather progress info and write it into
 * [ProgressContext]. Calls updateUi() to update the UI with the extracted
 * progress.
 */
private suspend fun ProgressContext.monitorProgress(
    backend: Backend,
    extractProgress: ProgressContext.() -> Unit,
    updateUi: ProgressContext.() -> Unit,
    ioDispatcher: CoroutineDispatcher = com.ichi2.anki.ioDispatcher,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    val state = this
    while (true) {
        state.progress =
            withContext(ioDispatcher) {
                backend.latestProgress()
            }
        state.extractProgress()
        // on main thread, so op can update UI
        withContext(mainDispatcher) {
            state.updateUi()
        }
        delay(100.milliseconds)
    }
}

/**
 * Holds the current backend progress, and text/amount properties
 * that can be written to in order to update the UI.
 */
data class ProgressContext(
    var progress: Progress = Progress.getDefaultInstance(),
    var text: String? = null,
    /** If set, shows a progress bar with `current` of `max` complete. */
    var amount: Amount? = null,
    val formatAmount: (Amount) -> String = { (current, max) -> "$current/$max" },
    /** Separator between [text] and [amount] */
    val separator: String = " ",
) {
    fun updateDialog(dialog: ProgressDialogControl) {
        val message =
            listOfNotNull(
                text,
                amount?.let { formatAmount(it) },
            ).joinToString(separator)
        dialog.setMessage(message)
    }

    companion object {
        /**
         * A [com.ichi2.anki.ProgressContext] which formats progress as bytes:
         *
         * `28 MB/141 MB`
         */
        fun ofBytes(context: Context): ProgressContext {
            val appContext = context.applicationContext
            return ProgressContext(
                formatAmount = { (current, max) ->
                    // replace spaces with NBSP so newlines are handled better
                    val curStr =
                        Formatter
                            .formatShortFileSize(appContext, current)
                            .replace(' ', '\u00A0')
                            .replace('\u202F', '\u00A0')
                    val maxStr =
                        Formatter
                            .formatShortFileSize(appContext, max)
                            .replace(' ', '\u00A0')
                            .replace('\u202F', '\u00A0')
                    appContext.getString(R.string.progress_amount_bytes, curStr, maxStr)
                },
            )
        }
    }

    /**
     * Represents a progress value and a maximum limit.
     *
     * @see ProgressContext
     */
    // values are 'Long' as this can represent bytes.
    data class Amount(
        val current: Long,
        val max: Long,
    )
}

/**
 * If a one-way sync is not already required, confirm the user wishes to proceed.
 * If the user agrees, the schema is bumped and the routine will return true.
 * On false, calling routine should abort.
 */
suspend fun AnkiActivity.userAcceptsSchemaChange(col: Collection): Boolean {
    if (col.schemaChanged()) {
        return true
    }
    return suspendCancellableCoroutine { coroutine ->
        MaterialAlertDialogBuilder(this).show {
            message(text = col.tr.deckConfigWillRequireFullSync()) // generic message
            positiveButton(R.string.dialog_ok) {
                col.modSchemaNoCheck()
                coroutine.resume(true)
            }
            negativeButton(R.string.dialog_cancel) { coroutine.resume(false) }
            setOnCancelListener { coroutine.resume(false) }
        }
    }
}

/**
 * Returns whether we are allowed to change the schema.
 *
 * If changing the schema would require the next sync to be a full sync, and it's not already required, ask
 * the user whether or not they still allow the schema change.
 */
suspend fun AnkiActivity.userAcceptsSchemaChange(): Boolean {
    if (withCol { schemaChanged() }) {
        return true
    }
    val hasAcceptedSchemaChange =
        suspendCancellableCoroutine { coroutine ->
            MaterialAlertDialogBuilder(this).show {
                message(text = TR.deckConfigWillRequireFullSync().replace("\\s+".toRegex(), " "))
                positiveButton(R.string.dialog_ok) { coroutine.resume(true) }
                negativeButton(R.string.dialog_cancel) { coroutine.resume(false) }
                setOnCancelListener { coroutine.resume(false) }
            }
        }
    if (hasAcceptedSchemaChange) {
        withCol { modSchemaNoCheck() }
    }
    return hasAcceptedSchemaChange
}

/**
 * Ensures that current continuation is not [cancelled][CancellableContinuation.isCancelled].
 *
 * @throws [CancellationException] if canceled. This does not contain the original cancellation cause
 */
fun <T> CancellableContinuation<T>.ensureActive() {
    // we can't use .isActive here, or the exception would take precedence over a resumed exception
    if (isCancelled) throw CancellationException()
}

/**
 * Displays an error dialog with title 'Error' and [throwable] data.
 * May report the error when the dialog is dismissed
 *
 * @param throwable The exception to display to the user
 * @param reportException If `true`, report the exception when the dialog is dismissed
 */
private fun Activity.showError(
    throwable: Throwable,
    reportException: Boolean = true,
) = showError(throwable.toString(), throwable.toCrashReportData(context = this, reportException))

/**
 * Launches a coroutine which is guaranteed to terminate within the [timeout] duration, which means
 * it is safe to call on the global coroutine scope. We handle the global scope carefully here to ensure
 * that the coroutine eventually terminates and does not cause a memory leak.
 */
fun runGloballyWithTimeout(
    timeout: Duration,
    block: suspend () -> Unit,
) {
    AnkiDroidApp.applicationScope.launch {
        try {
            withTimeout(timeout) {
                block()
            }
        } catch (e: TimeoutCancellationException) {
            Timber.w(e, "runGloballyWithTimeout timed out after $timeout")
        }
    }
}

data class CrashReportData(
    val exception: Throwable,
    val origin: String,
    val reportableException: Boolean,
) {
    /**
     * Optional link to a help page regarding the error
     *
     * For example: https://docs.ankiweb.net/templates/errors.html#no-cloze-filter-on-cloze-notetype
     * Or opening the deck options
     */
    val helpAction: HelpAction?
        get() = HelpAction.from(exception)

    fun shouldReportException(): Boolean {
        if (!reportableException) return false
        if (exception is BackendNotFoundException) return false
        if (exception.isInvalidFsrsParametersException()) return false
        if (exception.isDeckNotFoundInLimitsMapException()) return false
        return true
    }

    fun sendCrashReport() {
        if (!shouldReportException()) {
            Timber.i("skipped crash report due to further validation")
            return
        }
        CrashReportService.sendExceptionReport(exception, origin)
    }

    /**
     * Optional action to provide more information about an error
     *
     * Examples:
     * - Open https://docs.ankiweb.net/templates/errors.html#no-cloze-filter-on-cloze-notetype
     * - Open the deck options
     */
    sealed class HelpAction {
        data class AnkiBackendLink(
            val link: Uri,
        ) : HelpAction()

        /** Open the deck options for the current deck */
        data object OpenDeckOptions : HelpAction()

        /**
         * Opens settings at the Advanced screen, where changing the 'Hirameki directory'
         * resolves a [CollectionLockedException].
         */
        data object OpenAdvancedSettings : HelpAction()

        /** Opens 'Check Database' */
        data object OpenCheckDatabase : HelpAction()

        companion object {
            fun from(e: Throwable): HelpAction? {
                if (e is CollectionLockedException) return OpenAdvancedSettings

                val link =
                    try {
                        (e as? BackendException)
                            ?.getDesktopHelpPageLink(CollectionManager.getBackend())
                            ?.toUri()
                    } catch (e: Exception) {
                        Timber.w(e)
                        null
                    }

                if (link != null) return AnkiBackendLink(link)
                if (e.isInvalidFsrsParametersException()) return OpenDeckOptions
                if (e.isDeckNotFoundInLimitsMapException()) return OpenCheckDatabase
                if (e is BackendNotFoundException) return OpenCheckDatabase

                return null
            }
        }
    }

    companion object {
        @UseContextParameter("context")
        fun Throwable.toCrashReportData(
            context: Context,
            reportException: Boolean = true,
        ) = CrashReportData(
            exception = this,
            // Appears as 'ManageNotetypes'
            origin = context::class.java.simpleName,
            reportableException = reportException,
        )

        /**
         * If [throwOnShowError] is set, throws the exception from the crash report data
         *
         * So unit tests can fail if an unexpected exception is thrown
         *
         * Note: this occurs regardless of the status of [reportableException]
         *
         * @param message The message of the thrown [IllegalStateException]
         * @throws IllegalStateException with [exception] as an innerException if the receiver
         *  is non-null
         */
        fun CrashReportData?.throwIfDialogUnusable(message: String) {
            if (!throwOnShowError) return
            val message = "throwOnShowError: $message"
            if (this == null) throw IllegalStateException(message)
            throw IllegalStateException(message, exception)
        }

        private fun Throwable.isInvalidFsrsParametersException(): Boolean =
            // `TR` may fail in an error-reporting context
            try {
                when (message) {
                    // https://github.com/ankitects/anki/blob/f3b4284afbb38b894164cd4de3e7b690f2bc62a5/rslib/src/scheduler/fsrs/error.rs#L18
                    "invalid params provided" -> true
                    TR.deckConfigInvalidParameters() -> true
                    else -> false
                }
            } catch (_: Throwable) {
                false
            }

        @VisibleForTesting
        fun Throwable.isDeckNotFoundInLimitsMapException(): Boolean =
            this is BackendInvalidInputException && message == "deck not found in limits map"
    }
}
