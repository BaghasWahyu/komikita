package eu.kanade.presentation.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import eu.kanade.presentation.theme.LocalGlassUiEnabled
import mihon.presentation.core.util.isTabletUi
import tachiyomi.presentation.core.theme.glassBorder
import tachiyomi.presentation.core.theme.glassSurfaceColor
import tachiyomi.presentation.core.components.AdaptiveSheet as AdaptiveSheetImpl

/**
 * Sheet with adaptive position aligned to bottom on small screen, otherwise aligned to center
 * and will not be able to dismissed with swipe gesture.
 *
 * Max width of the content is set to 460 dp.
 */
@Composable
fun AdaptiveSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    enableImplicitDismiss: Boolean = true,
    useGlassUi: Boolean = LocalGlassUiEnabled.current,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sheetColor = colors.surfaceContainerHigh

    AdaptiveSheetImpl(
        isTabletUi = isTabletUi(),
        enableImplicitDismiss = enableImplicitDismiss,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        containerColor = if (useGlassUi) glassSurfaceColor(sheetColor, alpha = 0.90f) else sheetColor,
        contentColor = colors.onSurface,
        border = if (useGlassUi) glassBorder() else null,
    ) {
        content()
    }
}
