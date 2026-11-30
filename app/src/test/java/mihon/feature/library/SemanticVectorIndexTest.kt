package mihon.feature.library

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import kotlin.math.sqrt
import kotlin.random.Random

class SemanticVectorIndexTest {

    private data class Doc(
        val id: Long,
        val title: String,
        val description: String?,
        val genre: List<String>?,
        val raw: FloatArray,
    )

    @Test
    fun `quantizeUnit preserves cosine similarity within tight error bound`() {
        val rng = Random(42)
        val dim = 768
        val query = FloatArray(dim) { rng.nextFloat() * 2f - 1f }
        val qQuery = SemanticVectorIndex.quantizeUnit(query)

        repeat(20) {
            val doc = FloatArray(dim) { rng.nextFloat() * 2f - 1f }
            val qDoc = SemanticVectorIndex.quantizeUnit(doc)
            val exactCosine = fp32Cosine(query, doc)
            var dot = 0
            for (i in 0 until dim) {
                dot += qQuery.values[i].toInt() * qDoc.values[i].toInt()
            }
            val approxCosine = dot * qQuery.scale.toDouble() * qDoc.scale.toDouble()
            approxCosine shouldBe (exactCosine plusOrMinus 0.005)
        }
    }

    @Test
    fun `encode and decode support compact Int8 and legacy FP32 formats`() {
        val raw = floatArrayOf(3f, 4f, -2f, 0.5f, 1.25f)
        val quantized = SemanticVectorIndex.quantizeUnit(raw)

        val encoded = SemanticVectorIndex.encodeQuantized(quantized)
        encoded.size shouldBe 4 + raw.size
        val decoded = SemanticVectorIndex.decodeQuantized(encoded, raw.size)!!
        decoded.scale shouldBe quantized.scale
        decoded.values.toList() shouldContainExactly quantized.values.toList()

        val legacyBytes = ByteBuffer.allocate(raw.size * 4).apply {
            raw.forEach { putInt(it.toRawBits()) }
        }.array()
        val fromLegacy = SemanticVectorIndex.decodeQuantized(legacyBytes, raw.size)!!
        fromLegacy.scale shouldBe quantized.scale
        fromLegacy.values.toList() shouldContainExactly quantized.values.toList()

        SemanticVectorIndex.decodeQuantized(ByteArray(3), raw.size) shouldBe null
    }

    @Test
    fun `reuses in-memory cache and only re-resolves changed items`() = runBlocking {
        val index = SemanticVectorIndex()
        val docs = listOf(
            Doc(1L, "A", "desc A", listOf("Action"), floatArrayOf(1f, 0f, 0f, 0f)),
            Doc(2L, "B", "desc B", listOf("Romance"), floatArrayOf(0f, 1f, 0f, 0f)),
            Doc(3L, "C", "desc C", listOf("Fantasy"), floatArrayOf(0.8f, 0.6f, 0f, 0f)),
        )
        var resolvedCount = 0

        val first = index.rank(
            queryRaw = floatArrayOf(1f, 0f, 0f, 0f),
            items = docs,
            idOf = { it.id },
            fingerprintOf = { SemanticVectorIndex.ContentFingerprint(it.title, it.description, it.genre) },
            resolveVector = { doc, _ ->
                resolvedCount++
                SemanticVectorIndex.quantizeUnit(doc.raw)
            },
        )
        first.map { it.id } shouldContainExactly listOf(1L, 3L, 2L)
        resolvedCount shouldBe 3

        // Second search on unchanged items should hit packed matrix directly with zero resolutions.
        val second = index.rank(
            queryRaw = floatArrayOf(0f, 1f, 0f, 0f),
            items = docs,
            idOf = { it.id },
            fingerprintOf = { SemanticVectorIndex.ContentFingerprint(it.title, it.description, it.genre) },
            resolveVector = { doc, _ ->
                resolvedCount++
                SemanticVectorIndex.quantizeUnit(doc.raw)
            },
        )
        second.map { it.id } shouldContainExactly listOf(2L, 3L, 1L)
        resolvedCount shouldBe 3

        // Updating one item should re-resolve only that single item.
        val updatedDocs = listOf(
            docs[0],
            docs[1].copy(description = "updated", raw = floatArrayOf(0.95f, 0.31f, 0f, 0f)),
            docs[2],
        )
        val third = index.rank(
            queryRaw = floatArrayOf(1f, 0f, 0f, 0f),
            items = updatedDocs,
            idOf = { it.id },
            fingerprintOf = { SemanticVectorIndex.ContentFingerprint(it.title, it.description, it.genre) },
            resolveVector = { doc, _ ->
                resolvedCount++
                SemanticVectorIndex.quantizeUnit(doc.raw)
            },
        )
        third.map { it.id } shouldContainExactly listOf(1L, 2L, 3L)
        resolvedCount shouldBe 4
    }

    @Test
    fun `kotlin topK heap matches full sort order with deterministic tie-breaking`() {
        val rng = Random(123)
        val dim = 35 // non-multiple of 4 to test remainder loop
        val count = 200
        val query = ByteArray(dim) { (rng.nextInt(-127, 128)).toByte() }
        val docs = ByteArray(count * dim) { (rng.nextInt(-127, 128)).toByte() }
        val scales = FloatArray(count) { 0.001f + rng.nextFloat() * 0.01f }

        val full = SemanticVectorIndex.rankInt8CosineKotlin(query, docs, scales, dim, count)
        val top15 = SemanticVectorIndex.rankInt8CosineKotlin(query, docs, scales, dim, 15)
        top15.toList() shouldContainExactly full.take(15)

        // Ties should preserve original index order.
        val tieQuery = byteArrayOf(127, 0, 0, 0)
        val tieDocs = byteArrayOf(
            50, 0, 0, 0,
            50, 0, 0, 0,
            100, 0, 0, 0,
            50, 0, 0, 0,
        )
        val tieScales = floatArrayOf(1f, 1f, 1f, 1f)
        SemanticVectorIndex.rankInt8CosineKotlin(tieQuery, tieDocs, tieScales, 4, 4).toList() shouldContainExactly
            listOf(2, 0, 1, 3)
        SemanticVectorIndex.rankInt8CosineKotlin(tieQuery, tieDocs, tieScales, 4, 2).toList() shouldContainExactly
            listOf(2, 0)
    }

    private fun fp32Cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0.0 else dot / denom
    }
}
