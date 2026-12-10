package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.subscribeToList
import java.io.File
import java.util.Properties
import kotlin.system.measureNanoTime
import kotlin.time.Instant

class LibrarySummaryIvmTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: Database

    @BeforeEach
    fun setUp() {
        val props = Properties().apply { put("foreign_keys", "true") }
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, props)
        Database.Schema.synchronous().create(driver)
        database = DatabaseBindings.providesDatabase(driver)
    }

    @AfterEach
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `libraryView stays identical to full aggregate query across all mutations`() = runTest {
        // Insert a non-favorite manga first; library_summary should remain empty.
        val mangaId = insertManga(url = "/m1", title = "Manga 1", favoriteAt = null)
        insertChapter(mangaId, "/c1", scanlator = "ScanA", read = false, bookmark = false, upload = 100L, fetch = 1000L)
        insertChapter(mangaId, "/c2", scanlator = "ScanB", read = true, bookmark = true, upload = 200L, fetch = 2000L)
        countSummaryRows() shouldBe 0L
        assertLibraryViewMatchesOracle()

        // Favorite the manga -> trigger backfills summary.
        database.mangaQueries.update(
            userFavoriteAtSet = true,
            userFavoriteAt = Instant.fromEpochMilliseconds(5_000L),
            userNotes = null,
            userReaderFlags = null,
            userChapterFlags = null,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = null,
            stateCoverLastModified = null,
            id = mangaId,
        )
        countSummaryRows() shouldBe 1L
        assertLibraryViewMatchesOracle()

        // Insert chapter with newer upload & fetch, plus one with NULL upload.
        val c3 =
            insertChapter(
                mangaId,
                "/c3",
                scanlator = "ScanA",
                read = false,
                bookmark = true,
                upload = 300L,
                fetch = 3000L,
            )
        val c4 =
            insertChapter(mangaId, "/c4", scanlator = null, read = true, bookmark = false, upload = null, fetch = 2500L)
        assertLibraryViewMatchesOracle()

        // Mark c3 read and unbookmark, decrease fetch date from current max.
        database.chapterQueries.update(
            userRead = true,
            userBookmark = false,
            userLastPageRead = null,
            stateDateFetch = Instant.fromEpochMilliseconds(1500L),
            id = c3,
        )
        assertLibraryViewMatchesOracle()

        // Decrease c3 remote_date_upload from current max (300 -> 50).
        database.chapterQueries.updateRemote(
            remoteName = "Ch 3",
            remoteScanlator = "ScanA",
            remoteChapterNumber = 3.0,
            remoteOrder = 3L,
            remoteDateUpload = Instant.fromEpochMilliseconds(50L),
            remoteMemo = JsonObject(emptyMap()),
            id = c3,
        )
        assertLibraryViewMatchesOracle()

        // History upserts and resets.
        database.historyQueries.upsert(
            readAt = Instant.fromEpochMilliseconds(10_000L),
            readDuration = 60L,
            chapterId = c3,
        )
        assertLibraryViewMatchesOracle()
        database.historyQueries.upsert(
            readAt = Instant.fromEpochMilliseconds(20_000L),
            readDuration = 30L,
            chapterId = c4,
        )
        assertLibraryViewMatchesOracle()

        // Exclude ScanA -> chapters & lastRead must recompute.
        database.excluded_scanlatorQueries.insert(mangaId, "ScanA")
        assertLibraryViewMatchesOracle()

        // Change c4's scanlator to excluded ScanA -> moves out of included set.
        database.chapterQueries.updateRemote(
            remoteName = "Ch 4",
            remoteScanlator = "ScanA",
            remoteChapterNumber = 4.0,
            remoteOrder = 4L,
            remoteDateUpload = Instant.fromEpochMilliseconds(400L),
            remoteMemo = JsonObject(emptyMap()),
            id = c4,
        )
        assertLibraryViewMatchesOracle()

        // Remove excluded scanlator -> ScanA chapters return.
        database.excluded_scanlatorQueries.remove(mangaId, listOf("ScanA"))
        assertLibraryViewMatchesOracle()

        // Delete chapter c4 which currently holds max latestUpload AND max history read_at (FK cascade).
        database.chapterQueries.removeChaptersWithIds(listOf(c4))
        assertLibraryViewMatchesOracle()

        // Reset history on manga -> lastRead becomes null.
        database.historyQueries.resetHistoryByMangaId(mangaId)
        assertLibraryViewMatchesOracle()

        // Categories insert, delete, and category table cascade delete.
        database.categoryQueries.insert("Action", 0L)
        database.categoryQueries.insert("Fantasy", 0L)
        val userCats = database.categoryQueries.getUserCategoryIds().awaitAsList()
        database.manga_categoryQueries.insert(mangaId, userCats[0])
        database.manga_categoryQueries.insert(mangaId, userCats[1])
        assertLibraryViewMatchesOracle()

        database.categoryQueries.delete(userCats[0])
        assertLibraryViewMatchesOracle()

        // Unfavorite removes summary row cleanly.
        database.mangaQueries.update(
            userFavoriteAtSet = true,
            userFavoriteAt = null,
            userNotes = null,
            userReaderFlags = null,
            userChapterFlags = null,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = null,
            stateCoverLastModified = null,
            id = mangaId,
        )
        countSummaryRows() shouldBe 0L
        assertLibraryViewMatchesOracle()
    }

    @Test
    fun `reactive libraryView flow re-emits when chapter or history changes`() = runTest {
        val mangaId = insertManga(url = "/flow1", title = "Flow Manga", favoriteAt = 1000L)
        val ch1 =
            insertChapter(mangaId, "/f1", scanlator = null, read = false, bookmark = false, upload = 100L, fetch = 500L)

        val flow = database.libraryViewQueries.library(MangaMapper::mapLibraryManga).subscribeToList()
        val initial = flow.first()
        initial.single().readCount shouldBe 0L
        initial.single().lastRead shouldBe null

        database.chapterQueries.update(true, null, null, null, ch1)
        val afterRead = flow.first { it.single().readCount == 1L }
        afterRead.single().readCount shouldBe 1L

        val readTime = Instant.fromEpochMilliseconds(99_000L)
        database.historyQueries.upsert(readAt = readTime, readDuration = 120L, chapterId = ch1)
        val afterHistory = flow.first { it.single().lastRead == readTime }
        afterHistory.single().lastRead shouldBe readTime
    }

    @Test
    fun `query plan for libraryView does not scan chapter history or manga_category`() {
        val plan = queryPlan("SELECT * FROM libraryView")
        plan.lowercase().let { lower ->
            lower shouldNotContain "chapter"
            lower shouldNotContain "history"
            lower shouldNotContain "manga_category"
            lower shouldNotContain "excluded_scanlator"
        }
    }

    @Test
    fun `migration 23 backfills existing favorites and installs active triggers`() = runTest {
        // Recreate a v23 database by dropping v24 objects, populating data, then running 23.sqm.
        driver.execute(null, "DROP VIEW libraryView", 0)
        driver.execute(null, "DROP TABLE library_summary", 0)
        for (trigger in listOf(
            "library_summary_manga_insert",
            "library_summary_manga_favorite",
            "library_summary_manga_unfavorite",
            "library_summary_chapter_insert",
            "library_summary_chapter_update",
            "library_summary_chapter_scanlator_update",
            "library_summary_chapter_delete",
            "library_summary_history_insert",
            "library_summary_history_update",
            "library_summary_history_delete",
            "library_summary_excluded_scanlator_insert",
            "library_summary_excluded_scanlator_delete",
            "library_summary_manga_category_insert",
            "library_summary_manga_category_delete",
            "library_summary_category_delete",
        )) {
            driver.execute(null, "DROP TRIGGER IF EXISTS $trigger", 0)
        }
        driver.execute(null, "CREATE VIEW libraryView AS SELECT 1", 0)

        val favId = insertManga(url = "/mig1", title = "Fav", favoriteAt = 1_000L)
        val nonFavId = insertManga(url = "/mig2", title = "NonFav", favoriteAt = null)
        val ch1 =
            insertChapter(favId, "/mc1", scanlator = "Keep", read = true, bookmark = true, upload = 500L, fetch = 600L)
        insertChapter(favId, "/mc2", scanlator = "Skip", read = false, bookmark = false, upload = 900L, fetch = 900L)
        insertChapter(nonFavId, "/nc1", scanlator = null, read = false, bookmark = false, upload = 100L, fetch = 100L)
        database.excluded_scanlatorQueries.insert(favId, "Skip")
        database.historyQueries.upsert(
            readAt = Instant.fromEpochMilliseconds(7_777L),
            readDuration = 50L,
            chapterId = ch1,
        )

        // Execute migrations 23 -> 26 (23.sqm, 24.sqm, 25.sqm).
        Database.Schema.synchronous().migrate(driver, 23, 26)

        countSummaryRows() shouldBe 1L
        assertLibraryViewMatchesOracle()

        // Verify triggers work after migration.
        insertChapter(
            favId,
            "/mc3",
            scanlator = "Keep",
            read = false,
            bookmark = false,
            upload = 800L,
            fetch = 850L,
            chapterNumber = 2.0,
        )
        assertLibraryViewMatchesOracle()
    }

    @Test
    fun `counts unique chapter numbers across scan groups and preserves unnumbered chapters`() = runTest {
        val mangaId = insertManga(url = "/dup", title = "Multi Scan", favoriteAt = 1_000L)

        // Chapter 1 uploaded by two scan groups; only one is read.
        val ch1a =
            insertChapter(
                mangaId,
                "/c1a",
                "GroupA",
                read = true,
                bookmark = false,
                upload = 100L,
                fetch = 100L,
                chapterNumber = 1.0,
            )
        val ch1b =
            insertChapter(
                mangaId,
                "/c1b",
                "GroupB",
                read = false,
                bookmark = false,
                upload = 110L,
                fetch = 110L,
                chapterNumber = 1.0,
            )
        // Chapter 2 uploaded by two scan groups; neither is read.
        val ch2a =
            insertChapter(
                mangaId,
                "/c2a",
                "GroupA",
                read = false,
                bookmark = false,
                upload = 200L,
                fetch = 200L,
                chapterNumber = 2.0,
            )
        insertChapter(
            mangaId,
            "/c2b",
            "GroupB",
            read = false,
            bookmark = false,
            upload = 210L,
            fetch = 210L,
            chapterNumber = 2.0,
        )
        // Two unnumbered extras (-1.0) are counted individually.
        insertChapter(
            mangaId,
            "/ex1",
            "GroupA",
            read = true,
            bookmark = false,
            upload = 300L,
            fetch = 300L,
            chapterNumber = -1.0,
        )
        insertChapter(
            mangaId,
            "/ex2",
            "GroupB",
            read = false,
            bookmark = false,
            upload = 310L,
            fetch = 310L,
            chapterNumber = -1.0,
        )

        readLibraryViewRows().single().let {
            it.totalCount shouldBe 4L // ch1, ch2, ex1, ex2
            it.readCount shouldBe 2L // ch1, ex1
        }
        assertLibraryViewMatchesOracle()

        // Reading the second scan group for chapter 1 must not double-count readCount.
        database.chapterQueries.update(
            userRead = true,
            userBookmark = null,
            userLastPageRead = null,
            stateDateFetch = null,
            id = ch1b,
        )
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 4L
            it.readCount shouldBe 2L
        }
        assertLibraryViewMatchesOracle()

        // Unreading ch1a while ch1b is still read keeps readCount at 2.
        database.chapterQueries.update(
            userRead = false,
            userBookmark = null,
            userLastPageRead = null,
            stateDateFetch = null,
            id = ch1a,
        )
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 4L
            it.readCount shouldBe 2L
        }
        assertLibraryViewMatchesOracle()

        // Excluding GroupB removes ch1b (the only read ch1) and ex2 (unread), leaving ch1 unread, ch2 unread, ex1 read.
        database.excluded_scanlatorQueries.insert(mangaId, "GroupB")
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 3L // ch1, ch2, ex1
            it.readCount shouldBe 1L // ex1
        }
        assertLibraryViewMatchesOracle()

        // Re-including GroupB restores counts.
        database.excluded_scanlatorQueries.remove(mangaId, listOf("GroupB"))
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 4L
            it.readCount shouldBe 2L
        }
        assertLibraryViewMatchesOracle()

        // Deleting ch1b (the only read copy of ch1) decrements readCount but keeps totalCount (ch1a remains).
        database.chapterQueries.removeChaptersWithIds(listOf(ch1b))
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 4L
            it.readCount shouldBe 1L
        }
        assertLibraryViewMatchesOracle()

        // Changing ch2a's chapter number from 2.0 to 3.0 creates a new unique chapter.
        database.chapterQueries.updateRemote(
            remoteName = "Ch 3",
            remoteScanlator = "GroupA",
            remoteChapterNumber = 3.0,
            remoteOrder = 3L,
            remoteDateUpload = Instant.fromEpochMilliseconds(200L),
            remoteMemo = JsonObject(emptyMap()),
            id = ch2a,
        )
        readLibraryViewRows().single().let {
            it.totalCount shouldBe 5L // ch1, ch2, ch3, ex1, ex2
            it.readCount shouldBe 1L
        }
        assertLibraryViewMatchesOracle()
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KOMIKITA_BENCHMARK_OUTPUT", matches = ".+")
    fun benchmarkLibraryViewIvmVsAggregate() = runTest {
        val mangaCount = 500
        val chaptersPerManga = 200 // 100,000 total chapters

        database.transaction {
            for (m in 1..mangaCount) {
                val mangaId = insertMangaSync(
                    url = "/b/$m",
                    title = "Bench Manga $m",
                    favoriteAt = m.toLong() * 1000L,
                )
                for (c in 1..chaptersPerManga) {
                    insertChapterSync(
                        mangaId = mangaId,
                        url = "/b/$m/c$c",
                        read = c <= 100,
                        bookmark = c % 25 == 0,
                        upload = c.toLong() * 1000L,
                        fetch = c.toLong() * 1000L,
                    )
                }
            }
        }

        // Warmup
        repeat(3) {
            readLibraryViewRows()
            readOracleRows()
        }

        val ivmTimes = LongArray(11)
        val oracleTimes = LongArray(11)
        repeat(11) { i ->
            ivmTimes[i] = measureNanoTime { readLibraryViewRows() }
            oracleTimes[i] = measureNanoTime { readOracleRows() }
        }
        ivmTimes.sort()
        oracleTimes.sort()

        val output = File(System.getenv("KOMIKITA_BENCHMARK_OUTPUT"), "library-view-ivm.csv")
        output.parentFile?.mkdirs()
        output.writeText(
            "manga,chapters_per_manga,oracle_median_ms,ivm_median_ms\n" +
                "$mangaCount,$chaptersPerManga,${oracleTimes[5] / 1_000_000.0},${ivmTimes[5] / 1_000_000.0}\n",
        )
    }

    private suspend fun insertManga(url: String, title: String, favoriteAt: Long?): Long {
        return database.mangaQueries.insertReturningId(
            sourceId = 1L,
            remoteUrl = url,
            remoteTitle = title,
            remoteAuthor = null,
            remoteArtist = null,
            remoteDescription = null,
            remoteGenre = null,
            remoteStatus = 0L,
            remoteCover = null,
            remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            remoteMemo = JsonObject(emptyMap()),
            userFavoriteAt = favoriteAt?.let { Instant.fromEpochMilliseconds(it) },
            userNotes = "",
            userReaderFlags = 0L,
            userChapterFlags = 0L,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = 0L,
            stateCoverLastModified = null,
            stateInitialized = true,
        ).awaitAsOne()
    }

    private fun insertMangaSync(url: String, title: String, favoriteAt: Long?): Long {
        driver.execute(
            null,
            """
            INSERT INTO manga(
                source_id, remote_url, remote_title, remote_status, remote_update_strategy, remote_memo,
                user_favorite_at, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (1, ?, ?, 0, 0, X'7B7D', ?, '', 0, 0, 0, 1)
            """.trimIndent(),
            3,
        ) {
            bindString(0, url)
            bindString(1, title)
            bindLong(2, favoriteAt)
        }
        return driver.executeQuery(
            null,
            "SELECT last_insert_rowid()",
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0)!! else 0L) },
            0,
        ).value
    }

    private fun insertChapterSync(
        mangaId: Long,
        url: String,
        read: Boolean,
        bookmark: Boolean,
        upload: Long?,
        fetch: Long,
    ) {
        driver.execute(
            null,
            """
            INSERT INTO chapter(
                manga_id, remote_url, remote_name, remote_chapter_number, remote_date_upload,
                remote_order, remote_memo, user_read, user_bookmark, user_last_page_read, state_date_fetch
            ) VALUES (?, ?, ?, 1.0, ?, 1, X'7B7D', ?, ?, 0, ?)
            """.trimIndent(),
            7,
        ) {
            bindLong(0, mangaId)
            bindString(1, url)
            bindString(2, url)
            bindLong(3, upload)
            bindLong(4, if (read) 1L else 0L)
            bindLong(5, if (bookmark) 1L else 0L)
            bindLong(6, fetch)
        }
    }

    private suspend fun insertChapter(
        mangaId: Long,
        url: String,
        scanlator: String?,
        read: Boolean,
        bookmark: Boolean,
        upload: Long?,
        fetch: Long,
        chapterNumber: Double = 1.0,
    ): Long {
        return database.chapterQueries.insertReturningId(
            mangaId = mangaId,
            remoteUrl = url,
            remoteName = url,
            remoteScanlator = scanlator,
            remoteChapterNumber = chapterNumber,
            remoteDateUpload = upload?.let { Instant.fromEpochMilliseconds(it) },
            remoteOrder = 1L,
            remoteMemo = JsonObject(emptyMap()),
            userRead = read,
            userBookmark = bookmark,
            userLastPageRead = 0,
            stateDateFetch = Instant.fromEpochMilliseconds(fetch),
        ).awaitAsOne()
    }

    private fun countSummaryRows(): Long {
        return driver.executeQuery(
            null,
            "SELECT count(*) FROM library_summary",
            { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0)!! else 0L) },
            0,
        ).value
    }

    private fun queryPlan(sql: String): String {
        return driver.executeQuery(
            null,
            "EXPLAIN QUERY PLAN $sql",
            { cursor ->
                val sb = StringBuilder()
                while (cursor.next().value) {
                    sb.appendLine(cursor.getString(3))
                }
                QueryResult.Value(sb.toString())
            },
            0,
        ).value
    }

    private data class SummaryRow(
        val id: Long,
        val totalCount: Long,
        val readCount: Long,
        val latestUpload: Long?,
        val chapterFetchedAt: Long?,
        val lastRead: Long?,
        val bookmarkCount: Long,
        val categories: Set<String>,
    )

    private fun readLibraryViewRows(): List<SummaryRow> {
        return driver.executeQuery(
            null,
            """
            SELECT id, totalCount, readCount, latestUpload, chapterFetchedAt, lastRead, bookmarkCount, categories
            FROM libraryView
            ORDER BY id
            """.trimIndent(),
            { cursor ->
                val rows = mutableListOf<SummaryRow>()
                while (cursor.next().value) {
                    rows.add(
                        SummaryRow(
                            id = cursor.getLong(0)!!,
                            totalCount = cursor.getLong(1)!!,
                            readCount = cursor.getLong(2)!!,
                            latestUpload = cursor.getLong(3),
                            chapterFetchedAt = cursor.getLong(4),
                            lastRead = cursor.getLong(5),
                            bookmarkCount = cursor.getLong(6)!!,
                            categories = cursor.getString(7)!!.split(",").toSet(),
                        ),
                    )
                }
                QueryResult.Value(rows)
            },
            0,
        ).value
    }

    private fun readOracleRows(): List<SummaryRow> {
        return driver.executeQuery(
            null,
            """
            SELECT
                M.id,
                coalesce(C.total, 0) AS totalCount,
                coalesce(C.readCount, 0) AS readCount,
                C.latestUpload,
                C.fetchedAt,
                CASE WHEN EXISTS (SELECT 0 FROM excluded_scanlator WHERE excluded_scanlator.manga_id = M.id)
                THEN (
                    SELECT history.read_at
                    FROM history
                    JOIN chapter ON chapter.id = history.chapter_id
                    WHERE history.manga_id = M.id
                    AND history.read_at IS NOT NULL
                    AND NOT EXISTS (
                        SELECT 0 FROM excluded_scanlator
                        WHERE excluded_scanlator.manga_id = M.id
                        AND excluded_scanlator.scanlator = chapter.remote_scanlator
                    )
                    ORDER BY history.read_at DESC
                    LIMIT 1
                )
                ELSE (SELECT max(history.read_at) FROM history WHERE history.manga_id = M.id)
                END AS lastRead,
                coalesce(C.bookmarkCount, 0) AS bookmarkCount,
                coalesce(MC.categories, '0') AS categories
            FROM manga M
            LEFT JOIN (
                SELECT
                    chapter.manga_id,
                    count(DISTINCT CASE WHEN chapter.remote_chapter_number >= 0 THEN chapter.remote_chapter_number END)
                        + coalesce(sum(CASE WHEN chapter.remote_chapter_number < 0 THEN 1 ELSE 0 END), 0) AS total,
                    count(DISTINCT CASE WHEN chapter.remote_chapter_number >= 0 AND chapter.user_read = 1 THEN chapter.remote_chapter_number END)
                        + coalesce(sum(CASE WHEN chapter.remote_chapter_number < 0 AND chapter.user_read = 1 THEN 1 ELSE 0 END), 0) AS readCount,
                    max(chapter.remote_date_upload) AS latestUpload,
                    max(chapter.state_date_fetch) AS fetchedAt,
                    sum(chapter.user_bookmark) AS bookmarkCount
                FROM chapter
                LEFT JOIN excluded_scanlator
                ON chapter.manga_id = excluded_scanlator.manga_id
                AND chapter.remote_scanlator = excluded_scanlator.scanlator
                WHERE excluded_scanlator.scanlator IS NULL
                AND chapter.manga_id IN (SELECT id FROM manga WHERE user_favorite_at IS NOT NULL)
                GROUP BY chapter.manga_id
            ) AS C ON M.id = C.manga_id
            LEFT JOIN (
                SELECT manga_id, group_concat(category_id) AS categories
                FROM manga_category
                WHERE manga_id IN (SELECT id FROM manga WHERE user_favorite_at IS NOT NULL)
                GROUP BY manga_id
            ) AS MC ON MC.manga_id = M.id
            WHERE M.user_favorite_at IS NOT NULL
            ORDER BY M.id
            """.trimIndent(),
            { cursor ->
                val rows = mutableListOf<SummaryRow>()
                while (cursor.next().value) {
                    rows.add(
                        SummaryRow(
                            id = cursor.getLong(0)!!,
                            totalCount = cursor.getLong(1)!!,
                            readCount = cursor.getLong(2)!!,
                            latestUpload = cursor.getLong(3),
                            chapterFetchedAt = cursor.getLong(4),
                            lastRead = cursor.getLong(5),
                            bookmarkCount = cursor.getLong(6)!!,
                            categories = cursor.getString(7)!!.split(",").toSet(),
                        ),
                    )
                }
                QueryResult.Value(rows)
            },
            0,
        ).value
    }

    private fun assertLibraryViewMatchesOracle() {
        readLibraryViewRows() shouldBe readOracleRows()
    }
}
