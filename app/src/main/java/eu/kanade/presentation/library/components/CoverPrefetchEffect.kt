package eu.kanade.presentation.library.components

import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.manga.model.MangaCover

private data class ViewportSnapshot(
    val firstItemIndex: Int,
    val lastItemIndex: Int,
    val columnsPerRow: Int,
)

@Composable
internal fun LazyGridCoverPrefetch(
    state: LazyGridState,
    items: List<LibraryItem>,
    leadingItemCount: Int,
) {
    val context = LocalContext.current
    val planner = remember { GridPrefetchPlanner() }

    LaunchedEffect(state, items, leadingItemCount) {
        if (items.isEmpty()) return@LaunchedEffect
        planner.reset()
        val imageLoader = SingletonImageLoader.get(context)
        val inFlight = HashMap<Int, Disposable>()

        try {
            snapshotFlow {
                val visible = state.layoutInfo.visibleItemsInfo
                var first = Int.MAX_VALUE
                var last = -1
                var maxCol = 0
                for (info in visible) {
                    val itemIdx = info.index - leadingItemCount
                    if (itemIdx in items.indices) {
                        if (itemIdx < first) first = itemIdx
                        if (itemIdx > last) last = itemIdx
                        if (info.column > maxCol) maxCol = info.column
                    }
                }
                if (last < first) {
                    null
                } else {
                    ViewportSnapshot(
                        firstItemIndex = first,
                        lastItemIndex = last,
                        columnsPerRow = maxCol + 1,
                    )
                }
            }
                .distinctUntilChanged()
                .collect { snapshot ->
                    if (snapshot == null) return@collect
                    applyPrefetchPlan(
                        planner = planner,
                        snapshot = snapshot,
                        items = items,
                        inFlight = inFlight,
                        enqueueCover = { cover ->
                            val request = ImageRequest.Builder(context)
                                .data(cover)
                                .build()
                            imageLoader.enqueue(request)
                        },
                    )
                }
        } finally {
            inFlight.values.forEach { it.dispose() }
            inFlight.clear()
        }
    }
}

@Composable
internal fun LazyListCoverPrefetch(
    state: LazyListState,
    items: List<LibraryItem>,
    leadingItemCount: Int,
) {
    val context = LocalContext.current
    val planner = remember { GridPrefetchPlanner() }

    LaunchedEffect(state, items, leadingItemCount) {
        if (items.isEmpty()) return@LaunchedEffect
        planner.reset()
        val imageLoader = SingletonImageLoader.get(context)
        val inFlight = HashMap<Int, Disposable>()

        try {
            snapshotFlow {
                val visible = state.layoutInfo.visibleItemsInfo
                var first = Int.MAX_VALUE
                var last = -1
                for (info in visible) {
                    val itemIdx = info.index - leadingItemCount
                    if (itemIdx in items.indices) {
                        if (itemIdx < first) first = itemIdx
                        if (itemIdx > last) last = itemIdx
                    }
                }
                if (last < first) {
                    null
                } else {
                    ViewportSnapshot(
                        firstItemIndex = first,
                        lastItemIndex = last,
                        columnsPerRow = 1,
                    )
                }
            }
                .distinctUntilChanged()
                .collect { snapshot ->
                    if (snapshot == null) return@collect
                    applyPrefetchPlan(
                        planner = planner,
                        snapshot = snapshot,
                        items = items,
                        inFlight = inFlight,
                        enqueueCover = { cover ->
                            val request = ImageRequest.Builder(context)
                                .data(cover)
                                .build()
                            imageLoader.enqueue(request)
                        },
                    )
                }
        } finally {
            inFlight.values.forEach { it.dispose() }
            inFlight.clear()
        }
    }
}

private fun applyPrefetchPlan(
    planner: GridPrefetchPlanner,
    snapshot: ViewportSnapshot,
    items: List<LibraryItem>,
    inFlight: MutableMap<Int, Disposable>,
    enqueueCover: (MangaCover) -> Disposable,
) {
    val plan = planner.plan(
        firstVisibleIndex = snapshot.firstItemIndex,
        lastVisibleIndex = snapshot.lastItemIndex,
        totalItems = items.size,
        columnsPerRow = snapshot.columnsPerRow,
        timestampMs = SystemClock.uptimeMillis(),
        keyAt = { idx -> items[idx].id },
    )

    val iterator = inFlight.entries.iterator()
    while (iterator.hasNext()) {
        val (index, disposable) = iterator.next()
        if (disposable.isDisposed || index !in plan.retainRange) {
            disposable.dispose()
            iterator.remove()
        }
    }

    for (index in plan.indicesToEnqueue) {
        if (inFlight.containsKey(index)) continue
        val manga = items[index].libraryManga.manga
        val cover = MangaCover(
            mangaId = manga.id,
            sourceId = manga.source,
            isMangaFavorite = manga.favorite,
            url = manga.thumbnailUrl,
            lastModified = manga.coverLastModified,
        )
        inFlight[index] = enqueueCover(cover)
    }
}
