// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.ui.compose.theme

import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import com.ichi2.anki.R
import com.ichi2.themes.ArabicScriptFont
import com.ichi2.themes.Themes

@ColorInt
private fun ankiColor(
    context: Context,
    @AttrRes attr: Int,
): Int {
    val typedValue = TypedValue()
    context.theme.resolveAttribute(attr, typedValue, true)
    return typedValue.data
}

val AppShapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp), // Default M3
        small = RoundedCornerShape(8.dp), // Expressive: Slightly more rounded
        medium = RoundedCornerShape(16.dp), // Expressive: More pronounced rounding for cards/buttons
        large = RoundedCornerShape(24.dp), // Expressive: Very rounded for larger elements like dialogs
        extraLarge = RoundedCornerShape(32.dp), // Expressive: For prominent elements like FABs or hero containers
    )

fun appColorScheme(
    context: Context,
    isNightMode: Boolean,
): ColorScheme = if (isNightMode) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

/**
 * Monospace UI font family for the current locale. Resolves to [Vazirmatn] when
 * [ArabicScriptFont.appliesToUi] is active, because [RobotoMono] has no Arabic-script glyphs
 * (neither letters nor localized Arabic-Indic / Persian digits).
 */
val LocalMonospaceFontFamily = staticCompositionLocalOf { RobotoMono }

@Composable
fun AnkiDroidTheme(
    harmonizeRatings: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val currentAnkiTheme = Themes.currentTheme
    val isNightMode = currentAnkiTheme.isNightMode
    val colorScheme = appColorScheme(context, isNightMode)

    // In preview mode there is no AnkiDroidApp instance for Prefs to read, so keep the default typography.
    val isPreview = LocalInspectionMode.current
    val configuration = LocalConfiguration.current

    val useArabicScriptFont = !isPreview && ArabicScriptFont.appliesToUi(configuration)
    val typography =
        if (useArabicScriptFont) {
            ArabicScriptTypography
        } else {
            AppTypography
        }
    val monospaceFontFamily =
        if (useArabicScriptFont) {
            Vazirmatn
        } else {
            RobotoMono
        }

    val ratingColors =
        remember(colorScheme.primary, isNightMode, harmonizeRatings) {
            RatingColorFactory.createRatingColorScheme(
                primaryColor = colorScheme.primary,
                isDark = isNightMode,
                harmonize = harmonizeRatings,
            )
        }

    val ankiColors =
        remember(ratingColors, colorScheme, context) {
            AnkiColors(
                ratings = ratingColors,
                againButton = ratingColors.again.color,
                hardButton = ratingColors.hard.color,
                goodButton = ratingColors.good.color,
                easyButton = ratingColors.easy.color,
                newCount = Color(ankiColor(context, R.attr.newCountColor)),
                learnCount = Color(ankiColor(context, R.attr.learnCountColor)),
                reviewCount = Color(ankiColor(context, R.attr.reviewCountColor)),
                topBar = Color(ankiColor(context, R.attr.topBarColor)),
            )
        }

    CompositionLocalProvider(
        LocalAnkiColors provides ankiColors,
        LocalMonospaceFontFamily provides monospaceFontFamily,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = AppShapes,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}
