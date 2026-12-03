package app.komikita.benchmark

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.widget.TextView
import androidx.core.graphics.createBitmap
import coil3.Canvas
import coil3.Image
import coil3.decode.ImageSource
import coil3.memory.MemoryCache
import coil3.memory.MemoryCache.Key
import coil3.memory.MemoryCache.Value
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowRgb565
import coil3.size.Dimension
import coil3.size.Size
import eu.kanade.presentation.theme.colorscheme.CoverPalette
import eu.kanade.presentation.theme.colorscheme.CoverPaletteCache
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import eu.kanade.tachiyomi.data.coil.WindowTinyLfuMemoryCache
import eu.kanade.tachiyomi.data.coil.webtoonStrips
import eu.kanade.tachiyomi.data.coil.webtoonTiles
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonTileLayout
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import java.io.ByteArrayOutputStream
import java.io.File
import androidx.compose.ui.graphics.Color as ComposeColor

class ImageMemoryBenchmarkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = TextView(this).apply { text = "Image benchmark running" }
        setContentView(label)
        Thread {
            val directory = File(requireNotNull(getExternalFilesDir(null)), "image-memory").apply { mkdirs() }
            val status = File(directory, "status.txt")
            status.writeText("running")
            try {
                File(directory, "environment.txt").writeText(
                    "api=${Build.VERSION.SDK_INT}\ndevice=${Build.MODEL}\n" +
                        "abi=${Build.SUPPORTED_ABIS.joinToString()}\n" +
                        "heap_bytes=${Runtime.getRuntime().maxMemory()}\nrepetitions=$REPETITIONS\n" +
                        "jpeg=${PAGE_WIDTH}x$PAGE_HEIGHT\nviewport=${VIEW_WIDTH}x$VIEW_HEIGHT\n",
                )
                File(directory, "cache.csv").writeText(benchmarkCaches())
                File(directory, "webtoon.csv").writeText(runBlocking { benchmarkWebtoon() })
                status.writeText("complete")
                runOnUiThread { label.text = "Image benchmark complete" }
            } catch (e: Exception) {
                status.writeText(e.stackTraceToString())
                runOnUiThread { label.text = "Image benchmark failed" }
            }
        }.start()
    }

    private fun benchmarkCaches() = buildString {
        appendLine("cache,policy,iteration,hot_entries_retained,cache_limit,peak_bytes,cpu_ns")
        val hotKeys = List(12) { Key("favorite-$it") }
        val scanKeys = List(512) { Key("scan-$it") }
        val palette = CoverPalette(ComposeColor.Blue, true, 0.3, 0.3)
        repeat(REPETITIONS + WARMUP) { iteration ->
            val policies = listOf("lru", "wtinylfu")
            for (policy in if (iteration % 2 == 0) policies else policies.reversed()) {
                val cache = if (policy == "lru") {
                    MemoryCache.Builder().maxSizeBytes(COVER_BYTES).build()
                } else {
                    WindowTinyLfuMemoryCache(COVER_BYTES)
                }
                val startCpu = Debug.threadCpuTimeNanos()
                repeat(12) {
                    for (key in hotKeys) if (cache[key] == null) cache[key] = Value(CoverImage())
                }
                var peak = cache.size
                for (key in scanKeys) {
                    if (cache[key] == null) cache[key] = Value(CoverImage())
                    peak = maxOf(peak, cache.size)
                }
                val cpu = Debug.threadCpuTimeNanos() - startCpu
                // A key may still be visible through Coil's weak cache. Only strong entries contribute bytes.
                val retained = hotKeys.count { key ->
                    val before = cache.size
                    cache.remove(key)
                    cache.size < before
                }
                if (iteration >= WARMUP) {
                    appendLine("cover,$policy,${iteration - WARMUP + 1},$retained,$COVER_BYTES,$peak,$cpu")
                }
            }
            for (useLfu in if (iteration % 2 == 0) listOf(false, true) else listOf(true, false)) {
                val legacy = LinkedHashMap<Key, CoverPalette>(PALETTE_ENTRIES, 0.75f, true)
                val lfu = CoverPaletteCache(PALETTE_ENTRIES)
                val startCpu = Debug.threadCpuTimeNanos()
                for (key in hotKeys) if (useLfu) lfu.put(key.key, palette) else legacy[key] = palette
                repeat(12) {
                    for (key in hotKeys) check((if (useLfu) lfu.get(key.key) else legacy[key]) === palette)
                }
                for (key in scanKeys) {
                    if (useLfu) {
                        lfu.put(key.key, palette)
                    } else {
                        legacy[key] = palette
                        if (legacy.size > PALETTE_ENTRIES) legacy.remove(legacy.keys.first())
                    }
                }
                val cpu = Debug.threadCpuTimeNanos() - startCpu
                val retained = hotKeys.count { if (useLfu) lfu.get(it.key) != null else legacy.containsKey(it) }
                if (iteration >= WARMUP) {
                    val policy = if (useLfu) "lfu" else "lru"
                    appendLine("palette,$policy,${iteration - WARMUP + 1},$retained,$PALETTE_ENTRIES,,$cpu")
                }
            }
        }
    }

    private suspend fun benchmarkWebtoon(): String {
        val jpeg = fixtureJpeg()
        val viewportRows = VIEW_HEIGHT * PAGE_WIDTH / VIEW_WIDTH
        val lastStart = PAGE_HEIGHT - viewportRows
        val fullScroll = (0 until lastStart step (viewportRows * 2 / 3)).toList() + lastStart
        val workloads = mapOf("partial" to fullScroll.take(2), "full" to fullScroll)
        val output = StringBuilder(
            "workload,mode,iteration,viewports,bitmap_config,first_visible_ms,wall_ms,cpu_ms," +
                "peak_bitmap_bytes,tiles_decoded\n",
        )
        for ((workload, offsets) in workloads) {
            repeat(REPETITIONS + WARMUP) { iteration ->
                val modes = DecodeMode.entries
                for (mode in modes.indices.map { modes[(iteration + it) % modes.size] }) {
                    val result = measureDecode(jpeg, mode, offsets, viewportRows)
                    if (iteration >= WARMUP) {
                        val repetition = iteration - WARMUP + 1
                        output.appendLine("$workload,${mode.name.lowercase()},$repetition,${offsets.size},$result")
                    }
                }
            }
        }
        return output.toString()
    }

    private suspend fun measureDecode(
        jpeg: ByteArray,
        mode: DecodeMode,
        offsets: List<Int>,
        viewportRows: Int,
    ): String {
        val extras = ImageRequest.Builder(this)
            .webtoonStrips(true)
            .webtoonTiles(mode != DecodeMode.EAGER_8888)
            .allowRgb565(mode == DecodeMode.TILED_565)
            .build().extras
        val options = Options(this, size = Size(Dimension.Pixels(VIEW_WIDTH), Dimension.Undefined), extras = extras)
        val tiles = mutableMapOf<Int, Bitmap>()
        var strips = emptyList<Bitmap>()
        var region: ImageDecoder.RegionImage? = null
        try {
            var first = 0L
            var peak = 0L
            var decoded = 0
            lateinit var config: Bitmap.Config
            val start = System.nanoTime()
            val startCpu = Debug.threadCpuTimeNanos()
            val image = ImageSource(Buffer().write(jpeg), FileSystem.SYSTEM).use {
                ImageDecoder(it, options).decode().image
            }
            when (image) {
                is ImageDecoder.StripsImage -> {
                    strips = image.strips
                    check(mode == DecodeMode.EAGER_8888 && strips.isNotEmpty())
                    config = requireNotNull(strips.first().config)
                    peak = image.size
                    first = System.nanoTime() - start
                    decoded = strips.size
                }
                is ImageDecoder.RegionImage -> {
                    region = image
                    check(mode != DecodeMode.EAGER_8888)
                    val layout = WebtoonTileLayout.create(image.width, image.height, VIEW_WIDTH)
                    for (offset in offsets) {
                        val visible = layout.visible(offset, offset + viewportRows)
                        val retained = layout.retain(visible)
                        val iterator = tiles.iterator()
                        while (iterator.hasNext()) {
                            val (index, bitmap) = iterator.next()
                            if (index !in retained) {
                                bitmap.recycle()
                                iterator.remove()
                            }
                        }
                        for (index in visible.asSequence() + retained.asSequence()) {
                            if (index in tiles) continue
                            val bitmap = image.decode(layout.top(index), layout.bottom(index), layout.sampleSize)
                            tiles[index] = bitmap
                            config = requireNotNull(bitmap.config)
                            decoded++
                            peak = maxOf(peak, tiles.values.sumOf { it.allocationByteCount.toLong() })
                            if (first == 0L && visible.all(tiles::containsKey)) first = System.nanoTime() - start
                        }
                    }
                }
                else -> error("Unexpected Webtoon result: ${image::class}")
            }
            val elapsed = System.nanoTime() - start
            val cpu = Debug.threadCpuTimeNanos() - startCpu
            check(config == if (mode == DecodeMode.TILED_565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888)
            return "$config,${first / NANOS_PER_MS},${elapsed / NANOS_PER_MS},${cpu / NANOS_PER_MS},$peak,$decoded"
        } finally {
            region?.close()
            strips.forEach(Bitmap::recycle)
            tiles.values.forEach(Bitmap::recycle)
        }
    }

    private fun fixtureJpeg(): ByteArray {
        val bitmap = createBitmap(PAGE_WIDTH, PAGE_HEIGHT)
        try {
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint()
            canvas.drawColor(Color.WHITE)
            for (y in 0 until PAGE_HEIGHT step 72) {
                paint.color = Color.rgb(y % 256, (y * 3) % 256, (y * 5) % 256)
                canvas.drawRect(24f, y.toFloat(), (PAGE_WIDTH - 24).toFloat(), (y + 56).toFloat(), paint)
            }
            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private enum class DecodeMode { EAGER_8888, TILED_8888, TILED_565 }

    private class CoverImage : Image {
        override val width = 128
        override val height = 128
        override val size = width.toLong() * height * 4
        override val shareable = true
        override fun draw(canvas: Canvas) {}
    }

    companion object {
        private const val REPETITIONS = 7
        private const val WARMUP = 2
        private const val COVER_BYTES = 8L * 1024 * 1024
        private const val PALETTE_ENTRIES = 128
        private const val PAGE_WIDTH = 1800
        private const val PAGE_HEIGHT = 12001
        private const val VIEW_WIDTH = 900
        private const val VIEW_HEIGHT = 1600
        private const val NANOS_PER_MS = 1_000_000.0
    }
}
