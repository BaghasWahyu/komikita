package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import ca.mpreg.imagedecoder.ImageDecoder.DecodeException
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Draws a webtoon page as a stack of strips, so a very tall page never becomes one huge GPU texture.
 *
 * Ignores all touch events, because the webtoon viewer handles all the gestures.
 */
class WebtoonStripImageView(context: Context) : View(context) {

    private var strips: List<Bitmap> = emptyList()
    private var imageWidth = 0
    private var imageHeight = 0

    private var regionImage: ImageDecoder.RegionImage? = null
    private var tileObserver: ViewTreeObserver? = null
    private val tileScope = MainScope()
    private var tileJob: Job? = null
    private var tileRequest: TileRequest? = null
    private val tiles = mutableMapOf<Int, Bitmap>()
    private val visibleRect = Rect()
    private val origin = Point()
    private val observeTiles = ViewTreeObserver.OnPreDrawListener {
        updateTileRequest()
        true
    }

    private data class TileRequest(val layout: WebtoonTileLayout, val visible: IntRange) {
        val retained = layout.retain(visible)
    }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Applied to the strips as they draw. */
    var colorFilter: ColorFilter?
        get() = paint.colorFilter
        set(value) {
            paint.colorFilter = value
            invalidate()
        }
    private val clipRect = Rect()
    private val dstRect = Rect()

    /** Decodes the page again after its strips were freed off screen. */
    var onReload: (() -> Unit)? = null
    internal var onTileError: (() -> Unit)? = null

    private var isReleasedOffScreen = false

    fun setImage(image: ImageDecoder.StripsImage) {
        releaseStrips()
        releaseRegions()
        isReleasedOffScreen = false
        strips = image.strips
        setImageSize(image.width, image.height)
    }

    internal fun setImage(image: ImageDecoder.RegionImage) {
        releaseStrips()
        releaseRegions()
        isReleasedOffScreen = false
        regionImage = image
        setImageSize(image.width, image.height)
        if (isAttachedToWindow) observeRegionTiles()
    }

    private fun setImageSize(width: Int, height: Int) {
        imageWidth = width
        imageHeight = height
        requestLayout()
        invalidate()
    }

    fun recycle() {
        releaseStrips()
        releaseRegions()
        isReleasedOffScreen = false
        onReload = null
        onTileError = null
        imageWidth = 0
        imageHeight = 0
        requestLayout()
    }

    // The viewer keeps a few pages off screen without recycling them, which adds up for huge pages.
    // The size stays, so the layout doesn't move while the page decodes again.
    override fun onDetachedFromWindow() {
        if (regionImage != null || strips.sumOf { it.allocationByteCount.toLong() } > LARGE_PAGE_BYTES) {
            releaseRegions()
            releaseStrips()
            isReleasedOffScreen = true
        }
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isReleasedOffScreen) {
            isReleasedOffScreen = false
            onReload?.invoke()
        }
        if (regionImage != null) observeRegionTiles()
    }

    // A page's strips can be hundreds of MB, which would otherwise wait for a garbage collection to be freed
    private fun releaseStrips() {
        val released = strips
        strips = emptyList()
        released.forEach(Bitmap::recycle)
    }

    private fun observeRegionTiles() {
        tileObserver = viewTreeObserver.also { it.addOnPreDrawListener(observeTiles) }
    }

    private fun releaseRegions() {
        val image = regionImage
        regionImage = null
        tileObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(observeTiles)
        tileObserver = null
        tileRequest = null
        tiles.clear()
        val job = tileJob
        tileJob = null
        if (job == null) {
            image?.close()
        } else {
            job.cancel()
            job.invokeOnCompletion { image?.close() }
        }
    }

    private fun updateTileRequest() {
        val image = regionImage ?: return
        val request = visibleTiles(image)
        if (request == tileRequest) return
        if (request?.layout != tileRequest?.layout) tiles.clear()
        tileRequest = request
        if (request == null) {
            tiles.clear()
        } else {
            tiles.keys.removeAll { it !in request.retained }
            if (tileJob?.isActive != true) tileJob = tileScope.launch { loadTiles(image) }
        }
        invalidate()
    }

    private fun visibleTiles(image: ImageDecoder.RegionImage): TileRequest? {
        if (width <= 0 || !getGlobalVisibleRect(visibleRect, origin)) return null
        var screenScaleX = 1f
        var screenScaleY = 1f
        var ancestor: View? = this
        while (ancestor != null) {
            screenScaleX *= ancestor.scaleX
            screenScaleY *= ancestor.scaleY
            ancestor = ancestor.parent as? View
        }
        // The recycler scales as a whole, while its visible rect is in root coordinates.
        val sourceScale = image.width.toDouble() / (width * screenScaleY)
        val top = floor((visibleRect.top - origin.y) * sourceScale).toInt()
        val bottom = ceil((visibleRect.bottom - origin.y) * sourceScale).toInt()
        val layout = WebtoonTileLayout.create(image.width, image.height, (width * screenScaleX).roundToInt())
        val visible = layout.visible(top, bottom)
        return if (visible.isEmpty()) null else TileRequest(layout, visible)
    }

    private suspend fun loadTiles(image: ImageDecoder.RegionImage) {
        while (regionImage === image) {
            val request = tileRequest ?: return
            val index = request.visible.firstOrNull { it !in tiles }
                ?: request.retained.firstOrNull { it !in tiles }
                ?: return
            val layout = request.layout
            val bitmap = try {
                withContext(tileDispatcher) { image.decode(layout.top(index), layout.bottom(index), layout.sampleSize) }
            } catch (_: DecodeException) {
                if (regionImage === image) {
                    releaseRegions()
                    onTileError?.invoke()
                }
                return
            }
            val current = tileRequest
            if (regionImage === image && current?.layout == layout && index in current.retained) {
                tiles[index] = bitmap
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (imageWidth > 0) (width.toLong() * imageHeight / imageWidth).toInt() else 0
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        if (imageWidth <= 0) return
        canvas.getClipBounds(clipRect)

        val scale = width.toFloat() / imageWidth
        if (regionImage != null) {
            val layout = tileRequest?.layout ?: return
            for ((tile, bitmap) in tiles) {
                val top = (layout.top(tile) * scale).roundToInt()
                val bottom = (layout.bottom(tile) * scale).roundToInt()
                if (bottom <= clipRect.top || top >= clipRect.bottom) continue
                dstRect.set(0, top, width, bottom)
                canvas.drawBitmap(bitmap, null, dstRect, paint)
            }
            return
        }
        var srcTop = 0
        for (strip in strips) {
            val top = (srcTop * scale).roundToInt()
            srcTop += strip.height
            val bottom = (srcTop * scale).roundToInt()
            if (bottom <= clipRect.top) continue
            if (top >= clipRect.bottom) break
            dstRect.set(0, top, width, bottom)
            canvas.drawBitmap(strip, null, dstRect, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

private const val LARGE_PAGE_BYTES = 64L * 1024 * 1024
private val tileDispatcher = Dispatchers.Default.limitedParallelism(2)
