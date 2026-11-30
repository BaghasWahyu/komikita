package app.komikita.core.nativecore

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeVectorEngineTest {
    @Test
    fun ranksQuantizedVectorsThroughJni() {
        val query = byteArrayOf(127, 0, 0, 0)
        val documents = byteArrayOf(
            60, 0, 0, 0,
            127, 0, 0, 0,
            127, 0, 0, 0,
            -127, 0, 0, 0,
        )
        val scales = floatArrayOf(1.0f, 0.25f, 1.0f, 1.0f)

        assertArrayEquals(
            intArrayOf(2, 0, 1, 3),
            NativeVectorEngine.rankInt8Cosine(query, documents, scales, dim = 4),
        )
        assertArrayEquals(
            intArrayOf(2, 0),
            NativeVectorEngine.rankInt8Cosine(query, documents, scales, dim = 4, topK = 2),
        )
    }

    @Test
    fun rejectsMismatchedDimensions() {
        assertNull(
            NativeVectorEngine.rankInt8Cosine(
                query = byteArrayOf(1, 2),
                documents = byteArrayOf(1, 2, 3),
                scales = floatArrayOf(1.0f),
                dim = 2,
            ),
        )
        assertNull(
            NativeVectorEngine.rankInt8Cosine(
                query = byteArrayOf(),
                documents = byteArrayOf(),
                scales = floatArrayOf(),
                dim = 0,
            ),
        )
    }
}
