package mihon.feature.updatereport

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.flow.collectLatest
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.feature.updatereport.LibraryUpdateReportViewModel.EntryGroup
import mihon.feature.updatereport.LibraryUpdateReportViewModel.Event
import mihon.feature.updatereport.LibraryUpdateReportViewModel.ReportItem
import mihon.feature.updatereport.LibraryUpdateReportViewModel.ReportTab
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Help
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Error
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.komikita_update_report
import tachiyomi.i18n.komikita_update_report_cancelled
import tachiyomi.i18n.komikita_update_report_empty
import tachiyomi.i18n.komikita_update_report_failed_run
import tachiyomi.i18n.komikita_update_report_no_errors
import tachiyomi.i18n.komikita_update_report_retry_failed
import tachiyomi.i18n.komikita_update_report_running
import tachiyomi.i18n.komikita_update_report_tab_failed
import tachiyomi.i18n.komikita_update_report_tab_skipped
import tachiyomi.i18n.komikita_update_report_tab_updated
import tachiyomi.i18n.label_help
import tachiyomi.i18n.notification_chapters_generic
import tachiyomi.i18n.update_already_running
import tachiyomi.i18n.updates_last_update_info
import tachiyomi.i18n.updating_library
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.SnackbarHost
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.core.common.i18n.stringResource as contextStringResource

@Composable
fun LibraryUpdateReportScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val uriHandler = LocalUriHandler.current
    val viewModel = metroViewModel<LibraryUpdateReportViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is Event.RetryTriggered -> {
                    val msg = if (event.started) {
                        MR.strings.updating_library
                    } else {
                        MR.strings.update_already_running
                    }
                    viewModel.snackbarHostState.showSnackbar(context.contextStringResource(msg))
                }
            }
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.komikita_update_report),
                navigateUp = navigator::pop,
                actions = {
                    val actions = buildList {
                        if (state.failedCount > 0 && state.outcome != LibraryUpdateReport.Outcome.RUNNING) {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.komikita_update_report_retry_failed),
                                    icon = MaterialSymbols.Rounded.Refresh,
                                    onClick = viewModel::retryFailed,
                                ),
                            )
                        }
                        if (state.failedCount > 0) {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_copy_to_clipboard),
                                    icon = MaterialSymbols.Rounded.ContentCopy,
                                    onClick = {
                                        viewModel.formatErrorsForClipboard()?.let { formatted ->
                                            context.copyToClipboard(
                                                context.contextStringResource(MR.strings.komikita_update_report),
                                                formatted,
                                            )
                                        }
                                    },
                                ),
                            )
                        }
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.label_help),
                                icon = MaterialSymbols.AutoMirroredRounded.Help,
                                onClick = { uriHandler.openUri(Constants.URL_HELP) },
                            ),
                        )
                    }
                    AppBarActions(actions)
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(hostState = viewModel.snackbarHostState) },
    ) { contentPadding ->
        when {
            state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
            !state.hasReport -> EmptyScreen(
                stringRes = MR.strings.komikita_update_report_empty,
                modifier = Modifier.padding(contentPadding),
            )
            else -> {
                FastScrollLazyColumn(
                    contentPadding = contentPadding,
                ) {
                    item(key = "report-header") {
                        ReportHeader(
                            state = state,
                            onSelectTab = viewModel::selectTab,
                        )
                    }

                    when (state.activeTab) {
                        ReportTab.FAILED -> {
                            if (state.failedGroups.isEmpty() &&
                                state.outcome != LibraryUpdateReport.Outcome.RUNNING
                            ) {
                                item(key = "no-errors") {
                                    NoErrorsBanner()
                                }
                            } else {
                                groupedReportItems(
                                    prefix = "failed",
                                    groups = state.failedGroups,
                                    isError = true,
                                    onClickManga = { navigator.push(MangaRoute(it)) },
                                )
                            }
                        }

                        ReportTab.SKIPPED -> {
                            groupedReportItems(
                                prefix = "skipped",
                                groups = state.skippedGroups,
                                isError = false,
                                onClickManga = { navigator.push(MangaRoute(it)) },
                            )
                        }

                        ReportTab.UPDATED -> {
                            itemsIndexed(
                                items = state.updatedItems,
                                key = { index, item -> "updated-${item.mangaId}-$index" },
                            ) { _, item ->
                                ReportMangaRow(
                                    item = item,
                                    onClick = { navigator.push(MangaRoute(item.mangaId)) },
                                    trailing = {
                                        if (item.newChapters > 0) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = MaterialTheme.shapes.small,
                                            ) {
                                                Text(
                                                    text = pluralStringResource(
                                                        MR.plurals.notification_chapters_generic,
                                                        item.newChapters,
                                                        item.newChapters,
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    },
                                )
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }

                    item(key = "bottom-spacer") {
                        Spacer(modifier = Modifier.height(MaterialTheme.padding.medium))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportHeader(
    state: LibraryUpdateReportViewModel.State,
    onSelectTab: (ReportTab) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        if (state.outcome == LibraryUpdateReport.Outcome.RUNNING) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(MaterialTheme.padding.medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = stringResource(MR.strings.komikita_update_report_running),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        } else {
            Text(
                text = stringResource(
                    MR.strings.updates_last_update_info,
                    relativeTimeSpanString(state.timestamp),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val outcomeNote = when (state.outcome) {
                LibraryUpdateReport.Outcome.CANCELLED -> stringResource(MR.strings.komikita_update_report_cancelled)
                LibraryUpdateReport.Outcome.FAILED -> stringResource(MR.strings.komikita_update_report_failed_run)
                else -> null
            }
            if (outcomeNote != null) {
                Text(
                    text = outcomeNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            FilterChip(
                selected = state.activeTab == ReportTab.FAILED,
                onClick = { onSelectTab(ReportTab.FAILED) },
                label = {
                    Text(stringResource(MR.strings.komikita_update_report_tab_failed, state.failedCount))
                },
            )
            if (state.skippedCount > 0) {
                FilterChip(
                    selected = state.activeTab == ReportTab.SKIPPED,
                    onClick = { onSelectTab(ReportTab.SKIPPED) },
                    label = {
                        Text(stringResource(MR.strings.komikita_update_report_tab_skipped, state.skippedCount))
                    },
                )
            }
            if (state.updatedCount > 0) {
                FilterChip(
                    selected = state.activeTab == ReportTab.UPDATED,
                    onClick = { onSelectTab(ReportTab.UPDATED) },
                    label = {
                        Text(stringResource(MR.strings.komikita_update_report_tab_updated, state.updatedCount))
                    },
                )
            }
        }
    }
}

private fun LazyListScope.groupedReportItems(
    prefix: String,
    groups: List<EntryGroup>,
    isError: Boolean,
    onClickManga: (Long) -> Unit,
) {
    groups.forEachIndexed { groupIndex, group ->
        item(key = "$prefix-header-$groupIndex") {
            GroupReasonHeader(
                reason = group.reason,
                count = group.items.size,
                isError = isError,
            )
        }
        itemsIndexed(
            items = group.items,
            key = { index, item -> "$prefix-$groupIndex-${item.mangaId}-$index" },
        ) { _, item ->
            ReportMangaRow(
                item = item,
                onClick = { onClickManga(item.mangaId) },
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

@Composable
private fun GroupReasonHeader(
    reason: String,
    count: Int,
    isError: Boolean,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = MaterialTheme.padding.medium,
                end = MaterialTheme.padding.medium,
                top = MaterialTheme.padding.medium,
                bottom = MaterialTheme.padding.extraSmall,
            ),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            if (isError) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Error,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
            }
            Text(
                text = reason,
                style = MaterialTheme.typography.titleSmall,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun ReportMangaRow(
    item: ReportItem,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.sourceName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(MaterialTheme.padding.small))
            trailing()
        }
    }
}

@Composable
private fun NoErrorsBanner() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(MaterialTheme.padding.medium),
    ) {
        Row(
            modifier = Modifier.padding(MaterialTheme.padding.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(MR.strings.komikita_update_report_no_errors),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
