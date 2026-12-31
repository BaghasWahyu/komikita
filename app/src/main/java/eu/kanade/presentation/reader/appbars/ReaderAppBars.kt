package eu.kanade.presentation.reader.appbars

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.reader.components.AutoScrollControls
import eu.kanade.presentation.reader.components.ChapterNavigator
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import eu.kanade.presentation.reader.readerControlSurfaceColor
import eu.kanade.presentation.theme.LocalGlassUiEnabled
import eu.kanade.presentation.util.InteractionPhysics
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import mihon.presentation.core.util.isTabletUi
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.theme.GlassCardShape
import tachiyomi.presentation.core.theme.glassBorder

private val readerBarsSlideAnimationSpec = InteractionPhysics.ReaderBarsSlideSpring
private val readerBarsFadeAnimationSpec = InteractionPhysics.ReaderBarsFadeSpring

@Composable
fun ReaderAppBars(
    visible: Boolean,

    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    onClickTopAppBar: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,

    chapterNavigatorType: ChapterNavigatorType,
    verticalNavigatorHeight: Float,
    onNextChapter: () -> Unit,
    enabledNext: Boolean,
    onPreviousChapter: () -> Unit,
    enabledPrevious: Boolean,
    currentPage: Int,
    totalPages: Int,
    onPageIndexChange: (Int) -> Unit,
    onPageIndexChangeFinished: () -> Unit,

    showAutoScrollControls: Boolean,
    onAutoScrollFaster: () -> Unit,
    onStartAutoScroll: () -> Unit,
    onAutoScrollSlower: () -> Unit,

    onClickChapterList: () -> Unit,
    readingMode: ReadingMode,
    onClickReadingMode: () -> Unit,
    orientation: ReaderOrientation,
    onClickOrientation: () -> Unit,
    cropEnabled: Boolean,
    onClickCropBorder: () -> Unit,
    onClickSettings: () -> Unit,
) {
    val backgroundColor = readerControlSurfaceColor()
    val useGlassUi = LocalGlassUiEnabled.current
    val glassBorderStroke = if (useGlassUi) glassBorder() else null
    val navigatorInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)

    Column(modifier = Modifier.fillMaxHeight()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { -it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { -it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            val topModifier = if (useGlassUi) {
                Modifier
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(GlassCardShape)
                    .background(backgroundColor)
                    .border(glassBorderStroke!!, GlassCardShape)
                    .clickable(onClick = onClickTopAppBar)
            } else {
                Modifier
                    .background(backgroundColor)
                    .clickable(onClick = onClickTopAppBar)
            }
            ReaderTopBar(
                modifier = topModifier,
                mangaTitle = mangaTitle,
                chapterTitle = chapterTitle,
                navigateUp = navigateUp,
                bookmarked = bookmarked,
                onToggleBookmarked = onToggleBookmarked,
                onOpenInWebView = onOpenInWebView,
                onOpenInBrowser = onOpenInBrowser,
                onShare = onShare,
            )
        }

        if (!chapterNavigatorType.isHorizontal()) {
            val sliderOnLeft = chapterNavigatorType == ChapterNavigatorType.VERTICAL_LEFT
            CompositionLocalProvider(
                LocalLayoutDirection provides if (sliderOnLeft) LayoutDirection.Ltr else LayoutDirection.Rtl,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Horizontal)),
                ) {
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInHorizontally(readerBarsSlideAnimationSpec) { if (sliderOnLeft) -it else it } +
                            fadeIn(readerBarsFadeAnimationSpec),
                        exit = slideOutHorizontally(readerBarsSlideAnimationSpec) { if (sliderOnLeft) -it else it } +
                            fadeOut(readerBarsFadeAnimationSpec),
                    ) {
                        Row {
                            Spacer(modifier = Modifier.width(MaterialTheme.padding.small))
                            Box(
                                modifier = Modifier.fillMaxHeight(),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                ChapterNavigator(
                                    modifier = Modifier
                                        .heightIn(min = 112.dp)
                                        .fillMaxHeight(verticalNavigatorHeight),
                                    type = chapterNavigatorType,
                                    onNextChapter = onNextChapter,
                                    enabledNext = enabledNext,
                                    onPreviousChapter = onPreviousChapter,
                                    enabledPrevious = enabledPrevious,
                                    currentPage = currentPage,
                                    totalPages = totalPages,
                                    onPageIndexChange = onPageIndexChange,
                                    onPageIndexChangeFinished = onPageIndexChangeFinished,
                                )
                            }
                        }
                    }
                    // Across from the navigator rather than in the bottom bar, which would lift its bottom off the bar
                    AnimatedVisibility(
                        visible = visible && showAutoScrollControls,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        enter = slideInVertically(readerBarsSlideAnimationSpec) { it } +
                            fadeIn(readerBarsFadeAnimationSpec),
                        exit = slideOutVertically(readerBarsSlideAnimationSpec) { it } +
                            fadeOut(readerBarsFadeAnimationSpec),
                    ) {
                        Box(contentAlignment = Alignment.BottomEnd) {
                            AutoScrollControls(
                                onFaster = onAutoScrollFaster,
                                onStart = onStartAutoScroll,
                                onSlower = onAutoScrollSlower,
                                modifier = Modifier.padding(bottom = if (isTabletUi()) 24.dp else 8.dp),
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                AnimatedVisibility(
                    visible = showAutoScrollControls && chapterNavigatorType.isHorizontal(),
                    modifier = Modifier
                        .align(AbsoluteAlignment.Right)
                        .windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Right)),
                    enter = slideInVertically(readerBarsSlideAnimationSpec) { it / 2 } +
                        fadeIn(readerBarsFadeAnimationSpec),
                    exit = slideOutVertically(readerBarsSlideAnimationSpec) { it / 2 } +
                        fadeOut(readerBarsFadeAnimationSpec),
                ) {
                    AutoScrollControls(
                        onFaster = onAutoScrollFaster,
                        onStart = onStartAutoScroll,
                        onSlower = onAutoScrollSlower,
                    )
                }
                if (chapterNavigatorType.isHorizontal()) {
                    ChapterNavigator(
                        modifier = Modifier.windowInsetsPadding(navigatorInsets.only(WindowInsetsSides.Horizontal)),
                        type = chapterNavigatorType,
                        onNextChapter = onNextChapter,
                        enabledNext = enabledNext,
                        onPreviousChapter = onPreviousChapter,
                        enabledPrevious = enabledPrevious,
                        currentPage = currentPage,
                        totalPages = totalPages,
                        onPageIndexChange = onPageIndexChange,
                        onPageIndexChangeFinished = onPageIndexChangeFinished,
                    )
                }
                val bottomModifier = if (useGlassUi) {
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .clip(GlassCardShape)
                        .background(backgroundColor)
                        .border(glassBorderStroke!!, GlassCardShape)
                        .padding(horizontal = MaterialTheme.padding.small)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .background(backgroundColor)
                        .padding(horizontal = MaterialTheme.padding.small)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                }
                ReaderBottomBar(
                    modifier = bottomModifier,
                    onClickChapterList = onClickChapterList,
                    readingMode = readingMode,
                    onClickReadingMode = onClickReadingMode,
                    orientation = orientation,
                    onClickOrientation = onClickOrientation,
                    cropEnabled = cropEnabled,
                    onClickCropBorder = onClickCropBorder,
                    onClickSettings = onClickSettings,
                )
            }
        }
    }
}
