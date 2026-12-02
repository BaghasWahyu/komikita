package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * WCAG 2.1 relative luminance and contrast enforcement utilities for dynamic color schemes
 * and cover-overlaid surfaces.
 */
internal object ColorContrast {

    const val WCAG_AA_NORMAL = 4.5
    const val WCAG_AA_LARGE = 3.0
    const val WCAG_AAA_NORMAL = 7.0

    private const val BINARY_SEARCH_STEPS = 14

    // Precomputed sRGB-to-linear table avoids repeated pow() calls during pixel loops.
    private val linearChannelTable = DoubleArray(256) { value ->
        val srgb = value / 255.0
        if (srgb <= 0.04045) {
            srgb / 12.92
        } else {
            ((srgb + 0.055) / 1.055).pow(2.4)
        }
    }

    fun relativeLuminanceArgb(argb: Int): Double {
        val r = linearChannelTable[(argb ushr 16) and 0xFF]
        val g = linearChannelTable[(argb ushr 8) and 0xFF]
        val b = linearChannelTable[argb and 0xFF]
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun relativeLuminance(color: Color): Double = relativeLuminanceArgb(color.toArgb())

    fun contrastRatioFromLuminance(l1: Double, l2: Double): Double {
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double =
        contrastRatioFromLuminance(relativeLuminanceArgb(foregroundArgb), relativeLuminanceArgb(backgroundArgb))

    fun contrastRatio(foreground: Color, background: Color): Double =
        contrastRatio(foreground.toArgb(), background.toArgb())

    /**
     * Adjusts [foregroundArgb] toward white or black (whichever achieves higher contrast against
     * [backgroundArgb]) using binary search until the pair meets [minRatio], preserving alpha
     * and keeping the hue as close to the original as possible.
     */
    fun ensureContrast(
        foregroundArgb: Int,
        backgroundArgb: Int,
        minRatio: Double = WCAG_AA_NORMAL,
    ): Int {
        val bgLum = relativeLuminanceArgb(backgroundArgb)
        if (contrastRatioFromLuminance(relativeLuminanceArgb(foregroundArgb), bgLum) >= minRatio) {
            return foregroundArgb
        }

        val alpha = foregroundArgb ushr 24
        val fgR = (foregroundArgb ushr 16) and 0xFF
        val fgG = (foregroundArgb ushr 8) and 0xFF
        val fgB = foregroundArgb and 0xFF

        val targetChannel = if (contrastRatioFromLuminance(1.0, bgLum) >= contrastRatioFromLuminance(0.0, bgLum)) {
            255
        } else {
            0
        }

        val extremeArgb = (alpha shl 24) or (targetChannel shl 16) or (targetChannel shl 8) or targetChannel
        if (contrastRatioFromLuminance(relativeLuminanceArgb(extremeArgb), bgLum) < minRatio) {
            return extremeArgb
        }

        var low = 0.0
        var high = 1.0
        var bestArgb = extremeArgb

        repeat(BINARY_SEARCH_STEPS) {
            val mid = (low + high) * 0.5
            val candidate = blendTowardChannel(alpha, fgR, fgG, fgB, targetChannel, mid)
            if (contrastRatioFromLuminance(relativeLuminanceArgb(candidate), bgLum) >= minRatio) {
                bestArgb = candidate
                high = mid
            } else {
                low = mid
            }
        }

        return bestArgb
    }

    fun ensureContrast(
        foreground: Color,
        background: Color,
        minRatio: Double = WCAG_AA_NORMAL,
    ): Color = Color(ensureContrast(foreground.toArgb(), background.toArgb(), minRatio))

    /**
     * Computes the lowest tint alpha within `[minAlpha, maxAlpha]` that, when [tintColor] is
     * composited over a backdrop of [coverLuminance], yields at least [minRatio] WCAG contrast
     * against [textColor].
     */
    fun adaptiveBackdropAlpha(
        coverLuminance: Double,
        tintColor: Color,
        textColor: Color,
        minAlpha: Float = 0.62f,
        maxAlpha: Float = 0.92f,
        minRatio: Double = WCAG_AA_NORMAL,
    ): Float {
        val clampedCoverLum = coverLuminance.coerceIn(0.0, 1.0)
        val tintLum = relativeLuminance(tintColor)
        val textLum = relativeLuminance(textColor)

        fun blendedLuminance(alpha: Float): Double =
            alpha * tintLum + (1.0 - alpha) * clampedCoverLum

        if (contrastRatioFromLuminance(textLum, blendedLuminance(minAlpha)) >= minRatio) {
            return minAlpha
        }
        if (contrastRatioFromLuminance(textLum, blendedLuminance(maxAlpha)) < minRatio) {
            return maxAlpha
        }

        var low = minAlpha
        var high = maxAlpha
        repeat(BINARY_SEARCH_STEPS) {
            val mid = (low + high) * 0.5f
            if (contrastRatioFromLuminance(textLum, blendedLuminance(mid)) >= minRatio) {
                high = mid
            } else {
                low = mid
            }
        }
        return high
    }

    fun enforceSchemeContrast(
        scheme: ColorScheme,
        minRatio: Double = WCAG_AA_NORMAL,
    ): ColorScheme = scheme.copy(
        onPrimary = ensureContrast(scheme.onPrimary, scheme.primary, minRatio),
        onPrimaryContainer = ensureContrast(scheme.onPrimaryContainer, scheme.primaryContainer, minRatio),
        onSecondary = ensureContrast(scheme.onSecondary, scheme.secondary, minRatio),
        onSecondaryContainer = ensureContrast(scheme.onSecondaryContainer, scheme.secondaryContainer, minRatio),
        onTertiary = ensureContrast(scheme.onTertiary, scheme.tertiary, minRatio),
        onTertiaryContainer = ensureContrast(scheme.onTertiaryContainer, scheme.tertiaryContainer, minRatio),
        onBackground = ensureContrast(scheme.onBackground, scheme.background, minRatio),
        onSurface = ensureContrast(scheme.onSurface, scheme.surface, minRatio),
        onSurfaceVariant = ensureContrast(scheme.onSurfaceVariant, scheme.surfaceVariant, minRatio),
        inverseOnSurface = ensureContrast(scheme.inverseOnSurface, scheme.inverseSurface, minRatio),
        onError = ensureContrast(scheme.onError, scheme.error, minRatio),
        onErrorContainer = ensureContrast(scheme.onErrorContainer, scheme.errorContainer, minRatio),
    )

    private fun blendTowardChannel(
        alpha: Int,
        r: Int,
        g: Int,
        b: Int,
        target: Int,
        fraction: Double,
    ): Int {
        val nr = (r + (target - r) * fraction).roundToInt().coerceIn(0, 255)
        val ng = (g + (target - g) * fraction).roundToInt().coerceIn(0, 255)
        val nb = (b + (target - b) * fraction).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}
