package eu.kanade.tachiyomi.data.download

import android.net.Uri
import com.hippo.unifile.UniFile
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.system.measureNanoTime

class DownloadDirectoryScannerTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `reuses cached chapters only when uri and mtime match outside granularity guard`() {
        val uri1 = mockk<Uri>()
        val uri2 = mockk<Uri>()
        val prevDir = mockk<UniFile> { every { uri } returns uri1 }
        val sameDir = mockk<UniFile> { every { uri } returns uri1 }
        val otherDir = mockk<UniFile> { every { uri } returns uri2 }

        val oldMtime = 10_000L
        val safeNow = oldMtime + DownloadDirectoryScanner.MTIME_GRANULARITY_GUARD_MS + 1L
        val racyNow = oldMtime + DownloadDirectoryScanner.MTIME_GRANULARITY_GUARD_MS

        // Safe reuse when mtime matches and is older than the 2s granularity guard.
        DownloadDirectoryScanner.canReuseCachedChapters(
            previousDir = prevDir,
            previousLastModified = oldMtime,
            currentDir = sameDir,
            currentLastModified = oldMtime,
            nowMillis = safeNow,
        ) shouldBe true

        // Racy-clean guard: modified within last 2 seconds -> must rescan.
        DownloadDirectoryScanner.canReuseCachedChapters(
            previousDir = prevDir,
            previousLastModified = oldMtime,
            currentDir = sameDir,
            currentLastModified = oldMtime,
            nowMillis = racyNow,
        ) shouldBe false

        // Modified folder -> must rescan.
        DownloadDirectoryScanner.canReuseCachedChapters(
            previousDir = prevDir,
            previousLastModified = oldMtime,
            currentDir = sameDir,
            currentLastModified = oldMtime + 500L,
            nowMillis = safeNow + 500L,
        ) shouldBe false

        // Unknown/zero mtime (e.g. exotic SAF provider) -> must rescan.
        DownloadDirectoryScanner.canReuseCachedChapters(
            previousDir = prevDir,
            previousLastModified = 0L,
            currentDir = sameDir,
            currentLastModified = 0L,
            nowMillis = safeNow,
        ) shouldBe false

        // Different URI -> must rescan.
        DownloadDirectoryScanner.canReuseCachedChapters(
            previousDir = prevDir,
            previousLastModified = oldMtime,
            currentDir = otherDir,
            currentLastModified = oldMtime,
            nowMillis = safeNow,
        ) shouldBe false
    }

    @Test
    fun `listChapterDirNames keeps folders and cbz files while ignoring tmp and non-cbz files`() {
        val mangaFolder = File(tempDir, "MangaA").apply { mkdirs() }
        File(mangaFolder, "Ch. 1").mkdir()
        File(mangaFolder, "Ch. 2${Downloader.TMP_DIR_SUFFIX}").mkdir()
        File(mangaFolder, "Ch. 3.cbz").writeText("zip")
        File(mangaFolder, "cover.jpg").writeText("img")
        File(mangaFolder, ".nomedia").writeText("")

        val mangaUniFile = UniFile.fromFile(mangaFolder)!!
        DownloadDirectoryScanner.listChapterDirNames(mangaUniFile) shouldContainExactlyInAnyOrder
            setOf("Ch. 1", "Ch. 3")
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KOMIKITA_BENCHMARK_OUTPUT", matches = ".+")
    fun benchmarkIncrementalMtimeRenewal() {
        val mangaCount = 200
        val chaptersPerManga = 30
        val oldMtime = System.currentTimeMillis() - 60_000L
        val mangaDirs = List(mangaCount) { m ->
            val dir = File(tempDir, "Manga_$m").apply { mkdirs() }
            for (c in 1..chaptersPerManga) {
                File(dir, "Ch_$c").mkdir()
            }
            dir.setLastModified(oldMtime)
            val fakeUri = mockk<Uri>()
            spyk(UniFile.fromFile(dir)!!) { every { uri } returns fakeUri }
        }

        // Seed previous cache snapshot.
        val cached = mangaDirs.associate { dir ->
            dir.uri to (dir to Pair(DownloadDirectoryScanner.listChapterDirNames(dir), dir.lastModified()))
        }

        // Simulate 1 out of 200 manga folders modified since last renewal.
        val changedFile = File(tempDir, "Manga_0")
        File(changedFile, "Ch_new").mkdir()
        changedFile.setLastModified(oldMtime + 10_000L)
        val scanNow = System.currentTimeMillis()

        fun fullScan(): Int {
            var total = 0
            for (dir in mangaDirs) {
                total += DownloadDirectoryScanner.listChapterDirNames(dir).size
            }
            return total
        }

        fun incrementalScan(): Int {
            var total = 0
            for (dir in mangaDirs) {
                val mtime = dir.lastModified()
                val prev = cached[dir.uri]
                val chapters = if (prev != null && DownloadDirectoryScanner.canReuseCachedChapters(
                        previousDir = prev.first,
                        previousLastModified = prev.second.second,
                        currentDir = dir,
                        currentLastModified = mtime,
                        nowMillis = scanNow,
                    )
                ) {
                    prev.second.first
                } else {
                    DownloadDirectoryScanner.listChapterDirNames(dir)
                }
                total += chapters.size
            }
            return total
        }

        // Verify exact chapter count parity.
        incrementalScan() shouldBe fullScan()

        repeat(3) {
            fullScan()
            incrementalScan()
        }

        val fullTimes = LongArray(9)
        val incTimes = LongArray(9)
        repeat(9) { i ->
            fullTimes[i] = measureNanoTime { sink = fullScan() }
            incTimes[i] = measureNanoTime { sink = incrementalScan() }
        }
        fullTimes.sort()
        incTimes.sort()

        val output = File(System.getenv("KOMIKITA_BENCHMARK_OUTPUT"), "download-cache-mtime.csv")
        output.parentFile?.mkdirs()
        output.writeText(
            "manga,chapters_per_manga,full_median_ms,incremental_median_ms\n" +
                "$mangaCount,$chaptersPerManga,${fullTimes[4] / 1_000_000.0},${incTimes[4] / 1_000_000.0}\n",
        )
    }

    companion object {
        @Volatile
        private var sink: Int = 0
    }
}
