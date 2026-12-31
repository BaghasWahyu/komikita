package eu.kanade.presentation.reader.appbars

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import mihon.icons.custommaterialsymbols.CustomMaterialSymbols
import mihon.icons.custommaterialsymbols.rounded.CropOff
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Crop
import mihon.icons.materialsymbols.rounded.FormatListNumbered
import mihon.icons.materialsymbols.rounded.Settings
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_settings
import tachiyomi.i18n.chapters
import tachiyomi.i18n.pref_crop_borders
import tachiyomi.i18n.rotation_type
import tachiyomi.i18n.viewer
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderBottomBar(
    onClickChapterList: () -> Unit,
    readingMode: ReadingMode,
    onClickReadingMode: () -> Unit,
    orientation: ReaderOrientation,
    onClickOrientation: () -> Unit,
    cropEnabled: Boolean,
    onClickCropBorder: () -> Unit,
    onClickSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .pointerInput(Unit) {},
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClickChapterList) {
            Icon(
                imageVector = MaterialSymbols.Rounded.FormatListNumbered,
                contentDescription = stringResource(MR.strings.chapters),
            )
        }

        IconButton(onClick = onClickReadingMode) {
            AnimatedContent(
                targetState = readingMode.icon,
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150)))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.82f, animationSpec = tween(100)))
                },
                label = "ReadingModeIcon",
            ) { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(MR.strings.viewer),
                )
            }
        }

        IconButton(onClick = onClickOrientation) {
            AnimatedContent(
                targetState = orientation.icon,
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150)))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.82f, animationSpec = tween(100)))
                },
                label = "OrientationIcon",
            ) { icon ->
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(MR.strings.rotation_type),
                )
            }
        }

        IconButton(onClick = onClickCropBorder) {
            AnimatedContent(
                targetState = cropEnabled,
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150)))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.82f, animationSpec = tween(100)))
                },
                label = "CropBorderIcon",
            ) { enabled ->
                Icon(
                    imageVector = if (enabled) MaterialSymbols.Rounded.Crop else CustomMaterialSymbols.Rounded.CropOff,
                    contentDescription = stringResource(MR.strings.pref_crop_borders),
                )
            }
        }

        IconButton(onClick = onClickSettings) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Settings,
                contentDescription = stringResource(MR.strings.action_settings),
            )
        }
    }
}
