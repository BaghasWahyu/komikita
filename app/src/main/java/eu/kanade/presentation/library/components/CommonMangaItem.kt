package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.components.rememberHighlightedText
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.sharedMangaCover
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_resume
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground
import tachiyomi.domain.manga.model.MangaCover as MangaCoverModel

object CommonMangaItemDefaults {
    val GridHorizontalSpacer = 8.dp
    val GridVerticalSpacer = 12.dp

    @Suppress("ConstPropertyName")
    const val BrowseFavoriteCoverAlpha = 0.34f
}

private val ContinueReadingButtonSizeSmall = 44.dp

private val ContinueReadingButtonIconSizeSmall = 16.dp

private val ContinueReadingButtonListSpacing = 8.dp

private val CompactButtonSize = 32.dp
private val CompactButtonPadding = 4.dp
private val CompactTitlePadding = 6.dp
private val GridTitleFontSize = 12.sp

private const val GRID_SELECTED_COVER_ALPHA = 0.76f
private val CoverTextOverlayBrush = Brush.verticalGradient(
    0f to Color.Transparent,
    1f to Color(0xCC000000),
)

@Composable
internal fun shouldPlaceCompactTitleBelowCover(cellWidth: Dp): Boolean {
    val buttonWidth = CompactButtonSize + CompactButtonPadding * 2
    val titleWidth = cellWidth - buttonWidth - CompactTitlePadding * 2
    val minTitleWidth = with(LocalDensity.current) { GridTitleFontSize.toDp() * 3 }
    return titleWidth < minTitleWidth
}

/**
 * Compact grid item with the title below the cover when it cannot fit beside the resume button.
 * Accepts null [title] for a cover-only view.
 */
@Composable
fun MangaCompactGridItem(
    coverData: MangaCoverModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isSelected: Boolean = false,
    title: String? = null,
    onClickContinueReading: (() -> Unit)? = null,
    reserveContinueReadingSpace: Boolean = onClickContinueReading != null,
    placeTitleBelowCover: Boolean? = null,
    coverAlpha: Float = 1f,
    coverBadgeStart: @Composable (RowScope.() -> Unit)? = null,
    coverBadgeEnd: @Composable (RowScope.() -> Unit)? = null,
    highlightQuery: String? = null,
    modifier: Modifier = Modifier,
) {
    GridItemSelectable(
        isSelected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    ) {
        val cover: @Composable (String?) -> Unit = { overlayTitle ->
            MangaGridCover(
                cover = {
                    MangaCover.Book(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sharedMangaCover(coverData.mangaId)
                            .alpha(if (isSelected) GRID_SELECTED_COVER_ALPHA else coverAlpha),
                        data = coverData,
                    )
                },
                badgesStart = coverBadgeStart,
                badgesEnd = coverBadgeEnd,
                content = {
                    if (overlayTitle != null) {
                        CoverTextOverlay(
                            title = overlayTitle,
                            highlightQuery = highlightQuery,
                            onClickContinueReading = onClickContinueReading,
                        )
                    } else if (onClickContinueReading != null) {
                        val buttonWidth = if (title == null) {
                            Modifier.fillMaxWidth(0.3f).widthIn(min = 18.dp, max = 40.dp)
                        } else {
                            Modifier.width(CompactButtonSize)
                        }
                        GridContinueReadingButton(
                            onClick = onClickContinueReading,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(CompactButtonPadding)
                                .then(buttonWidth)
                                .aspectRatio(1f),
                        )
                    }
                },
            )
        }
        if (title == null || !reserveContinueReadingSpace) {
            cover(title)
        } else if (placeTitleBelowCover != null) {
            if (placeTitleBelowCover) {
                Column {
                    cover(null)
                    GridItemTitle(
                        modifier = Modifier.padding(top = 4.dp),
                        title = title,
                        highlightQuery = highlightQuery,
                        style = MaterialTheme.typography.titleSmall,
                        minLines = 1,
                    )
                }
            } else {
                cover(title)
            }
        } else {
            BoxWithConstraints {
                if (shouldPlaceCompactTitleBelowCover(maxWidth)) {
                    Column {
                        cover(null)
                        GridItemTitle(
                            modifier = Modifier.padding(top = 4.dp),
                            title = title,
                            highlightQuery = highlightQuery,
                            style = MaterialTheme.typography.titleSmall,
                            minLines = 1,
                        )
                    }
                } else {
                    cover(title)
                }
            }
        }
    }
}

/**
 * Title overlay for [MangaCompactGridItem]
 */
@Composable
private fun BoxScope.CoverTextOverlay(
    title: String,
    highlightQuery: String? = null,
    onClickContinueReading: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
            .background(CoverTextOverlayBrush)
            .fillMaxHeight(0.38f)
            .fillMaxWidth()
            .align(Alignment.BottomCenter),
    )
    Row(
        modifier = Modifier.align(Alignment.BottomStart),
        verticalAlignment = Alignment.Bottom,
    ) {
        GridItemTitle(
            modifier = Modifier
                .weight(1f)
                .padding(CompactTitlePadding),
            title = title,
            highlightQuery = highlightQuery,
            onDarkOverlay = true,
            style = MaterialTheme.typography.titleSmall.copy(
                color = Color.White,
                shadow = Shadow(
                    color = Color.Black,
                    blurRadius = 4f,
                ),
            ),
            minLines = 1,
        )
        if (onClickContinueReading != null) {
            GridContinueReadingButton(
                onClick = onClickContinueReading,
                modifier = Modifier
                    .padding(CompactButtonPadding)
                    .size(CompactButtonSize),
            )
        }
    }
}

/**
 * Layout of grid list item with title below the cover.
 */
@Composable
fun MangaComfortableGridItem(
    coverData: MangaCoverModel,
    title: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isSelected: Boolean = false,
    titleMaxLines: Int = 2,
    coverAlpha: Float = 1f,
    coverBadgeStart: (@Composable RowScope.() -> Unit)? = null,
    coverBadgeEnd: (@Composable RowScope.() -> Unit)? = null,
    onClickContinueReading: (() -> Unit)? = null,
    subtitle: String? = null,
    highlightQuery: String? = null,
    modifier: Modifier = Modifier,
) {
    GridItemSelectable(
        isSelected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
    ) {
        Column {
            MangaGridCover(
                cover = {
                    MangaCover.Book(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sharedMangaCover(coverData.mangaId)
                            .alpha(if (isSelected) GRID_SELECTED_COVER_ALPHA else coverAlpha),
                        data = coverData,
                    )
                },
                badgesStart = coverBadgeStart,
                badgesEnd = coverBadgeEnd,
                content = if (onClickContinueReading != null) {
                    {
                        GridContinueReadingButton(
                            onClick = onClickContinueReading,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .fillMaxWidth(0.3f)
                                .widthIn(min = 18.dp, max = 40.dp)
                                .aspectRatio(1f),
                        )
                    }
                } else {
                    null
                },
            )
            GridItemTitle(
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp, bottom = 2.dp),
                title = title,
                highlightQuery = highlightQuery,
                style = MaterialTheme.typography.titleSmall,
                minLines = 2,
                maxLines = titleMaxLines,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    modifier = Modifier.padding(horizontal = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Common cover layout to add contents to be drawn on top of the cover.
 */
@Composable
private fun MangaGridCover(
    modifier: Modifier = Modifier,
    cover: @Composable BoxScope.() -> Unit = {},
    badgesStart: (@Composable RowScope.() -> Unit)? = null,
    badgesEnd: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable (BoxScope.() -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(MangaCover.Book.ratio)
            .clip(MaterialTheme.shapes.medium),
    ) {
        cover()
        content?.invoke(this)
        if (badgesStart != null) {
            BadgeGroup(
                modifier = Modifier
                    .padding(4.dp)
                    .align(Alignment.TopStart),
                content = badgesStart,
            )
        }

        if (badgesEnd != null) {
            BadgeGroup(
                modifier = Modifier
                    .padding(4.dp)
                    .align(Alignment.TopEnd),
                content = badgesEnd,
            )
        }
    }
}

@Composable
private fun GridItemTitle(
    title: String,
    style: TextStyle,
    minLines: Int,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
    highlightQuery: String? = null,
    onDarkOverlay: Boolean = false,
) {
    val displayTitle = rememberHighlightedText(
        text = title,
        query = highlightQuery,
        parseLibraryQuery = true,
        onDarkOverlay = onDarkOverlay,
    )
    Text(
        modifier = modifier,
        text = displayTitle,
        fontSize = GridTitleFontSize,
        lineHeight = 18.sp,
        minLines = minLines,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        style = style,
    )
}

/**
 * Wrapper for grid items to handle selection state, click and long click.
 */
@Composable
private fun GridItemSelectable(
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .selectedOutline(isSelected = isSelected, color = MaterialTheme.colorScheme.primaryContainer)
            .padding(4.dp),
    ) {
        val contentColor = if (isSelected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            LocalContentColor.current
        }
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}

/**
 * @see GridItemSelectable
 */
private fun Modifier.selectedOutline(
    isSelected: Boolean,
    color: Color,
) = drawBehind { if (isSelected) drawRect(color = color) }

/**
 * Layout of list item.
 */
@Composable
fun MangaListItem(
    coverData: MangaCoverModel,
    title: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    badge: @Composable (RowScope.() -> Unit),
    isSelected: Boolean = false,
    coverAlpha: Float = 1f,
    onClickContinueReading: (() -> Unit)? = null,
    subtitle: String? = null,
    progress: Float? = null,
    highlightQuery: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .selectedBackground(isSelected)
            .heightIn(min = if (subtitle != null) 96.dp else 56.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (subtitle != null) {
            MangaCover.Book(
                modifier = Modifier
                    .height(72.dp)
                    .sharedMangaCover(coverData.mangaId)
                    .alpha(coverAlpha),
                data = coverData,
            )
        } else {
            MangaCover.Square(
                modifier = Modifier
                    .size(40.dp)
                    .sharedMangaCover(coverData.mangaId)
                    .alpha(coverAlpha),
                data = coverData,
            )
        }
        Column(
            modifier = Modifier
                .padding(start = 16.dp, end = 8.dp)
                .weight(1f),
        ) {
            val displayTitle = rememberHighlightedText(
                text = title,
                query = highlightQuery,
                parseLibraryQuery = true,
            )
            Text(
                text = displayTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
        }
        BadgeGroup(content = badge)
        if (onClickContinueReading != null) {
            ContinueReadingButton(
                size = ContinueReadingButtonSizeSmall,
                iconSize = ContinueReadingButtonIconSizeSmall,
                onClick = onClickContinueReading,
                modifier = Modifier.padding(start = ContinueReadingButtonListSpacing),
            )
        }
    }
}

@Composable
private fun GridContinueReadingButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledIconButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f),
            contentColor = contentColorFor(MaterialTheme.colorScheme.primaryContainer),
        ),
        modifier = modifier,
    ) {
        Icon(
            imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
            contentDescription = stringResource(MR.strings.action_resume),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ContinueReadingButton(
    size: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        FilledIconButton(
            onClick = onClick,
            shape = MaterialTheme.shapes.small,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f),
                contentColor = contentColorFor(MaterialTheme.colorScheme.primaryContainer),
            ),
            modifier = Modifier.size(size),
        ) {
            Icon(
                imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                contentDescription = stringResource(MR.strings.action_resume),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}
