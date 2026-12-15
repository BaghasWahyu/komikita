package eu.kanade.presentation.library.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.data.library.LibraryUpdateProgress
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.FlipToBack
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.SelectAll
import mihon.icons.materialsymbols.rounded.TravelExplore
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_open_random_manga
import tachiyomi.i18n.action_search
import tachiyomi.i18n.action_select_all
import tachiyomi.i18n.action_select_inverse
import tachiyomi.i18n.action_update_category
import tachiyomi.i18n.action_update_library
import tachiyomi.i18n.komikita_clear_search
import tachiyomi.i18n.komikita_library_tagline
import tachiyomi.i18n.komikita_library_update_progress
import tachiyomi.i18n.komikita_search_library
import tachiyomi.i18n.komikita_search_meaning
import tachiyomi.i18n.komikita_search_meaning_model
import tachiyomi.i18n.label_download_queue
import tachiyomi.i18n.updating_category
import tachiyomi.i18n.updating_library
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun LibraryToolbar(
    hasActiveFilters: Boolean,
    selectedCount: Int,
    title: LibraryToolbarTitle,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
    onClickFilter: () -> Unit,
    onClickDownloads: () -> Unit,
    onClickRefresh: () -> Unit,
    onClickGlobalUpdate: () -> Unit,
    onClickOpenRandomManga: () -> Unit,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior?,
    updateProgress: LibraryUpdateProgress? = null,
    searchByMeaning: Boolean = false,
    showSemanticSearchHint: Boolean = false,
    onToggleSearchByMeaning: (() -> Unit)? = null,
    onSubmitSemanticSearch: () -> Unit = {},
) {
    var lastUpdateProgress by remember { mutableStateOf(updateProgress) }
    if (updateProgress != null) {
        lastUpdateProgress = updateProgress
    }

    Column {
        AnimatedContent(
            targetState = selectedCount > 0,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInVertically(tween(180)) { -it / 6 })
                    .togetherWith(fadeOut(tween(120)))
            },
            label = "LibraryToolbarMode",
        ) { isActionMode ->
            if (isActionMode) {
                LibrarySelectionToolbar(
                    selectedCount = selectedCount,
                    onClickUnselectAll = onClickUnselectAll,
                    onClickSelectAll = onClickSelectAll,
                    onClickInvertSelection = onClickInvertSelection,
                )
            } else {
                LibraryRegularToolbar(
                    title = title,
                    hasFilters = hasActiveFilters,
                    searchQuery = searchQuery,
                    onSearchQueryChange = onSearchQueryChange,
                    searchByMeaning = searchByMeaning,
                    showSemanticSearchHint = showSemanticSearchHint,
                    onToggleSearchByMeaning = onToggleSearchByMeaning,
                    onSubmitSemanticSearch = onSubmitSemanticSearch,
                    onClickFilter = onClickFilter,
                    onClickDownloads = onClickDownloads,
                    onClickRefresh = onClickRefresh,
                    onClickGlobalUpdate = onClickGlobalUpdate,
                    onClickOpenRandomManga = onClickOpenRandomManga,
                    scrollBehavior = scrollBehavior,
                )
            }
        }
        AnimatedVisibility(
            visible = updateProgress != null,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(150)),
        ) {
            lastUpdateProgress?.let { LibraryUpdateProgressIndicator(it) }
        }
    }
}

@Composable
private fun LibraryUpdateProgressIndicator(progress: LibraryUpdateProgress) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (progress.isCategoryUpdate) MR.strings.updating_category else MR.strings.updating_library,
                ),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (progress.total > 0) {
                Text(
                    text = stringResource(
                        MR.strings.komikita_library_update_progress,
                        progress.completed,
                        progress.total,
                        (progress.completed.toLong() * 100 / progress.total).toInt(),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (progress.total > 0) {
            val animatedProgress by animateFloatAsState(
                targetValue = (progress.completed.toFloat() / progress.total).coerceIn(0f, 1f),
                animationSpec = tween(220),
                label = "LibraryUpdateProgress",
            )
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LibraryRegularToolbar(
    title: LibraryToolbarTitle,
    hasFilters: Boolean,
    searchQuery: String?,
    onSearchQueryChange: (String?) -> Unit,
    searchByMeaning: Boolean,
    showSemanticSearchHint: Boolean,
    onToggleSearchByMeaning: (() -> Unit)?,
    onSubmitSemanticSearch: () -> Unit,
    onClickFilter: () -> Unit,
    onClickDownloads: () -> Unit,
    onClickRefresh: () -> Unit,
    onClickGlobalUpdate: () -> Unit,
    onClickOpenRandomManga: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior?,
) {
    val focusManager = LocalFocusManager.current
    val submitSearch = {
        onSubmitSemanticSearch()
        focusManager.clearFocus()
    }
    Column {
        AppBar(
            titleContent = {
                Column {
                    Text(
                        text = title.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(MR.strings.komikita_library_tagline),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            actions = {
                AppBarActions(
                    listOf(
                        AppBar.Action(
                            title = stringResource(MR.strings.label_download_queue),
                            icon = MaterialSymbols.Rounded.Download,
                            onClick = onClickDownloads,
                        ),
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_update_library),
                            onClick = onClickGlobalUpdate,
                        ),
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_update_category),
                            onClick = onClickRefresh,
                        ),
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_open_random_manga),
                            onClick = onClickOpenRandomManga,
                        ),
                    ),
                )
            },
            scrollBehavior = scrollBehavior,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = searchQuery.orEmpty(),
                onValueChange = { onSearchQueryChange(it.takeIf(String::isNotEmpty)) },
                modifier = Modifier.weight(1f),
                placeholder = {
                    val hint = if (searchByMeaning) {
                        MR.strings.komikita_search_meaning
                    } else {
                        MR.strings.komikita_search_library
                    }
                    Text(stringResource(hint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = {
                    if (searchByMeaning) {
                        IconButton(onClick = submitSearch, enabled = !searchQuery.isNullOrBlank()) {
                            Icon(MaterialSymbols.Rounded.Search, stringResource(MR.strings.action_search))
                        }
                    } else {
                        Icon(MaterialSymbols.Rounded.Search, contentDescription = null)
                    }
                },
                trailingIcon = {
                    if (!searchQuery.isNullOrEmpty()) {
                        IconButton(onClick = { onSearchQueryChange(null) }) {
                            Icon(MaterialSymbols.Rounded.Close, stringResource(MR.strings.komikita_clear_search))
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                ),
            )
            if (onToggleSearchByMeaning != null) {
                FilledTonalIconToggleButton(
                    checked = searchByMeaning,
                    onCheckedChange = { onToggleSearchByMeaning() },
                    modifier = Modifier.size(56.dp),
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Icon(MaterialSymbols.Rounded.TravelExplore, stringResource(MR.strings.komikita_search_meaning))
                }
            }
            FilledTonalIconButton(
                onClick = onClickFilter,
                modifier = Modifier.size(56.dp),
                shape = MaterialTheme.shapes.medium,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (hasFilters) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (hasFilters) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                ),
            ) {
                Icon(MaterialSymbols.Rounded.FilterList, stringResource(MR.strings.action_filter))
            }
        }
        AnimatedVisibility(
            visible = showSemanticSearchHint,
            enter = expandVertically(tween(180)) + fadeIn(tween(150)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
        ) {
            Text(
                text = stringResource(MR.strings.komikita_search_meaning_model),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LibrarySelectionToolbar(
    selectedCount: Int,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
) {
    AppBar(
        titleContent = { Text(text = "$selectedCount") },
        actions = {
            AppBarActions(
                listOf(
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = MaterialSymbols.Rounded.SelectAll,
                        onClick = onClickSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = MaterialSymbols.Rounded.FlipToBack,
                        onClick = onClickInvertSelection,
                    ),
                ),
            )
        },
        isActionMode = true,
        onCancelActionMode = onClickUnselectAll,
    )
}

@Immutable
data class LibraryToolbarTitle(
    val text: String,
    val numberOfManga: Int? = null,
)

@PreviewLightDark
@Preview(name = "Indonesian", locale = "in")
@Composable
private fun LibraryToolbarUpdatePreview() {
    TachiyomiPreviewTheme {
        LibraryToolbar(
            hasActiveFilters = false,
            selectedCount = 0,
            title = LibraryToolbarTitle("Library"),
            onClickUnselectAll = {},
            onClickSelectAll = {},
            onClickInvertSelection = {},
            onClickFilter = {},
            onClickDownloads = {},
            onClickRefresh = {},
            onClickGlobalUpdate = {},
            onClickOpenRandomManga = {},
            searchQuery = null,
            onSearchQueryChange = {},
            scrollBehavior = null,
            updateProgress = LibraryUpdateProgress(
                completed = 12,
                total = 60,
                isCategoryUpdate = true,
            ),
        )
    }
}
