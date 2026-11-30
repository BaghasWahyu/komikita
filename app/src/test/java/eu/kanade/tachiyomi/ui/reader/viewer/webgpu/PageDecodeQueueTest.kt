package eu.kanade.tachiyomi.ui.reader.viewer.webgpu

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageDecodeQueueTest {

    private class FakePage(val id: String, var onScreen: Boolean = false)

    @Test
    fun `polls on-screen then prioritized then closest to live viewport anchor`() {
        val queue = PageDecodeQueue<FakePage>()
        val p0 = FakePage("p0")
        val p2 = FakePage("p2")
        val p5 = FakePage("p5")
        val p6 = FakePage("p6")
        val p4 = FakePage("p4")
        val p9 = FakePage("p9", onScreen = true)
        val otherChapter = FakePage("otherCh")

        queue.enqueue(p0, chapterId = 1L, pageIndex = 0, prioritized = false)
        queue.enqueue(p2, chapterId = 1L, pageIndex = 2, prioritized = false)
        queue.enqueue(p4, chapterId = 1L, pageIndex = 4, prioritized = false)
        queue.enqueue(p6, chapterId = 1L, pageIndex = 6, prioritized = false)
        queue.enqueue(p5, chapterId = 1L, pageIndex = 5, prioritized = true)
        queue.enqueue(p9, chapterId = 1L, pageIndex = 9, prioritized = false)
        queue.enqueue(otherChapter, chapterId = 2L, pageIndex = 5, prioritized = false)

        val drained = mutableListOf<String>()
        while (!queue.isEmpty()) {
            drained.add(queue.pollBest(anchorChapterId = 1L, anchorPageIndex = 5) { it.onScreen }!!.id)
        }
        // Order: on-screen (p9) -> prioritized (p5) -> same chapter closest with ahead bias (p6 before p4, then p2, p0) -> other chapter.
        drained shouldContainExactly listOf("p9", "p5", "p6", "p4", "p2", "p0", "otherCh")
    }

    @Test
    fun `re-prioritizes dynamically when viewport anchor moves`() {
        val queue = PageDecodeQueue<FakePage>()
        val pages = List(10) { FakePage("p$it") }
        pages.forEachIndexed { idx, p -> queue.enqueue(p, chapterId = 1L, pageIndex = idx, prioritized = false) }

        // Anchor at page 1 -> pops p1 first.
        queue.pollBest(1L, 1) { false }!!.id shouldBe "p1"
        // User scrolls quickly to page 8 -> next pop immediately jumps to p8, then p9 (ahead), then p7 (behind).
        queue.pollBest(1L, 8) { false }!!.id shouldBe "p8"
        queue.pollBest(1L, 8) { false }!!.id shouldBe "p9"
        queue.pollBest(1L, 8) { false }!!.id shouldBe "p7"
    }

    @Test
    fun `supports upgrade remove and removeWhere cleanly`() {
        val queue = PageDecodeQueue<FakePage>()
        val p1 = FakePage("p1")
        val p2 = FakePage("p2")
        val p3 = FakePage("p3")
        val p4 = FakePage("p4")

        queue.enqueue(p1, 1L, 1, prioritized = false)
        queue.enqueue(p2, 1L, 2, prioritized = false)
        queue.enqueue(p3, 1L, 3, prioritized = false)
        queue.enqueue(p4, 1L, 4, prioritized = false)

        // Upgrade p4 to prioritized and remove p2.
        queue.enqueue(p4, 1L, 4, prioritized = true)
        queue.remove(p2) shouldBe true
        queue.remove(p2) shouldBe false
        queue.size shouldBe 3

        // Drop p1 via removeWhere.
        val removed = mutableListOf<String>()
        queue.removeWhere(predicate = { it === p1 }, onRemoved = { removed.add(it.id) })
        removed shouldContainExactly listOf("p1")
        queue.size shouldBe 2

        // Remaining: p4 (prioritized) then p3.
        queue.pollBest(1L, 3) { false }!!.id shouldBe "p4"
        queue.pollBest(1L, 3) { false }!!.id shouldBe "p3"
        queue.pollBest(1L, 3) { false } shouldBe null
    }
}
