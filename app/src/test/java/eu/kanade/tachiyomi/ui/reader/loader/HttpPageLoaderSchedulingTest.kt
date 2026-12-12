package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mihon.data.cache.ChapterCache
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private const val COMIX_ID = 7537715367149829912L

class HttpPageLoaderSchedulingTest {
    private val source = mockk<HttpSource> {
        every { id } returns COMIX_ID
    }
    private val cache = mockk<ChapterCache>(relaxed = true)

    @Test
    fun startsWithTheLastReadPageThroughChapterLoader() = runTest {
        val chapter = ReaderChapter(Chapter.create().copy(lastPageRead = 15))
        val firstUrlRequest = CompletableDeferred<Int>()
        coEvery { cache.getPageList(any()) } returns List(30) { Page(it, url = "/chapter") }
        coEvery { source.getImageUrl(any()) } coAnswers {
            firstUrlRequest.complete(firstArg<Page>().index)
            awaitCancellation()
        }
        val downloadManager = mockk<DownloadManager>()
        coEvery { downloadManager.findChapterDir(any(), any(), any(), any(), any()) } returns null
        val loader =
            ChapterLoader(
                mockk(),
                downloadManager,
                mockk(),
                cache,
                backgroundScope,
                { false },
                { true },
                Manga.create(),
                source,
            )

        try {
            loader.loadChapter(chapter)
            val pages = (chapter.state as ReaderChapter.State.Loaded).pages
            chapter.pageLoader!!.onPageSelected(pages[chapter.requestedPage])

            firstUrlRequest.await() shouldBe 15
            chapter.requestedPage shouldBe 15
        } finally {
            chapter.pageLoader?.recycle()
        }
    }

    @ParameterizedTest
    @ValueSource(longs = [1L, COMIX_ID])
    fun viewerCanLoadACachedPageDuringADownload(sourceId: Long) = runTest(timeout = 10.seconds) {
        every { source.id } returns sourceId
        val chapter = ReaderChapter(Chapter.create())
        coEvery { cache.getPageList(any()) } returns List(6) { Page(it, imageUrl = "image-$it") }
        coEvery { cache.acquireImage("image-0") } returns null
        coEvery { cache.acquireImage("image-5") } returns mockk(relaxed = true)
        coEvery { source.getImage(any()) } coAnswers { awaitCancellation() }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { false }, { true })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            loader.onPageSelected(pages[0])
            pages[0].statusFlow.first { it == Page.State.DownloadImage }
            // Outside the limited prefetch window, so only the viewer requests it.
            loader.loadPage(pages[5])
            pages[5].statusFlow.first { it == Page.State.Ready }
            pages[0].status shouldBe Page.State.DownloadImage
        } finally {
            loader.recycle()
        }
    }

    @ParameterizedTest
    @ValueSource(longs = [1L, COMIX_ID])
    fun fillsAFreeDownloadSlotWhileTheSelectedPageIsLoading(sourceId: Long) = runTest(timeout = 10.seconds) {
        every { source.id } returns sourceId
        val chapter = ReaderChapter(Chapter.create())
        val downloads = Channel<Int>(Channel.UNLIMITED)
        val releaseSecond = CompletableDeferred<Unit>()
        coEvery { cache.getPageList(any()) } returns List(6) { Page(it, imageUrl = "image-$it") }
        coEvery { cache.acquireImage(any()) } returns null
        coEvery { source.getImage(any()) } coAnswers {
            val index = firstArg<Page>().index
            downloads.send(index)
            if (index == 1) {
                releaseSecond.await()
                throw IOException("Image unavailable")
            }
            awaitCancellation()
        }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { true }, { true })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            loader.onPageSelected(pages[0])
            setOf(downloads.receive(), downloads.receive()) shouldBe setOf(0, 1)
            pages[2].status shouldBe Page.State.Queue
            releaseSecond.complete(Unit)
            downloads.receive() shouldBe 2
            pages[0].status shouldBe Page.State.DownloadImage
            (pages[1].status is Page.State.Error) shouldBe true
        } finally {
            loader.recycle()
        }
    }

    @Test
    fun viewerRequestsShareTheNetworkLimitButCacheHitsDontWait() = runTest(timeout = 10.seconds) {
        every { source.id } returns 1L
        val chapter = ReaderChapter(Chapter.create())
        val limit = AdaptivePrefetchPolicy.MAX_PARALLELISM
        val downloads = Channel<Int>(Channel.UNLIMITED)
        val releaseFirst = CompletableDeferred<Unit>()
        coEvery { cache.getPageList(any()) } returns List(limit + 2) { Page(it, imageUrl = "image-$it") }
        coEvery { cache.acquireImage(any()) } returns null
        coEvery { cache.acquireImage("image-${limit + 1}") } returns mockk(relaxed = true)
        coEvery { source.getImage(any()) } coAnswers {
            val index = firstArg<Page>().index
            downloads.send(index)
            if (index == 0) {
                releaseFirst.await()
                throw IOException("Image unavailable")
            }
            awaitCancellation()
        }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { false }, { false })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            for (index in 0 until limit) {
                loader.loadPage(pages[index])
                downloads.receive() shouldBe index
            }
            loader.loadPage(pages[limit])
            pages[limit].statusFlow.first { it == Page.State.DownloadImage }
            loader.loadPage(pages.last())
            pages.last().statusFlow.first { it == Page.State.Ready }
            downloads.tryReceive().isFailure shouldBe true

            releaseFirst.complete(Unit)
            downloads.receive() shouldBe limit
        } finally {
            loader.recycle()
        }
    }

    @Test
    fun independentUrlLookupsCanOverlap() = runTest(timeout = 10.seconds) {
        every { source.id } returns 1L
        val chapter = ReaderChapter(Chapter.create())
        val lookups = Channel<Int>(Channel.UNLIMITED)
        coEvery { cache.getPageList(any()) } returns List(4) { Page(it, url = "/page/$it") }
        coEvery { source.getImageUrl(any()) } coAnswers {
            lookups.send(firstArg<Page>().index)
            awaitCancellation()
        }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { true }, { true })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            loader.onPageSelected(pages[1])
            setOf(lookups.receive(), lookups.receive()) shouldBe setOf(1, 2)
            pages[1].status shouldBe Page.State.LoadPage
            pages[2].status shouldBe Page.State.LoadPage
        } finally {
            loader.recycle()
        }
    }

    @Test
    fun givesComixSeekToTheNewSelectionEvenWhenTheOldPageIsNearby() = runTest(timeout = 10.seconds) {
        val chapter = ReaderChapter(Chapter.create())
        val lookups = Channel<Int>(Channel.UNLIMITED)
        coEvery { cache.getPageList(any()) } returns List(4) { Page(it, url = "/chapter") }
        coEvery { source.getImageUrl(any()) } coAnswers {
            lookups.send(firstArg<Page>().index)
            awaitCancellation()
        }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { true }, { true })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            loader.onPageSelected(pages[0])
            lookups.receive() shouldBe 0
            loader.onPageSelected(pages[1])
            lookups.receive() shouldBe 1
        } finally {
            loader.recycle()
        }
    }

    @Test
    fun serializesComixUrlDiscoveryWhileAllowingDownloadsToOverlap() = runTest {
        val chapter = ReaderChapter(Chapter.create())
        val firstIndex = java.util.concurrent.atomic.AtomicInteger(-1)
        val firstUrlStarted = CompletableDeferred<Int>()
        val releaseFirstUrl = CompletableDeferred<Unit>()
        val nextUrlStarted = CompletableDeferred<Unit>()
        val firstDownloadStarted = CompletableDeferred<Unit>()
        coEvery { cache.getPageList(any()) } returns List(3) { Page(it, url = "/chapter") }
        coEvery { cache.acquireImage(any()) } returns null
        coEvery { source.getImageUrl(any()) } coAnswers {
            val index = firstArg<Page>().index
            if (firstIndex.compareAndSet(-1, index)) {
                firstUrlStarted.complete(index)
                releaseFirstUrl.await()
            } else {
                nextUrlStarted.complete(Unit)
            }
            "image-$index"
        }
        coEvery { source.getImage(any()) } coAnswers {
            if (firstArg<Page>().index == firstIndex.get()) {
                firstDownloadStarted.complete(Unit)
            }
            awaitCancellation()
        }
        val loader = HttpPageLoader(chapter, source, cache, backgroundScope, { true }, { true })

        try {
            val pages = loader.getPages()
            chapter.state = ReaderChapter.State.Loaded(pages)
            pages[0].status = Page.State.Ready
            loader.onPageSelected(pages[0])
            val first = firstUrlStarted.await()
            val other = if (first == 1) 2 else 1
            pages[other].statusFlow.first { it == Page.State.LoadPage }

            coVerify(exactly = 1) { source.getImageUrl(any()) }
            releaseFirstUrl.complete(Unit)
            firstDownloadStarted.await()
            nextUrlStarted.await()
            pages[first].status shouldBe Page.State.DownloadImage
        } finally {
            loader.recycle()
        }
    }
}
