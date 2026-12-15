package tachiyomi.domain.manga.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount

interface MangaRepository {

    suspend fun getMangaById(id: Long): Manga

    suspend fun getMangaByIds(ids: Collection<Long>): List<Manga>

    fun getMangaByIdAsFlow(id: Long): Flow<Manga>

    fun getMangaByIdsAsFlow(ids: Collection<Long>): Flow<List<Manga>>

    suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga?

    suspend fun getMangaByUrlsAndSourceId(urls: Collection<String>, sourceId: Long): List<Manga>

    fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?>

    suspend fun getFavorites(): List<Manga>

    suspend fun getReadMangaNotInLibrary(): List<Manga>

    suspend fun getLibraryManga(): List<LibraryManga>

    suspend fun getLibraryMangaForUpdate(
        includedCategories: List<Long>,
        excludedCategories: List<Long>,
    ): List<LibraryManga>

    suspend fun getLibraryMangaForUpdateByCategory(categoryId: Long): List<LibraryManga>

    suspend fun getLibraryMangaForUpdateByIds(mangaIds: List<Long>): List<LibraryManga>

    fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>>

    suspend fun getHiddenLibraryMangaIds(categoryIds: List<Long>): Set<Long>

    fun getHiddenLibraryMangaIdsAsFlow(categoryIds: List<Long>): Flow<Set<Long>>

    fun getHiddenLibrarySourceIdsAsFlow(categoryIds: List<Long>): Flow<Set<Long>>

    fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>>

    suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount>

    suspend fun getUpcomingManga(
        statuses: Set<MangaStatus>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>>

    suspend fun resetViewerFlags(): Boolean

    suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean)

    suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>)

    suspend fun setMangaCategories(mangaCategories: Map<Long, List<Long>>)

    suspend fun getExcludedScanlators(mangaId: Long): Set<String>

    suspend fun getExcludedScanlatorsByMangaIds(mangaIds: List<Long>): Map<Long, List<String>>

    fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>>

    suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>)

    suspend fun update(update: MangaUpdate): Boolean

    suspend fun updateRemote(update: MangaRemoteUpdate): Boolean

    suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean

    suspend fun insertNetworkManga(manga: List<Manga>): List<Manga>
}
