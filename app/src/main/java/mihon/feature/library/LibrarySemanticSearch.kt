package mihon.feature.library

import android.content.Context
import android.os.Process
import android.util.AtomicFile
import coil3.disk.DiskCache
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder.EmbeddingType
import com.google.mediapipe.tasks.text.textembedder.TextEmbedder.TextFormatContext
import com.google.mediapipe.tasks.text.textembedder.TextEmbedderResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.ui.library.LibraryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.core.metro.AppCoroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import okio.HashingSink
import okio.Path.Companion.toOkioPath
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

@Inject
@SingleIn(AppScope::class)
class LibrarySemanticSearch(
    private val context: Context,
    @AppCoroutineScope private val appScope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val client by lazy { OkHttpClient() }
    private val vectorIndex = SemanticVectorIndex()
    private var cachedEmbedder: TextEmbedder? = null
    private var idleCloseJob: Job? = null
    private val embeddings by lazy {
        DiskCache.Builder()
            .directory(File(context.cacheDir, "library-embeddings").toOkioPath())
            .maxSizeBytes(16L * 1024 * 1024)
            .build()
    }

    val isSupported: Boolean
        get() = Process.is64Bit()

    suspend fun rank(query: String, items: List<LibraryItem>): List<LibraryItem> {
        if (items.isEmpty()) return emptyList()

        return withContext(Dispatchers.IO) {
            mutex.withLock {
                idleCloseJob?.cancel()
                idleCloseJob = null

                val embedder = try {
                    getOrCreateEmbedderLocked()
                } catch (e: Throwable) {
                    closeEmbedderLocked()
                    throw e
                }

                try {
                    val queryFormat = TextFormatContext.builder()
                        .setTaskType(EmbeddingType.RETRIEVAL_QUERY)
                        .build()
                    val queryRaw = embedder.embed(query.take(1024), queryFormat)
                        .firstEmbedding()
                        .floatEmbedding()

                    vectorIndex.rank(
                        queryRaw = queryRaw,
                        items = items,
                        idOf = { it.id },
                        fingerprintOf = { item ->
                            val manga = item.libraryManga.manga
                            SemanticVectorIndex.ContentFingerprint(
                                title = manga.title,
                                description = manga.description,
                                genre = manga.genre,
                            )
                        },
                        resolveVector = { item, dim ->
                            ensureActive()
                            resolveEmbedding(embedder, item, dim)
                        },
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Drop potentially corrupted native embedder state on non-cancellation failures.
                    closeEmbedderLocked()
                    throw e
                } finally {
                    scheduleIdleCloseLocked()
                }
            }
        }
    }

    private suspend fun getOrCreateEmbedderLocked(): TextEmbedder {
        cachedEmbedder?.let { return it }
        return TextEmbedder.createFromFile(context, getModel()).also { cachedEmbedder = it }
    }

    private fun closeEmbedderLocked() {
        val embedder = cachedEmbedder
        cachedEmbedder = null
        try {
            embedder?.close()
        } catch (_: Throwable) {
        }
    }

    private fun scheduleIdleCloseLocked() {
        if (cachedEmbedder == null) return
        idleCloseJob?.cancel()
        idleCloseJob = appScope.launch(Dispatchers.IO) {
            delay(EMBEDDER_IDLE_TTL)
            mutex.withLock {
                closeEmbedderLocked()
                idleCloseJob = null
            }
        }
    }

    private fun resolveEmbedding(
        embedder: TextEmbedder,
        item: LibraryItem,
        dim: Int,
    ): QuantizedVector {
        val manga = item.libraryManga.manga
        val document = listOfNotNull(manga.genre?.joinToString(", "), manga.description)
            .filter(String::isNotBlank)
            .joinToString("\n")
            .ifBlank { manga.title }
            .take(1200)
        val key = "$MODEL_SHA256\u0000${manga.title}\u0000$document".encodeUtf8().sha256().hex()
        readQuantizedEmbedding(key, dim)?.let { return it }

        val format = TextFormatContext.builder()
            .setTaskType(EmbeddingType.RETRIEVAL_DOCUMENT)
            .setTitle(manga.title)
            .build()
        val raw = embedder.embed(document, format).firstEmbedding().floatEmbedding()
        return SemanticVectorIndex.quantizeUnit(raw).also { writeQuantizedEmbedding(key, it) }
    }

    private fun readQuantizedEmbedding(key: String, dim: Int): QuantizedVector? = try {
        embeddings.openSnapshot(key)?.use { snapshot ->
            val bytes = embeddings.fileSystem.read(snapshot.data) { readByteArray() }
            SemanticVectorIndex.decodeQuantized(bytes, dim)
        }
    } catch (_: IOException) {
        null
    }

    private fun writeQuantizedEmbedding(key: String, vector: QuantizedVector) {
        val editor = embeddings.openEditor(key) ?: return
        try {
            embeddings.fileSystem.write(editor.metadata) {}
            embeddings.fileSystem.write(editor.data) {
                write(SemanticVectorIndex.encodeQuantized(vector))
            }
            editor.commit()
        } catch (_: IOException) {
            editor.abort()
        }
    }

    private suspend fun getModel(): File {
        val file = File(context.noBackupFilesDir, "embedding-gemma-$MODEL_SHA256.task")
        if (file.length() == MODEL_SIZE) return file

        val coroutine = currentCoroutineContext()
        val model = AtomicFile(file)
        val request = Request.Builder().url(MODEL_URL).build()
        client.newCall(request).awaitSuccess().use { response ->
            val source = response.body.source()
            val output = model.startWrite()
            try {
                val hash = HashingSink.sha256(output.sink())
                val sink = hash.buffer()
                var remaining = MODEL_SIZE
                while (remaining > 0) {
                    coroutine.ensureActive()
                    val read = source.read(sink.buffer, minOf(remaining, 64 * 1024L))
                    if (read == -1L) throw IOException("Incomplete semantic search model")
                    sink.emitCompleteSegments()
                    remaining -= read
                }
                sink.flush()
                if (!source.exhausted() || hash.hash.hex() != MODEL_SHA256) {
                    throw IOException("Invalid semantic search model")
                }
                coroutine.ensureActive()
                model.finishWrite(output)
            } catch (e: Throwable) {
                model.failWrite(output)
                throw e
            }
        }
        return file
    }

    private fun TextEmbedderResult.firstEmbedding() = embeddingResult().embeddings().first()

    private companion object {
        const val MODEL_URL = "https://huggingface.co/litert-community/MediaPipe-TextEmbedder-EmbeddingGemma-300M" +
            "/resolve/93c96b51d328c85e4cbbfe3039d3cd9b98d8a55d/embedding_gemma.task"
        const val MODEL_SIZE = 183_816_181L
        const val MODEL_SHA256 = "913b7a1edc7c7c3d1da3979ec1d0648ed9e0a370f181bb59ab177ca4b97707ad"
        val EMBEDDER_IDLE_TTL = 60.seconds
    }
}
