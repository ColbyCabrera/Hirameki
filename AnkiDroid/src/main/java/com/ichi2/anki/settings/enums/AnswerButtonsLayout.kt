// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.settings.enums

import androidx.annotation.StringRes
import com.ichi2.anki.R

/**
 * How the study screen's answer buttons are laid out relative to the card.
 *
 * [R.array.answer_buttons_layout_values]
 */
enum class AnswerButtonsLayout(
    @StringRes
    override val entryResId: Int,
) : PrefEnum {
    /** A floating toolbar drawn over the bottom of the card. */
    FLOATING(R.string.answer_buttons_layout_floating_value),

    /** A toolbar docked to the bottom of the screen. The card ends above it. */
    DOCKED(R.string.answer_buttons_layout_docked_value),

    /** A docked bar with large buttons in a 2×2 grid when vertical space allows. */
    DOCKED_GRID(R.string.answer_buttons_layout_docked_grid_value),
}
