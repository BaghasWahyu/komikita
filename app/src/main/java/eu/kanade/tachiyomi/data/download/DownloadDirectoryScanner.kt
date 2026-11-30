package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.storage.nameWithoutExtension

/**
 * Incremental filesystem scanner for download directories.
 *
 * Uses each manga directory's `lastModified` timestamp (`mtime`) to skip `listFiles()` calls on
 * unchanged folders during periodic cache renewals, with a racy-clean guard for coarse (1–2 s)
 * filesystem timestamps and an automatic full-scan fallback whenever `mtime <= 0`.
 */
internal object DownloadDirectoryScanner {
    // Filesystems like FAT32 and some SAF providers have 1–2 second timestamp granularity.
    internal const val MTIME_GRANULARITY_GUARD_MS = 2_000L

    internal fun canReuseCachedChapters(
        previousDir: UniFile?,
        previousLastModified: Long,
        currentDir: UniFile,
        currentLastModified: Long,
        nowMillis: Long,
    ): Boolean {
        if (previousDir == null || previousLastModified <= 0L || currentLastModified <= 0L) return false
        if (previousLastModified != currentLastModified) return false
        if (previousDir.uri != currentDir.uri) return false
        return nowMillis - currentLastModified > MTIME_GRANULARITY_GUARD_MS
    }

    internal fun listChapterDirNames(mangaDir: UniFile): Set<String> {
        val files = mangaDir.listFiles() ?: return emptySet()
        val result = HashSet<String>(files.size)
        for (file in files) {
            val name = file.name ?: continue
            when {
                // Ignore incomplete downloads
                name.endsWith(Downloader.TMP_DIR_SUFFIX) -> Unit
                // Folder of images
                file.isDirectory -> result.add(name)
                // CBZ files
                file.isFile && file.extension == "cbz" -> file.nameWithoutExtension?.let(result::add)
                // Anything else is irrelevant
                else -> Unit
            }
        }
        return result
    }
}
