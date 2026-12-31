package tachiyomi.presentation.core.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

val LocalGlassUiEnabled = compositionLocalOf { false }

val GlassCoverShape = RoundedCornerShape(12.dp)
val GlassCardShape = RoundedCornerShape(20.dp)
val GlassDockShape = RoundedCornerShape(28.dp)

@Composable
fun isLightTheme(): Boolean = MaterialTheme.colorScheme.background.luminance() > 0.5f

@Composable
fun glassSurfaceColor(
    baseColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    alpha: Float = 0.84f,
): Color {
    return if (isLightTheme()) {
        Color.White.copy(alpha = alpha.coerceIn(0.84f, 0.94f))
    } else {
        lerp(baseColor, Color.White, 0.06f).copy(alpha = alpha)
    }
}

@Composable
fun glassBorder(
    color: Color? = null,
): BorderStroke {
    if (color != null) return BorderStroke(1.dp, color)
    val isLight = isLightTheme()
    val brush = if (isLight) {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.90f),
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.06f),
            ),
        )
    }
    return BorderStroke(1.dp, brush)
}

@Composable
fun glassCardColors(
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    alpha: Float = 0.82f,
): CardColors = CardDefaults.cardColors(
    containerColor = glassSurfaceColor(baseColor = containerColor, alpha = alpha),
    contentColor = contentColor,
)

@Composable
fun glassFilterChipColors(
    selectedContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    selectedLabelColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
): SelectableChipColors {
    val colors = MaterialTheme.colorScheme
    val unselectedContainer = if (isLightTheme()) {
        Color.White.copy(alpha = 0.84f)
    } else {
        lerp(colors.surfaceContainerHigh, Color.White, 0.05f).copy(alpha = 0.72f)
    }
    return FilterChipDefaults.filterChipColors(
        containerColor = unselectedContainer,
        labelColor = colors.onSurface,
        iconColor = colors.onSurfaceVariant,
        selectedContainerColor = selectedContainerColor.copy(alpha = 0.86f),
        selectedLabelColor = selectedLabelColor,
        selectedLeadingIconColor = selectedLabelColor,
    )
}

@Composable
fun glassFilterChipBorder(
    enabled: Boolean,
    selected: Boolean,
): BorderStroke = FilterChipDefaults.filterChipBorder(
    enabled = enabled,
    selected = selected,
    borderColor = if (isLightTheme()) {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    } else {
        Color.White.copy(alpha = 0.16f)
    },
    selectedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
    selectedBorderWidth = 1.dp,
)
