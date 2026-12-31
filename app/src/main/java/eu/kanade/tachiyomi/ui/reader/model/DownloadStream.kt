package eu.kanade.tachiyomi.ui.reader.model

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * A download's bytes as they arrive, for one reader. Past its memory budget, or once that reader is
 * closed, it stops keeping them; [append] never throws, so the download itself carries on.
 */
class DownloadStream internal constructor(
    private val budget: StreamMemoryBudget = sharedBudget,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) : Closeable {
    // Object exposes wait()/notifyAll(), which are unavailable on Any.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private var data = ByteArray(0)
    private var head = 0
    private var size = 0
    private var received = 0
    private var done = false
    private var hasReader = false
    private var error: Throwable? = null

    /** Uses Content-Length to size the first buffer, up to one transfer chunk. */
    fun reserve(bytes: Long) {
        synchronized(lock) {
            val capacity = minOf(bytes, INITIAL_BUFFER_BYTES.toLong())
            if (error == null && !done && capacity > data.size && bytes <= maxBytes) {
                grow(capacity.toInt())
            }
        }
    }

    fun append(src: ByteArray, offset: Int, length: Int) {
        synchronized(lock) {
            if (error != null || done) return
            if (length > maxBytes - received) {
                // Too big to decode while downloading; the whole-file decode takes over.
                drop("Download too large to stream")
                return
            }
            val needed = size + length
            if (needed > data.size) {
                val doubled = maxOf(data.size.toLong() * 2, INITIAL_BUFFER_BYTES.toLong())
                val capacity = maxOf(needed, doubled.coerceAtMost(maxBytes.toLong()).toInt())
                if (!grow(capacity)) return
            }
            if (length == 0) return
            val tail = indexAfter(size)
            val first = minOf(length, data.size - tail)
            System.arraycopy(src, offset, data, tail, first)
            if (first < length) System.arraycopy(src, offset + first, data, 0, length - first)
            size += length
            received += length
            lock.notifyAll()
        }
    }

    /** Ends the bytes; readers throw [error] if given. */
    fun finish(error: Throwable? = null) {
        synchronized(lock) {
            done = true
            if (error != null || !hasReader) drop(error?.message ?: "Download complete; use cached file")
            lock.notifyAll()
        }
    }

    /** From the start; [Reader.read] blocks for bytes. Closing it drops what's kept. */
    fun reader(): Reader = synchronized(lock) {
        check(!hasReader)
        hasReader = true
        Reader()
    }

    override fun close() {
        synchronized(lock) { drop("Reader released") }
    }

    private fun grow(capacity: Int): Boolean {
        if (!budget.acquire(capacity)) {
            drop("Streaming memory budget exhausted")
            return false
        }
        val replacement = try {
            ByteArray(capacity).also { copyUnreadTo(it, 0, size) }
        } catch (_: OutOfMemoryError) {
            budget.release(capacity)
            drop("Out of memory buffering the download")
            return false
        }
        budget.release(data.size)
        data = replacement
        head = 0
        return true
    }

    private fun indexAfter(count: Int): Int {
        val toEnd = data.size - head
        return if (count < toEnd) head + count else count - toEnd
    }

    private fun copyUnreadTo(destination: ByteArray, offset: Int, count: Int) {
        val first = minOf(count, data.size - head)
        System.arraycopy(data, head, destination, offset, first)
        if (first < count) System.arraycopy(data, 0, destination, offset + first, count - first)
    }

    private fun consume(count: Int) {
        head = indexAfter(count)
        size -= count
    }

    // Rather than hold a second copy of the page.
    private fun drop(why: String) {
        if (error == null) error = IOException(why)
        budget.release(data.size)
        data = ByteArray(0)
        head = 0
        size = 0
        lock.notifyAll()
    }

    private companion object {
        const val DEFAULT_MAX_BYTES = 64 shl 20
        const val INITIAL_BUFFER_BYTES = 1 shl 16
        val sharedBudget = StreamMemoryBudget(
            (Runtime.getRuntime().maxMemory() / 8).coerceIn(8L shl 20, 128L shl 20),
        )
    }

    inner class Reader : InputStream() {
        /** All read; throws if the download failed. */
        val ended: Boolean
            get() = synchronized(lock) {
                checkError()
                done && size == 0
            }

        override fun read(): Int {
            synchronized(lock) {
                while (size == 0 && !done && error == null) lock.wait()
                checkError()
                if (size == 0) return -1
                val value = data[head].toInt() and 0xFF
                consume(1)
                return value
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            synchronized(lock) {
                if (len == 0) return 0
                while (size == 0 && !done && error == null) lock.wait()
                checkError()
                if (size == 0) return -1
                val n = minOf(len, size)
                copyUnreadTo(b, off, n)
                consume(n)
                return n
            }
        }

        override fun available(): Int = synchronized(lock) { if (error != null) 0 else size }

        /** Waits up to [timeoutMs] for [min] unread bytes or the end. */
        fun await(min: Int, timeoutMs: Long) {
            synchronized(lock) {
                val until = TimeSource.Monotonic.markNow() + timeoutMs.milliseconds
                while (size < min && !done && error == null) {
                    val left = -until.elapsedNow().inWholeMilliseconds
                    if (left <= 0) return
                    lock.wait(left)
                }
            }
        }

        override fun close() {
            synchronized(lock) { drop("No longer read") }
        }

        private fun checkError() {
            error?.let { throw IOException("Download failed", it) }
        }
    }
}
