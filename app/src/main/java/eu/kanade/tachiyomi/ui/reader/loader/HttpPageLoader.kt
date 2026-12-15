package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.source.isComix
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import mihon.core.common.cache.TtlDiskCache
import mihon.data.cache.ChapterCache
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/**
 * Loader used to load chapters from an online source.
 */
internal class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    private val chapterCache: ChapterCache,
    private val appScope: CoroutineScope,
    private val canLoadAhead: () -> Boolean,
    private val isBeingRead: () -> Boolean,
) : PageLoader() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchLock = Any()
    private var prefetchJob: Job? = null
    private val downloadJobs = ConcurrentHashMap<Int, Job>()

    // Viewer requests and retries can start independently of the prefetch loop.
    private val networkSlots = Semaphore(AdaptivePrefetchPolicy.MAX_PARALLELISM)
    private val imageUrlLock = Mutex()
    private val comixSeekOrder = MutableStateFlow<List<ReaderPage>>(emptyList())
    private val leaseLock = Any()
    private val imageLeases = mutableMapOf<Int, TtlDiskCache.Lease>()
    private val prefetchPolicy = AdaptivePrefetchPolicy()
    private var retainedPages = 0..AdaptivePrefetchPolicy.BASE_RETAIN_AHEAD
    private var recycled = false

    /** The page being read, which downloads are planned around. */
    @Volatile
    private var selectedIndex = -1

    override var isLocal: Boolean = false

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = chapterCache.getPageList(chapter.chapter)
            ?: source.getPageList(chapter.chapter.toSChapter())
        if (pages.isNotEmpty()) {
            retainPagesAround(chapter.requestedPage.coerceIn(pages.indices))
        }
        return pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl, page.musicKey)
        }
    }

    /**
     * Loads a page through the queue. Handles re-enqueueing pages if they were evicted from the cache.
     */
    override suspend fun loadPage(page: ReaderPage) {
        withContext(Dispatchers.IO) {
            retainPagesAround(page.index)
            requeueIfNeeded(page)
            launchLoadOnce(page)
        }
    }

    override fun onPageSelected(page: ReaderPage) {
        selectedIndex = page.index
        val plan = synchronized(leaseLock) {
            prefetchPolicy.onPageSelected(page.index).also { applyRetentionWindowLocked(it.retainWindow) }
        }
        scope.launch {
            requeueIfNeeded(page)
            synchronized(prefetchLock) {
                if (page.index != selectedIndex) return@launch
                prefetchJob?.cancel()
                // Start the selected page before walking the chapter to order the rest.
                val selected = launchLoadOnce(page)
                val ordered = pagesInReadingOrder(page.index, plan.direction)
                val keep = ordered.take(plan.keepPageCount).mapTo(HashSet()) { it.index }
                downloadJobs.forEach { (index, job) ->
                    if (index !in keep) job.cancel()
                }
                if (source.isComix()) comixSeekOrder.value = ordered.take(plan.parallelism)
                prefetchJob = scope.launch {
                    prefetch(ordered, selected, plan.parallelism)
                }
            }
        }
    }

    /**
     * Puts [page] back in the queue if it failed or its image was evicted from the cache.
     */
    private suspend fun requeueIfNeeded(page: ReaderPage) {
        val imageUrl = page.imageUrl

        // Check if the image has been deleted
        if (page.status == Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
            page.status = Page.State.Queue
        }

        // Automatically retry failed pages when subscribed to this page
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }
    }

    private fun retainPagesAround(index: Int) {
        synchronized(leaseLock) {
            applyRetentionWindowLocked(prefetchPolicy.currentPlan(index).retainWindow)
        }
    }

    private fun applyRetentionWindowLocked(window: IntRange) {
        retainedPages = window
        val iterator = imageLeases.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in retainedPages) {
                entry.value.close()
                iterator.remove()
            }
        }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }

        val pageIndex = page.index
        val previous = downloadJobs[pageIndex]?.also { it.cancel() }
        scope.launch {
            // Or its end would overwrite this load's status
            previous?.join()
            internalLoadPage(page, force = true)
        }
            .trackAsDownloadJob(pageIndex)
    }

    override fun recycle() {
        super.recycle()
        scope.cancel()
        downloadJobs.clear()
        synchronized(leaseLock) {
            recycled = true
            imageLeases.values.forEach { it.close() }
            imageLeases.clear()
        }
        chapter.pages?.forEach { it.downloadStream?.close() }

        // Cache current page list progress for online chapters to allow a faster reopen
        chapter.pages?.let { pages ->
            appScope.launch(Dispatchers.IO) {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl, it.musicKey) }
                    chapterCache.putPageList(chapter.chapter, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Keeps [this] in [downloadJobs] under [pageIndex] until it completes. The entry is only removed if it still
     * points at this job, so a newer job for the same page isn't evicted by an older one finishing.
     */
    @IgnorableReturnValue
    private fun Job.trackAsDownloadJob(pageIndex: Int) = also { job ->
        downloadJobs[pageIndex] = job
        job.invokeOnCompletion { downloadJobs.remove(pageIndex, job) }
    }

    /**
     * Starts loading [page] unless it's already loaded or a load is already in flight for it. Claiming the slot and
     * starting the job has to be atomic because the viewer and prefetch can request the same page.
     */
    @IgnorableReturnValue
    private fun launchLoadOnce(page: ReaderPage): Job? {
        val pageIndex = page.index
        // isActive is also false before a claimed lazy job starts.
        val previous = downloadJobs[pageIndex]
        if (previous != null && !previous.isCancelled && !previous.isCompleted) return previous
        if (previous == null && page.status !is Page.State.Queue && page.status !is Page.State.Error) return null

        // A cancelled download only puts its page back in the queue once it ends
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            if (page.status is Page.State.Queue || page.status is Page.State.Error) internalLoadPage(page)
        }
        val claimed = if (previous == null) {
            downloadJobs.putIfAbsent(pageIndex, job) == null
        } else {
            downloadJobs.replace(pageIndex, previous, job)
        }
        if (!claimed) {
            job.cancel()
            return launchLoadOnce(page)
        }
        job.invokeOnCompletion { downloadJobs.remove(pageIndex, job) }
        job.start()
        return job
    }

    private fun pagesInReadingOrder(index: Int, direction: Int): List<ReaderPage> {
        val ordered = prefetchPolicy.orderPages(chapter.pages.orEmpty(), index, direction)
        if (canLoadAhead()) return ordered
        val window = if (direction >= 0) {
            (index - 1)..(index + LIMITED_PAGES_AHEAD)
        } else {
            (index - LIMITED_PAGES_AHEAD)..(index + 1)
        }
        return ordered.filter { it.index in window }
    }

    private suspend fun prefetch(pages: List<ReaderPage>, selected: Job?, parallelism: Int) {
        for (position in 1..pages.lastIndex) {
            val page = pages[position]
            if (page.status == Page.State.Ready) continue
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!isBeingRead()) return
                val existing = downloadJobs[page.index]
                if (existing != null && !existing.isCancelled) break

                // Count downloads kept across page turns, including ones started by the viewer.
                val running = downloadJobs.values.filterNot { it.isCompleted || it.isCancelled }
                val limit = if (selected != null && !selected.isCompleted) 2 else parallelism
                if (running.size < limit) {
                    launchLoadOnce(page)
                    break
                }
                select<Unit> {
                    running.forEach { it.onJoin {} }
                }
            }
        }
    }

    private suspend fun getComixImageUrl(page: ReaderPage): String {
        // Comix has a single WebView seek target. Yield to nearer pages only until they
        // have their URLs, so image transfers can overlap.
        return comixSeekOrder.transformLatest { order ->
            for (prior in order) {
                if (prior === page || !isBeingRead()) break
                val job = downloadJobs[prior.index] ?: continue
                if (job.isCancelled) continue
                if (prior.status == Page.State.Queue || prior.status == Page.State.LoadPage) {
                    emit(false)
                    prior.statusFlow.first { it != Page.State.Queue && it != Page.State.LoadPage }
                }
            }
            emit(true)
        }
            .distinctUntilChanged()
            .transformLatest { canSeek ->
                if (canSeek) emit(imageUrlLock.withLock { source.getImageUrl(page) })
            }
            .first()
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    private suspend fun internalLoadPage(page: ReaderPage, force: Boolean = false) {
        try {
            if (page.imageUrl.isNullOrEmpty()) {
                page.status = Page.State.LoadPage
                page.imageUrl = if (source.isComix()) {
                    getComixImageUrl(page)
                } else {
                    networkSlots.withPermit { source.getImageUrl(page) }
                }
            }
            val imageUrl = page.imageUrl!!

            val lease = (if (force) null else chapterCache.acquireImage(imageUrl)) ?: run {
                // Together, so a viewer can't attach a stream after this took the page's
                val live = synchronized(page) {
                    page.status = Page.State.DownloadImage
                    page.downloadStream
                }
                try {
                    networkSlots.withPermit {
                        chapterCache.putImage(imageUrl, source.getImage(page), live)
                    }.also { live?.finish() }
                } catch (e: Throwable) {
                    live?.finish(e)
                    throw e
                }
            }

            val file = lease.file
            synchronized(leaseLock) {
                if (!recycled && page.index in retainedPages) {
                    imageLeases.put(page.index, lease)?.close()
                } else {
                    lease.close()
                }
            }
            page.downloadStream = null
            page.stream = {
                try {
                    file.inputStream()
                } catch (e: FileNotFoundException) {
                    // Gone from the cache since, so it's fetched again and shown once it's back
                    page.status = Page.State.Queue
                    launchLoadOnce(page)
                    throw e
                }
            }
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            page.downloadStream?.close()
            page.downloadStream = null
            // Also when not a CancellationException, as cancelling the call fails its read with an IOException
            if (e is CancellationException || !currentCoroutineContext().isActive) {
                // A page cancelled on a turn has to be eligible for the next pass.
                page.status = Page.State.Queue
                currentCoroutineContext().ensureActive()
                throw e
            }
            page.status = Page.State.Error(e)
        }
    }
}

private const val LIMITED_PAGES_AHEAD = 4
