package mihon.domain.source.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
) {
    suspend operator fun invoke(
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            updateDetails = updateDetails,
            updateChapters = updateChapters,
            manualFetch = manualFetch,
            fetchWindow = fetchWindow,
        )
    }

    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        updateDetails: Boolean = false,
        updateChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<Instant>? = null,
    ): Result<RemoteMangaUpdate> = withContext(Dispatchers.IO) {
        try {
            val dbChapters = chapterRepository.getChapterByMangaId(manga.id)
            val chapters = dbChapters
                .sortedBy { it.sourceOrder }
                .map(Chapter::toSChapter)
            // A combined request can hold up the details until the first chapter list finishes loading.
            val earlyDetails = if (updateDetails && updateChapters && chapters.isEmpty()) {
                try {
                    source.getMangaUpdate(manga.toSManga(), chapters, fetchDetails = true, fetchChapters = false).manga
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The combined request may still work if the details-only request failed.
                    logcat(LogPriority.WARN, e) { "Could not fetch manga details before chapters" }
                    null
                }
            } else {
                null
            }
            val savedDetails = if (earlyDetails != null && awaitUpdateFromSource(manga, earlyDetails, manualFetch)) {
                mangaRepository.getMangaById(manga.id)
            } else {
                null
            }
            val currentManga = savedDetails ?: manga
            val sourceManga = currentManga.toSManga().apply {
                if (savedDetails != null) update_strategy = currentManga.updateStrategy
            }
            val update = source.getMangaUpdate(
                manga = sourceManga,
                chapters = chapters,
                fetchDetails = savedDetails == null,
                fetchChapters = updateChapters,
            )
            val remoteManga = if (updateDetails && savedDetails == null) {
                update.manga
            } else {
                currentManga.toSManga().apply { memo = update.manga.memo }
            }
            awaitUpdateFromSource(currentManga, remoteManga, manualFetch && savedDetails == null)
            val newChapters = if (updateChapters) {
                syncChaptersWithSource.await(
                    rawSourceChapters = update.chapters,
                    manga = currentManga,
                    source = source,
                    manualFetch = manualFetch,
                    fetchWindow = fetchWindow,
                    dbChapters = dbChapters,
                )
            } else {
                emptyList()
            }
            val updatedManga = mangaRepository.getMangaById(manga.id)

            Result.success(RemoteMangaUpdate(manga = updatedManga, newChapters = newChapters))
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure(e)
        }
    }

    @IgnorableReturnValue
    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        manualFetch: Boolean,
    ): Boolean {
        val remoteTitle = remoteManga.title

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles.get())) {
                remoteTitle
            } else {
                null
            }

        val coverLastModified = when {
            // Never refresh covers if the url is empty to avoid "losing" existing covers
            remoteManga.thumbnail_url.isNullOrEmpty() -> null
            !manualFetch && localManga.thumbnailUrl == remoteManga.thumbnail_url -> null
            localManga.isLocal() -> Clock.System.now()
            localManga.hasCustomCover(coverCache) -> {
                coverCache.deleteFromCache(localManga, false)
                null
            }
            else -> {
                coverCache.deleteFromCache(localManga, false)
                Clock.System.now()
            }
        }

        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }

        val remoteUpdate = MangaRemoteUpdate(
            id = localManga.id,
            title = title,
            coverLastModified = coverLastModified,
            author = remoteManga.author,
            artist = remoteManga.artist,
            description = remoteManga.description,
            genre = remoteManga.getGenres(),
            thumbnailUrl = thumbnailUrl,
            status = remoteManga.status.toLong(),
            updateStrategy = remoteManga.update_strategy,
            initialized = true,
            memo = remoteManga.memo,
        )
        if (!remoteUpdate.hasChanges(localManga)) {
            return false
        }

        val success = mangaRepository.updateRemote(remoteUpdate)
        if (success && title != null && title != localManga.title) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }

    private fun MangaRemoteUpdate.hasChanges(local: Manga): Boolean {
        return (title != null && title != local.title) ||
            coverLastModified != null ||
            (author != null && author != local.author) ||
            (artist != null && artist != local.artist) ||
            (description != null && description != local.description) ||
            (genre != null && genre != local.genre) ||
            (thumbnailUrl != null && thumbnailUrl != local.thumbnailUrl) ||
            status != local.status ||
            updateStrategy != local.updateStrategy ||
            initialized != local.initialized ||
            memo != local.memo
    }
}
