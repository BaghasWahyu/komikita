package mihon.feature.updatereport

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport
import eu.kanade.tachiyomi.data.library.LibraryUpdateReportStore
import eu.kanade.tachiyomi.data.library.LibraryUpdateWorker
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.domain.library.service.LibraryVisibility
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.unknown_error
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class LibraryUpdateReportViewModel(
    private val context: Context,
    reportStore: LibraryUpdateReportStore,
    visibility: LibraryVisibility,
    private val sourceManager: SourceManager,
) : ViewModel() {

    private val subscriberGate = SubscriberGate()

    val snackbarHostState = SnackbarHostState()

    private val _events = Channel<Event>(Int.MAX_VALUE)
    val events: Flow<Event> = _events.receiveAsFlow()

    private val selectedTabOverride = MutableStateFlow<Pair<Long, ReportTab>?>(null)

    val state: StateFlow<State> = combine(
        reportStore.changes(),
        visibility.hiddenMangaIdsFlow(),
        selectedTabOverride,
    ) { report, hiddenIds, tabOverride ->
        if (report == null) {
            return@combine State(isLoading = false)
        }
        val visibleReport = report.withoutHiddenManga(hiddenIds)
        val unknownError = context.stringResource(MR.strings.unknown_error)
        val sourceNames = buildMap {
            for (entry in visibleReport.entries) {
                if (entry.sourceId !in this) {
                    put(entry.sourceId, sourceManager.getOrStub(entry.sourceId).toString())
                }
            }
        }
        buildReportState(
            report = visibleReport,
            unknownReason = unknownError,
            resolveSourceName = { sourceId -> sourceNames[sourceId].orEmpty() },
            preferredTab = tabOverride?.takeIf { it.first == visibleReport.startedAt }?.second,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            viewModelScope + subscriberGate,
            subscriberGate.whileSubscribed(5.seconds),
            State(isLoading = true),
        )

    fun selectTab(tab: ReportTab) {
        val startedAt = state.value.startedAt ?: return
        selectedTabOverride.update { startedAt to tab }
    }

    fun retryFailed() {
        val current = state.value
        val startedAt = current.startedAt ?: return
        if (current.failedCount == 0 || current.outcome == LibraryUpdateReport.Outcome.RUNNING) return
        viewModelScope.launch {
            val started = LibraryUpdateWorker.startNow(context.workManager, retryReport = startedAt)
            _events.send(Event.RetryTriggered(started))
        }
    }

    fun formatErrorsForClipboard(): String? {
        return formatFailedGroups(state.value.failedGroups)
    }

    enum class ReportTab {
        FAILED,
        SKIPPED,
        UPDATED,
    }

    @Immutable
    data class ReportItem(
        val mangaId: Long,
        val sourceName: String,
        val title: String,
        val newChapters: Int = 0,
    )

    @Immutable
    data class EntryGroup(
        val reason: String,
        val items: List<ReportItem>,
    )

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val startedAt: Long? = null,
        val finishedAt: Long? = null,
        val outcome: LibraryUpdateReport.Outcome? = null,
        val activeTab: ReportTab = ReportTab.FAILED,
        val failedGroups: List<EntryGroup> = emptyList(),
        val skippedGroups: List<EntryGroup> = emptyList(),
        val updatedItems: List<ReportItem> = emptyList(),
    ) {
        val hasReport: Boolean
            get() = startedAt != null

        val failedCount: Int
            get() = failedGroups.sumOf { it.items.size }

        val skippedCount: Int
            get() = skippedGroups.sumOf { it.items.size }

        val updatedCount: Int
            get() = updatedItems.size

        val timestamp: Long
            get() = finishedAt ?: startedAt ?: 0L
    }

    sealed interface Event {
        data class RetryTriggered(val started: Boolean) : Event
    }
}

internal fun buildReportState(
    report: LibraryUpdateReport,
    unknownReason: String,
    resolveSourceName: (Long) -> String,
    preferredTab: LibraryUpdateReportViewModel.ReportTab? = null,
): LibraryUpdateReportViewModel.State {
    val failed = mutableListOf<Pair<String, LibraryUpdateReportViewModel.ReportItem>>()
    val skipped = mutableListOf<Pair<String, LibraryUpdateReportViewModel.ReportItem>>()
    val updated = mutableListOf<LibraryUpdateReportViewModel.ReportItem>()

    report.entries.forEach { entry ->
        val item = LibraryUpdateReportViewModel.ReportItem(
            mangaId = entry.mangaId,
            sourceName = resolveSourceName(entry.sourceId),
            title = entry.title,
            newChapters = entry.newChapters,
        )
        when (entry.status) {
            LibraryUpdateReport.Status.FAILED -> {
                val reason = entry.reason?.takeIf { it.isNotBlank() } ?: unknownReason
                failed.add(reason to item)
            }
            LibraryUpdateReport.Status.SKIPPED -> {
                val reason = entry.reason?.takeIf { it.isNotBlank() } ?: unknownReason
                skipped.add(reason to item)
            }
            LibraryUpdateReport.Status.SUCCESS -> {
                updated.add(item)
            }
        }
    }

    val failedGroups = failed.toEntryGroups()
    val skippedGroups = skipped.toEntryGroups()
    val updatedItems = updated.sortedWith(
        compareByDescending<LibraryUpdateReportViewModel.ReportItem> { it.newChapters }
            .thenBy { it.title.lowercase() },
    )

    val defaultTab = when {
        failedGroups.isNotEmpty() -> LibraryUpdateReportViewModel.ReportTab.FAILED
        updatedItems.isNotEmpty() -> LibraryUpdateReportViewModel.ReportTab.UPDATED
        skippedGroups.isNotEmpty() -> LibraryUpdateReportViewModel.ReportTab.SKIPPED
        else -> LibraryUpdateReportViewModel.ReportTab.FAILED
    }

    val activeTab = when (preferredTab) {
        LibraryUpdateReportViewModel.ReportTab.FAILED -> preferredTab
        LibraryUpdateReportViewModel.ReportTab.SKIPPED ->
            if (skippedGroups.isNotEmpty()) preferredTab else defaultTab
        LibraryUpdateReportViewModel.ReportTab.UPDATED ->
            if (updatedItems.isNotEmpty()) preferredTab else defaultTab
        null -> defaultTab
    }

    return LibraryUpdateReportViewModel.State(
        isLoading = false,
        startedAt = report.startedAt,
        finishedAt = report.finishedAt,
        outcome = report.outcome,
        activeTab = activeTab,
        failedGroups = failedGroups,
        skippedGroups = skippedGroups,
        updatedItems = updatedItems,
    )
}

private fun List<Pair<String, LibraryUpdateReportViewModel.ReportItem>>.toEntryGroups():
    List<LibraryUpdateReportViewModel.EntryGroup> {
    return groupBy({ it.first }, { it.second })
        .map { (reason, items) ->
            LibraryUpdateReportViewModel.EntryGroup(
                reason = reason,
                items = items.sortedBy { it.title.lowercase() },
            )
        }
        .sortedWith(
            compareByDescending<LibraryUpdateReportViewModel.EntryGroup> { it.items.size }
                .thenBy { it.reason.lowercase() },
        )
}

internal fun formatFailedGroups(groups: List<LibraryUpdateReportViewModel.EntryGroup>): String? {
    if (groups.isEmpty()) return null
    return buildString {
        groups.forEachIndexed { index, group ->
            if (index > 0) append('\n')
            append("! ").append(group.reason).append('\n')
            group.items.groupBy { it.sourceName }.forEach { (source, items) ->
                append("  # ").append(source).append('\n')
                items.forEach { item ->
                    append("    - ").append(item.title).append('\n')
                }
            }
        }
    }.trimEnd()
}
