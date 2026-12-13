package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.data.download.model.Download
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class ChapterListTest {
    private val first = ChapterList.Item(
        chapter = Chapter.create().copy(id = 1, chapterNumber = 1.0, read = true),
        downloadState = Download.State.NOT_DOWNLOADED,
    )
    private val second = ChapterList.Item(
        chapter = Chapter.create().copy(id = 2, chapterNumber = 2.0),
        downloadState = Download.State.DOWNLOADED,
    )
    private val state = MangaViewModel.State.Success(
        manga = Manga.create().copy(chapterFlags = Manga.CHAPTER_SORTING_NUMBER),
        source = mockk(),
        sourceName = "",
        isFromSource = false,
        chapters = listOf(first, second),
        availableScanlators = setOf("Team A"),
        excludedScanlators = emptySet(),
    )

    @Test
    fun filteredChaptersDoNotCreateMissingChapterWarningsOrSeparators() {
        val unreadOnly = state.manga.copy(chapterFlags = Manga.CHAPTER_SHOW_UNREAD)
        val filteredStates = listOf(
            state.copy(manga = unreadOnly),
            state.copy(downloadedOnly = true),
            state.copy(chapters = listOf(second), excludedScanlators = setOf("Team A")),
        )
        for (filtered in filteredStates) {
            filtered.filterActive shouldBe true
            filtered.missingChapterCount shouldBe 0
            filtered.chapterListItems shouldBe listOf(second)
        }
    }

    @Test
    fun unfilteredChaptersKeepMissingChapterWarningsAndSeparators() {
        val third = second.copy(chapter = second.chapter.copy(id = 3, chapterNumber = 3.0))
        val unfiltered = state.copy(chapters = listOf(first, third))

        unfiltered.filterActive shouldBe false
        unfiltered.missingChapterCount shouldBe 1
        unfiltered.chapterListItems shouldBe listOf(third, ChapterList.MissingCount("1-3", 1), first)
    }
}
