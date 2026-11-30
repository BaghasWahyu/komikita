package app.komikita.core.nativecore

/** Optional native quantized vector similarity ranking; failure leaves the Kotlin path available. */
object NativeVectorEngine {
    // Match the Rust limit (64 MiB) so oversized matrices skip JNI transfers.
    private const val MAX_NATIVE_MATRIX_BYTES = 64 * 1024 * 1024

    @Volatile
    private var available = NativeLibrary.isAvailable

    fun rankInt8Cosine(
        query: ByteArray,
        documents: ByteArray,
        scales: FloatArray,
        dim: Int,
        topK: Int = scales.size,
    ): IntArray? {
        if (!available || dim <= 0 || query.size != dim || topK < 0) return null
        if (documents.size > MAX_NATIVE_MATRIX_BYTES) return null
        val expectedSize = scales.size.toLong() * dim.toLong()
        if (documents.size.toLong() != expectedSize) return null
        return try {
            nativeRankInt8Cosine(query, documents, scales, dim, topK)
        } catch (_: LinkageError) {
            available = false
            null
        }
    }

    @JvmStatic
    private external fun nativeRankInt8Cosine(
        query: ByteArray,
        documents: ByteArray,
        scales: FloatArray,
        dim: Int,
        topK: Int,
    ): IntArray?
}
