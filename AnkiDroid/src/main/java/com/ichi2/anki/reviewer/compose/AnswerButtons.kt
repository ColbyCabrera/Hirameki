// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer.compose

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialTheme.motionScheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import anki.scheduler.CardAnswer
import com.ichi2.anki.R
import com.ichi2.anki.ui.compose.theme.LocalAnkiColors

/*
 * The controls inside the answer bar: 'Show answer', the rating buttons, 'More options' and the
 * type-in field. Floating and docked bars each pick their own presentation while sharing colors,
 * haptics, and input handling.
 */

private object AnswerButtonsConstants {
    val TextFieldBorderWidth = 2.dp
    val SubmitIconEndPadding = 4.dp
    val ToolbarIconHeight = 48.dp
    val MainButtonHeight = ButtonDefaults.MediumContainerHeight // 56.dp
    val GridButtonHeight = 64.dp
    val ConnectedButtonSpacing = 2.dp
    val StandardButtonSpacing = 8.dp
    val GridShowAnswerHeight = ButtonDefaults.ExtraLargeContainerHeight // 136.dp = 64 + 8 + 64
    val WidenedShowAnswerExtraPadding = 24.dp
    val PressedAnimationExtraPadding = 4.dp
    val OverlappingBadgeButtonBottomPadding = 6.dp
    val InsideBadgeBottomPadding = 2.dp
    val InsideBadgeTextTopPadding = 14.dp
    val WidenedRatingButtonHorizontalPadding = 28.dp
    val DockedRowVerticalPadding = 6.dp
    val DockedGridVerticalPadding = 8.dp
    val DockedRowButtonPadding = PaddingValues(horizontal = 6.dp, vertical = DockedRowVerticalPadding)
    val DockedGridButtonPadding = PaddingValues(horizontal = 12.dp, vertical = DockedGridVerticalPadding)
    val MinAutoSizeFontSize = 9.sp
}

private val ratings =
    listOf(
        R.string.ease_button_again to CardAnswer.Rating.AGAIN,
        R.string.ease_button_hard to CardAnswer.Rating.HARD,
        R.string.ease_button_good to CardAnswer.Rating.GOOD,
        R.string.ease_button_easy to CardAnswer.Rating.EASY,
    )

private fun ratingContentDescription(
    label: String,
    nextTime: String,
): String = if (nextTime.isNotEmpty()) "$label, $nextTime" else label

@Composable
internal fun MoreOptionsButton(
    onClick: () -> Unit,
    tonalContainer: Boolean = false,
) {
    if (tonalContainer) {
        FilledIconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.more_options),
            )
        }
    } else {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.height(AnswerButtonsConstants.ToolbarIconHeight),
        ) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.more_options),
            )
        }
    }
}

@Composable
internal fun TypeInAnswerField(
    typedAnswer: String,
    isNumber: Boolean,
    onTypedAnswerChanged: (String) -> Unit,
    isAnswerShown: Boolean,
    onShowAnswer: () -> Unit,
    modifier: Modifier = Modifier,
    showSubmitButton: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val submitAnswer = {
        focusManager.clearFocus()
        keyboardController?.hide()
        if (!isAnswerShown) {
            onShowAnswer()
        }
    }

    LaunchedEffect(isAnswerShown) {
        if (isAnswerShown) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    TextField(
        value = typedAnswer,
        onValueChange = onTypedAnswerChanged,
        label = { Text(stringResource(R.string.type_in_the_answer)) },
        trailingIcon =
            if (showSubmitButton && !isAnswerShown) {
                {
                    FilledIconButton(
                        onClick = submitAnswer,
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.padding(end = AnswerButtonsConstants.SubmitIconEndPadding),
                        colors =
                            IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                    ) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = stringResource(R.string.show_answer),
                        )
                    }
                }
            } else {
                null
            },
        modifier =
            modifier.border(
                AnswerButtonsConstants.TextFieldBorderWidth,
                if (isFocused) MaterialTheme.colorScheme.tertiary else Color.Transparent,
                MaterialTheme.shapes.large,
            ),
        shape = MaterialTheme.shapes.large,
        interactionSource = interactionSource,
        readOnly = isAnswerShown,
        singleLine = true,
        colors =
            TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = if (isNumber) KeyboardType.Decimal else KeyboardType.Unspecified,
                imeAction = ImeAction.Done,
            ),
        keyboardActions = KeyboardActions(onDone = { submitAnswer() }),
    )
}

@Composable
internal fun FloatingShowAnswerButton(
    widened: Boolean,
    onShowAnswer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val baseHorizontalPadding =
        ButtonDefaults.MediumContentPadding.calculateLeftPadding(LocalLayoutDirection.current) +
            if (widened) AnswerButtonsConstants.WidenedShowAnswerExtraPadding else 0.dp
    val horizontalPadding by animateDpAsState(
        if (isPressed) baseHorizontalPadding + AnswerButtonsConstants.PressedAnimationExtraPadding else baseHorizontalPadding,
        motionScheme.fastSpatialSpec(),
        label = "ShowAnswerButtonPadding",
    )

    Button(
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onShowAnswer()
        },
        modifier = modifier.height(AnswerButtonsConstants.MainButtonHeight),
        interactionSource = interactionSource,
        contentPadding = PaddingValues(horizontal = horizontalPadding),
        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary),
    ) {
        Text(
            text = stringResource(R.string.show_answer),
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * Hosts the docked 'Show answer' pill and rating buttons, morphing between them with a spring
 * split/merge animation so the single pill physically splits into four pills (1×4 or 2×2) and
 * fuses back without alpha dimming or overlapping labels.
 *
 * The real interactive button(s) stay mounted underneath during the transition so taps and
 * semantics work immediately on frame 1.
 */
@Composable
internal fun DockedAnswerControls(
    isAnswerShown: Boolean,
    nextTimes: List<String>,
    showLabels: Boolean,
    colorize: Boolean,
    isGrid: Boolean,
    onShowAnswer: () -> Unit,
    onRateCard: (CardAnswer.Rating) -> Unit,
    modifier: Modifier = Modifier,
) {
    val buttonHeight = dockedRatingButtonMinHeight(isGrid = isGrid, showLabels = showLabels)
    val controlsHeight = if (isGrid) buttonHeight * 2 + AnswerButtonsConstants.StandardButtonSpacing else buttonHeight
    val target = if (isAnswerShown) 1f else 0f
    val spatialProgressState =
        animateFloatAsState(
            targetValue = target,
            animationSpec = motionScheme.fastSpatialSpec(),
            visibilityThreshold = 0.001f,
            label = "DockedControlsSplitSpatial",
        )
    val effectsProgressState =
        animateFloatAsState(
            targetValue = target,
            animationSpec = motionScheme.defaultEffectsSpec(),
            visibilityThreshold = 0.001f,
            label = "DockedControlsSplitEffects",
        )
    val isTransitioning by
        remember(target) {
            derivedStateOf { spatialProgressState.value != target || effectsProgressState.value != target }
        }
    var cachedNextTimes by remember { mutableStateOf(nextTimes) }
    SideEffect {
        if (isAnswerShown) {
            cachedNextTimes = nextTimes
        }
    }
    val overlayNextTimes = if (isAnswerShown) nextTimes else cachedNextTimes

    Box(
        modifier = modifier.fillMaxWidth().height(controlsHeight),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (isTransitioning) 0f else 1f },
        ) {
            if (!isAnswerShown) {
                DockedShowAnswerButton(
                    isGrid = isGrid,
                    minHeight = controlsHeight,
                    onShowAnswer = onShowAnswer,
                )
            } else {
                DockedRatingButtons(
                    nextTimes = nextTimes,
                    showLabels = showLabels,
                    colorize = colorize,
                    isGrid = isGrid,
                    minHeight = buttonHeight,
                    onRateCard = onRateCard,
                )
            }
        }
        if (isTransitioning) {
            DockedSplitMorphOverlay(
                spatialProgressState = spatialProgressState,
                effectsProgressState = effectsProgressState,
                isAnswerShown = isAnswerShown,
                nextTimes = overlayNextTimes,
                showLabels = showLabels,
                colorize = colorize,
                isGrid = isGrid,
                modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun DockedSplitMorphOverlay(
    spatialProgressState: State<Float>,
    effectsProgressState: State<Float>,
    isAnswerShown: Boolean,
    nextTimes: List<String>,
    showLabels: Boolean,
    colorize: Boolean,
    isGrid: Boolean,
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val ratingColors = LocalAnkiColors.current.ratings
    val containerColors =
        remember(colorize, primaryColor, ratingColors) {
            ratings.map { (_, rating) ->
                if (colorize) ratingColors.forRating(rating).colorContainer else primaryColor
            }
        }
    val contentColors =
        remember(colorize, onPrimaryColor, ratingColors) {
            ratings.map { (_, rating) ->
                if (colorize) ratingColors.forRating(rating).onColorContainer else onPrimaryColor
            }
        }
    val path = remember { Path() }
    val layoutDirection = LocalLayoutDirection.current
    val rtlSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    val maxGapPx = with(LocalDensity.current) { AnswerButtonsConstants.StandardButtonSpacing.toPx() }
    val contentPadding = if (isGrid) AnswerButtonsConstants.DockedGridButtonPadding else AnswerButtonsConstants.DockedRowButtonPadding

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val p = spatialProgressState.value
            val clampedT = p.coerceIn(0f, 1f)
            val colorT = effectsProgressState.value.coerceIn(0f, 1f)
            val gap = (maxGapPx * p).coerceAtLeast(0f)
            val seamOverlap = if (gap < 0.5f) 0.5f else 0f
            val w = size.width
            val h = size.height

            if (!isGrid) {
                val cellW = (w - gap * 3f) / 4f
                val showOuterR = minOf(w, h) / 2f
                val cellEndR = minOf((w - maxGapPx * 3f) / 4f, h) / 2f
                val innerR = (cellEndR * clampedT).coerceAtMost(cellW / 2f)
                val outerR = (showOuterR + (cellEndR - showOuterR) * clampedT).coerceAtMost(cellW - innerR)
                for (col in 0 until 4) {
                    val ratingIndex = if (layoutDirection == LayoutDirection.Rtl) 3 - col else col
                    val left = col * (cellW + gap) - if (col > 0) seamOverlap else 0f
                    val right = col * (cellW + gap) + cellW
                    val leftCorner = CornerRadius(if (col == 0) outerR else innerR)
                    val rightCorner = CornerRadius(if (col == 3) outerR else innerR)
                    path.rewind()
                    path.addRoundRect(
                        RoundRect(
                            left = left,
                            top = 0f,
                            right = right,
                            bottom = h,
                            topLeftCornerRadius = leftCorner,
                            topRightCornerRadius = rightCorner,
                            bottomRightCornerRadius = rightCorner,
                            bottomLeftCornerRadius = leftCorner,
                        ),
                    )
                    drawPath(path, color = lerp(primaryColor, containerColors[ratingIndex], colorT))
                }
            } else {
                val cellW = (w - gap) / 2f
                val cellH = (h - gap) / 2f
                val showOuterR = minOf(w, h) / 2f
                val cellEndR = minOf((w - maxGapPx) / 2f, (h - maxGapPx) / 2f) / 2f
                val innerR = (cellEndR * clampedT).coerceAtMost(cellH / 2f)
                val outerR = (showOuterR + (cellEndR - showOuterR) * clampedT).coerceAtMost(cellH - innerR)
                val outerCorner = CornerRadius(outerR)
                val innerCorner = CornerRadius(innerR)
                for (row in 0 until 2) {
                    for (col in 0 until 2) {
                        val logicalCol = if (layoutDirection == LayoutDirection.Rtl) 1 - col else col
                        val ratingIndex = row * 2 + logicalCol
                        val left = col * (cellW + gap) - if (col == 1) seamOverlap else 0f
                        val top = row * (cellH + gap) - if (row == 1) seamOverlap else 0f
                        val right = col * (cellW + gap) + cellW
                        val bottom = row * (cellH + gap) + cellH
                        path.rewind()
                        path.addRoundRect(
                            RoundRect(
                                left = left,
                                top = top,
                                right = right,
                                bottom = bottom,
                                topLeftCornerRadius = if (row == 0 && col == 0) outerCorner else innerCorner,
                                topRightCornerRadius = if (row == 0 && col == 1) outerCorner else innerCorner,
                                bottomRightCornerRadius = if (row == 1 && col == 1) outerCorner else innerCorner,
                                bottomLeftCornerRadius = if (row == 1 && col == 0) outerCorner else innerCorner,
                            ),
                        )
                        drawPath(path, color = lerp(primaryColor, containerColors[ratingIndex], colorT))
                    }
                }
            }
        }

        // Sequential fade-through keeps 'Show answer' and rating labels from ever overlapping.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val e = effectsProgressState.value
                        val a = (if (isAnswerShown) 1f - e / 0.32f else 1f - e / 0.58f).coerceIn(0f, 1f)
                        alpha = a
                        val scale = 0.92f + 0.08f * a
                        scaleX = scale
                        scaleY = scale
                    }.padding(ButtonDefaults.ContentPadding),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalContentColor provides onPrimaryColor) {
                DockedShowAnswerLabel(isGrid = isGrid)
            }
        }

        val ratingCell: @Composable (Int, Int, Int, Modifier) -> Unit = { index, row, col, cellModifier ->
            Box(
                modifier =
                    cellModifier
                        .fillMaxHeight()
                        .graphicsLayer {
                            val p = spatialProgressState.value
                            val e = effectsProgressState.value
                            val gap = (maxGapPx * p).coerceAtLeast(0f)
                            val a = (if (isAnswerShown) (e - 0.36f) / 0.48f else (e - 0.64f) / 0.36f).coerceIn(0f, 1f)
                            alpha = a
                            val scale = 0.90f + 0.10f * a
                            scaleX = scale
                            scaleY = scale
                            if (!isGrid) {
                                translationX = (maxGapPx - gap) * (1.5f - index) * 0.25f * rtlSign
                            } else {
                                translationX = (maxGapPx - gap) * (0.5f - col) * 0.5f * rtlSign
                                translationY = (maxGapPx - gap) * (0.5f - row) * 0.5f
                            }
                        }.padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalContentColor provides contentColors[index]) {
                    DockedRatingLabel(
                        labelText = stringResource(ratings[index].first),
                        nextTime = nextTimes.getOrElse(index) { "" },
                        showLabel = showLabels,
                        isGrid = isGrid,
                    )
                }
            }
        }

        if (!isGrid) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
            ) {
                repeat(4) { index ->
                    ratingCell(index, 0, index, Modifier.weight(1f))
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
            ) {
                repeat(2) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
                    ) {
                        repeat(2) { col ->
                            ratingCell(row * 2 + col, row, col, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full-width 'Show answer' button for docked layouts. Its height matches the rating controls at
 * every font scale so flipping to the answer side doesn't resize the card above it.
 */
@Composable
private fun DockedShowAnswerButton(
    isGrid: Boolean,
    minHeight: Dp,
    onShowAnswer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val shapeHeight = if (isGrid) AnswerButtonsConstants.GridShowAnswerHeight else AnswerButtonsConstants.MainButtonHeight

    Button(
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onShowAnswer()
        },
        shapes = ButtonDefaults.shapesFor(shapeHeight),
        modifier = modifier.fillMaxWidth().height(minHeight),
        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary),
    ) {
        DockedShowAnswerLabel(isGrid = isGrid)
    }
}

@Composable
private fun DockedShowAnswerLabel(isGrid: Boolean) {
    val textStyle =
        if (isGrid) {
            MaterialTheme.typography.titleLargeEmphasized
        } else {
            MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
        }
    Text(
        text = stringResource(R.string.show_answer),
        style = textStyle,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        autoSize =
            TextAutoSize.StepBased(
                minFontSize = AnswerButtonsConstants.MinAutoSizeFontSize,
                maxFontSize = textStyle.fontSize,
            ),
    )
}

/**
 * Connected pill rating buttons with difficulty badges, used inside the floating toolbar.
 */
@Composable
internal fun FloatingRatingButtons(
    nextTimes: List<String>,
    showBadges: Boolean,
    badgesInside: Boolean,
    colorize: Boolean,
    onRateCard: (CardAnswer.Rating) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val ratingColors = LocalAnkiColors.current.ratings
    val widened = showBadges && badgesInside

    ButtonGroup(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.ConnectedButtonSpacing),
        overflowIndicator = { },
    ) {
        ratings.forEachIndexed { index, (labelResId, rating) ->
            customItem(
                buttonGroupContent = {
                    val interactionSource = remember { MutableInteractionSource() }
                    val labelText = stringResource(labelResId)
                    val nextTime = nextTimes.getOrElse(index) { "" }
                    val description = ratingContentDescription(labelText, nextTime)
                    val tonalRole = ratingColors.forRating(rating)
                    val (badgeContainerColor, badgeContentColor) =
                        if (colorize) {
                            tonalRole.color to tonalRole.onColor
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    val shape =
                        when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShape
                            ratings.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShape
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes().shape
                        }
                    val bottomPadding: Dp =
                        if (showBadges && !badgesInside) AnswerButtonsConstants.OverlappingBadgeButtonBottomPadding else 0.dp

                    Box(
                        modifier = Modifier.animateWidth(interactionSource),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Button(
                            onClick = {
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                onRateCard(rating)
                            },
                            shapes = ButtonDefaults.shapes(shape = shape, pressedShape = shape),
                            modifier =
                                Modifier
                                    .height(AnswerButtonsConstants.MainButtonHeight)
                                    .fillMaxWidth()
                                    .padding(bottom = bottomPadding)
                                    .semantics { contentDescription = description },
                            contentPadding =
                                if (widened) {
                                    PaddingValues(horizontal = AnswerButtonsConstants.WidenedRatingButtonHorizontalPadding)
                                } else {
                                    ButtonDefaults.ExtraSmallContentPadding
                                },
                            interactionSource = interactionSource,
                            colors = ratingButtonColors(rating, colorize),
                        ) {
                            Text(
                                modifier =
                                    Modifier
                                        .clearAndSetSemantics {}
                                        .then(
                                            if (widened) {
                                                Modifier.fillMaxHeight().padding(top = AnswerButtonsConstants.InsideBadgeTextTopPadding)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                text = nextTime,
                                softWrap = false,
                                overflow = TextOverflow.Visible,
                            )
                        }

                        if (showBadges) {
                            Badge(
                                modifier =
                                    Modifier
                                        .clearAndSetSemantics {}
                                        .then(
                                            if (badgesInside) {
                                                Modifier.padding(bottom = AnswerButtonsConstants.InsideBadgeBottomPadding)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                containerColor = badgeContainerColor,
                                contentColor = badgeContentColor,
                            ) {
                                Text(
                                    modifier = Modifier.padding(1.dp),
                                    text = labelText,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                },
                menuContent = {},
            )
        }
    }
}

/**
 * Separate full-width rating buttons for the docked bar: either a 1×4 [ButtonGroup] row with
 * neighbor-pushing press physics or a 2×2 grid of larger expressive buttons.
 */
@Composable
private fun DockedRatingButtons(
    nextTimes: List<String>,
    showLabels: Boolean,
    colorize: Boolean,
    isGrid: Boolean,
    minHeight: Dp,
    onRateCard: (CardAnswer.Rating) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isGrid) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
        ) {
            repeat(2) { row ->
                val rowStart = row * 2
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
                ) {
                    for (index in rowStart until rowStart + 2) {
                        val (labelResId, rating) = ratings[index]
                        DockedRatingButton(
                            rating = rating,
                            labelText = stringResource(labelResId),
                            nextTime = nextTimes.getOrElse(index) { "" },
                            showLabel = showLabels,
                            colorize = colorize,
                            isGrid = true,
                            minHeight = minHeight,
                            onRateCard = onRateCard,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    } else {
        ButtonGroup(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AnswerButtonsConstants.StandardButtonSpacing),
            overflowIndicator = { },
        ) {
            ratings.forEachIndexed { index, (labelResId, rating) ->
                customItem(
                    buttonGroupContent = {
                        val interactionSource = remember { MutableInteractionSource() }
                        DockedRatingButton(
                            rating = rating,
                            labelText = stringResource(labelResId),
                            nextTime = nextTimes.getOrElse(index) { "" },
                            showLabel = showLabels,
                            colorize = colorize,
                            isGrid = false,
                            minHeight = minHeight,
                            onRateCard = onRateCard,
                            interactionSource = interactionSource,
                            modifier = Modifier.weight(1f).animateWidth(interactionSource),
                        )
                    },
                    menuContent = {},
                )
            }
        }
    }
}

@Composable
private fun dockedRatingButtonMinHeight(
    isGrid: Boolean,
    showLabels: Boolean,
): Dp {
    val baseHeight = if (isGrid) AnswerButtonsConstants.GridButtonHeight else AnswerButtonsConstants.MainButtonHeight
    val verticalPadding = if (isGrid) AnswerButtonsConstants.DockedGridVerticalPadding else AnswerButtonsConstants.DockedRowVerticalPadding
    val intervalStyle = if (isGrid) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium
    val labelStyle = if (isGrid) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.labelLarge
    val textHeight =
        with(LocalDensity.current) {
            if (showLabels) {
                intervalStyle.lineHeight.toDp() + labelStyle.lineHeight.toDp()
            } else {
                labelStyle.lineHeight.toDp()
            }
        }
    return maxOf(baseHeight, textHeight + verticalPadding * 2)
}

@Composable
private fun DockedRatingButton(
    rating: CardAnswer.Rating,
    labelText: String,
    nextTime: String,
    showLabel: Boolean,
    colorize: Boolean,
    isGrid: Boolean,
    minHeight: Dp,
    onRateCard: (CardAnswer.Rating) -> Unit,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val view = LocalView.current
    val shapeHeight = if (isGrid) AnswerButtonsConstants.GridButtonHeight else AnswerButtonsConstants.MainButtonHeight
    val contentPadding = if (isGrid) AnswerButtonsConstants.DockedGridButtonPadding else AnswerButtonsConstants.DockedRowButtonPadding
    val description = ratingContentDescription(labelText, nextTime)

    Button(
        onClick = {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onRateCard(rating)
        },
        shapes = ButtonDefaults.shapesFor(shapeHeight),
        modifier =
            modifier
                .height(minHeight)
                .fillMaxWidth()
                .semantics { contentDescription = description },
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        colors = ratingButtonColors(rating, colorize),
    ) {
        DockedRatingLabel(
            labelText = labelText,
            nextTime = nextTime,
            showLabel = showLabel,
            isGrid = isGrid,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun DockedRatingLabel(
    labelText: String,
    nextTime: String,
    showLabel: Boolean,
    isGrid: Boolean,
    modifier: Modifier = Modifier,
) {
    val intervalStyle = if (isGrid) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium
    val labelStyle =
        if (isGrid) {
            MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold)
        } else {
            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
        }
    if (showLabel) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (nextTime.isNotEmpty()) {
                Text(
                    text = nextTime,
                    style = intervalStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    autoSize =
                        TextAutoSize.StepBased(
                            minFontSize = AnswerButtonsConstants.MinAutoSizeFontSize,
                            maxFontSize = intervalStyle.fontSize,
                        ),
                )
            }
            Text(
                text = labelText,
                style = labelStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                autoSize =
                    TextAutoSize.StepBased(
                        minFontSize = AnswerButtonsConstants.MinAutoSizeFontSize,
                        maxFontSize = labelStyle.fontSize,
                    ),
            )
        }
    } else {
        Text(
            modifier = modifier,
            text = nextTime,
            style = labelStyle,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            autoSize =
                TextAutoSize.StepBased(
                    minFontSize = AnswerButtonsConstants.MinAutoSizeFontSize,
                    maxFontSize = labelStyle.fontSize,
                ),
        )
    }
}

@Composable
private fun ratingButtonColors(
    rating: CardAnswer.Rating,
    colorize: Boolean,
): ButtonColors {
    val (container, content) =
        if (colorize) {
            val role = LocalAnkiColors.current.ratings.forRating(rating)
            role.colorContainer to role.onColorContainer
        } else {
            MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
        }
    return ButtonDefaults.buttonColors(containerColor = container, contentColor = content)
}
