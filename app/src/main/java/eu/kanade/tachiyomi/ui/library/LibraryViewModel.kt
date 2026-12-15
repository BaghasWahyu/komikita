package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.core.preference.asState
import eu.kanade.core.util.fastFilterNot
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.library.components.LibraryToolbarTitle
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import mihon.core.common.utils.mutate
import mihon.core.metro.AppCoroutineScope
import mihon.domain.library.model.search.QueryNode
import mihon.feature.library.LibrarySemanticSearch
import mihon.feature.library.rank
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.model.LibrarySort
import tachiyomi.domain.library.model.sort
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.model.legacyLang
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track
import tachiyomi.source.local.isLocal
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LibraryViewModel(
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val getLibraryManga: GetLibraryManga,
    private val getCategories: GetCategories,
    private val getTracksPerManga: GetTracksPerManga,
    private val getNextChapters: GetNextChapters,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getBookmarkedChaptersByMangaId: GetBookmarkedChaptersByMangaId,
    private val setReadStatus: SetReadStatus,
    private val updateManga: UpdateManga,
    private val setMangaCategories: SetMangaCategories,
    private val preferences: BasePreferences,
    private val libraryPreferences: LibraryPreferences,
    private val coverCache: CoverCache,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val downloadCache: DownloadCache,
    private val trackerManager: TrackerManager,
    private val semanticSearch: LibrarySemanticSearch,
) : ViewModel() {

    private val subscriberGate = SubscriberGate()
    private val filterAndSort = LibraryFilterAndSort()

    private val search = MutableStateFlow(Search())

    val supportsSemanticSearch = semanticSearch.isSupported

    private val selection = MutableStateFlow(emptySet</* Manga */ Long>())

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val activeCategoryIndex = MutableStateFlow(libraryPreferences.lastUsedCategory.get())

    private val displayPreferences = combine(
        libraryPreferences.categoryTabs.changes(),
        libraryPreferences.categoryNumberOfItems.changes(),
        libraryPreferences.showContinueReadingButton.changes(),
        ::DisplayPreferences,
    )

    private val hiddenCategoriesFlow: Flow<Set<Long>> = libraryPreferences.hiddenCategories.changes()
        .map { values -> values.mapNotNull { it.toLongOrNull() }.toSet() }
        .distinctUntilChanged()

    private val filterPreferencesFlow: Flow<FilterPreferences> = combine(
        libraryPreferences.autoUpdateMangaRestrictions.changes(),
        preferences.downloadedOnly.changes(),
        libraryPreferences.filterDownloaded.changes(),
        libraryPreferences.filterUnread.changes(),
        libraryPreferences.filterStarted.changes(),
        libraryPreferences.filterBookmarked.changes(),
        libraryPreferences.filterCompleted.changes(),
        libraryPreferences.filterIntervalCustom.changes(),
    ) {
        FilterPreferences(
            skipOutsideReleasePeriod = LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in (it[0] as Set<*>),
            globalFilterDownloaded = it[1] as Boolean,
            filterDownloaded = it[2] as TriState,
            filterUnread = it[3] as TriState,
            filterStarted = it[4] as TriState,
            filterBookmarked = it[5] as TriState,
            filterCompleted = it[6] as TriState,
            filterIntervalCustom = it[7] as TriState,
        )
    }
        .distinctUntilChanged()

    private val hasActiveFilters = combine(
        filterPreferencesFlow,
        getTrackingFiltersFlow(),
    ) { prefs, trackFilters ->
        listOf(
            prefs.filterDownloaded,
            prefs.filterUnread,
            prefs.filterStarted,
            prefs.filterBookmarked,
            prefs.filterCompleted,
            prefs.filterIntervalCustom,
            *trackFilters.values.toTypedArray(),
        )
            .any { it != TriState.DISABLED }
    }
        .distinctUntilChanged()

    // Tracks are only used by tracker filters and the tracker score sort, and loading every track is slow on
    // large libraries
    private val tracks = combine(getCategories.subscribe(), getTrackingFiltersFlow()) { categories, trackingFilters ->
        trackingFilters.values.any { it != TriState.DISABLED } ||
            categories.any { it.sort.type == LibrarySort.Type.TrackerMean }
    }
        .distinctUntilChanged()
        .flatMapLatest { needsTracks -> if (needsTracks) getTracksPerManga.subscribe() else flowOf(emptyMap()) }

    // Shared separately so search, selection and dialog changes still reach [state] before the
    // first query result
    private val library = combine(
        search.debounce { if (it.byMeaning) 0L else 250L },
        getCategories.subscribe(),
        getFavoritesFlow(),
        combine(tracks, getTrackingFiltersFlow(), ::Pair),
        filterPreferencesFlow,
    ) { search, categories, (visibleFavorites, hiddenCategories), (tracksMap, trackingFilters), filterPreferences ->
        val showSystemCategory = visibleFavorites.any { it.libraryManga.categories.contains(0) }
        LibraryData(
            isInitialized = true,
            hiddenCategoryIds = hiddenCategories,
            showSystemCategory = showSystemCategory,
            categories = categories.filterNot { it.id in hiddenCategories },
            favorites = visibleFavorites.applyFilters(tracksMap, trackingFilters, filterPreferences),
            tracksMap = tracksMap,
            loggedInTrackerIds = trackingFilters.keys,
        ) to search
    }
        .distinctUntilChanged()
        .transformLatest { (data, search) ->
            val query = search.query
            when {
                query.isNullOrEmpty() -> emit(data.groupAndSort())
                !search.byMeaning -> {
                    val queryNode = QueryNode.from(query)
                    val ranked = queryNode.rank(data.favorites)
                    emit(
                        data.copy(favorites = ranked.items)
                            .groupAndSort(preserveOrder = ranked.hasRelevanceSpread),
                    )
                }
                search.attempt == 0 -> emit(data.groupAndSort())
                else -> {
                    emit(data.copy(favorites = emptyList()).groupAndSort(search, SemanticSearchStatus.Searching))
                    val ranked = try {
                        semanticSearch.rank(query.trim(), data.favorites)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat { "Semantic search failed: ${e.javaClass.simpleName}" }
                        null
                    } catch (e: LinkageError) {
                        logcat { "Semantic search unavailable: ${e.javaClass.simpleName}" }
                        null
                    }
                    val status = if (ranked != null) SemanticSearchStatus.Results else SemanticSearchStatus.Failed
                    emit(data.copy(favorites = ranked.orEmpty()).groupAndSort(search, status))
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope + subscriberGate, SharingStarted.Eagerly, null)

    val state: StateFlow<State> = combine(
        library,
        combine(search, selection, dialog, ::Triple),
        combine(activeCategoryIndex, displayPreferences, hasActiveFilters, ::Triple),
    ) { library, (search, selection, dialog), (activeCategoryIndex, display, hasActiveFilters) ->
        State(
            isLoading = library == null,
            searchQuery = search.query,
            searchByMeaning = search.byMeaning,
            semanticSearchStatus = if (search.attempt != 0) {
                library?.semanticSearchStatus.takeIf { library?.search == search } ?: SemanticSearchStatus.Searching
            } else {
                null
            },
            selection = selection,
            hasActiveFilters = hasActiveFilters,
            showCategoryTabs = display.showCategoryTabs,
            showMangaCount = display.showMangaCount,
            showMangaContinueButton = display.showMangaContinueButton,
            dialog = dialog,
            libraryData = library?.data ?: LibraryData(),
            activeCategoryIndex = activeCategoryIndex,
            groupedFavorites = library?.groupedFavorites.orEmpty(),
        )
    }
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State())

    private data class DisplayPreferences(
        val showCategoryTabs: Boolean,
        val showMangaCount: Boolean,
        val showMangaContinueButton: Boolean,
    )

    private data class Library(
        val data: LibraryData,
        val groupedFavorites: Map<Category, List<LibraryItem>>,
        val search: Search?,
        val semanticSearchStatus: SemanticSearchStatus?,
    )

    private data class Search(val query: String? = null, val byMeaning: Boolean = false, val attempt: Int = 0)

    enum class SemanticSearchStatus { Searching, Results, Failed }

    private fun LibraryData.groupAndSort(
        search: Search? = null,
        status: SemanticSearchStatus? = null,
        preserveOrder: Boolean = status == SemanticSearchStatus.Results,
    ): Library {
        val groupedItems = filterAndSort.groupAndSort(
            items = favorites,
            categories = categories,
            showSystemCategory = showSystemCategory,
            preserveOrder = preserveOrder,
            trackMap = tracksMap,
            randomSortSeed = libraryPreferences.randomSortSeed.get(),
            trackersProvider = { trackerManager.getAll(loggedInTrackerIds) },
        )
        return Library(this, groupedItems, search, status)
    }

    private fun List<LibraryItem>.applyFilters(
        trackMap: Map<Long, List<Track>>,
        trackingFilter: Map<Long, TriState>,
        preferences: FilterPreferences,
    ): List<LibraryItem> = filterAndSort.filterItems(
        items = this,
        trackMap = trackMap,
        trackingFilter = trackingFilter,
        filterDownloaded = preferences.filterDownloaded,
        filterUnread = preferences.filterUnread,
        filterStarted = preferences.filterStarted,
        filterBookmarked = preferences.filterBookmarked,
        filterCompleted = preferences.filterCompleted,
        filterIntervalCustom = preferences.filterIntervalCustom,
        skipOutsideReleasePeriod = preferences.skipOutsideReleasePeriod,
        globalFilterDownloaded = preferences.globalFilterDownloaded,
    )

    private fun getBadgePreferencesFlow(): Flow<BadgePreferences> {
        return combine(
            combine(
                libraryPreferences.downloadBadge.changes(),
                libraryPreferences.unreadBadge.changes(),
                libraryPreferences.localBadge.changes(),
                libraryPreferences.languageBadge.changes(),
                libraryPreferences.extensionBadge.changes(),
            ) { download, unread, local, language, extension ->
                BadgePreferences(
                    downloadBadge = download,
                    unreadBadge = unread,
                    localBadge = local,
                    languageBadge = language,
                    extensionBadge = extension,
                    hiddenCategories = emptySet(),
                )
            },
            hiddenCategoriesFlow,
        ) { badges, hiddenCategories ->
            badges.copy(hiddenCategories = hiddenCategories)
        }
            .distinctUntilChanged()
    }

    private fun getFavoritesFlow(): Flow<Pair<List<LibraryItem>, Set<Long>>> {
        return combine(
            getLibraryManga.subscribe(),
            getBadgePreferencesFlow(),
            downloadCache.changes.pausedWhileUnsubscribed(),
        ) { allLibraryManga, preferences, _ ->
            val libraryManga = allLibraryManga.filter { it.isVisibleInLibrary(preferences.hiddenCategories) }
            val sources = libraryManga
                .mapTo(mutableSetOf()) { it.manga.source }
                .associateWith { sourceManager.getOrStub(it) }
            val downloadCounts = downloadManager.getDownloadCounts(libraryManga.map { it.manga })
            val items = libraryManga.map { manga ->
                val source = sources.getValue(manga.manga.source)
                val downloadCount = downloadCounts.getValue(manga.id)
                LibraryItem(
                    libraryManga = manga,
                    downloadCount = downloadCount,
                    unreadCount = manga.unreadCount,
                    isLocal = manga.manga.isLocal(),
                    sourceName = source.name.lowercase(),
                    sourceLanguage = source.legacyLang,
                    badges = LibraryItem.Badges(
                        sourceId = manga.manga.source.takeIf { preferences.extensionBadge && !manga.manga.isLocal() },
                        downloadCount = if (preferences.downloadBadge) {
                            downloadCount
                        } else {
                            0
                        },
                        unreadCount = if (preferences.unreadBadge) {
                            manga.unreadCount
                        } else {
                            0
                        },
                        isLocal = if (preferences.localBadge) {
                            manga.manga.isLocal()
                        } else {
                            false
                        },
                        sourceLanguage = if (preferences.languageBadge) {
                            source.legacyLang
                        } else {
                            ""
                        },
                    ),
                )
            }
            items to preferences.hiddenCategories
        }
    }

    /**
     * Flow of tracking filter preferences
     *
     * @return map of track id with the filter value
     */
    private fun getTrackingFiltersFlow(): Flow<Map<Long, TriState>> {
        return trackerManager.loggedInTrackersFlow().flatMapLatest { loggedInTrackers ->
            if (loggedInTrackers.isEmpty()) {
                flowOf(emptyMap())
            } else {
                val filterFlows = loggedInTrackers.map { tracker ->
                    libraryPreferences.filterTracking(tracker.id.toInt()).changes().map { tracker.id to it }
                }
                combine(filterFlows) { it.toMap() }
            }
        }
    }

    private suspend fun getCategoryIds(manga: Manga): Set<Long> {
        return state.value.libraryData.favoritesById[manga.id]
            ?.libraryManga
            ?.categories
            // The library reports no category as 0
            ?.filterTo(mutableSetOf()) { it != 0L }
            ?: getCategories.await(manga.id).mapTo(mutableSetOf()) { it.id }
    }

    suspend fun getNextUnreadChapter(manga: Manga): Chapter? {
        val chapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true)
        return withContext(Dispatchers.Default) {
            chapters.getNextUnread(manga, preferences.downloadedOnly.get(), downloadManager)
        }
    }

    /**
     * Queues the amount specified of unread chapters from the list of selected manga
     */
    fun performDownloadAction(action: DownloadAction) {
        when (action) {
            DownloadAction.NEXT_1_CHAPTER -> downloadNextChapters(1)
            DownloadAction.NEXT_5_CHAPTERS -> downloadNextChapters(5)
            DownloadAction.NEXT_10_CHAPTERS -> downloadNextChapters(10)
            DownloadAction.NEXT_25_CHAPTERS -> downloadNextChapters(25)
            DownloadAction.UNREAD_CHAPTERS -> downloadNextChapters(null)
            DownloadAction.BOOKMARKED_CHAPTERS -> downloadBookmarkedChapters()
        }
        clearSelection()
    }

    private fun downloadNextChapters(amount: Int?) {
        val mangas = selectedManga
        appScope.launch {
            val chaptersByMangaId = getNextChapters.awaitAll(mangas)
            val queuedDownloads = downloadManager.getQueuedDownloadsByChapterId()
            mangas.forEach { manga ->
                val chapters = chaptersByMangaId[manga.id].orEmpty()
                    .filterNotQueuedOrDownloaded(manga, queuedDownloads)
                    .let { if (amount != null) it.take(amount) else it }

                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    private fun downloadBookmarkedChapters() {
        val mangas = selectedManga
        appScope.launch {
            val chaptersByMangaId = getBookmarkedChaptersByMangaId.awaitAll(mangas.map { it.id })
            val queuedDownloads = downloadManager.getQueuedDownloadsByChapterId()
            mangas.forEach { manga ->
                val chapters = chaptersByMangaId[manga.id].orEmpty()
                    .filterNotQueuedOrDownloaded(manga, queuedDownloads)
                downloadManager.downloadChapters(manga, chapters)
            }
        }
    }

    private fun List<Chapter>.filterNotQueuedOrDownloaded(
        manga: Manga,
        queuedDownloads: Map<Long, Download> = downloadManager.getQueuedDownloadsByChapterId(),
    ): List<Chapter> {
        val downloadedChapterIds = downloadManager.getDownloadedChapterIds(this, manga)
        return fastFilterNot { it.id in queuedDownloads || it.id in downloadedChapterIds }
    }

    /**
     * Marks mangas' chapters read status.
     */
    fun markReadSelection(read: Boolean) {
        val selection = selectedManga
        appScope.launch {
            val _ = setReadStatus.await(
                mangas = selection,
                read = read,
            )
        }
        clearSelection()
    }

    /**
     * Remove the selected manga.
     *
     * @param mangas the list of manga to delete.
     * @param deleteFromLibrary whether to delete manga from library.
     * @param deleteChapters whether to delete downloaded chapters.
     */
    fun removeMangas(mangas: List<Manga>, deleteFromLibrary: Boolean, deleteChapters: Boolean) {
        appScope.launch {
            if (deleteFromLibrary) {
                val toDelete = mangas.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(it.id) {
                        favoriteAt = null
                    }
                }
                updateManga.awaitAll(toDelete)
            }

            if (deleteChapters) {
                mangas.forEach { manga ->
                    val source = sourceManager.get(manga.source) as? HttpSource
                    if (source != null) {
                        downloadManager.deleteManga(manga, source)
                    }
                }
            }
        }
    }

    /**
     * Bulk update categories of manga using old and new common categories.
     *
     * @param mangaList the list of manga to move.
     * @param addCategories the categories to add for all mangas.
     * @param removeCategories the categories to remove in all mangas.
     */
    fun setMangaCategories(mangaList: List<Manga>, addCategories: List<Long>, removeCategories: List<Long>) {
        appScope.launch {
            val removeSet = removeCategories.toSet()
            val updates = mangaList.associate { manga ->
                manga.id to getCategoryIds(manga)
                    .subtract(removeSet)
                    .plus(addCategories)
                    .toList()
            }
            setMangaCategories.await(updates)
        }
    }

    private val displayModeState by lazy { libraryPreferences.displayMode.asState(viewModelScope) }
    private val portraitColumnsState by lazy { libraryPreferences.portraitColumns.asState(viewModelScope) }
    private val landscapeColumnsState by lazy { libraryPreferences.landscapeColumns.asState(viewModelScope) }

    fun getDisplayMode(): PreferenceMutableState<LibraryDisplayMode> = displayModeState

    fun getColumnsForOrientation(isLandscape: Boolean): PreferenceMutableState<Int> {
        return if (isLandscape) landscapeColumnsState else portraitColumnsState
    }

    fun getRandomLibraryItemForCurrentCategory(): LibraryItem? {
        val state = state.value
        return state.getItemsForCategoryId(state.activeCategory?.id).randomOrNull()
    }

    fun showSettingsDialog() {
        dialog.update { Dialog.SettingsSheet }
    }

    private data class LastSelection(val categoryId: Long, val mangaId: Long)

    private var lastSelection: LastSelection? = null

    /**
     * Reads from [selection] rather than [state], which is derived asynchronously and can still
     * hold the previous selection immediately after a toggle.
     */
    private val selectedManga: List<Manga>
        get() {
            val favoritesById = state.value.libraryData.favoritesById
            return selection.value.mapNotNull { favoritesById[it]?.libraryManga?.manga }
        }

    fun clearSelection() {
        lastSelection = null
        selection.update { setOf() }
    }

    fun toggleSelection(category: Category, manga: LibraryManga) {
        selection.update { selection ->
            val newSelection = selection.mutate { set ->
                if (!set.remove(manga.id)) set.add(manga.id)
            }
            lastSelection = LastSelection(category.id, manga.id).takeIf { manga.id in newSelection }
            newSelection
        }
    }

    /**
     * Selects all mangas between and including the given manga and the last pressed manga from the
     * same category as the given manga
     */
    fun toggleRangeSelection(category: Category, manga: LibraryManga) {
        val state = state.value
        selection.update { selection ->
            val newSelection = selection.mutate { list ->
                val items = state.getItemsForCategoryId(category.id).fastMap { it.id }
                val lastMangaIndex = lastSelection
                    ?.takeIf { it.categoryId == category.id && it.mangaId in list }
                    ?.let { items.indexOf(it.mangaId) }
                    ?: -1
                val curMangaIndex = items.indexOf(manga.id)
                if (lastMangaIndex == -1 || curMangaIndex == -1) {
                    list.add(manga.id)
                    return@mutate
                }

                val selectionRange = when {
                    lastMangaIndex < curMangaIndex -> lastMangaIndex..curMangaIndex
                    else -> curMangaIndex..lastMangaIndex
                }
                list.addAll(items.subList(selectionRange.first, selectionRange.last + 1))
            }
            lastSelection = LastSelection(category.id, manga.id)
            newSelection
        }
    }

    fun selectAll() {
        lastSelection = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                state.getItemsForCategoryId(state.activeCategory?.id).map { it.id }.let(list::addAll)
            }
        }
    }

    fun invertSelection() {
        lastSelection = null
        val state = state.value
        selection.update { selection ->
            selection.mutate { list ->
                val itemIds = state.getItemsForCategoryId(state.activeCategory?.id).fastMap { it.id }
                itemIds.forEach { id ->
                    if (!list.remove(id)) list.add(id)
                }
            }
        }
    }

    fun search(query: String?) {
        search.update { it.copy(query = query, attempt = 0) }
    }

    fun searchByKeyword(query: String) {
        search.value = Search(query)
    }

    fun toggleSearchByMeaning() {
        search.update { it.copy(byMeaning = !it.byMeaning, attempt = 0) }
    }

    fun submitSemanticSearch() {
        search.update {
            if (it.byMeaning && !it.query.isNullOrBlank()) it.copy(attempt = it.attempt + 1) else it
        }
    }

    fun updateActiveCategoryIndex(index: Int) {
        activeCategoryIndex.update { index }
        // Coerce here rather than reading it back off [state], which is derived asynchronously
        // and would still hold the previous index at this point.
        val lastIndex = state.value.displayedCategories.lastIndex.coerceAtLeast(0)
        libraryPreferences.lastUsedCategory.set(index.coerceIn(0, lastIndex))
    }

    fun openChangeCategoryDialog() {
        viewModelScope.launch {
            // Create a copy of selected manga
            val mangaList = selectedManga

            // Hide the default category because it has a different behavior than the ones from db.
            val categories = state.value.displayedCategories.filter { it.id != 0L }

            val mangaCategoryIds = mangaList.map { getCategoryIds(it) }
            val common = mangaCategoryIds.reduceOrNull { set1, set2 -> set1 intersect set2 }.orEmpty()
            val mix = mangaCategoryIds.flatten().toSet() - common
            val preselected = categories
                .map {
                    when (it.id) {
                        in common -> CheckboxState.State.Checked(it)
                        in mix -> CheckboxState.TriState.Exclude(it)
                        else -> CheckboxState.State.None(it)
                    }
                }

            dialog.update { Dialog.ChangeCategory(mangaList, preselected) }
        }
    }

    fun openDeleteMangaDialog() {
        dialog.update { Dialog.DeleteManga(selectedManga) }
    }

    fun closeDialog() {
        dialog.update { null }
    }

    sealed interface Dialog {
        data object SettingsSheet : Dialog
        data class ChangeCategory(
            val manga: List<Manga>,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog

        data class DeleteManga(val manga: List<Manga>) : Dialog
    }

    @Immutable
    private data class BadgePreferences(
        val downloadBadge: Boolean,
        val unreadBadge: Boolean,
        val localBadge: Boolean,
        val languageBadge: Boolean,
        val extensionBadge: Boolean,
        val hiddenCategories: Set<Long>,
    )

    @Immutable
    private data class FilterPreferences(
        val skipOutsideReleasePeriod: Boolean,
        val globalFilterDownloaded: Boolean,
        val filterDownloaded: TriState,
        val filterUnread: TriState,
        val filterStarted: TriState,
        val filterBookmarked: TriState,
        val filterCompleted: TriState,
        val filterIntervalCustom: TriState,
    )

    @Immutable
    data class LibraryData(
        val isInitialized: Boolean = false,
        val hiddenCategoryIds: Set<Long> = emptySet(),
        val showSystemCategory: Boolean = false,
        val categories: List<Category> = emptyList(),
        val favorites: List<LibraryItem> = emptyList(),
        val tracksMap: Map</* Manga */ Long, List<Track>> = emptyMap(),
        val loggedInTrackerIds: Set<Long> = emptySet(),
    ) {
        val favoritesById by lazy { favorites.associateBy { it.id } }
    }

    @Immutable
    data class State(
        val isInitialized: Boolean = false,
        val isLoading: Boolean = true,
        val searchQuery: String? = null,
        val searchByMeaning: Boolean = false,
        val semanticSearchStatus: SemanticSearchStatus? = null,
        val selection: Set</* Manga */ Long> = setOf(),
        val hasActiveFilters: Boolean = false,
        val showCategoryTabs: Boolean = false,
        val showMangaCount: Boolean = false,
        val showMangaContinueButton: Boolean = false,
        val dialog: Dialog? = null,
        val libraryData: LibraryData = LibraryData(),
        private val activeCategoryIndex: Int = 0,
        private val groupedFavorites: Map<Category, List<LibraryItem>> = emptyMap(),
    ) {
        val displayedCategories: List<Category> = groupedFavorites.keys.toList()

        val coercedActiveCategoryIndex = activeCategoryIndex.coerceIn(
            minimumValue = 0,
            maximumValue = displayedCategories.lastIndex.coerceAtLeast(0),
        )

        val activeCategory: Category? = displayedCategories.getOrNull(coercedActiveCategoryIndex)

        val isLibraryEmpty = libraryData.favorites.isEmpty()

        val selectionMode = selection.isNotEmpty()

        val selectedManga by lazy { selection.mapNotNull { libraryData.favoritesById[it]?.libraryManga?.manga } }

        fun getItemsForCategoryId(categoryId: Long?): List<LibraryItem> {
            if (categoryId == null) return emptyList()
            val category = displayedCategories.find { it.id == categoryId } ?: return emptyList()
            return getItemsForCategory(category)
        }

        fun getItemsForCategory(category: Category): List<LibraryItem> {
            return groupedFavorites[category].orEmpty()
        }

        fun getItemCountForCategory(category: Category): Int? {
            return if (showMangaCount || !searchQuery.isNullOrEmpty()) groupedFavorites[category]?.size else null
        }

        fun getToolbarTitle(
            defaultTitle: String,
            defaultCategoryTitle: String,
            page: Int,
        ): LibraryToolbarTitle {
            val category = displayedCategories.getOrNull(page) ?: return LibraryToolbarTitle(defaultTitle)
            val categoryName = category.let {
                if (it.isSystemCategory) defaultCategoryTitle else it.name
            }
            val title = if (showCategoryTabs) defaultTitle else categoryName
            val count = when {
                !showMangaCount -> null
                !showCategoryTabs -> getItemCountForCategory(category)
                // Whole library count
                else -> libraryData.favorites.size
            }
            return LibraryToolbarTitle(title, count)
        }
    }
}
