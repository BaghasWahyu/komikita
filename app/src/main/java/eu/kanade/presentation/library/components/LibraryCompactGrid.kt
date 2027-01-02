package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.asMangaCover

@Composable
internal fun LibraryCompactGrid(
    items: List<LibraryItem>,
    header: @Composable () -> Unit,
    showTitle: Boolean,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    onClick: (LibraryManga) -> Unit,
    onLongClick: (LibraryManga) -> Unit,
    onClickContinueReading: ((LibraryManga) -> Unit)?,
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    val leadingItemCount = if (!searchQuery.isNullOrEmpty()) 2 else 1
    LazyGridCoverPrefetch(
        state = gridState,
        items = items,
        leadingItemCount = leadingItemCount,
    )

    val layoutDirection = LocalLayoutDirection.current
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val horizontalPadding = contentPadding.calculateStartPadding(layoutDirection) +
            contentPadding.calculateEndPadding(layoutDirection) +
            24.dp
        val availableWidth = (maxWidth - horizontalPadding).coerceAtLeast(0.dp)
        val effectiveColumns = if (columns == 0) {
            maxOf((availableWidth / 104.dp).toInt(), 1)
        } else {
            columns
        }
        val totalSpacing = CommonMangaItemDefaults.GridHorizontalSpacer * (effectiveColumns - 1).coerceAtLeast(0)
        val cellWidth = (availableWidth - totalSpacing) / effectiveColumns
        val placeTitleBelowCover = shouldPlaceCompactTitleBelowCover(cellWidth)

        LazyLibraryGrid(
            modifier = Modifier.fillMaxSize(),
            columns = columns,
            contentPadding = contentPadding,
            state = gridState,
        ) {
            item(key = "library_header", span = { GridItemSpan(maxLineSpan) }, contentType = "library_header") {
                Box(Modifier.padding(horizontal = 4.dp)) { header() }
            }
            globalSearchItem(searchQuery, onGlobalSearchClicked)

            items(
                items = items,
                key = { it.libraryManga.id },
                contentType = { "library_compact_grid_item" },
            ) { libraryItem ->
                val manga = libraryItem.libraryManga.manga
                val coverData =
                    remember(manga.id, manga.source, manga.favorite, manga.thumbnailUrl, manga.coverLastModified) {
                        manga.asMangaCover()
                    }
                MangaCompactGridItem(
                    modifier = Modifier.animateItem(),
                    isSelected = manga.id in selection,
                    title = manga.title.takeIf { showTitle },
                    highlightQuery = searchQuery,
                    coverData = coverData,
                    coverBadgeStart = {
                        DownloadsBadge(count = libraryItem.badges.downloadCount)
                        UnreadBadge(count = libraryItem.badges.unreadCount)
                    },
                    coverBadgeEnd = {
                        ExtensionBadge(sourceId = libraryItem.badges.sourceId)
                        LanguageBadge(
                            isLocal = libraryItem.badges.isLocal,
                            sourceLanguage = libraryItem.badges.sourceLanguage,
                        )
                    },
                    onLongClick = { onLongClick(libraryItem.libraryManga) },
                    onClick = { onClick(libraryItem.libraryManga) },
                    reserveContinueReadingSpace = onClickContinueReading != null,
                    placeTitleBelowCover = placeTitleBelowCover,
                    onClickContinueReading = if (onClickContinueReading != null && libraryItem.unreadCount > 0) {
                        { onClickContinueReading(libraryItem.libraryManga) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
