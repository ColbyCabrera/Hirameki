// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.ui.compose

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import com.ichi2.anki.AnkiActivity
import com.ichi2.anki.CollectionManager.withCol
import com.ichi2.anki.StudyOptionsComposeActivity
import com.ichi2.anki.common.time.TimeManager
import com.ichi2.anki.dialogs.customstudy.CustomStudyDialog
import com.ichi2.anki.dialogs.customstudy.CustomStudyDialog.CustomStudyAction
import com.ichi2.anki.launchCatchingTask
import com.ichi2.anki.libanki.DeckId
import com.ichi2.anki.pages.DeckOptions
import com.ichi2.anki.utils.ext.setFragmentResultListener
import com.ichi2.anki.utils.ext.showDialogFragment
import kotlinx.coroutines.Job

class CongratsActivity : AnkiActivity() {
    private var timeUntilNextDay by mutableLongStateOf(0L)
    private var currentDeckId: DeckId? = null
    private var pendingDeckActionJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        if (showedActivityFailedScreen(savedInstanceState)) {
            return
        }
        super.onCreate(savedInstanceState)

        setFragmentResultListener(CustomStudyAction.REQUEST_KEY) { _, bundle ->
            when (CustomStudyAction.fromBundle(bundle)) {
                CustomStudyAction.CUSTOM_STUDY_SESSION, CustomStudyAction.EXTEND_STUDY_LIMITS -> {
                    openStudyOptionsAndFinish()
                }
            }
        }

        setContent {
            CongratsScreen(
                onNavigateUp = { finish() },
                onDeckOptions = {
                    withCurrentDeckId { deckId ->
                        startActivity(DeckOptions.getIntent(this, deckId))
                    }
                },
                onCustomStudy = {
                    withCurrentDeckId { deckId ->
                        showDialogFragment(CustomStudyDialog.createInstance(deckId))
                    }
                },
                timeUntilNextDay = timeUntilNextDay,
            )
        }

        launchCatchingTask {
            val (remaining, deckId) =
                withCol {
                    val remaining =
                        (sched.dayCutoff * 1000 - TimeManager.time.intTimeMS()).coerceAtLeast(0L)
                    remaining to decks.current().id
                }
            timeUntilNextDay = remaining
            currentDeckId = deckId
        }
    }

    private fun withCurrentDeckId(action: (DeckId) -> Unit) {
        currentDeckId?.let {
            action(it)
            return
        }
        if (pendingDeckActionJob?.isActive == true) return
        pendingDeckActionJob =
            launchCatchingTask {
                val deckId = withCol { decks.current().id }
                currentDeckId = deckId
                action(deckId)
            }
    }

    private fun openStudyOptionsAndFinish() {
        launchCatchingTask {
            val deckId = withCol { decks.selected() }
            val intent =
                Intent(this@CongratsActivity, StudyOptionsComposeActivity::class.java).apply {
                    putExtra(StudyOptionsComposeActivity.DECK_ID, deckId)
                }
            startActivity(intent)
            finish()
        }
    }
}
