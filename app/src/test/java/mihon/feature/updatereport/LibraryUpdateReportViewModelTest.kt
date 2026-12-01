package mihon.feature.updatereport

import eu.kanade.tachiyomi.data.library.LibraryUpdateReport
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport.Entry
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport.Outcome
import eu.kanade.tachiyomi.data.library.LibraryUpdateReport.Status
import io.kotest.matchers.shouldBe
import mihon.feature.updatereport.LibraryUpdateReportViewModel.ReportTab
import org.junit.jupiter.api.Test

class LibraryUpdateReportViewModelTest {

    @Test
    fun `groups failures by reason with fallback and defaults to failed tab`() {
        val report = LibraryUpdateReport(
            startedAt = 100L,
            finishedAt = 200L,
            outcome = Outcome.COMPLETED,
            entries = listOf(
                Entry(1L, 10L, "Zeta", Status.FAILED, "HTTP error 403"),
                Entry(2L, 10L, "Alpha", Status.FAILED, "HTTP error 403"),
                Entry(3L, 20L, "Beta", Status.FAILED, null),
                Entry(4L, 20L, "Gamma", Status.SKIPPED, "Completed"),
                Entry(5L, 10L, "Delta", Status.SUCCESS, newChapters = 3),
                Entry(6L, 10L, "Epsilon", Status.SUCCESS, newChapters = 0),
            ),
        )

        val state = buildReportState(
            report = report,
            unknownReason = "Unknown error",
            resolveSourceName = { "Source $it" },
        )

        state.activeTab shouldBe ReportTab.FAILED
        state.failedCount shouldBe 3
        state.skippedCount shouldBe 1
        state.updatedCount shouldBe 2
        state.failedGroups.map { it.reason } shouldBe listOf("HTTP error 403", "Unknown error")
        state.failedGroups[0].items.map { it.title } shouldBe listOf("Alpha", "Zeta")
        state.failedGroups[1].items.map { it.title } shouldBe listOf("Beta")
        state.updatedItems.map { it.title } shouldBe listOf("Delta", "Epsilon")
    }

    @Test
    fun `defaults to updated tab when there are no failures`() {
        val report = LibraryUpdateReport(
            startedAt = 100L,
            finishedAt = 200L,
            outcome = Outcome.COMPLETED,
            entries = listOf(
                Entry(1L, 10L, "One", Status.SUCCESS, newChapters = 1),
                Entry(2L, 10L, "Two", Status.SKIPPED, "Completed"),
            ),
        )

        val state = buildReportState(
            report = report,
            unknownReason = "Unknown error",
            resolveSourceName = { "Source $it" },
        )

        state.activeTab shouldBe ReportTab.UPDATED
    }

    @Test
    fun `respects preferred tab when populated and falls back when empty`() {
        val report = LibraryUpdateReport(
            startedAt = 100L,
            finishedAt = 200L,
            outcome = Outcome.COMPLETED,
            entries = listOf(
                Entry(1L, 10L, "One", Status.FAILED, "Timeout"),
                Entry(2L, 10L, "Two", Status.SKIPPED, "Completed"),
            ),
        )

        buildReportState(
            report = report,
            unknownReason = "Unknown error",
            resolveSourceName = { "Source $it" },
            preferredTab = ReportTab.SKIPPED,
        ).activeTab shouldBe ReportTab.SKIPPED

        buildReportState(
            report = report,
            unknownReason = "Unknown error",
            resolveSourceName = { "Source $it" },
            preferredTab = ReportTab.UPDATED,
        ).activeTab shouldBe ReportTab.FAILED
    }

    @Test
    fun `formats failed groups for clipboard without creating files`() {
        val report = LibraryUpdateReport(
            startedAt = 100L,
            finishedAt = 200L,
            outcome = Outcome.COMPLETED,
            entries = listOf(
                Entry(1L, 10L, "Zeta", Status.FAILED, "HTTP 500"),
                Entry(2L, 10L, "Alpha", Status.FAILED, "HTTP 500"),
                Entry(3L, 20L, "Beta", Status.FAILED, "Timeout"),
            ),
        )

        val state = buildReportState(
            report = report,
            unknownReason = "Unknown error",
            resolveSourceName = { "Source $it" },
        )

        formatFailedGroups(emptyList()) shouldBe null
        formatFailedGroups(state.failedGroups) shouldBe """
            ! HTTP 500
              # Source 10
                - Alpha
                - Zeta

            ! Timeout
              # Source 20
                - Beta
        """.trimIndent()
    }
}
