package eu.kanade.tachiyomi.ui.reader.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.IOException

class DownloadStreamTest {
    @Test
    fun readsBytesAndReleasesBudgetOnClose() {
        val budget = StreamMemoryBudget(128 * 1024)
        val stream = DownloadStream(budget, 64 * 1024)
        val reader = stream.reader()
        val bytes = ByteArray(32 * 1024) { (it % 127).toByte() }
        stream.reserve(bytes.size.toLong())
        stream.append(bytes, 0, bytes.size)
        stream.finish()
        reader.readBytes().toList() shouldBe bytes.toList()
        reader.close()
        budget.used shouldBe 0
        reader.close()
        budget.used shouldBe 0
    }

    @Test
    fun exceedingLimitDropsStreamWithoutFailingProducer() {
        val budget = StreamMemoryBudget(128 * 1024)
        val stream = DownloadStream(budget, 16 * 1024)
        val reader = stream.reader()
        val bytes = ByteArray(32 * 1024)
        stream.append(bytes, 0, bytes.size)
        stream.append(bytes, 0, bytes.size)
        stream.finish()
        shouldThrow<IOException> { reader.read() }
        budget.used shouldBe 0
    }

    @Test
    fun streamsShareBudgetAndReleaseForNextPage() {
        val budget = StreamMemoryBudget(64 * 1024)
        val a = DownloadStream(budget, 64 * 1024)
        val b = DownloadStream(budget, 64 * 1024)
        val readerA = a.reader()
        val readerB = b.reader()
        a.append(ByteArray(64 * 1024), 0, 64 * 1024)
        b.append(ByteArray(1), 0, 1)
        budget.used shouldBe 64 * 1024
        shouldThrow<IOException> { readerB.read() }
        readerA.close()
        budget.used shouldBe 0
        val c = DownloadStream(budget, 64 * 1024)
        c.append(ByteArray(1), 0, 1)
        budget.used shouldBe 64 * 1024
        c.close()
        budget.used shouldBe 0
    }

    @Test
    fun completedPrefetchWithoutDecoderReleasesBudget() {
        val budget = StreamMemoryBudget(128 * 1024)
        val stream = DownloadStream(budget, 64 * 1024)
        stream.append(ByteArray(1), 0, 1)
        stream.finish()
        budget.used shouldBe 0
        shouldThrow<IOException> { stream.reader().read() }
    }

    @Test
    fun countsTransientOldAndNewArraysDuringGrowth() {
        val budget = StreamMemoryBudget(64 * 1024)
        val stream = DownloadStream(budget, 64 * 1024)
        stream.reserve(32 * 1024L)
        stream.append(ByteArray(32 * 1024), 0, 32 * 1024)
        stream.append(ByteArray(1), 0, 1)
        budget.used shouldBe 0
        shouldThrow<IOException> { stream.reader().read() }
    }

    @Test
    fun reusesConsumedSpaceWithoutGrowing() {
        val budget = StreamMemoryBudget(8)
        val stream = DownloadStream(budget, 64)
        stream.reserve(8)
        stream.reader().use { reader ->
            val bytes = ByteArray(12) { it.toByte() }
            stream.append(bytes, 0, 6)
            repeat(5) { reader.read() shouldBe it }
            stream.append(bytes, 6, 6)
            budget.used shouldBe 8

            stream.finish()
            reader.readBytes().toList() shouldBe bytes.drop(5)
        }
        budget.used shouldBe 0
    }

    @Test
    fun growingAWrappedBufferKeepsUnreadBytesInOrder() {
        val budget = StreamMemoryBudget(72)
        val stream = DownloadStream(budget, 64)
        stream.reserve(8)
        stream.reader().use { reader ->
            val bytes = ByteArray(16) { it.toByte() }
            stream.append(bytes, 0, 6)
            repeat(5) { reader.read() shouldBe it }
            stream.append(bytes, 6, 6)
            stream.append(bytes, 12, 4)
            budget.used shouldBe 64

            stream.finish()
            reader.readBytes().toList() shouldBe bytes.drop(5)
        }
        budget.used shouldBe 0
    }

    @Test
    fun consumptionDoesNotExtendTheStreamSizeLimit() {
        val budget = StreamMemoryBudget(8)
        val stream = DownloadStream(budget, 8)
        stream.reader().use { reader ->
            stream.append(ByteArray(8), 0, 8)
            repeat(8) { reader.read() shouldBe 0 }

            stream.append(byteArrayOf(1), 0, 1)

            shouldThrow<IOException> { reader.read() }
        }
        budget.used shouldBe 0
    }

    @Test
    fun contentLengthOnlyReservesOneTransferChunk() {
        val budget = StreamMemoryBudget(128 * 1024)
        DownloadStream(budget, 128 * 1024).use { stream ->
            stream.reserve(128 * 1024L)
            budget.used shouldBe 64 * 1024
        }
        budget.used shouldBe 0
    }
}
