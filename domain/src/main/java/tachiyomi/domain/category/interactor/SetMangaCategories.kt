package tachiyomi.domain.category.interactor

import dev.zacsweers.metro.Inject
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.repository.MangaRepository

@Inject
class SetMangaCategories(
    private val mangaRepository: MangaRepository,
) {

    suspend fun await(mangaId: Long, categoryIds: List<Long>) {
        try {
            mangaRepository.setMangaCategories(mangaId, categoryIds)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    suspend fun await(mangaCategories: Map<Long, List<Long>>) {
        if (mangaCategories.isEmpty()) return
        try {
            mangaRepository.setMangaCategories(mangaCategories)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
}
