package eu.kanade.presentation.reader

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.LocalGlassUiEnabled
import tachiyomi.presentation.core.theme.glassSurfaceColor

@Composable
internal fun readerControlSurfaceColor(): Color {
    val base = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
    return if (LocalGlassUiEnabled.current) {
        glassSurfaceColor(baseColor = base, alpha = 0.86f)
    } else {
        val opacity = if (isSystemInDarkTheme()) 0.90f else 0.95f
        base.copy(alpha = opacity)
    }
}
