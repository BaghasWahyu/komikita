package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

internal data class WebtoonTileLayout(
    val sampleSize: Int,
    val rows: Int,
    val imageHeight: Int,
) {
    private val lastTile = (imageHeight - 1) / rows

    fun top(tile: Int): Int = tile * rows

    fun bottom(tile: Int): Int = top(tile) + minOf(rows, imageHeight - top(tile))

    fun visible(top: Int, bottom: Int): IntRange {
        val start = top.coerceIn(0, imageHeight)
        val end = bottom.coerceIn(0, imageHeight)
        return if (start < end) (start / rows)..((end - 1) / rows) else IntRange.EMPTY
    }

    fun retain(visible: IntRange): IntRange =
        (visible.first - 1).coerceAtLeast(0)..(visible.last + 1).coerceAtMost(lastTile)

    companion object {
        fun create(width: Int, height: Int, displayWidth: Int): WebtoonTileLayout {
            val displaySample = Integer.highestOneBit((width / displayWidth.coerceAtLeast(1)).coerceAtLeast(1))
            val textureSample = Integer.highestOneBit((width - 1) / MAX_TILE_WIDTH) * 2
            val sample = maxOf(displaySample, textureSample)
            val sampledWidth = (width - 1) / sample + 1
            val sampledRows = TILE_BYTES / (sampledWidth * 4)
            val sourceRows = (sampledRows.toLong() * sample).coerceIn(1L, height.toLong())
            return WebtoonTileLayout(sample, sourceRows.toInt(), height)
        }

        private const val MAX_TILE_WIDTH = 4096
        private const val TILE_BYTES = 4 * 1024 * 1024
    }
}
