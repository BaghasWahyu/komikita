package eu.kanade.tachiyomi.data.coil

import coil3.memory.MemoryCache.Key
import coil3.memory.MemoryCache.Value
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test

class WindowTinyLfuMemoryCacheTest {

    @Test
    fun `weighted admission keeps both residents if one required victim is hotter`() {
        val cache = WindowTinyLfuMemoryCache(1000)
        val hot = Key("hot")
        val cold = Key("cold")
        val candidate = Key("candidate")
        cache[hot] = value(300)
        cache[cold] = value(600)
        repeat(3) { cache[hot] }
        cache[candidate]

        cache[candidate] = value(800)

        cache.size shouldBe 900L
        cache[hot]?.image?.size shouldBe 300L
        cache[cold]?.image?.size shouldBe 600L
    }

    @Test
    fun `a more frequent candidate displaces a colder entry by weight`() {
        val cache = WindowTinyLfuMemoryCache(1000)
        val hot = Key("hot")
        val cold = Key("cold")
        val candidate = Key("candidate")
        cache[hot] = value(300)
        cache[cold] = value(400)
        repeat(4) { cache[hot] }
        repeat(2) { cache[candidate] }

        cache[candidate] = value(700)

        cache.size shouldBe 1000L
        cache[hot]?.image?.size shouldBe 300L
        cache[candidate]?.image?.size shouldBe 700L
    }

    @Test
    fun `window insert respects the byte limit when the main cache is full`() {
        val cache = WindowTinyLfuMemoryCache(1000)
        val large = Key("large")
        cache[large] = value(1000)
        cache[large]

        cache[Key("small")] = value(8)

        cache.size shouldBe 1000L
    }

    @Test
    fun `an unshareable image is removed after its first read`() {
        val cache = WindowTinyLfuMemoryCache(1000)
        val key = Key("unshareable")
        cache[key] = value(100, shareable = false)

        cache[key]?.image?.size shouldBe 100L
        cache[key] shouldBe null
        cache.size shouldBe 0L
    }

    private fun value(bytes: Long, shareable: Boolean = true) = Value(
        mockk {
            every { size } returns bytes
            every { this@mockk.shareable } returns shareable
        },
    )
}
