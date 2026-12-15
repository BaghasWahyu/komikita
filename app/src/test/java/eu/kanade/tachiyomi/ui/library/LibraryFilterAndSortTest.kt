package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.compareToWithCollator
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.random.Random
import kotlin.system.measureNanoTime

class LibraryFilterAndSortTest {

    @Test
    fun `filterItems returns same list when no filters are active`() {
        val engine = LibraryFilterAndSort()
        val items = listOf(item(1L, "Alpha"), item(2L, "Beta"))

        val filtered = engine.filterItems(
            items = items,
            trackMap = emptyMap(),
            trackingFilter = emptyMap(),
            filterDownloaded = TriState.DISABLED,
            filterUnread = TriState.DISABLED,
            filterStarted = TriState.DISABLED,
            filterBookmarked = TriState.DISABLED,
            filterCompleted = TriState.DISABLED,
            filterIntervalCustom = TriState.DISABLED,
            skipOutsideReleasePeriod = false,
            globalFilterDownloaded = false,
        )

        filtered shouldBeSameInstanceAs items
    }

    @Test
    fun `bitmask filter matches all boolean flags and tracker combinations including overflow ids`() {
        val engine = LibraryFilterAndSort()
        val items = listOf(
            item(1L, "DownloadedUnread", downloadCount = 3, totalChapters = 10, readCount = 2, bookmarkCount = 1),
            item(2L, "LocalCompleted", isLocal = true, totalChapters = 5, readCount = 5, status = SManga.COMPLETED),
            item(3L, "CustomInterval", downloadCount = 1, totalChapters = 4, readCount = 0, fetchInterval = -2),
            item(4L, "Untracked", downloadCount = 2, totalChapters = 4, readCount = 0),
        )
        val trackMap = mapOf(
            1L to listOf(track(1L, 1L), track(1L, 100L)),
            2L to listOf(track(2L, 2L)),
            3L to listOf(track(3L, 1L), track(3L, 2L)),
        )

        // Downloaded + Unread + Started + Bookmarked
        engine.filterItems(
            items = items,
            trackMap = trackMap,
            trackingFilter = emptyMap(),
            filterDownloaded = TriState.ENABLED_IS,
            filterUnread = TriState.ENABLED_IS,
            filterStarted = TriState.ENABLED_IS,
            filterBookmarked = TriState.ENABLED_IS,
            filterCompleted = TriState.ENABLED_NOT,
            filterIntervalCustom = TriState.DISABLED,
            skipOutsideReleasePeriod = false,
            globalFilterDownloaded = false,
        ).map { it.id } shouldContainExactly listOf(1L)

        // Custom interval filter ignored when skipOutsideReleasePeriod is false, applied when true.
        engine.filterItems(
            items = items,
            trackMap = trackMap,
            trackingFilter = emptyMap(),
            filterDownloaded = TriState.DISABLED,
            filterUnread = TriState.DISABLED,
            filterStarted = TriState.DISABLED,
            filterBookmarked = TriState.DISABLED,
            filterCompleted = TriState.DISABLED,
            filterIntervalCustom = TriState.ENABLED_IS,
            skipOutsideReleasePeriod = false,
            globalFilterDownloaded = false,
        ).map { it.id } shouldContainExactly listOf(1L, 2L, 3L, 4L)

        engine.filterItems(
            items = items,
            trackMap = trackMap,
            trackingFilter = emptyMap(),
            filterDownloaded = TriState.DISABLED,
            filterUnread = TriState.DISABLED,
            filterStarted = TriState.DISABLED,
            filterBookmarked = TriState.DISABLED,
            filterCompleted = TriState.DISABLED,
            filterIntervalCustom = TriState.ENABLED_IS,
            skipOutsideReleasePeriod = true,
            globalFilterDownloaded = false,
        ).map { it.id } shouldContainExactly listOf(3L)

        // Track filter: include tracker 1, exclude tracker 2 -> only item 1 matches (item 3 has tracker 2).
        engine.filterItems(
            items = items,
            trackMap = trackMap,
            trackingFilter = mapOf(1L to TriState.ENABLED_IS, 2L to TriState.ENABLED_NOT),
            filterDownloaded = TriState.DISABLED,
            filterUnread = TriState.DISABLED,
            filterStarted = TriState.DISABLED,
            filterBookmarked = TriState.DISABLED,
            filterCompleted = TriState.DISABLED,
            filterIntervalCustom = TriState.DISABLED,
            skipOutsideReleasePeriod = false,
            globalFilterDownloaded = false,
        ).map { it.id } shouldContainExactly listOf(1L)

        // Overflow tracker id (> 63): include 100L matches only item 1.
        engine.filterItems(
            items = items,
            trackMap = trackMap,
            trackingFilter = mapOf(100L to TriState.ENABLED_IS),
            filterDownloaded = TriState.DISABLED,
            filterUnread = TriState.DISABLED,
            filterStarted = TriState.DISABLED,
            filterBookmarked = TriState.DISABLED,
            filterCompleted = TriState.DISABLED,
            filterIntervalCustom = TriState.DISABLED,
            skipOutsideReleasePeriod = false,
            globalFilterDownloaded = false,
        ).map { it.id } shouldContainExactly listOf(1L)
    }

    @Test
    fun `schwartzian alphabetical sort matches collator order for ascending and descending`() {
        val engine = LibraryFilterAndSort()
        val titles = listOf("éclair", "Beta", "alpha", "Étoile", "delta", "Cafe", "café", "Zebra")
        val items = titles.mapIndexed { idx, title -> item(idx.toLong() + 1, title, categories = listOf(1L)) }

        for (direction in listOf(LibrarySort.Direction.Ascending, LibrarySort.Direction.Descending)) {
            val category = Category(1L, "Main", 0L, LibrarySort(LibrarySort.Type.Alphabetical, direction).flag)
            val actual = engine.groupAndSort(
                items = items,
                categories = listOf(category),
                showSystemCategory = false,
                preserveOrder = false,
                trackMap = emptyMap(),
                randomSortSeed = 0,
                trackersProvider = { emptyList() },
            )[category]!!.map { it.libraryManga.manga.title }

            val baseComparator = Comparator<LibraryItem> { a, b ->
                a.libraryManga.manga.title.compareToWithCollator(b.libraryManga.manga.title)
            }
            val expected = items
                .sortedWith(
                    if (direction ==
                        LibrarySort.Direction.Ascending
                    ) {
                        baseComparator
                    } else {
                        baseComparator.reversed()
                    },
                )
                .map { it.libraryManga.manga.title }

            actual shouldContainExactly expected
        }
    }

    @Test
    fun `unread count keeps zero unread last in both directions and breaks ties alphabetically`() {
        val engine = LibraryFilterAndSort()
        val items = listOf(
            item(1L, "Zeta", totalChapters = 5, readCount = 5, categories = listOf(1L)), // 0 unread
            item(2L, "Beta", totalChapters = 10, readCount = 5, categories = listOf(1L)), // 5 unread
            item(3L, "Alpha", totalChapters = 10, readCount = 5, categories = listOf(1L)), // 5 unread (tie)
            item(4L, "Gamma", totalChapters = 10, readCount = 8, categories = listOf(1L)), // 2 unread
            item(5L, "Aardvark", totalChapters = 3, readCount = 3, categories = listOf(1L)), // 0 unread (tie)
        )

        val ascCat =
            Category(1L, "Main", 0L, LibrarySort(LibrarySort.Type.UnreadCount, LibrarySort.Direction.Ascending).flag)
        engine.groupAndSort(items, listOf(ascCat), false, false, emptyMap(), 0) { emptyList() }[ascCat]!!
            .map { it.id } shouldContainExactly listOf(4L, 3L, 2L, 5L, 1L)

        val descCat =
            Category(1L, "Main", 0L, LibrarySort(LibrarySort.Type.UnreadCount, LibrarySort.Direction.Descending).flag)
        engine.groupAndSort(items, listOf(descCat), false, false, emptyMap(), 0) { emptyList() }[descCat]!!
            .map { it.id } shouldContainExactly listOf(3L, 2L, 4L, 5L, 1L)
    }

    @Test
    fun `preserveOrder keeps semantic search ranking intact`() {
        val engine = LibraryFilterAndSort()
        val items = listOf(
            item(3L, "Zebra", categories = listOf(1L)),
            item(1L, "Alpha", categories = listOf(1L)),
            item(2L, "Middle", categories = listOf(1L)),
        )
        val cat =
            Category(1L, "Main", 0L, LibrarySort(LibrarySort.Type.Alphabetical, LibrarySort.Direction.Ascending).flag)

        engine.groupAndSort(items, listOf(cat), false, true, emptyMap(), 0) { emptyList() }[cat]!!
            .map { it.id } shouldContainExactly listOf(3L, 1L, 2L)
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KOMIKITA_BENCHMARK_OUTPUT", matches = ".+")
    fun benchmarkSortAndFilter() {
        val rng = Random(7)
        val count = 3_000
        val category =
            Category(1L, "All", 0L, LibrarySort(LibrarySort.Type.Alphabetical, LibrarySort.Direction.Ascending).flag)
        val items = List(count) { idx ->
            item(
                id = idx.toLong() + 1,
                title = "Manga ${(0..9999).random(rng)} ${if (idx % 5 == 0) "Édition" else "Volume"} $idx",
                downloadCount = idx % 3,
                totalChapters = 20,
                readCount = (idx % 21).toLong(),
                bookmarkCount = (idx % 2).toLong(),
                status = if (idx % 4 == 0) SManga.COMPLETED else SManga.ONGOING,
                categories = listOf(1L),
            )
        }
        val trackMap = items.associate { it.id to listOf(track(it.id, (it.id % 5) + 1)) }
        val trackingFilter = mapOf(1L to TriState.ENABLED_IS, 2L to TriState.ENABLED_NOT)
        val engine = LibraryFilterAndSort()

        fun legacyFilterAndSort(): List<LibraryItem> {
            val excluded = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_NOT) it.key else null }
            val included = trackingFilter.mapNotNull { if (it.value == TriState.ENABLED_IS) it.key else null }
            val filtered = items.filter { item ->
                (item.isLocal || item.downloadCount > 0) &&
                    item.libraryManga.unreadCount > 0 &&
                    item.libraryManga.manga.status != tachiyomi.domain.manga.model.MangaStatus.Completed &&
                    run {
                        val ids = trackMap[item.id].orEmpty().map { it.trackerId }
                        ids.none { it in excluded } && ids.any { it in included }
                    }
            }
            val byId = filtered.associateBy { it.id }
            val groupedIds = filtered.map { it.id }
            val sortedIds = groupedIds.mapNotNull { byId[it] }
                .sortedWith { a, b ->
                    a.libraryManga.manga.title.compareToWithCollator(b.libraryManga.manga.title)
                }
                .map { it.id }
            return sortedIds.mapNotNull { byId[it] }
        }

        fun optimizedFilterAndSort(): List<LibraryItem> {
            val filtered = engine.filterItems(
                items = items,
                trackMap = trackMap,
                trackingFilter = trackingFilter,
                filterDownloaded = TriState.ENABLED_IS,
                filterUnread = TriState.ENABLED_IS,
                filterStarted = TriState.DISABLED,
                filterBookmarked = TriState.DISABLED,
                filterCompleted = TriState.ENABLED_NOT,
                filterIntervalCustom = TriState.DISABLED,
                skipOutsideReleasePeriod = false,
                globalFilterDownloaded = false,
            )
            return engine.groupAndSort(filtered, listOf(category), false, false, trackMap, 0) {
                emptyList()
            }[category]!!
        }

        // Verify identical output before benchmarking.
        optimizedFilterAndSort().map { it.id } shouldContainExactly legacyFilterAndSort().map { it.id }

        repeat(10) {
            legacyFilterAndSort()
            optimizedFilterAndSort()
        }

        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        bean.isThreadAllocatedMemoryEnabled = true
        val legacyTimes = LongArray(15)
        val optTimes = LongArray(15)
        val legacyBytes = LongArray(15)
        val optBytes = LongArray(15)

        repeat(15) { i ->
            val b0 = bean.getThreadAllocatedBytes(Thread.currentThread().threadId())
            legacyTimes[i] = measureNanoTime { sink = legacyFilterAndSort() }
            legacyBytes[i] = bean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - b0

            val b1 = bean.getThreadAllocatedBytes(Thread.currentThread().threadId())
            optTimes[i] = measureNanoTime { sink = optimizedFilterAndSort() }
            optBytes[i] = bean.getThreadAllocatedBytes(Thread.currentThread().threadId()) - b1
        }
        legacyTimes.sort()
        optTimes.sort()
        legacyBytes.sort()
        optBytes.sort()

        val output = File(System.getenv("KOMIKITA_BENCHMARK_OUTPUT"), "library-filter-sort.csv")
        output.parentFile?.mkdirs()
        output.writeText(
            "items,legacy_median_ms,optimized_median_ms,legacy_allocated_bytes,optimized_allocated_bytes\n" +
                "$count,${legacyTimes[7] / 1_000_000.0},${optTimes[7] / 1_000_000.0},${legacyBytes[7]},${optBytes[7]}\n",
        )
    }

    private fun item(
        id: Long,
        title: String,
        downloadCount: Int = 0,
        isLocal: Boolean = false,
        totalChapters: Long = 10,
        readCount: Long = 0,
        bookmarkCount: Long = 0,
        status: Int = SManga.ONGOING,
        fetchInterval: Int = 0,
        categories: List<Long> = listOf(0L),
    ): LibraryItem {
        val manga = Manga.create().copy(
            id = id,
            title = title,
            status = tachiyomi.domain.manga.model.MangaStatus.fromCode(status),
            fetchInterval = fetchInterval,
        )
        val libraryManga = LibraryManga(
            manga = manga,
            categories = categories,
            totalChapters = totalChapters,
            readCount = readCount,
            bookmarkCount = bookmarkCount,
            latestUpload = null,
            chapterFetchedAt = null,
            lastRead = null,
        )
        return LibraryItem(
            libraryManga = libraryManga,
            downloadCount = downloadCount,
            unreadCount = libraryManga.unreadCount,
            isLocal = isLocal,
            sourceName = "Test",
            sourceLanguage = "en",
            badges = LibraryItem.Badges(
                downloadCount = downloadCount,
                unreadCount = libraryManga.unreadCount,
                isLocal = isLocal,
                sourceLanguage = "en",
            ),
        )
    }

    private fun track(mangaId: Long, trackerId: Long) = Track(
        id = mangaId * 100 + trackerId,
        mangaId = mangaId,
        trackerId = trackerId,
        remoteId = mangaId,
        libraryId = null,
        title = "",
        lastChapterRead = 0.0,
        totalChapters = 0,
        status = 0,
        score = 0.0,
        remoteUrl = "",
        startDate = null,
        finishDate = null,
        private = false,
    )

    companion object {
        @Volatile
        private var sink: Any? = null
    }
}
