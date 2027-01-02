package eu.kanade.presentation.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ArrowDownward
import mihon.icons.materialsymbols.rounded.ArrowUpward
import mihon.icons.materialsymbols.roundedfilled.Bookmark
import mihon.icons.materialsymbols.roundedfilled.Circle
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter_bookmarked
import tachiyomi.i18n.action_resume
import tachiyomi.i18n.action_sort
import tachiyomi.i18n.chapter_progress
import tachiyomi.i18n.chapters
import tachiyomi.i18n.unread
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground

@Composable
fun ReaderChapterListDialog(
    chapters: List<Chapter>,
    currentChapterId: Long?,
    onChapterSelected: (Long) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var reversed by remember { mutableStateOf(false) }
    val displayedChapters = remember(chapters, reversed) {
        if (reversed) chapters.asReversed() else chapters
    }
    val currentIndex = remember(displayedChapters, currentChapterId) {
        displayedChapters.indexOfFirst { it.id == currentChapterId }
    }
    val initialIndex = remember(chapters, currentChapterId) {
        val index = chapters.indexOfFirst { it.id == currentChapterId }
        if (index >= 0) (index - 2).coerceAtLeast(0) else 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val scope = rememberCoroutineScope()
    val showJumpToCurrent by remember(currentIndex) {
        derivedStateOf {
            currentIndex >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == currentIndex }
        }
    }

    BoxWithConstraints {
        AdaptiveSheet(
            onDismissRequest = onDismissRequest,
            modifier = Modifier.heightIn(max = maxHeight * 0.75f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 6.dp, end = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${stringResource(MR.strings.chapters)} (${chapters.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (showJumpToCurrent) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    listState.animateScrollToItem((currentIndex - 2).coerceAtLeast(0))
                                }
                            },
                        ) {
                            Text(text = stringResource(MR.strings.action_resume))
                        }
                    }
                    IconButton(
                        onClick = {
                            reversed = !reversed
                            scope.launch {
                                val nextIndex = if (reversed) {
                                    chapters.asReversed().indexOfFirst { it.id == currentChapterId }
                                } else {
                                    chapters.indexOfFirst { it.id == currentChapterId }
                                }
                                if (nextIndex >= 0) {
                                    listState.scrollToItem((nextIndex - 2).coerceAtLeast(0))
                                }
                            }
                        },
                    ) {
                        Icon(
                            imageVector = if (reversed) {
                                MaterialSymbols.Rounded.ArrowUpward
                            } else {
                                MaterialSymbols.Rounded.ArrowDownward
                            },
                            contentDescription = stringResource(MR.strings.action_sort),
                        )
                    }
                }
                HorizontalDivider()
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(
                        items = displayedChapters,
                        key = { it.id },
                    ) { chapter ->
                        val isCurrent = chapter.id == currentChapterId
                        ReaderChapterListItem(
                            chapter = chapter,
                            isCurrent = isCurrent,
                            onClick = { onChapterSelected(chapter.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderChapterListItem(
    chapter: Chapter,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val textAlpha = when {
        isCurrent -> 1f
        chapter.read -> DISABLED_ALPHA
        else -> 1f
    }
    val subtitleAlpha = if (chapter.read && !isCurrent) DISABLED_ALPHA else SECONDARY_ALPHA
    val readProgress = if (!chapter.read && chapter.lastPageRead > 0) {
        stringResource(MR.strings.chapter_progress, chapter.lastPageRead + 1)
    } else {
        null
    }
    val subtitle = listOfNotNull(readProgress, chapter.scanlator)
        .joinToString(" • ")
        .takeIf { it.isNotEmpty() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectedBackground(isCurrent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!chapter.read) {
                Icon(
                    imageVector = MaterialSymbols.RoundedFilled.Circle,
                    contentDescription = stringResource(MR.strings.unread),
                    modifier = Modifier.height(8.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (chapter.bookmark) {
                Icon(
                    imageVector = MaterialSymbols.RoundedFilled.Bookmark,
                    contentDescription = stringResource(MR.strings.action_filter_bookmarked),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = chapter.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isCurrent) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalContentColor.current.copy(alpha = textAlpha)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current.copy(alpha = subtitleAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
