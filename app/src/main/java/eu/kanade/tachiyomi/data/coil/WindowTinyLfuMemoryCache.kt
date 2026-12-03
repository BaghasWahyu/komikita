package eu.kanade.tachiyomi.data.coil

import coil3.memory.MemoryCache
import coil3.memory.MemoryCache.Key
import coil3.memory.MemoryCache.Value

/** Byte-weighted W-TinyLFU with Coil's weak references for evicted images. */
internal class WindowTinyLfuMemoryCache(
    override val initialMaxSize: Long,
) : MemoryCache {

    private val window = Segment()
    private val probation = Segment()
    private val protected = Segment()
    private val frequencies = FrequencySketch()
    private val weak = MemoryCache.Builder().strongReferencesEnabled(false).build()

    @get:Synchronized
    override val size: Long
        get() = window.bytes + probation.bytes + protected.bytes

    @get:Synchronized
    @set:Synchronized
    override var maxSize = initialMaxSize
        set(value) {
            require(value >= 0)
            field = value
            trimToSize(value)
            rebalanceProtected()
        }

    @get:Synchronized
    override val keys: Set<Key>
        get() = window.entries.keys + probation.entries.keys + protected.entries.keys + weak.keys

    @Synchronized
    override fun get(key: Key): Value? {
        frequencies.record(key)
        val entry = window.entries[key] ?: protected.entries[key] ?: probation.remove(key)?.also {
            protected.add(it)
            rebalanceProtected()
        }
        val value = entry?.value ?: weak[key]
        if (value != null && !value.image.shareable) remove(key)
        return value
    }

    @Synchronized
    override fun set(key: Key, value: Value) {
        val imageSize = value.image.size
        require(imageSize >= 0)
        remove(key)
        val entry = Entry(key, value, imageSize.coerceAtLeast(1L))
        if (entry.bytes > maxSize) {
            weak[key] = value
            return
        }
        val windowLimit = maxSize / 100
        if (entry.bytes > windowLimit) {
            admit(entry)
            return
        }
        window.add(entry)
        while (window.bytes > windowLimit || size > maxSize) {
            admit(window.removeOldest() ?: break)
        }
    }

    @Synchronized
    override fun remove(key: Key): Boolean {
        val strong = window.remove(key) ?: probation.remove(key) ?: protected.remove(key)
        val removedWeak = weak.remove(key)
        return strong != null || removedWeak
    }

    @Synchronized
    override fun trimToSize(size: Long) {
        val limit = size.coerceAtLeast(0)
        while (this.size > limit) {
            val entry = probation.removeOldest() ?: window.removeOldest() ?: protected.removeOldest() ?: break
            weak[entry.key] = entry.value
        }
    }

    @Synchronized
    override fun clear() {
        window.clear()
        probation.clear()
        protected.clear()
        frequencies.clear()
        weak.clear()
    }

    private fun admit(candidate: Entry) {
        var bytesNeeded = candidate.bytes - (maxSize - size)
        if (bytesNeeded > 0) {
            val frequency = frequencies.estimate(candidate.key)
            val victims = probation.entries.values.asSequence() + protected.entries.values + window.entries.values
            for (victim in victims) {
                if (frequencies.estimate(victim.key) >= frequency) {
                    weak[candidate.key] = candidate.value
                    return
                }
                bytesNeeded -= victim.bytes
                if (bytesNeeded <= 0) break
            }
        }
        while (candidate.bytes > maxSize - size) {
            val victim = probation.removeOldest() ?: protected.removeOldest() ?: window.removeOldest() ?: break
            weak[victim.key] = victim.value
        }
        probation.add(candidate)
    }

    private fun rebalanceProtected() {
        val mainLimit = maxSize - maxSize / 100
        val limit = mainLimit - mainLimit / 5
        while (protected.bytes > limit) {
            probation.add(protected.removeOldest() ?: break)
        }
    }

    private data class Entry(val key: Key, val value: Value, val bytes: Long)

    private class Segment {
        val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)
        var bytes = 0L
            private set

        fun add(entry: Entry) {
            entries[entry.key] = entry
            bytes += entry.bytes
        }

        fun remove(key: Key): Entry? = entries.remove(key)?.also { bytes -= it.bytes }

        fun removeOldest(): Entry? = entries.keys.firstOrNull()?.let(::remove)

        fun clear() {
            entries.clear()
            bytes = 0
        }
    }

    private class FrequencySketch {
        private val rows = Array(4) { ByteArray(2048) }
        private var samples = 0

        fun record(key: Key) {
            var hash = key.hashCode()
            for (row in rows) {
                hash = mix(hash)
                val index = hash and (row.size - 1)
                if (row[index] < 15) row[index] = (row[index] + 1).toByte()
            }
            if (++samples == rows[0].size * 10) {
                for (row in rows) {
                    for (i in row.indices) row[i] = (row[i].toInt() ushr 1).toByte()
                }
                samples = 0
            }
        }

        fun estimate(key: Key): Int {
            var hash = key.hashCode()
            var count = 15
            for (row in rows) {
                hash = mix(hash)
                count = minOf(count, row[hash and (row.size - 1)].toInt())
            }
            return count
        }

        fun clear() {
            rows.forEach { it.fill(0) }
            samples = 0
        }

        private fun mix(hash: Int): Int = (hash xor (hash ushr 16)) * -2048144789 + 0x9e3779b9.toInt()
    }
}
