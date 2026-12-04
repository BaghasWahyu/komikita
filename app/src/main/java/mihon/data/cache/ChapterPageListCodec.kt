package mihon.data.cache

import eu.kanade.tachiyomi.source.model.Page
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
internal class ChapterPageListCodec(private val json: Json) {
    fun read(input: InputStream): List<Page> = input.buffered().use { buffered ->
        buffered.mark(2)
        val compressed = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()

        if (compressed) {
            GZIPInputStream(buffered).use { json.decodeFromStream(it) }
        } else {
            json.decodeFromStream(buffered)
        }
    }

    fun write(output: OutputStream, pages: List<Page>) {
        FastGzipOutputStream(output).use { json.encodeToStream(pages, it) }
    }

    private class FastGzipOutputStream(output: OutputStream) : GZIPOutputStream(output) {
        init {
            def.setLevel(Deflater.BEST_SPEED)
        }
    }
}
