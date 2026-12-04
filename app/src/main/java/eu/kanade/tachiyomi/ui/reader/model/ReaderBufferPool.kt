package eu.kanade.tachiyomi.ui.reader.model

import androidx.core.util.Pools

internal class ReaderBufferPool(private val size: Int, capacity: Int) {
    private val idle = Pools.SynchronizedPool<ByteArray>(capacity)

    inline fun <T> useBuffer(block: (ByteArray) -> T): T {
        val buffer = idle.acquire() ?: ByteArray(size)
        try {
            return block(buffer)
        } finally {
            idle.release(buffer)
        }
    }
}
