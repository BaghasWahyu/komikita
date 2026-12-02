package eu.kanade.presentation.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import mihon.feature.library.FuzzySearchMatcher

@Composable
fun rememberHighlightedText(
    text: String,
    query: String?,
    parseLibraryQuery: Boolean = false,
    onDarkOverlay: Boolean = false,
): AnnotatedString {
    val highlightBackground = if (onDarkOverlay) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val highlightForeground = if (onDarkOverlay) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val style = remember(highlightBackground, highlightForeground) {
        SpanStyle(
            color = highlightForeground,
            background = highlightBackground,
            fontWeight = FontWeight.SemiBold,
        )
    }
    return remember(text, query, style, parseLibraryQuery) {
        buildHighlightedText(
            text = text,
            query = query,
            highlightStyle = style,
            parseLibraryQuery = parseLibraryQuery,
        )
    }
}

internal fun buildHighlightedText(
    text: String,
    query: String?,
    highlightStyle: SpanStyle,
    parseLibraryQuery: Boolean = false,
): AnnotatedString {
    if (query.isNullOrBlank() || text.isEmpty()) {
        return AnnotatedString(text)
    }

    val terms = if (parseLibraryQuery) {
        FuzzySearchMatcher.extractTitleTerms(query)
    } else {
        listOf(query.trim())
    }
    val ranges = FuzzySearchMatcher.highlightRanges(text, terms)
    if (ranges.isEmpty()) {
        return AnnotatedString(text)
    }

    return buildAnnotatedString {
        append(text)
        for (range in ranges) {
            val start = range.first.coerceIn(0, text.length)
            val endExclusive = (range.last + 1).coerceIn(start, text.length)
            if (start < endExclusive) {
                addStyle(highlightStyle, start, endExclusive)
            }
        }
    }
}
