// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer

import androidx.compose.runtime.Immutable
import com.ichi2.anki.settings.Prefs
import com.ichi2.anki.settings.enums.AnswerButtonsLayout
import com.ichi2.anki.settings.enums.MoreOptionsPosition

/**
 * The user's settings for how the study screen's answer bar looks.
 *
 * Read from [Prefs] by [ReviewerViewModel] (and refreshed on activity recreation after Settings)
 * so that the UI only reads [ReviewerState].
 */
@Immutable
data class AnswerButtonsAppearance(
    val layout: AnswerButtonsLayout = AnswerButtonsLayout.FLOATING,
    val moreOptionsPosition: MoreOptionsPosition = MoreOptionsPosition.START,
    val showBadges: Boolean = true,
    val colorize: Boolean = false,
) {
    val isDocked: Boolean get() = layout != AnswerButtonsLayout.FLOATING

    val isDockedGrid: Boolean get() = layout == AnswerButtonsLayout.DOCKED_GRID

    val moreOptionsInTopAppBar: Boolean get() = moreOptionsPosition == MoreOptionsPosition.TOP_APP_BAR

    companion object {
        fun fromPrefs() =
            AnswerButtonsAppearance(
                layout = Prefs.answerButtonsLayout,
                moreOptionsPosition = Prefs.moreOptionsPosition,
                showBadges = Prefs.showAnswerButtonBadges,
                colorize = Prefs.colorizeAnswerButtons,
            )
    }
}
