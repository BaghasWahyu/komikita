package eu.kanade.tachiyomi.data.coil

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import ca.mpreg.imagedecoder.ImageDecoder
import coil3.Canvas
import coil3.Image
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.allowRgb565
import eu.kanade.tachiyomi.ui.reader.viewer.ContentBounds
import eu.kanade.tachiyomi.ui.reader.viewer.PageImageAnalyzer
import eu.kanade.tachiyomi.ui.reader.viewer.RgbaByteBufferReader
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.BufferedSource
import tachiyomi.core.common.util.system.ImageUtil
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A [Decoder] that uses [ImageDecoder] to decode image formats not supported
 * by the Android system decoder (AVIF, JXL, HEIF, etc.).
 */
class ImageDecoder(private val resources: ImageSource, private val options: Options) : Decoder {

    /**
     * Wraps a raw [ImageDecoder.Frame] as a Coil [Image] for callers that want
     * direct access to the RGBA [java.nio.ByteBuffer] (e.g. the new-decoder path).
     */
    class DecodeResultImage(
        val frame: ImageDecoder.Frame,
        val isHdr: Boolean,
        val hdrHeadroom: Float,
        val gainmap: ImageDecoder.Gainmap?,
    ) : Image {
        val image: java.nio.ByteBuffer get() = frame.image

        // Taken now: a caller may close the frame once it has the pixels.
        override val size: Long = frame.image.capacity().toLong()
        override val width: Int get() = frame.width
        override val height: Int get() = frame.height
        override val shareable: Boolean get() = true
        override fun draw(canvas: Canvas) {}
    }

    /**
     * A page cut into immutable strips of about [STRIP_BYTES] each. The renderer uploads an
     * immutable bitmap only when it is drawn, so only the strips on screen reach the GPU instead of
     * the whole page as one texture.
     */
    class StripsImage(val strips: List<Bitmap>) : Image {
        override val size: Long = strips.sumOf { it.allocationByteCount.toLong() }
        override val width: Int = strips.firstOrNull()?.width ?: 0
        override val height: Int = strips.sumOf { it.height }
        override val shareable: Boolean get() = false
        override fun draw(canvas: Canvas) {}
    }

    internal class RegionImage(
        private val decoder: ImageDecoder,
        private val rgb565: Boolean,
    ) : Image, AutoCloseable {
        override val width = decoder.width
        override val height = decoder.height
        override val size = 0L
        override val shareable = false
        override fun draw(canvas: Canvas) {}

        fun decode(top: Int, bottom: Int, sampleSize: Int): Bitmap {
            val bitmap = decoder.decodeToBitmap(Rect(0, top, width, bottom), sampleSize)
            if (!rgb565) return bitmap
            return bitmap.copy(Bitmap.Config.RGB_565, false)?.also { bitmap.recycle() } ?: bitmap
        }

        override fun close() = decoder.close()
    }

    override suspend fun decode(): DecodeResult {
        if (options.webtoonStrips) return decodeStrips()

        return resources.source().use {
            ImageDecoder.open(it.inputStream()).use { dec ->
                // Raw frame for custom rendering; sampling is the caller's.
                if (options.newDecoder) {
                    return@use DecodeResult(
                        image = DecodeResultImage(
                            dec.decodeNext(),
                            dec.isHdr,
                            dec.hdrHeadroom,
                            if (dec.hdrKind == ImageDecoder.HdrKind.GAINMAP) dec.getGainmap() else null,
                        ),
                        isSampled = false,
                    )
                }

                // Shrunk while decoding. Sizes round up, so may be a pixel over BitmapFactory's.
                val sampleSize = DecodeUtils.calculateInSampleSize(
                    srcWidth = dec.width,
                    srcHeight = dec.height,
                    dstWidth = options.size.widthPx(options.scale) { dec.width },
                    dstHeight = options.size.heightPx(options.scale) { dec.height },
                    scale = options.scale,
                )
                DecodeResult(
                    image = dec.decodeToBitmap(null, sampleSize).asImage(),
                    isSampled = sampleSize > 1,
                )
            }
        }
    }

    private suspend fun decodeStrips(): DecodeResult = stripDecodes.withPermit {
        val decoder = resources.source().use { ImageDecoder.open(it.inputStream()) }
        var ownsDecoder = true
        try {
            val sdr = decoder.hdrKind == ImageDecoder.HdrKind.NONE
            val rgb565 = options.allowRgb565 && sdr && decoder.format == ImageDecoder.Format.JPEG
            val viewWidth = options.size.widthPx(options.scale) { decoder.width }
            val displayedWidth = min(decoder.width, viewWidth)
            val estimatedBytes = displayedWidth.toDouble() * displayedWidth * decoder.height / decoder.width * 4
            val canTile = decoder.format == ImageDecoder.Format.JPEG || decoder.format == ImageDecoder.Format.WEBP
            if (options.webtoonTiles && !options.cropBorders && sdr && canTile && !decoder.isAnimated &&
                decoder.height.toLong() >= 2L * decoder.width && estimatedBytes > TILED_PAGE_BYTES
            ) {
                val result = DecodeResult(RegionImage(decoder, rgb565), isSampled = displayedWidth < decoder.width)
                ownsDecoder = false
                result
            } else {
                decodeWholeStrips(decoder, viewWidth, rgb565)
            }
        } finally {
            if (ownsDecoder) decoder.close()
        }
    }

    private fun decodeWholeStrips(decoder: ImageDecoder, viewWidth: Int, rgb565: Boolean): DecodeResult {
        val isHdr = decoder.isHdr
        val bytesPerPixel = if (isHdr) 8 else 4
        val sampleSize = DecodeUtils.calculateInSampleSize(
            srcWidth = decoder.width,
            srcHeight = decoder.height,
            dstWidth = viewWidth,
            dstHeight = options.size.heightPx(options.scale) { decoder.height },
            scale = options.scale,
        )
        val budgetWidth = sqrt(MAX_PAGE_BYTES.toDouble() / bytesPerPixel * decoder.width / decoder.height).toInt()
        val stripWidth = maxOf(viewWidth, min(decoder.width / sampleSize, budgetWidth))
            .coerceAtMost(MAX_STRIP_WIDTH)
            .coerceIn(1, decoder.width)
        val decodeSample = (decoder.width / stripWidth).coerceAtLeast(1)
        return decoder.decode(null, decodeSample).use { frame ->
            val config = if (isHdr) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
            val stripConfig = if (rgb565) Bitmap.Config.RGB_565 else config
            val rowBytes = frame.width * bytesPerPixel

            val pixelReader = if (!isHdr) RgbaByteBufferReader(frame.image, frame.width) else null
            val bounds = if (options.cropBorders && pixelReader != null) {
                PageImageAnalyzer.detectContentBounds(frame.width, frame.height, pixelReader)
            } else {
                ContentBounds(0, 0, frame.width, frame.height)
            }
            val effectiveStripWidth = min(stripWidth, bounds.width).coerceAtLeast(1)
            val scale = effectiveStripWidth.toFloat() / bounds.width

            // Strips of about the same size in bytes, so each takes about as long to upload
            val stripRows = (STRIP_BYTES / (effectiveStripWidth * bytesPerPixel)).coerceAtLeast(1)
            val bandRows = (stripRows / scale).toInt().coerceIn(1, bounds.height)
            val stripRanges = if (pixelReader != null) {
                PageImageAnalyzer.planStripSplits(
                    startY = bounds.top,
                    endY = bounds.bottom,
                    maxBandRows = bandRows,
                    contentLeft = bounds.left,
                    contentRight = bounds.right,
                    reader = pixelReader,
                )
            } else {
                (bounds.top..<bounds.bottom step bandRows).map { top ->
                    top until min(top + bandRows, bounds.bottom)
                }
            }

            val needsCropOrScale = bounds.left > 0 || bounds.width < frame.width || effectiveStripWidth < bounds.width
            val matrix = if (effectiveStripWidth < bounds.width) {
                Matrix().apply { setScale(scale, scale) }
            } else {
                null
            }
            val band = createBitmap(frame.width, bandRows, config)
            val strips = stripRanges.map { range ->
                val top = range.first
                val rows = range.last - range.first + 1
                if (rows != band.height) band.reconfigure(frame.width, rows, config)
                band.copyPixelsFromBuffer(
                    frame.image.duplicate().apply {
                        position(top * rowBytes)
                        limit((top + rows) * rowBytes)
                    },
                )
                val strip = if (needsCropOrScale) {
                    Bitmap.createBitmap(band, bounds.left, 0, bounds.width, rows, matrix, matrix != null)
                } else {
                    band
                }
                // createBitmap returns a mutable bitmap despite its docs, and copy is the only way to an immutable one
                strip.copy(stripConfig, false).also { if (strip !== band) strip.recycle() }
            }
            band.recycle()
            DecodeResult(image = StripsImage(strips), isSampled = effectiveStripWidth < decoder.width)
        }
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            return if (options.newDecoder || options.webtoonStrips || isApplicable(result.source.source())) {
                ImageDecoder(result.source, options)
            } else {
                null
            }
        }

        private fun isApplicable(source: BufferedSource): Boolean {
            val type = source.peek().inputStream().use {
                ImageUtil.findImageType(it)
            }
            return when (type) {
                ImageUtil.ImageType.AVIF,
                ImageUtil.ImageType.JXL,
                ImageUtil.ImageType.HEIF,
                ImageUtil.ImageType.JP2,
                -> true

                else -> false
            }
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }
}

private const val STRIP_BYTES = 4 * 1024 * 1024
private const val TILED_PAGE_BYTES = 16L * 1024 * 1024

private const val MAX_PAGE_BYTES = 128 * 1024 * 1024

private const val MAX_STRIP_WIDTH = 4096

// Each decode holds the whole native frame until its strips are copied, and the reader loads pages ahead in parallel
private val stripDecodes = Semaphore(1)
