package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.source.model.SManga
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.toCollationKey
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.track.model.Track
import java.text.CollationKey
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * High-throughput filtering, grouping, and sorting for [LibraryItem] collections using
 * branchless bitmask predicates and a Schwartzian-transform [CollationKey] cache.
 */
internal class LibraryFilterAndSort(
    private val maxCachedKeys: Int = DEFAULT_MAX_CACHED_KEYS,
) {
    private val collationKeys = ConcurrentHashMap<String, CollationKey>(256)

    internal fun collationKeyOf(title: String): CollationKey {
        collationKeys[title]?.let { return it }
        if (collationKeys.size >= maxCachedKeys) {
            collationKeys.clear()
        }
        return collationKeys.computeIfAbsent(title) { it.toCollationKey() }
    }

    internal fun filterItems(
        items: List<LibraryItem>,
        trackMap: Map<Long, List<Track>>,
        trackingFilter: Map<Long, TriState>,
        filterDownloaded: TriState,
        filterUnread: TriState,
        filterStarted: TriState,
        filterBookmarked: TriState,
        filterCompleted: TriState,
        filterIntervalCustom: TriState,
        skipOutsideReleasePeriod: Boolean,
        globalFilterDownloaded: Boolean,
    ): List<LibraryItem> {
        if (items.isEmpty()) return items

        val effectiveDownloaded = if (globalFilterDownloaded) TriState.ENABLED_IS else filterDownloaded
        val effectiveInterval = if (skipOutsideReleasePeriod) filterIntervalCustom else TriState.DISABLED

        var requiredMask = 0
        var excludedMask = 0
        fun register(state: TriState, bit: Int) {
            when (state) {
                TriState.ENABLED_IS -> requiredMask = requiredMask or bit
                TriState.ENABLED_NOT -> excludedMask = excludedMask or bit
                TriState.DISABLED -> Unit
            }
        }
        register(effectiveDownloaded, FLAG_DOWNLOADED)
        register(filterUnread, FLAG_UNREAD)
        register(filterStarted, FLAG_STARTED)
        register(filterBookmarked, FLAG_BOOKMARKED)
        register(filterCompleted, FLAG_COMPLETED)
        register(effectiveInterval, FLAG_CUSTOM_INTERVAL)

        val activeFlagMask = requiredMask or excludedMask

        var includedTrackMask = 0L
        var excludedTrackMask = 0L
        var includedTrackOverflow: HashSet<Long>? = null
        var excludedTrackOverflow: HashSet<Long>? = null
        for ((trackerId, state) in trackingFilter) {
            when (state) {
                TriState.ENABLED_IS -> {
                    if (trackerId in 0L..63L) {
                        includedTrackMask = includedTrackMask or (1L shl trackerId.toInt())
                    } else {
                        (includedTrackOverflow ?: HashSet<Long>().also { includedTrackOverflow = it }).add(trackerId)
                    }
                }
                TriState.ENABLED_NOT -> {
                    if (trackerId in 0L..63L) {
                        excludedTrackMask = excludedTrackMask or (1L shl trackerId.toInt())
                    } else {
                        (excludedTrackOverflow ?: HashSet<Long>().also { excludedTrackOverflow = it }).add(trackerId)
                    }
                }
                TriState.DISABLED -> Unit
            }
        }

        val hasIncludedTrack = includedTrackMask != 0L || includedTrackOverflow != null
        val hasExcludedTrack = excludedTrackMask != 0L || excludedTrackOverflow != null
        val hasTrackFilter = hasIncludedTrack || hasExcludedTrack

        if (activeFlagMask == 0 && !hasTrackFilter) return items

        val result = ArrayList<LibraryItem>(items.size)
        for (index in items.indices) {
            val item = items[index]
            if (activeFlagMask != 0) {
                val flags = computeFlags(item, activeFlagMask)
                if ((flags and requiredMask) != requiredMask || (flags and excludedMask) != 0) {
                    continue
                }
            }
            if (hasTrackFilter && !matchesTrackFilter(
                    tracks = trackMap[item.id],
                    includedMask = includedTrackMask,
                    excludedMask = excludedTrackMask,
                    hasIncluded = hasIncludedTrack,
                    includedOverflow = includedTrackOverflow,
                    excludedOverflow = excludedTrackOverflow,
                )
            ) {
                continue
            }
            result.add(item)
        }
        return result
    }

    internal fun groupAndSort(
        items: List<LibraryItem>,
        categories: List<Category>,
        showSystemCategory: Boolean,
        preserveOrder: Boolean,
        trackMap: Map<Long, List<Track>>,
        randomSortSeed: Int,
        trackersProvider: () -> List<Tracker>,
    ): Map<Category, List<LibraryItem>> {
        val groupCache = HashMap<Long, ArrayList<LibraryItem>>(categories.size * 2)
        for (index in items.indices) {
            val item = items[index]
            val itemCategories = item.libraryManga.categories
            for (catIndex in itemCategories.indices) {
                val categoryId = itemCategories[catIndex]
                groupCache.getOrPut(categoryId) { ArrayList() }.add(item)
            }
        }

        val visibleCategories = ArrayList<Category>(categories.size)
        for (index in categories.indices) {
            val category = categories[index]
            if (showSystemCategory || !category.isSystemCategory) {
                visibleCategories.add(category)
            }
        }

        val trackerScores by lazy(LazyThreadSafetyMode.NONE) {
            val trackerMap = trackersProvider().associateBy { it.id }
            trackMap.mapValues { (_, tracks) ->
                if (tracks.isEmpty()) {
                    null
                } else {
                    var sum = 0.0
                    var count = 0
                    for (i in tracks.indices) {
                        val track = tracks[i]
                        val score = trackerMap[track.trackerId]?.get10PointScore(track)
                        if (score != null) {
                            sum += score
                            count++
                        }
                    }
                    if (count == 0) Double.NaN else sum / count
                }
            }
        }

        val result = LinkedHashMap<Category, List<LibraryItem>>(visibleCategories.size * 2)
        for (index in visibleCategories.indices) {
            val category = visibleCategories[index]
            val bucket = groupCache[category.id]
            if (bucket == null || bucket.size <= 1 || preserveOrder) {
                result[category] = bucket.orEmpty()
                continue
            }
            val sort = category.sort
            if (sort.type == LibrarySort.Type.Random) {
                bucket.shuffle(Random(randomSortSeed))
                result[category] = bucket
                continue
            }
            result[category] = sortBucket(bucket, sort) { trackerScores }
        }
        return result
    }

    private fun sortBucket(
        items: ArrayList<LibraryItem>,
        sort: LibrarySort,
        trackerScoresProvider: () -> Map<Long, Double?>,
    ): List<LibraryItem> {
        val ascending = sort.isAscending
        if (sort.type == LibrarySort.Type.Alphabetical) {
            // Schwartzian transform: resolve each CollationKey once (O(N)), then sort raw byte keys.
            val decorated = Array(items.size) { index ->
                val item = items[index]
                DecoratedItem(item, collationKeyOf(item.libraryManga.manga.title))
            }
            if (ascending) {
                Arrays.sort(decorated) { a, b -> a.key.compareTo(b.key) }
            } else {
                Arrays.sort(decorated) { a, b -> b.key.compareTo(a.key) }
            }
            for (index in decorated.indices) {
                items[index] = decorated[index].item
            }
            return items
        }

        val trackerScores = if (sort.type == LibrarySort.Type.TrackerMean) trackerScoresProvider() else null
        val comparator = Comparator<LibraryItem> { a, b ->
            val primary = comparePrimary(a, b, sort.type, ascending, trackerScores)
            if (primary != 0) {
                primary
            } else {
                collationKeyOf(a.libraryManga.manga.title).compareTo(collationKeyOf(b.libraryManga.manga.title))
            }
        }
        items.sortWith(comparator)
        return items
    }

    private fun comparePrimary(
        a: LibraryItem,
        b: LibraryItem,
        type: LibrarySort.Type,
        ascending: Boolean,
        trackerScores: Map<Long, Double?>?,
    ): Int {
        val cmp = when (type) {
            LibrarySort.Type.LastRead -> compareValues(a.libraryManga.lastRead, b.libraryManga.lastRead)
            LibrarySort.Type.LastUpdate -> compareValues(
                a.libraryManga.manga.lastUpdate,
                b.libraryManga.manga.lastUpdate,
            )
            LibrarySort.Type.UnreadCount -> {
                val u1 = a.libraryManga.unreadCount
                val u2 = b.libraryManga.unreadCount
                // Always keep zero-unread entries after unread ones regardless of direction.
                return when {
                    u1 == u2 -> 0
                    u1 == 0L -> 1
                    u2 == 0L -> -1
                    ascending -> u1.compareTo(u2)
                    else -> u2.compareTo(u1)
                }
            }
            LibrarySort.Type.TotalChapters -> a.libraryManga.totalChapters.compareTo(b.libraryManga.totalChapters)
            LibrarySort.Type.LatestChapter -> compareValues(a.libraryManga.latestUpload, b.libraryManga.latestUpload)
            LibrarySort.Type.ChapterFetchDate -> compareValues(
                a.libraryManga.chapterFetchedAt,
                b.libraryManga.chapterFetchedAt,
            )
            LibrarySort.Type.DateAdded -> compareValues(
                a.libraryManga.manga.favoriteAt,
                b.libraryManga.manga.favoriteAt,
            )
            LibrarySort.Type.TrackerMean -> {
                val s1 = trackerScores?.get(a.id) ?: DEFAULT_TRACKER_SCORE
                val s2 = trackerScores?.get(b.id) ?: DEFAULT_TRACKER_SCORE
                s1.compareTo(s2)
            }
            LibrarySort.Type.Alphabetical, LibrarySort.Type.Random -> 0
        }
        return if (ascending) cmp else -cmp
    }

    private class DecoratedItem(
        val item: LibraryItem,
        val key: CollationKey,
    )

    companion object {
        private const val DEFAULT_MAX_CACHED_KEYS = 16_384
        private const val DEFAULT_TRACKER_SCORE = -1.0

        private const val FLAG_DOWNLOADED = 1 shl 0
        private const val FLAG_UNREAD = 1 shl 1
        private const val FLAG_STARTED = 1 shl 2
        private const val FLAG_BOOKMARKED = 1 shl 3
        private const val FLAG_COMPLETED = 1 shl 4
        private const val FLAG_CUSTOM_INTERVAL = 1 shl 5

        private fun computeFlags(item: LibraryItem, activeMask: Int): Int {
            var flags = 0
            if ((activeMask and FLAG_DOWNLOADED) != 0 && (item.isLocal || item.downloadCount > 0)) {
                flags = flags or FLAG_DOWNLOADED
            }
            if ((activeMask and FLAG_UNREAD) != 0 && item.libraryManga.unreadCount > 0) {
                flags = flags or FLAG_UNREAD
            }
            if ((activeMask and FLAG_STARTED) != 0 && item.libraryManga.hasStarted) {
                flags = flags or FLAG_STARTED
            }
            if ((activeMask and FLAG_BOOKMARKED) != 0 && item.libraryManga.hasBookmarks) {
                flags = flags or FLAG_BOOKMARKED
            }
            if ((activeMask and FLAG_COMPLETED) != 0 && item.libraryManga.manga.status.toInt() == SManga.COMPLETED) {
                flags = flags or FLAG_COMPLETED
            }
            if ((activeMask and FLAG_CUSTOM_INTERVAL) != 0 && item.libraryManga.manga.fetchInterval < 0) {
                flags = flags or FLAG_CUSTOM_INTERVAL
            }
            return flags
        }

        private fun matchesTrackFilter(
            tracks: List<Track>?,
            includedMask: Long,
            excludedMask: Long,
            hasIncluded: Boolean,
            includedOverflow: HashSet<Long>?,
            excludedOverflow: HashSet<Long>?,
        ): Boolean {
            if (tracks.isNullOrEmpty()) return !hasIncluded

            var itemMask = 0L
            var matchedIncludedOverflow = false
            for (index in tracks.indices) {
                val id = tracks[index].trackerId
                if (id in 0L..63L) {
                    itemMask = itemMask or (1L shl id.toInt())
                } else {
                    if (excludedOverflow != null && id in excludedOverflow) return false
                    if (includedOverflow != null && id in includedOverflow) matchedIncludedOverflow = true
                }
            }
            if ((itemMask and excludedMask) != 0L) return false
            return !hasIncluded || (itemMask and includedMask) != 0L || matchedIncludedOverflow
        }
    }
}
