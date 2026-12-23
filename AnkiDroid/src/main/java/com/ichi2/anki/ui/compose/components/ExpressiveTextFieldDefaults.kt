// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.ui.compose.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape

private const val DISABLED_CONTAINER_ALPHA = 0.38f

/**
 * Styling for the filled
 * [M3 Expressive text field](https://m3.material.io/components/text-fields/overview).
 */
object ExpressiveTextFieldDefaults {
    val shape: Shape
        @Composable get() = TextFieldDefaults.roundedShape

    /** For fields placed directly on a `surface` background. */
    @Composable
    fun colors(): TextFieldColors = TextFieldDefaults.tonalColors()

    /** For fields inside dialogs and cards, where the fill of [colors] would blend into the background. */
    @Composable
    fun colorsOnContainer(): TextFieldColors {
        val containerColor = MaterialTheme.colorScheme.surface
        return colors().copy(
            focusedContainerColor = containerColor,
            unfocusedContainerColor = containerColor,
            disabledContainerColor = containerColor.copy(alpha = DISABLED_CONTAINER_ALPHA),
        )
    }
}
