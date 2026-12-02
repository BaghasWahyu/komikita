package mihon.feature.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import eu.kanade.presentation.components.buildHighlightedText
import eu.kanade.tachiyomi.ui.library.LibraryItem
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import mihon.domain.library.model.search.QueryNode
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga

class FuzzySearchMatcherTest {

    @Test
    fun exactPrefixAndBoundaryScoresOutrankInteriorAndFuzzyHits() {
        val exact = FuzzySearchMatcher.match("Naruto", "naruto").shouldNotBeNull()
        val prefix = FuzzySearchMatcher.match("Naruto Shippuden", "naruto").shouldNotBeNull()
        val boundary = FuzzySearchMatcher.match("Boruto: Naruto Next", "naruto").shouldNotBeNull()
        val interior = FuzzySearchMatcher.match("Supernaruto", "naruto").shouldNotBeNull()
        val typo = FuzzySearchMatcher.match("Naruto", "narot").shouldNotBeNull()

        exact.score shouldBeGreaterThan prefix.score
        prefix.score shouldBeGreaterThan boundary.score
        boundary.score shouldBeGreaterThan interior.score
        interior.score shouldBeGreaterThan typo.score
    }

    @Test
    fun toleratesTyposTranspositionsAndMergedWords() {
        FuzzySearchMatcher.match("One Piece", "peice").shouldNotBeNull().ranges shouldContainExactly listOf(4..8)
        FuzzySearchMatcher.match("One Piece", "onepeice").shouldNotBeNull().ranges shouldContainExactly listOf(0..8)
        FuzzySearchMatcher.match("Solo Leveling", "levling").shouldNotBeNull().ranges shouldContainExactly listOf(5..12)
        FuzzySearchMatcher.match("Kagurabachi", "kagurabchi").shouldNotBeNull().ranges shouldContainExactly
            listOf(0..10)
    }

    @Test
    fun supportsAcronymSubsequenceMatchingWithPerCharacterSpans() {
        val match = FuzzySearchMatcher.match("One Punch Man", "opm").shouldNotBeNull()
        match.ranges shouldContainExactly listOf(0..0, 4..4, 10..10)
    }

    @Test
    fun rejectsUnrelatedStringsNumericTyposAndShortNonExactQueries() {
        FuzzySearchMatcher.match("Chapter 12", "13").shouldBeNull()
        FuzzySearchMatcher.match("Chapter 123", "124").shouldBeNull()
        FuzzySearchMatcher.match("Berserk", "bx").shouldBeNull()
        FuzzySearchMatcher.match("One Piece", "unmatched").shouldBeNull()
    }

    @Test
    fun extractTitleTermsSkipsNegationsAndNonTitleFields() {
        val terms = FuzzySearchMatcher.extractTitleTerms("one peice -filler author:oda unread>5 title:romance")
        terms shouldContainExactly listOf("one", "peice", "romance")
    }

    @Test
    fun queryNodeRanksExactTitleAboveTypoAndDescriptionMatches() {
        val descOnly = libraryItem(id = 1, title = "Ocean Tales", description = "Inspired by Naruto")
        val typoTitle = libraryItem(id = 2, title = "Narot Chronicles")
        val exactTitle = libraryItem(id = 3, title = "Naruto")

        val ranked = QueryNode.from("naruto").rank(listOf(descOnly, typoTitle, exactTitle))
        ranked.hasRelevanceSpread.shouldBeTrue()
        ranked.items.map { it.id } shouldContainExactly listOf(3L, 2L, 1L)
    }

    @Test
    fun queryNodePreservesNoSpreadForUniformComparisonFilters() {
        val a = libraryItem(id = 1, title = "Alpha", unread = 10)
        val b = libraryItem(id = 2, title = "Beta", unread = 20)

        val ranked = QueryNode.from("unread>5").rank(listOf(a, b))
        ranked.hasRelevanceSpread.shouldBeFalse()
        ranked.items.map { it.id } shouldContainExactly listOf(1L, 2L)
    }

    @Test
    fun buildHighlightedTextAppliesSpanStylesToMatchedRanges() {
        val style = SpanStyle(color = Color.Black, background = Color.Yellow, fontWeight = FontWeight.SemiBold)
        val highlighted = buildHighlightedText(
            text = "One Piece",
            query = "one peice -filler author:oda",
            highlightStyle = style,
            parseLibraryQuery = true,
        )

        highlighted.text shouldBe "One Piece"
        highlighted.spanStyles.map { it.start until it.end } shouldContainExactly listOf(0..2, 4..8)

        val blank = buildHighlightedText(text = "One Piece", query = "  ", highlightStyle = style)
        blank.spanStyles.shouldBeEmpty()
    }

    private fun libraryItem(
        id: Long,
        title: String,
        description: String? = null,
        unread: Long = 0,
    ): LibraryItem {
        val manga = Manga.create().copy(
            id = id,
            title = title,
            description = description,
        )
        return LibraryItem(
            libraryManga = LibraryManga(
                manga = manga,
                categories = listOf(0L),
                totalChapters = unread,
                readCount = 0L,
                bookmarkCount = 0L,
                latestUpload = null,
                chapterFetchedAt = null,
                lastRead = null,
            ),
            downloadCount = 0,
            unreadCount = unread,
            isLocal = false,
            sourceName = "test",
            sourceLanguage = "en",
            badges = LibraryItem.Badges(
                downloadCount = 0,
                unreadCount = unread,
                isLocal = false,
                sourceLanguage = "en",
            ),
        )
    }
}
