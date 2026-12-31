package mihon.feature.library

import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import mihon.domain.library.model.search.AndNode
import mihon.domain.library.model.search.ComparisonField
import mihon.domain.library.model.search.ComparisonQueryNode
import mihon.domain.library.model.search.EmptyQueryNode
import mihon.domain.library.model.search.FieldQueryNode
import mihon.domain.library.model.search.GeneralQueryNode
import mihon.domain.library.model.search.MangaField
import mihon.domain.library.model.search.NotNode
import mihon.domain.library.model.search.OrNode
import mihon.domain.library.model.search.QueryNode
import tachiyomi.source.local.LocalSource
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Instant

private const val TITLE_WEIGHT = 1.0
private const val AUTHOR_WEIGHT = 0.78
private const val ARTIST_WEIGHT = 0.75
private const val GENRE_WEIGHT = 0.70
private const val SOURCE_WEIGHT = 0.65
private const val METADATA_EXACT_SCORE = 0.55

internal data class RankedLibrarySearch(
    val items: List<LibraryItem>,
    val hasRelevanceSpread: Boolean,
)

fun QueryNode.matches(item: LibraryItem): Boolean = score(item) > 0.0

fun QueryNode.score(item: LibraryItem): Double {
    return when (this) {
        is AndNode -> {
            if (children.isEmpty()) return 1.0
            var sum = 0.0
            for (child in children) {
                val childScore = child.score(item)
                if (childScore <= 0.0) return 0.0
                sum += childScore
            }
            sum / children.size
        }
        is OrNode -> {
            var best = 0.0
            for (child in children) {
                val childScore = child.score(item)
                if (childScore > best) best = childScore
            }
            best
        }
        is NotNode -> if (child.matches(item)) 0.0 else 1.0
        is EmptyQueryNode -> 1.0
        is GeneralQueryNode -> scoreGeneral(item)
        is FieldQueryNode -> scoreField(item)
        is ComparisonQueryNode -> if (matches(item)) 1.0 else 0.0
    }
}

internal fun QueryNode.rank(items: List<LibraryItem>): RankedLibrarySearch {
    if (items.isEmpty()) return RankedLibrarySearch(emptyList(), hasRelevanceSpread = false)

    val scored = ArrayList<Pair<LibraryItem, Double>>(items.size)
    var minScore = Double.POSITIVE_INFINITY
    var maxScore = Double.NEGATIVE_INFINITY

    for (item in items) {
        val s = score(item)
        if (s > 0.0) {
            scored.add(item to s)
            if (s < minScore) minScore = s
            if (s > maxScore) maxScore = s
        }
    }

    if (scored.isEmpty()) {
        return RankedLibrarySearch(emptyList(), hasRelevanceSpread = false)
    }

    val hasSpread = scored.size > 1 && (maxScore - minScore) > 1e-6
    val result = if (hasSpread) {
        scored.sortByDescending { it.second }
        scored.map { it.first }
    } else {
        scored.map { it.first }
    }
    return RankedLibrarySearch(items = result, hasRelevanceSpread = hasSpread)
}

private fun GeneralQueryNode.scoreGeneral(item: LibraryItem): Double {
    val manga = item.libraryManga.manga
    var best = 0.0

    // Use when so each added field has to be handled explicitly
    for (field in MangaField.entries) {
        if (field.fieldOnly) continue

        val fieldScore = when (field) {
            MangaField.TITLE -> fuzzyScore(manga.title, value) * TITLE_WEIGHT
            MangaField.AUTHOR -> manga.author?.let { fuzzyScore(it, value) * AUTHOR_WEIGHT } ?: 0.0
            MangaField.ARTIST -> manga.artist?.let { fuzzyScore(it, value) * ARTIST_WEIGHT } ?: 0.0
            MangaField.DESCRIPTION -> {
                if (manga.description?.contains(value, ignoreCase = true) == true) METADATA_EXACT_SCORE else 0.0
            }
            MangaField.GENRE -> {
                var bestGenre = 0.0
                manga.genre?.forEach { genre ->
                    val s = fuzzyScore(genre, value) * GENRE_WEIGHT
                    if (s > bestGenre) bestGenre = s
                }
                bestGenre
            }
            MangaField.SOURCE -> {
                val localScore = if (value.equals("local", ignoreCase = true) && manga.source == LocalSource.ID) {
                    1.0
                } else {
                    0.0
                }
                max(fuzzyScore(item.sourceName, value), localScore) * SOURCE_WEIGHT
            }
            MangaField.NOTES -> {
                if (manga.notes.contains(value, ignoreCase = true)) METADATA_EXACT_SCORE else 0.0
            }

            // field-only queries; unreachable; added here to make `when` exhaustive
            MangaField.LANGUAGE, MangaField.SOURCE_ID -> error("How did we get here?")
        }
        if (fieldScore > best) best = fieldScore
    }

    return if (negated) {
        if (best > 0.0) 0.0 else 1.0
    } else {
        best
    }
}

private fun FieldQueryNode.scoreField(item: LibraryItem): Double {
    val manga = item.libraryManga.manga

    val rawScore = when (field) {
        MangaField.GENRE -> {
            if (value.isEmpty()) {
                if (manga.genre.isNullOrEmpty()) 1.0 else 0.0
            } else {
                var best = 0.0
                manga.genre?.forEach { genre ->
                    val s = fuzzyScore(genre, value)
                    if (s > best) best = s
                }
                best
            }
        }

        MangaField.SOURCE -> {
            if (value.isEmpty()) {
                if (item.sourceName.isEmpty()) 1.0 else 0.0
            } else {
                val localScore = if (value.equals("local", ignoreCase = true) && manga.source == LocalSource.ID) {
                    1.0
                } else {
                    0.0
                }
                max(fuzzyScore(item.sourceName, value), localScore)
            }
        }

        MangaField.SOURCE_ID -> {
            if (value.toLongOrNull()?.let { it == manga.source } == true) 1.0 else 0.0
        }

        else -> {
            val text = when (field) {
                MangaField.TITLE -> manga.title
                MangaField.AUTHOR -> manga.author
                MangaField.ARTIST -> manga.artist
                MangaField.DESCRIPTION -> manga.description
                MangaField.NOTES -> manga.notes
                MangaField.LANGUAGE -> item.sourceLanguage

                // unreachable; added here to make `when` exhaustive
                MangaField.GENRE, MangaField.SOURCE, MangaField.SOURCE_ID -> error("How did we get here?")
            }

            if (value.isEmpty()) {
                if (text.isNullOrEmpty()) 1.0 else 0.0
            } else if (field == MangaField.DESCRIPTION || field == MangaField.NOTES || field == MangaField.LANGUAGE) {
                if (text?.contains(value, ignoreCase = true) == true) 1.0 else 0.0
            } else {
                text?.let { fuzzyScore(it, value) } ?: 0.0
            }
        }
    }

    return if (negated) {
        if (rawScore > 0.0) 0.0 else 1.0
    } else {
        rawScore
    }
}

private fun fuzzyScore(text: String, query: String): Double =
    FuzzySearchMatcher.match(text, query)?.score ?: 0.0

private fun ComparisonQueryNode.matches(item: LibraryItem): Boolean {
    val manga = item.libraryManga.manga

    fun compareDates(date: LocalDate, value: String): Boolean? {
        val inputDate = runCatching { LocalDate.parse(value) }.getOrNull() ?: return null
        return queryComparator.apply(date, inputDate)
    }

    fun compareDates(date: Instant, value: String): Boolean? {
        return compareDates(date.toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date, value)
    }

    val match = when (field) {
        ComparisonField.ID -> value.toLongOrNull()?.let { queryComparator.apply(manga.id, it) }

        ComparisonField.DATE_ADDED -> manga.favoriteAt?.let { compareDates(it, value) }

        ComparisonField.FETCH_INTERVAL -> value.toIntOrNull()
            ?.let { queryComparator.apply(abs(manga.fetchInterval), it) }

        ComparisonField.NEXT_UPDATE -> manga.nextUpdate?.let { compareDates(it, value) }

        ComparisonField.UNREAD -> {
            value.toLongOrNull()?.let {
                queryComparator.apply(item.unreadCount, it)
            }
        }

        ComparisonField.READ -> {
            value.toLongOrNull()?.let {
                queryComparator.apply(item.libraryManga.readCount, it)
            }
        }

        ComparisonField.TOTAL -> {
            value.toLongOrNull()?.let {
                queryComparator.apply(item.libraryManga.totalChapters, it)
            }
        }
    } ?: false

    return if (negated) !match else match
}
