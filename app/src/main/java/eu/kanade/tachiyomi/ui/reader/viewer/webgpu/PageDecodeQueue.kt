package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Indexed binary min-heap for pending page decodes ordered by viewport proximity.
 *
 * Supports `O(log Q)` enqueue/reprioritize/remove/poll with `O(1)` identity lookup and
 * `O(Q)` Floyd re-heapification whenever the active viewport anchor moves.
 * Caller must synchronize externally.
 */
internal class PageDecodeQueue<T : Any> {
    private class Entry<T>(
        val item: T,
        val chapterId: Long?,
        val pageIndex: Int,
        var prioritized: Boolean,
        var sequence: Long,
        var onScreenSnapshot: Boolean = false,
    )

    private val heap = ArrayList<Entry<T>>()
    private val indexByItem = IdentityHashMap<T, Int>()
    private var nextSequence = 0L

    private var anchorChapterId: Long? = null
    private var anchorPageIndex: Int = 0
    private var hasAnchor: Boolean = false

    val size: Int get() = heap.size

    fun isEmpty(): Boolean = heap.isEmpty()

    fun enqueue(item: T, chapterId: Long?, pageIndex: Int, prioritized: Boolean) {
        val existingIdx = indexByItem[item]
        if (existingIdx != null) {
            val entry = heap[existingIdx]
            if (prioritized && !entry.prioritized) {
                entry.prioritized = true
                entry.sequence = ++nextSequence
                siftUp(existingIdx)
            }
            return
        }
        val entry = Entry(
            item = item,
            chapterId = chapterId,
            pageIndex = pageIndex,
            prioritized = prioritized,
            sequence = ++nextSequence,
        )
        val idx = heap.size
        heap.add(entry)
        indexByItem[item] = idx
        siftUp(idx)
    }

    fun remove(item: T): Boolean {
        val idx = indexByItem.remove(item) ?: return false
        val lastIdx = heap.lastIndex
        val last = heap.removeAt(lastIdx)
        if (idx < lastIdx) {
            heap[idx] = last
            indexByItem[last.item] = idx
            if (!siftUp(idx)) {
                siftDown(idx)
            }
        }
        return true
    }

    fun removeWhere(predicate: (T) -> Boolean, onRemoved: (T) -> Unit) {
        if (heap.isEmpty()) return
        var write = 0
        var removedAny = false
        for (read in heap.indices) {
            val entry = heap[read]
            if (predicate(entry.item)) {
                indexByItem.remove(entry.item)
                onRemoved(entry.item)
                removedAny = true
            } else {
                if (write != read) {
                    heap[write] = entry
                    indexByItem[entry.item] = write
                }
                write++
            }
        }
        if (!removedAny) return
        for (i in heap.lastIndex downTo write) {
            heap.removeAt(i)
        }
        heapify()
    }

    fun clear() {
        heap.clear()
        indexByItem.clear()
    }

    /**
     * Extracts the highest-priority pending page relative to `(anchorChapterId, anchorPageIndex)`
     * and live visibility [isOnScreen].
     */
    fun pollBest(
        anchorChapterId: Long?,
        anchorPageIndex: Int,
        isOnScreen: (T) -> Boolean,
    ): T? {
        if (heap.isEmpty()) return null

        var needsHeapify = !hasAnchor ||
            this.anchorChapterId != anchorChapterId ||
            this.anchorPageIndex != anchorPageIndex
        this.anchorChapterId = anchorChapterId
        this.anchorPageIndex = anchorPageIndex
        hasAnchor = true

        for (i in heap.indices) {
            val entry = heap[i]
            val visible = isOnScreen(entry.item)
            if (entry.onScreenSnapshot != visible) {
                entry.onScreenSnapshot = visible
                needsHeapify = true
            }
        }
        if (needsHeapify && heap.size > 1) {
            heapify()
        }

        val best = heap[0]
        indexByItem.remove(best.item)
        val last = heap.removeAt(heap.lastIndex)
        if (heap.isNotEmpty()) {
            heap[0] = last
            indexByItem[last.item] = 0
            siftDown(0)
        }
        return best.item
    }

    private fun heapify() {
        for (i in (heap.size ushr 1) - 1 downTo 0) {
            siftDown(i)
        }
    }

    private fun siftUp(startIdx: Int): Boolean {
        var idx = startIdx
        val target = heap[idx]
        while (idx > 0) {
            val parentIdx = (idx - 1) ushr 1
            val parent = heap[parentIdx]
            if (!isHigherPriority(target, parent)) break
            heap[idx] = parent
            indexByItem[parent.item] = idx
            idx = parentIdx
        }
        if (idx != startIdx) {
            heap[idx] = target
            indexByItem[target.item] = idx
            return true
        }
        return false
    }

    private fun siftDown(startIdx: Int) {
        var idx = startIdx
        val size = heap.size
        val half = size ushr 1
        val target = heap[idx]
        while (idx < half) {
            var bestChildIdx = (idx shl 1) + 1
            var bestChild = heap[bestChildIdx]
            val rightIdx = bestChildIdx + 1
            if (rightIdx < size && isHigherPriority(heap[rightIdx], bestChild)) {
                bestChildIdx = rightIdx
                bestChild = heap[rightIdx]
            }
            if (!isHigherPriority(bestChild, target)) break
            heap[idx] = bestChild
            indexByItem[bestChild.item] = idx
            idx = bestChildIdx
        }
        heap[idx] = target
        indexByItem[target.item] = idx
    }

    private fun isHigherPriority(a: Entry<T>, b: Entry<T>): Boolean {
        if (a.onScreenSnapshot != b.onScreenSnapshot) return a.onScreenSnapshot
        if (a.prioritized != b.prioritized) return a.prioritized
        if (hasAnchor) {
            val aSameChapter = a.chapterId == anchorChapterId
            val bSameChapter = b.chapterId == anchorChapterId
            if (aSameChapter != bSameChapter) return aSameChapter
            if (aSameChapter) {
                val distA = abs(a.pageIndex - anchorPageIndex)
                val distB = abs(b.pageIndex - anchorPageIndex)
                if (distA != distB) return distA < distB
                val aheadA = a.pageIndex >= anchorPageIndex
                val aheadB = b.pageIndex >= anchorPageIndex
                if (aheadA != aheadB) return aheadA
            }
        }
        return a.sequence > b.sequence
    }
}
