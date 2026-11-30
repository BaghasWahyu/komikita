package mihon.feature.library

import app.komikita.core.nativecore.NativeVectorEngine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Symmetric per-vector Int8 quantization of an L2-normalized embedding.
 *
 * For unit vectors `u` and `v`, `cos(u, v) = u · v ≈ (scale_u * scale_v) * dot_i8(q_u, q_v)`.
 */
internal class QuantizedVector(
    val values: ByteArray,
    val scale: Float,
)

/**
 * In-memory quantized vector index with content-fingerprint memoization, contiguous flat-matrix
 * reuse across consecutive queries, and native SIMD ranking with a pure-Kotlin fallback.
 */
internal class SemanticVectorIndex(
    private val maxCachedEntries: Int = DEFAULT_MAX_CACHED_ENTRIES,
) {
    internal data class ContentFingerprint(
        val title: String,
        val description: String?,
        val genre: List<String>?,
    )

    private class CachedEntry(
        val fingerprint: ContentFingerprint,
        val vector: QuantizedVector,
    )

    private class PackedMatrix(
        val dim: Int,
        val itemIds: LongArray,
        val fingerprints: Array<ContentFingerprint>,
        val documents: ByteArray,
        val scales: FloatArray,
    )

    private val entries = LinkedHashMap<Long, CachedEntry>(256, 0.75f, true)
    private var packedMatrix: PackedMatrix? = null

    fun clear() {
        entries.clear()
        packedMatrix = null
    }

    /**
     * Ranks [items] descending by approximate cosine similarity to [queryRaw].
     * [resolveVector] is invoked only when an item's content fingerprint is absent or changed.
     */
    suspend fun <T> rank(
        queryRaw: FloatArray,
        items: List<T>,
        topK: Int = items.size,
        idOf: (T) -> Long,
        fingerprintOf: (T) -> ContentFingerprint,
        resolveVector: suspend (item: T, dim: Int) -> QuantizedVector,
    ): List<T> {
        val count = items.size
        if (count == 0 || topK <= 0) return emptyList()
        val dim = queryRaw.size
        if (dim == 0) return items.take(topK)

        val query = quantizeUnit(queryRaw)
        val matrix = prepareMatrix(dim, items, idOf, fingerprintOf, resolveVector)
        val rankedIndices = rankInt8Cosine(
            query = query.values,
            documents = matrix.documents,
            scales = matrix.scales,
            dim = dim,
            topK = topK.coerceAtMost(count),
        )
        return List(rankedIndices.size) { items[rankedIndices[it]] }
    }

    private suspend fun <T> prepareMatrix(
        dim: Int,
        items: List<T>,
        idOf: (T) -> Long,
        fingerprintOf: (T) -> ContentFingerprint,
        resolveVector: suspend (item: T, dim: Int) -> QuantizedVector,
    ): PackedMatrix {
        val count = items.size
        val existing = packedMatrix
        if (existing != null && existing.dim == dim && existing.itemIds.size == count) {
            var unchanged = true
            for (index in 0 until count) {
                val item = items[index]
                if (existing.itemIds[index] != idOf(item) ||
                    existing.fingerprints[index] != fingerprintOf(item)
                ) {
                    unchanged = false
                    break
                }
            }
            if (unchanged) return existing
        }

        val itemIds = LongArray(count)
        val fingerprints = arrayOfNulls<ContentFingerprint>(count)
        val documents = ByteArray(count * dim)
        val scales = FloatArray(count)

        for (index in 0 until count) {
            val item = items[index]
            val id = idOf(item)
            val fingerprint = fingerprintOf(item)
            itemIds[index] = id
            fingerprints[index] = fingerprint

            val cached = entries[id]
            val vector = if (cached != null &&
                cached.fingerprint == fingerprint &&
                cached.vector.values.size == dim
            ) {
                cached.vector
            } else {
                resolveVector(item, dim).also { resolved ->
                    entries[id] = CachedEntry(fingerprint, resolved)
                }
            }

            if (vector.values.size == dim) {
                System.arraycopy(vector.values, 0, documents, index * dim, dim)
                scales[index] = vector.scale
            }
        }

        trimCacheIfNeeded()

        @Suppress("UNCHECKED_CAST")
        val packed = PackedMatrix(
            dim = dim,
            itemIds = itemIds,
            fingerprints = fingerprints as Array<ContentFingerprint>,
            documents = documents,
            scales = scales,
        )
        packedMatrix = packed
        return packed
    }

    private fun trimCacheIfNeeded() {
        if (entries.size <= maxCachedEntries) return
        val iterator = entries.entries.iterator()
        while (entries.size > maxCachedEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        private const val DEFAULT_MAX_CACHED_ENTRIES = 16_384
        private const val NATIVE_RANK_THRESHOLD = 64

        fun quantizeUnit(raw: FloatArray): QuantizedVector {
            val dim = raw.size
            if (dim == 0) return QuantizedVector(ByteArray(0), 0f)

            var sumSq = 0.0
            var rawMaxAbs = 0f
            for (value in raw) {
                if (!value.isFinite()) return QuantizedVector(ByteArray(dim), 0f)
                sumSq += value.toDouble() * value.toDouble()
                val absValue = abs(value)
                if (absValue > rawMaxAbs) rawMaxAbs = absValue
            }

            if (rawMaxAbs == 0f || sumSq == 0.0 || !sumSq.isFinite()) {
                return QuantizedVector(ByteArray(dim), 0f)
            }

            val norm = sqrt(sumSq)
            val scale = (rawMaxAbs / (127.0 * norm)).toFloat()
            val invMax = 127.0f / rawMaxAbs
            val quantized = ByteArray(dim)
            for (index in 0 until dim) {
                quantized[index] = (raw[index] * invMax).roundToInt().coerceIn(-127, 127).toByte()
            }
            return QuantizedVector(quantized, scale)
        }

        fun encodeQuantized(vector: QuantizedVector): ByteArray {
            val dim = vector.values.size
            val out = ByteArray(4 + dim)
            val bits = vector.scale.toRawBits()
            out[0] = (bits ushr 24).toByte()
            out[1] = (bits ushr 16).toByte()
            out[2] = (bits ushr 8).toByte()
            out[3] = bits.toByte()
            System.arraycopy(vector.values, 0, out, 4, dim)
            return out
        }

        /**
         * Decodes either the compact Int8 format (`4 + dim` bytes) or a legacy FP32 cache entry
         * (`dim * 4` bytes, quantized on the fly). Returns `null` if the payload length does not match.
         */
        fun decodeQuantized(bytes: ByteArray, dim: Int): QuantizedVector? {
            if (dim <= 1) return null
            if (bytes.size == 4 + dim) {
                val bits = ((bytes[0].toInt() and 0xFF) shl 24) or
                    ((bytes[1].toInt() and 0xFF) shl 16) or
                    ((bytes[2].toInt() and 0xFF) shl 8) or
                    (bytes[3].toInt() and 0xFF)
                val scale = Float.fromBits(bits)
                if (!scale.isFinite() || scale < 0f) return null
                val values = ByteArray(dim)
                System.arraycopy(bytes, 4, values, 0, dim)
                return QuantizedVector(values, scale)
            }
            if (bytes.size == dim * 4) {
                val raw = FloatArray(dim)
                var offset = 0
                for (index in 0 until dim) {
                    val bits = ((bytes[offset].toInt() and 0xFF) shl 24) or
                        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 3].toInt() and 0xFF)
                    raw[index] = Float.fromBits(bits)
                    offset += 4
                }
                return quantizeUnit(raw)
            }
            return null
        }

        fun rankInt8Cosine(
            query: ByteArray,
            documents: ByteArray,
            scales: FloatArray,
            dim: Int,
            topK: Int = scales.size,
        ): IntArray {
            val count = scales.size
            val resultSize = topK.coerceIn(0, count)
            if (resultSize == 0 || dim <= 0) return IntArray(0)

            if (count >= NATIVE_RANK_THRESHOLD) {
                NativeVectorEngine.rankInt8Cosine(query, documents, scales, dim, resultSize)?.let {
                    return it
                }
            }
            return rankInt8CosineKotlin(query, documents, scales, dim, resultSize)
        }

        internal fun rankInt8CosineKotlin(
            query: ByteArray,
            documents: ByteArray,
            scales: FloatArray,
            dim: Int,
            topK: Int = scales.size,
        ): IntArray {
            val count = scales.size
            val resultSize = topK.coerceIn(0, count)
            if (resultSize == 0 || dim <= 0) return IntArray(0)

            val scores = FloatArray(count)
            val unrolledLimit = dim and 3.inv()
            for (docIndex in 0 until count) {
                val scale = scales[docIndex]
                if (!scale.isFinite()) {
                    scores[docIndex] = Float.NEGATIVE_INFINITY
                    continue
                }
                val base = docIndex * dim
                var acc0 = 0
                var acc1 = 0
                var acc2 = 0
                var acc3 = 0
                var i = 0
                while (i < unrolledLimit) {
                    acc0 += query[i].toInt() * documents[base + i].toInt()
                    acc1 += query[i + 1].toInt() * documents[base + i + 1].toInt()
                    acc2 += query[i + 2].toInt() * documents[base + i + 2].toInt()
                    acc3 += query[i + 3].toInt() * documents[base + i + 3].toInt()
                    i += 4
                }
                var dot = (acc0 + acc1) + (acc2 + acc3)
                while (i < dim) {
                    dot += query[i].toInt() * documents[base + i].toInt()
                    i++
                }
                scores[docIndex] = dot * scale
            }

            if (resultSize < count) {
                return selectTopKDescending(scores, resultSize)
            }
            val indices = IntArray(count) { it }
            mergeSortIndicesDescending(indices, IntArray(count), scores, 0, count)
            return indices
        }

        /** Min-heap of size [k] keeping the [k] best `(score, index)` entries in `O(N log K)`. */
        private fun selectTopKDescending(scores: FloatArray, k: Int): IntArray {
            val heap = IntArray(k) { it }
            for (i in (k ushr 1) - 1 downTo 0) {
                siftDownMin(heap, k, i, scores)
            }
            for (candidate in k until scores.size) {
                if (isBetter(candidate, heap[0], scores)) {
                    heap[0] = candidate
                    siftDownMin(heap, k, 0, scores)
                }
            }
            // Extract in descending order by popping the minimum into the tail of the array.
            for (end in k - 1 downTo 1) {
                val min = heap[0]
                heap[0] = heap[end]
                heap[end] = min
                siftDownMin(heap, end, 0, scores)
            }
            return heap
        }

        private fun siftDownMin(heap: IntArray, size: Int, start: Int, scores: FloatArray) {
            var pos = start
            val half = size ushr 1
            while (pos < half) {
                var worst = (pos shl 1) + 1
                val right = worst + 1
                if (right < size && isBetter(heap[worst], heap[right], scores)) {
                    worst = right
                }
                if (!isBetter(heap[pos], heap[worst], scores)) break
                val tmp = heap[pos]
                heap[pos] = heap[worst]
                heap[worst] = tmp
                pos = worst
            }
        }

        /** Primitive merge sort on indices avoiding boxed `Array<Int>` allocations. */
        private fun mergeSortIndicesDescending(
            indices: IntArray,
            scratch: IntArray,
            scores: FloatArray,
            from: Int,
            to: Int,
        ) {
            val length = to - from
            if (length <= 16) {
                for (i in from + 1 until to) {
                    val key = indices[i]
                    var j = i - 1
                    while (j >= from && isBetter(key, indices[j], scores)) {
                        indices[j + 1] = indices[j]
                        j--
                    }
                    indices[j + 1] = key
                }
                return
            }
            val mid = (from + to) ushr 1
            mergeSortIndicesDescending(indices, scratch, scores, from, mid)
            mergeSortIndicesDescending(indices, scratch, scores, mid, to)
            if (!isBetter(indices[mid], indices[mid - 1], scores)) return

            var left = from
            var right = mid
            var dest = from
            while (left < mid && right < to) {
                if (isBetter(indices[right], indices[left], scores)) {
                    scratch[dest++] = indices[right++]
                } else {
                    scratch[dest++] = indices[left++]
                }
            }
            while (left < mid) scratch[dest++] = indices[left++]
            while (right < to) scratch[dest++] = indices[right++]
            System.arraycopy(scratch, from, indices, from, length)
        }

        /** Returns true if index [a] ranks strictly ahead of index [b]. */
        private fun isBetter(a: Int, b: Int, scores: FloatArray): Boolean {
            val sa = scores[a]
            val sb = scores[b]
            val cmp = sa.compareTo(sb)
            return cmp > 0 || (cmp == 0 && a < b)
        }
    }
}
