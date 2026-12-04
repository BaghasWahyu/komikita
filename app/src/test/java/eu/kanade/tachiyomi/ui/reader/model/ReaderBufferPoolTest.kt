package eu.kanade.tachiyomi.ui.reader.model

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReaderBufferPoolTest {
    @Test
    fun leasesAreExclusiveAndOnlyOneIdleBufferIsKept() {
        val pool = ReaderBufferPool(size = 8, capacity = 1)
        lateinit var first: ByteArray
        lateinit var second: ByteArray
        pool.useBuffer { active ->
            first = active
            pool.useBuffer { other ->
                second = other
                (active === other) shouldBe false
            }
        }

        pool.useBuffer { active ->
            (active === second) shouldBe true
            pool.useBuffer { other -> (other === first) shouldBe false }
        }
    }

    @Test
    fun returnsABufferWhenTheConsumerThrows() {
        val pool = ReaderBufferPool(size = 8, capacity = 1)
        lateinit var returned: ByteArray
        shouldThrow<IllegalStateException> {
            pool.useBuffer {
                returned = it
                error("consumer failed")
            }
        }
        pool.useBuffer { (it === returned) shouldBe true }
    }
}
