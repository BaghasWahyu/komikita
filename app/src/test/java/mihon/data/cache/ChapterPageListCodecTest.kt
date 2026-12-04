package mihon.data.cache

import eu.kanade.tachiyomi.source.model.Page
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class ChapterPageListCodecTest {
    private val json = Json
    private val codec = ChapterPageListCodec(json)

    private val pages = listOf(
        Page(4, "https://example.com/bab/é", "https://example.com/images/4.jpg"),
        Page(7, "https://example.com/bab/7"),
        Page(9, imageUrl = "https://example.com/images/9.png"),
    )

    @Test
    fun readsLegacyJsonAndNewGzipWithTheSamePageMetadata() {
        val legacy = json.encodeToString(pages).encodeToByteArray()
        val compressed = encode(pages)

        for (bytes in listOf(legacy, compressed)) {
            val decoded = codec.read(bytes.inputStream())
            decoded.map { Triple(it.index, it.url, it.imageUrl) } shouldBe
                pages.map { Triple(it.index, it.url, it.imageUrl) }
        }
    }

    @Test
    fun compressesRepeatedPageMetadata() {
        val chapter = List(120) { index ->
            Page(
                index,
                url = "https://example.com/catalog/series/chapter/volume-4?page=$index",
                imageUrl = "https://images.example.com/series/chapter/volume-4/page-$index.png",
            )
        }

        val compressed = encode(chapter)
        (compressed.size < json.encodeToString(chapter).encodeToByteArray().size) shouldBe true
        codec.read(compressed.inputStream()).size shouldBe chapter.size
    }

    @Test
    fun rejectsTruncatedGzip() {
        val compressed = encode(pages)
        val truncated = compressed.copyOf(compressed.size - 4)

        shouldThrow<IOException> { codec.read(truncated.inputStream()) }
    }

    private fun encode(pages: List<Page>): ByteArray =
        ByteArrayOutputStream().also { codec.write(it, pages) }.toByteArray()
}
