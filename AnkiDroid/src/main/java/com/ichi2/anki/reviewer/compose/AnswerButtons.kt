// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.reviewer.compose

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialTheme.motionScheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import anki.scheduler.CardAnswer
import com.ichi2.anki.R
import com.ichi2.anki.ui.compose.theme.LocalAnkiColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

private const val RATING_POP_START_SCALE = 0.85f
private const val RATING_POP_STAGGER_MS = 18L
private const val SHOW_ANSWER_REST_MIN_SCALE = 0.94f
private const val SHOW_ANSWER_LABEL_DELAY_MS = 25L

/**
 * Hosts the docked 'Show answer' pill and rating buttons, cross-transitioning with a shared
 * backing pill behind staggered spring-popping rating buttons (no custom Canvas drawing).
 *
 * The active layer always sits on top (`zIndex = 1f`) so taps and semantics target the current
 * state immediately while the outgoing layer fades behind it with clicks disabled.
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
    val spatialSpec = motionScheme.fastSpatialSpec<Float>()
    val enterEffectsSpec = motionScheme.defaultEffectsSpec<Float>()
    val exitEffectsSpec = motionScheme.fastEffectsSpec<Float>()

    val showScale = remember { Animatable(if (isAnswerShown) SHOW_ANSWER_REST_MIN_SCALE else 1f, visibilityThreshold = 0.001f) }
    val showAlpha = remember { Animatable(if (isAnswerShown) 0f else 1f, visibilityThreshold = 0.001f) }
    val showLabelAlpha = remember { Animatable(if (isAnswerShown) 0f else 1f, visibilityThreshold = 0.001f) }
    val ratingScales =
        remember {
            List(ratings.size) { Animatable(if (isAnswerShown) 1f else RATING_POP_START_SCALE, visibilityThreshold = 0.001f) }
        }
    val ratingAlphas =
        remember {
            List(ratings.size) { Animatable(if (isAnswerShown) 1f else 0f, visibilityThreshold = 0.001f) }
        }
    var previousIsAnswerShown by remember { mutableStateOf(isAnswerShown) }
    var cachedNextTimes by remember { mutableStateOf(nextTimes) }
    SideEffect {
        if (isAnswerShown) {
            cachedNextTimes = nextTimes
        }
    }

    LaunchedEffect(isAnswerShown) {
        if (previousIsAnswerShown == isAnswerShown) return@LaunchedEffect
        previousIsAnswerShown = isAnswerShown
        if (isAnswerShown) {
            launch { showLabelAlpha.animateTo(0f, exitEffectsSpec) }
            launch { showScale.animateTo(SHOW_ANSWER_REST_MIN_SCALE, spatialSpec) }
            launch { showAlpha.animateTo(0f, enterEffectsSpec) }
            ratings.indices.forEach { index ->
                launch {
                    delay(index * RATING_POP_STAGGER_MS)
                    launch { ratingScales[index].animateTo(1f, spatialSpec) }
                    launch { ratingAlphas[index].animateTo(1f, enterEffectsSpec) }
                }
            }
        } else {
            ratings.indices.forEach { index ->
                launch { ratingScales[index].animateTo(RATING_POP_START_SCALE, spatialSpec) }
                launch { ratingAlphas[index].animateTo(0f, exitEffectsSpec) }
            }
            launch { showScale.animateTo(1f, spatialSpec) }
            launch { showAlpha.animateTo(1f, enterEffectsSpec) }
            launch {
                delay(SHOW_ANSWER_LABEL_DELAY_MS)
                showLabelAlpha.animateTo(1f, enterEffectsSpec)
            }
        }
    }

    val showAnswerMounted by remember(isAnswerShown) { derivedStateOf { !isAnswerShown || showAlpha.value > 0.001f } }
    val ratingsMounted by
        remember(isAnswerShown) {
            derivedStateOf { isAnswerShown || ratingAlphas.any { it.value > 0.001f } }
        }

    Box(
        modifier = modifier.fillMaxWidth().height(controlsHeight),
        contentAlignment = Alignment.Center,
    ) {
        if (showAnswerMounted) {
            DockedShowAnswerButton(
                isGrid = isGrid,
                minHeight = controlsHeight,
                onShowAnswer = if (!isAnswerShown) onShowAnswer else ({}),
                labelModifier = Modifier.graphicsLayer { alpha = showLabelAlpha.value },
                modifier =
                    Modifier
                        .zIndex(if (!isAnswerShown) 1f else 0f)
                        .graphicsLayer {
                            val s = showScale.value
                            scaleX = s
                            scaleY = s
                            alpha = showAlpha.value
                        }.then(if (isAnswerShown) Modifier.clearAndSetSemantics {} else Modifier),
            )
        }
        if (ratingsMounted) {
            DockedRatingButtons(
                nextTimes = if (isAnswerShown) nextTimes else cachedNextTimes,
                showLabels = showLabels,
                colorize = colorize,
                isGrid = isGrid,
                minHeight = buttonHeight,
                onRateCard = if (isAnswerShown) onRateCard else ({}),
                itemModifier = { index ->
                    Modifier.graphicsLayer {
                        val s = ratingScales[index].value
                        scaleX = s
                        scaleY = s
                        alpha = ratingAlphas[index].value
                    }
                },
                modifier =
                    Modifier
                        .zIndex(if (isAnswerShown) 1f else 0f)
                        .then(if (!isAnswerShown) Modifier.clearAndSetSemantics {} else Modifier),
            )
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
    labelModifier: Modifier = Modifier,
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
        DockedShowAnswerLabel(isGrid = isGrid, modifier = labelModifier)
    }
}

@Composable
private fun DockedShowAnswerLabel(
    isGrid: Boolean,
    modifier: Modifier = Modifier,
) {
    val textStyle =
        if (isGrid) {
            MaterialTheme.typography.titleLargeEmphasized
        } else {
            MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
        }
    Text(
        modifier = modifier,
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
    itemModifier: (Int) -> Modifier = { Modifier },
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
                            modifier = Modifier.weight(1f).then(itemModifier(index)),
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
                            modifier = Modifier.weight(1f).animateWidth(interactionSource).then(itemModifier(index)),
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
