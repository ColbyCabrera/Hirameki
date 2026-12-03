// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.settings.enums

import androidx.annotation.StringRes
import com.ichi2.anki.R

/**
 * Where the study screen's 'More options' button is shown.
 *
 * [START] and [END] follow the layout direction, so they swap sides in right-to-left languages.
 *
 * [R.array.more_options_position_values]
 */
enum class MoreOptionsPosition(
    @StringRes
    override val entryResId: Int,
) : PrefEnum {
    /** In the answer bar, before the answer buttons. */
    START(R.string.more_options_position_start_value),

    /** In the answer bar, after the answer buttons. */
    END(R.string.more_options_position_end_value),

    /** In the top app bar. The answer buttons get the full width of the answer bar. */
    TOP_APP_BAR(R.string.more_options_position_top_app_bar_value),
}
