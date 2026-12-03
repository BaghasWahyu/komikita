package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WebtoonTileLayoutTest {

    @Test
    fun `samples to the display width and uses more detail at higher zoom`() {
        WebtoonTileLayout.create(2400, 12000, 900).sampleSize shouldBe 2
        WebtoonTileLayout.create(2400, 12000, 1800).sampleSize shouldBe 1
        WebtoonTileLayout.create(8193, 24000, 9000).sampleSize shouldBe 4
    }

    @Test
    fun `only the visible tiles and their immediate neighbors are retained`() {
        val layout = WebtoonTileLayout(sampleSize = 2, rows = 1000, imageHeight = 4501)
        val visible = layout.visible(1000, 3000)

        visible shouldBe (1..2)
        layout.retain(visible) shouldBe (0..3)
        layout.retain(layout.visible(4400, 5000)) shouldBe (3..4)
        layout.visible(4501, 5000).isEmpty() shouldBe true
    }

    @Test
    fun `the last tile ends at the exact source height`() {
        val layout = WebtoonTileLayout(sampleSize = 4, rows = 1000, imageHeight = 3001)

        layout.bottom(2) shouldBe layout.top(3)
        layout.bottom(3) shouldBe 3001
    }
}
