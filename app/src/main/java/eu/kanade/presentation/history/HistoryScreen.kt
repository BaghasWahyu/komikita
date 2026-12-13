package eu.kanade.presentation.history

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.history.components.HistoryItem
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.ui.history.HistoryViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.LocalDate
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.DeleteSweep
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.history
import tachiyomi.i18n.information_no_recent_manga
import tachiyomi.i18n.internal_error
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.pref_clear_history
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.SnackbarHost
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun HistoryScreen(
    state: HistoryViewModel.State,
    history: LazyPagingItems<HistoryUiModel>,
    snackbarHostState: SnackbarHostState,
    onSearchQueryChange: (String?) -> Unit,
    onClickCover: (mangaId: Long) -> Unit,
    onClickResume: (mangaId: Long, chapterId: Long) -> Unit,
    onClickFavorite: (mangaId: Long) -> Unit,
    onDialogChange: (HistoryViewModel.Dialog?) -> Unit,
    subHeader: (@Composable () -> Unit)? = null,
) {
    val loadState = history.loadState
    val error = sequenceOf(loadState.refresh, loadState.append, loadState.prepend).filterIsInstance<LoadState.Error>()
        .firstOrNull()
    val errorMessage = stringResource(MR.strings.internal_error)
    val retryLabel = stringResource(MR.strings.action_retry)
    LaunchedEffect(error) {
        if (error != null) {
            logcat(LogPriority.ERROR, error.error)
            if (history.itemCount > 0 &&
                snackbarHostState.showSnackbar(errorMessage, retryLabel) == SnackbarResult.ActionPerformed
            ) {
                history.retry()
            }
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
                SearchToolbar(
                    titleContent = { AppBarTitle(stringResource(MR.strings.history)) },
                    searchQuery = state.searchQuery,
                    onChangeSearchQuery = onSearchQueryChange,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.pref_clear_history),
                                    icon = MaterialSymbols.Rounded.DeleteSweep,
                                    onClick = {
                                        onDialogChange(HistoryViewModel.Dialog.DeleteAll)
                                    },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior.takeIf { subHeader == null },
                )
                subHeader?.invoke()
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { contentPadding ->
        when {
            history.itemCount == 0 && loadState.refresh is LoadState.Loading -> {
                LoadingScreen(Modifier.padding(contentPadding))
            }
            history.itemCount == 0 -> {
                val message = when {
                    error != null -> MR.strings.internal_error
                    !state.searchQuery.isNullOrEmpty() -> MR.strings.no_results_found
                    else -> MR.strings.information_no_recent_manga
                }
                EmptyScreen(
                    stringRes = message,
                    modifier = Modifier.padding(contentPadding),
                    actions = if (error != null) {
                        listOf(
                            EmptyScreenAction(MR.strings.action_retry, MaterialSymbols.Rounded.Refresh, history::retry),
                        )
                    } else {
                        emptyList()
                    },
                )
            }
            else -> {
                HistoryScreenContent(
                    history = history,
                    contentPadding = contentPadding,
                    onClickCover = { history -> onClickCover(history.mangaId) },
                    onClickResume = { history -> onClickResume(history.mangaId, history.chapterId) },
                    onClickDelete = { item -> onDialogChange(HistoryViewModel.Dialog.Delete(item)) },
                    onClickFavorite = { history -> onClickFavorite(history.mangaId) },
                )
            }
        }
    }
}

@Composable
private fun HistoryScreenContent(
    history: LazyPagingItems<HistoryUiModel>,
    contentPadding: PaddingValues,
    onClickCover: (HistoryWithRelations) -> Unit,
    onClickResume: (HistoryWithRelations) -> Unit,
    onClickDelete: (HistoryWithRelations) -> Unit,
    onClickFavorite: (HistoryWithRelations) -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalLocale.current
    val is24HourSystem = rememberIs24HourSystem()
    val timeFormat by remember { context.appGraph.uiPreferences.timeFormat }.collectAsState()
    val timeFormatter = remember(timeFormat, locale, is24HourSystem) {
        UiPreferences.timeFormat(timeFormat, locale.platformLocale, is24HourSystem)
    }

    FastScrollLazyColumn(
        contentPadding = contentPadding,
    ) {
        items(
            count = history.itemCount,
            key = history.itemKey { it.key },
            contentType = history.itemContentType {
                when (it) {
                    is HistoryUiModel.Header -> "header"
                    is HistoryUiModel.Item -> "item"
                }
            },
        ) { index ->
            when (val item = history[index]) {
                is HistoryUiModel.Header -> {
                    ListGroupHeader(
                        modifier = Modifier.animateItem(),
                        text = relativeDateText(item.date),
                    )
                }
                is HistoryUiModel.Item -> {
                    val value = item.item
                    HistoryItem(
                        modifier = Modifier.animateItem(),
                        history = value,
                        timeFormatter = timeFormatter,
                        onClickCover = { onClickCover(value) },
                        onClickResume = { onClickResume(value) },
                        onClickDelete = { onClickDelete(value) },
                        onClickFavorite = { onClickFavorite(value) },
                    )
                }
                null -> Unit
            }
        }
    }
}

sealed interface HistoryUiModel {
    val key: String

    data class Header(val date: LocalDate) : HistoryUiModel {
        override val key: String get() = "history-header-$date"
    }

    data class Item(val item: HistoryWithRelations) : HistoryUiModel {
        override val key: String get() = "history-${item.id}"
    }
}

@PreviewLightDark
@Composable
internal fun HistoryScreenPreviews(
    @PreviewParameter(HistoryviewModelStateProvider::class)
    example: HistoryviewModelStateProvider.Example,
) {
    val pagingData = remember(example) {
        val data = example.rows?.let { PagingData.from(it) }
            ?: PagingData.empty<HistoryUiModel>(
                sourceLoadStates = LoadStates(
                    LoadState.Loading,
                    LoadState.NotLoading(true),
                    LoadState.NotLoading(true),
                ),
            )
        MutableStateFlow(data)
    }
    TachiyomiPreviewTheme {
        HistoryScreen(
            state = HistoryViewModel.State(searchQuery = example.searchQuery),
            history = pagingData.collectAsLazyPagingItems(),
            snackbarHostState = SnackbarHostState(),
            onSearchQueryChange = {},
            onClickCover = {},
            onClickResume = { _, _ -> run {} },
            onDialogChange = {},
            onClickFavorite = {},
        )
    }
}
