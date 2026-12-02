// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright (c) 2025-2026 Colby Cabrera <colbycabrera.wd@gmail.com>

package com.ichi2.anki.dialogs.compose

import android.annotation.SuppressLint
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.ichi2.anki.R
import com.ichi2.anki.libanki.withCollapsedWhitespace
import java.util.Locale

sealed interface TagsState {
    object Loading : TagsState

    data class Loaded(
        val tags: List<String>,
    ) : TagsState

    /**
     * The tag list could not be fetched.
     *
     * This is deliberately distinct from [Loaded] with an empty list: an empty list means
     * "this deck genuinely has no tags", while this means "we could not find out".
     */
    data object Error : TagsState
}

/**
 * Normalizes a tag by trimming whitespace, collapsing internal whitespace,
 * and converting to lowercase for consistent comparison.
 */
// Tag comparison, not user-facing text: a tag is an identifier, so it must normalize the same
// way regardless of the device language. Locale.ROOT rather than Locale.getDefault() because
// Turkish and Azerbaijani lowercase "I" to a dotless "\u0131", which would make "IPHONE" and
// "iphone" compare unequal and break the duplicate check.
@SuppressLint("LocaleRootUsage")
private fun normalizeTag(tag: String): String {
    // Collapse runs of internal whitespace to a single space and trim, mirroring the
    // backend's space-separated tag handling.
    return withCollapsedWhitespace(tag)
        .trim()
        .lowercase(Locale.ROOT)
}

private fun isDuplicateTag(
    tag: String,
    normalizedExistingTags: Set<String>,
    additionalTags: Set<String>,
): Boolean {
    val normalized = normalizeTag(tag)
    return normalized in normalizedExistingTags ||
        additionalTags.any { normalizeTag(it) == normalized }
}

/**
 * How many tag chips go into a single `LazyColumn` item.
 *
 * See the usage site for why the list is chunked rather than emitted as one item.
 */
private const val TAG_CHUNK_SIZE = 200

@Composable
fun TagsDialog(
    onDismissRequest: () -> Unit,
    onConfirm: (checked: Set<String>, indeterminate: Set<String>) -> Unit,
    allTags: TagsState,
    initialSelection: Set<String>,
    initialIndeterminate: Set<String> = emptySet(),
    deckTags: Set<String> = emptySet(),
    initialFilterByDeck: Boolean = false,
    onFilterByDeckChanged: (Boolean) -> Unit = {},
    title: String,
    confirmButtonText: String,
    showFilterByDeckToggle: Boolean = false,
    maxSelection: Int? = null,
    onMaxSelectionReached: (() -> Unit)? = null,
    onAddTag: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    BasicAlertDialog(onDismissRequest = onDismissRequest) {
        TagsDialogContent(
            onDismissRequest = onDismissRequest,
            onConfirm = onConfirm,
            allTags = allTags,
            initialSelection = initialSelection,
            initialIndeterminate = initialIndeterminate,
            deckTags = deckTags,
            initialFilterByDeck = initialFilterByDeck,
            onFilterByDeckChanged = onFilterByDeckChanged,
            title = title,
            confirmButtonText = confirmButtonText,
            showFilterByDeckToggle = showFilterByDeckToggle,
            maxSelection = maxSelection,
            onMaxSelectionReached = onMaxSelectionReached,
            onAddTag = onAddTag,
            onRetry = onRetry,
        )
    }
}

@Composable
fun TagsDialogContent(
    modifier: Modifier = Modifier,
    onDismissRequest: () -> Unit,
    onConfirm: (checked: Set<String>, indeterminate: Set<String>) -> Unit,
    allTags: TagsState,
    initialSelection: Set<String>,
    initialIndeterminate: Set<String> = emptySet(),
    deckTags: Set<String> = emptySet(),
    initialFilterByDeck: Boolean = false,
    onFilterByDeckChanged: (Boolean) -> Unit = {},
    title: String,
    confirmButtonText: String,
    showFilterByDeckToggle: Boolean = false,
    maxSelection: Int? = null,
    onMaxSelectionReached: (() -> Unit)? = null,
    onAddTag: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    var checkedTags by remember(initialSelection) { mutableStateOf(initialSelection) }
    var indeterminateTags by remember(initialIndeterminate) { mutableStateOf(initialIndeterminate) }
    var addedTags by remember { mutableStateOf(emptySet<String>()) }
    var searchQuery by remember { mutableStateOf("") }
    var isToggleChecked by remember(initialFilterByDeck) { mutableStateOf(initialFilterByDeck) }

    val loadedTags = (allTags as? TagsState.Loaded)?.tags.orEmpty()
    val loadedByNormalized =
        remember(loadedTags) {
            loadedTags.associateBy(::normalizeTag)
        }
    val canonicalAddedTags =
        remember(addedTags, loadedByNormalized) {
            if (addedTags.isEmpty()) {
                emptySet()
            } else {
                addedTags.mapTo(HashSet()) { loadedByNormalized[normalizeTag(it)] ?: it }
            }
        }
    val effectiveCheckedTags =
        remember(checkedTags, addedTags, loadedByNormalized) {
            if (addedTags.isEmpty()) {
                checkedTags
            } else {
                // Keep newly created tags selected under the canonical spelling returned after
                // a backend refresh (e.g., "parent::child" -> "Parent::child").
                checkedTags.mapTo(HashSet()) { tag ->
                    if (tag in addedTags) loadedByNormalized[normalizeTag(tag)] ?: tag else tag
                }
            }
        }
    val availableTags =
        remember(loadedTags, loadedByNormalized, addedTags) {
            val extraTags = addedTags.filter { normalizeTag(it) !in loadedByNormalized }
            if (extraTags.isEmpty()) loadedTags else (loadedTags + extraTags).sorted()
        }

    val addNewTag = {
        val newTag = searchQuery.trim()
        if (newTag.isNotEmpty() && onAddTag != null) {
            // Check if the normalized tag is not already present in existing tags or current selection
            if (!isDuplicateTag(newTag, loadedByNormalized.keys, effectiveCheckedTags + indeterminateTags + canonicalAddedTags)) {
                if (maxSelection != null && effectiveCheckedTags.size >= maxSelection) {
                    onMaxSelectionReached?.invoke()
                } else {
                    onAddTag(newTag)
                    addedTags = addedTags + newTag
                    checkedTags = effectiveCheckedTags + newTag
                    // If it was indeterminate (unlikely for new tag), remove it
                    indeterminateTags = indeterminateTags - newTag
                }
            }
            searchQuery = ""
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(16.dp))

            when (allTags) {
                is TagsState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularWavyProgressIndicator(modifier = Modifier.padding(vertical = 32.dp))
                    }
                }

                is TagsState.Error -> {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.card_browser_load_tags_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            if (onRetry != null) {
                                TextButton(onClick = onRetry) {
                                    Text(text = stringResource(R.string.retry))
                                }
                            }
                        }
                    }
                }

                is TagsState.Loaded -> {
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        SearchBarRow(
                            searchQuery = searchQuery,
                            onSearchQueryChange = { searchQuery = it },
                            isToggleChecked = isToggleChecked,
                            onToggleCheckedChange = {
                                isToggleChecked = it
                                onFilterByDeckChanged(it)
                            },
                            showFilterByDeckToggle = showFilterByDeckToggle,
                            onDone = addNewTag,
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                        Surface(
                            modifier = Modifier.weight(1f, fill = false),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.large,
                        ) {
                            val filteredTags =
                                remember(
                                    availableTags,
                                    searchQuery,
                                    isToggleChecked,
                                    deckTags,
                                    effectiveCheckedTags,
                                    indeterminateTags,
                                    canonicalAddedTags,
                                ) {
                                    val trimmedQuery = searchQuery.trim()
                                    availableTags.filter {
                                        it.contains(
                                            other = trimmedQuery,
                                            ignoreCase = true,
                                        ) &&
                                            (
                                                !isToggleChecked ||
                                                    it in deckTags ||
                                                    it in effectiveCheckedTags ||
                                                    it in indeterminateTags ||
                                                    it in canonicalAddedTags
                                            )
                                    }
                                }
                            val potentialNewTag =
                                remember(
                                    onAddTag,
                                    searchQuery,
                                    loadedByNormalized,
                                    effectiveCheckedTags,
                                    indeterminateTags,
                                    canonicalAddedTags,
                                ) {
                                    if (onAddTag == null) return@remember null
                                    val trimmedQuery = searchQuery.trim()
                                    if (trimmedQuery.isEmpty()) {
                                        null
                                    } else {
                                        // Show potential new tag only if it doesn't exist in all tags or selection
                                        trimmedQuery.takeIf {
                                            !isDuplicateTag(
                                                trimmedQuery,
                                                loadedByNormalized.keys,
                                                effectiveCheckedTags + indeterminateTags + canonicalAddedTags,
                                            )
                                        }
                                    }
                                }

                            LazyColumn(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                contentPadding = PaddingValues(vertical = 16.dp),
                            ) {
                                if (filteredTags.isEmpty() && potentialNewTag == null) {
                                    item(key = "empty") {
                                        Box(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.card_browser_no_tags_found),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                } else {
                                    // A single `item` holding every chip would mean `LazyColumn`
                                    // cannot skip anything: it only avoids building off-screen
                                    // *items*, and there would only ever be one. Splitting into
                                    // chunks restores that for large tag counts. Below
                                    // [TAG_CHUNK_SIZE] this is still exactly one item, so normal
                                    // decks keep a single continuous `FlowRow`.
                                    // When no existing tags match the query, keep a single empty
                                    // chunk so the "add tag" chip still renders in `tags-0`.
                                    val chunks =
                                        filteredTags
                                            .chunked(TAG_CHUNK_SIZE)
                                            .ifEmpty { listOf(emptyList()) }
                                    chunks.forEachIndexed { chunkIndex, chunk ->
                                        item(key = "tags-$chunkIndex") {
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                // Keep the "add tag" chip on the first row, as before.
                                                if (chunkIndex == 0) {
                                                    potentialNewTag?.let { newTag ->
                                                        FilterChip(
                                                            modifier =
                                                                Modifier.height(
                                                                    FilterChipDefaults.Height,
                                                                ),
                                                            selected = false,
                                                            onClick = addNewTag,
                                                            label = { Text(text = newTag) },
                                                            leadingIcon = {
                                                                Icon(
                                                                    painter = painterResource(R.drawable.add_24px),
                                                                    contentDescription = stringResource(R.string.add_tag),
                                                                    modifier =
                                                                        Modifier.size(
                                                                            FilterChipDefaults.IconSize,
                                                                        ),
                                                                )
                                                            },
                                                        )
                                                    }
                                                }
                                                chunk.forEach { tag ->
                                                    TagFilterChip(
                                                        tag = tag,
                                                        isSelected = tag in effectiveCheckedTags,
                                                        isIndeterminate = tag in indeterminateTags,
                                                        onClick = {
                                                            when (tag) {
                                                                in indeterminateTags -> {
                                                                    if (maxSelection != null && effectiveCheckedTags.size >= maxSelection) {
                                                                        onMaxSelectionReached?.invoke()
                                                                    } else {
                                                                        indeterminateTags = indeterminateTags - tag
                                                                        checkedTags = effectiveCheckedTags + tag
                                                                    }
                                                                }

                                                                in effectiveCheckedTags -> {
                                                                    // Unchecking is always allowed
                                                                    checkedTags = effectiveCheckedTags - tag
                                                                }

                                                                else -> {
                                                                    if (maxSelection != null && effectiveCheckedTags.size >= maxSelection) {
                                                                        onMaxSelectionReached?.invoke()
                                                                    } else {
                                                                        checkedTags = effectiveCheckedTags + tag
                                                                    }
                                                                }
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(id = R.string.dialog_cancel))
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(
                    onClick = { onConfirm(effectiveCheckedTags, indeterminateTags) },
                    // Require `Loaded`, not merely "not Error". Both `Loading` and `Error` leave
                    // `checkedTags` empty, and an empty include-tag list means "no tag
                    // restriction" to the scheduler — so confirming during either state would
                    // start a study session over every card in the deck. The user has to wait for
                    // the tags, then retry, or cancel out.
                    enabled =
                        allTags is TagsState.Loaded &&
                            (maxSelection == null || effectiveCheckedTags.size <= maxSelection),
                ) {
                    Text(text = confirmButtonText)
                }
            }
        }
    }
}

@Composable
private fun TagFilterChip(
    tag: String,
    isSelected: Boolean,
    isIndeterminate: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animatedCornerRadius by animateDpAsState(
        targetValue = if (isSelected || isIndeterminate) 24.dp else 8.dp,
        label = "corner radius",
        animationSpec =
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow,
            ),
    )

    // We manually adjust the icon size by -0.2.dp for the selected state to prevent a slight layout shift.
    // The unselected state uses half-size spacers on both sides for visual balance, while the selected state
    // uses a full-size leading icon. This structure caused a tiny width discrepancy that -0.2.dp corrects.
    FilterChip(
        modifier = modifier.height(FilterChipDefaults.Height),
        selected = isSelected || isIndeterminate,
        onClick = onClick,
        label = { Text(text = tag) },
        leadingIcon = {
            if (isSelected) {
                Icon(
                    painter = painterResource(R.drawable.check_24px),
                    contentDescription = stringResource(R.string.done_icon),
                    modifier = Modifier.size(FilterChipDefaults.IconSize - 0.2.dp),
                )
            } else if (isIndeterminate) {
                Icon(
                    painter = painterResource(R.drawable.remove_24px),
                    contentDescription = stringResource(R.string.tag_indeterminate_state),
                    modifier = Modifier.size(FilterChipDefaults.IconSize - 0.2.dp),
                )
            } else {
                Spacer(Modifier.size(FilterChipDefaults.IconSize / 2))
            }
        },
        shape = RoundedCornerShape(animatedCornerRadius),
        trailingIcon = {
            if (!isSelected && !isIndeterminate) {
                Spacer(Modifier.size(FilterChipDefaults.IconSize / 2))
            }
        },
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.tertiary,
                selectedLabelColor = MaterialTheme.colorScheme.onTertiary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onTertiary,
            ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBarRow(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    isToggleChecked: Boolean,
    onToggleCheckedChange: (Boolean) -> Unit,
    showFilterByDeckToggle: Boolean,
    modifier: Modifier = Modifier,
    onDone: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.extraLargeIncreased,
        modifier = modifier,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text(
                        text = stringResource(id = R.string.card_browser_search_tags_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.search_24px),
                        contentDescription = stringResource(R.string.card_browser_search_hint),
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(
                                painter = painterResource(R.drawable.close_24px),
                                contentDescription = stringResource(R.string.close),
                            )
                        }
                    }
                },
                colors =
                    TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                    ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )

            if (showFilterByDeckToggle) {
                val tooltipContent =
                    if (isToggleChecked) {
                        stringResource(R.string.card_browser_filter_tags_by_deck_on_description)
                    } else {
                        stringResource(R.string.card_browser_filter_tags_by_deck_off_description)
                    }
                TooltipBox(
                    positionProvider =
                        TooltipDefaults.rememberTooltipPositionProvider(
                            TooltipAnchorPosition.Above,
                        ),
                    tooltip = {
                        PlainTooltip {
                            Text(tooltipContent)
                        }
                    },
                    state = rememberTooltipState(),
                ) {
                    FilledTonalIconToggleButton(
                        checked = isToggleChecked,
                        onCheckedChange = onToggleCheckedChange,
                        shapes = IconButtonDefaults.toggleableShapes(),
                    ) {
                        Icon(
                            painter =
                                painterResource(
                                    if (isToggleChecked) R.drawable.filter_alt_24px else R.drawable.filter_alt_off_24px,
                                ),
                            contentDescription = tooltipContent,
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun TagsDialogPreview() {
    MaterialTheme {
        TagsDialog(
            onDismissRequest = {},
            onConfirm = { _, _ -> },
            allTags = TagsState.Loaded(listOf("tag1", "tag2", "very long tag", "another")),
            initialSelection = setOf("tag1"),
            title = "Filter by Tags",
            confirmButtonText = "OK",
            showFilterByDeckToggle = true,
            onAddTag = {},
        )
    }
}

@Preview(showBackground = true, name = "Indeterminate")
@Composable
private fun TagsDialogIndeterminatePreview() {
    MaterialTheme {
        TagsDialog(
            onDismissRequest = {},
            onConfirm = { _, _ -> },
            allTags = TagsState.Loaded(listOf("tag1", "tag2", "tag3", "tag4")),
            initialSelection = setOf("tag1"),
            initialIndeterminate = setOf("tag3"),
            title = "Filter by Tags",
            confirmButtonText = "OK",
            showFilterByDeckToggle = true,
            onAddTag = {},
        )
    }
}

@Preview(showBackground = true, name = "Loading")
@Composable
private fun TagsDialogLoadingPreview() {
    MaterialTheme {
        TagsDialog(
            onDismissRequest = {},
            onConfirm = { _, _ -> },
            allTags = TagsState.Loading,
            initialSelection = emptySet(),
            title = "Filter by Tags",
            confirmButtonText = "OK",
            showFilterByDeckToggle = true,
            onAddTag = {},
        )
    }
}

@Preview(showBackground = true, name = "Empty")
@Composable
private fun TagsDialogEmptyPreview() {
    MaterialTheme {
        TagsDialog(
            onDismissRequest = {},
            onConfirm = { _, _ -> },
            allTags = TagsState.Loaded(emptyList()),
            initialSelection = emptySet(),
            title = "Filter by Tags",
            confirmButtonText = "OK",
            showFilterByDeckToggle = true,
            onAddTag = {},
        )
    }
}
