package eu.kanade.presentation.manga.components

import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.ui.manga.ChapterList
import mihon.feature.library.FuzzySearchMatcher

enum class ChapterQuickFilter {
    ALL,
    UNREAD,
    DOWNLOADED,
}

internal fun filterChapterItems(
    chapters: List<ChapterList>,
    query: String,
    quickFilter: ChapterQuickFilter,
    isLocalManga: Boolean,
): List<ChapterList> {
    val search = query.trim()
    if (search.isEmpty() && quickFilter == ChapterQuickFilter.ALL) return chapters

    // Missing-chapter separators describe the full list, not gaps created by search or quick filters.
    return chapters.filterIsInstance<ChapterList.Item>().filter { item ->
        val matchesFilter = when (quickFilter) {
            ChapterQuickFilter.ALL -> true
            ChapterQuickFilter.UNREAD -> !item.chapter.read
            ChapterQuickFilter.DOWNLOADED -> item.isDownloaded || isLocalManga
        }
        matchesFilter && (
            search.isEmpty() ||
                FuzzySearchMatcher.match(item.chapter.name, search) != null ||
                FuzzySearchMatcher.match(item.chapter.scanlator.orEmpty(), search) != null ||
                formatChapterNumber(item.chapter.chapterNumber).contains(search)
            )
    }
}
