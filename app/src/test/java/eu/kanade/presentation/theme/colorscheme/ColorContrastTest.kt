package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ColorContrastTest {

    @Test
    fun relativeLuminanceMatchesWcagReferenceEndpoints() {
        ColorContrast.relativeLuminance(Color.Black) shouldBe (0.0 plusOrMinus 1e-6)
        ColorContrast.relativeLuminance(Color.White) shouldBe (1.0 plusOrMinus 1e-6)
        ColorContrast.contrastRatio(Color.Black, Color.White) shouldBe (21.0 plusOrMinus 1e-4)
        ColorContrast.contrastRatio(Color.White, Color.Black) shouldBe (21.0 plusOrMinus 1e-4)
        ColorContrast.contrastRatio(Color(0xFF4488CC), Color(0xFF4488CC)) shouldBe (1.0 plusOrMinus 1e-6)
    }

    @Test
    fun ensureContrastPreservesAlreadyCompliantForeground() {
        val compliant = ColorContrast.ensureContrast(
            foreground = Color(0xFF111111),
            background = Color(0xFFFAFAFA),
            minRatio = ColorContrast.WCAG_AA_NORMAL,
        )
        compliant shouldBe Color(0xFF111111)
    }

    @Test
    fun ensureContrastAdjustsLowContrastColorToMeetWcagAa() {
        val darkBackground = Color(0xFF1A1C1E)
        val lowContrastText = Color(0xFF3E4452)
        val adjustedOnDark = ColorContrast.ensureContrast(lowContrastText, darkBackground)
        ColorContrast.contrastRatio(adjustedOnDark, darkBackground) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL

        val lightBackground = Color(0xFFF5F5F5)
        val paleText = Color(0xFFC2C8D0)
        val adjustedOnLight = ColorContrast.ensureContrast(paleText, lightBackground)
        ColorContrast.contrastRatio(adjustedOnLight, lightBackground) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL
    }

    @Test
    fun enforceSchemeContrastFixesLowContrastTokenPairs() {
        val brokenLight = lightColorScheme(
            primary = Color(0xFF90CAF9),
            onPrimary = Color(0xFFFFFFFF),
            secondary = Color(0xFFCFD8DC),
            onSecondary = Color(0xFFECEFF1),
            surface = Color(0xFFF8F9FA),
            onSurface = Color(0xFFCCCCCC),
        )
        val fixedLight = ColorContrast.enforceSchemeContrast(brokenLight)

        ColorContrast.contrastRatio(fixedLight.onPrimary, fixedLight.primary) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL
        ColorContrast.contrastRatio(fixedLight.onSecondary, fixedLight.secondary) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL
        ColorContrast.contrastRatio(fixedLight.onSurface, fixedLight.surface) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL

        val brokenDark = darkColorScheme(
            primary = Color(0xFF1E3A5F),
            onPrimary = Color(0xFF284B75),
            surfaceVariant = Color(0xFF262A30),
            onSurfaceVariant = Color(0xFF424852),
        )
        val fixedDark = ColorContrast.enforceSchemeContrast(brokenDark)

        ColorContrast.contrastRatio(fixedDark.onPrimary, fixedDark.primary) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL
        ColorContrast.contrastRatio(fixedDark.onSurfaceVariant, fixedDark.surfaceVariant) shouldBeGreaterThanOrEqual
            ColorContrast.WCAG_AA_NORMAL
    }

    @Test
    fun adaptiveBackdropAlphaIncreasesOpacityForClashingCovers() {
        val darkTint = Color(0xFF121212)
        val lightText = Color(0xFFF5F5F5)

        val darkCoverAlpha = ColorContrast.adaptiveBackdropAlpha(
            coverLuminance = 0.05,
            tintColor = darkTint,
            textColor = lightText,
            minAlpha = 0.62f,
            maxAlpha = 0.90f,
        )
        val brightCoverAlpha = ColorContrast.adaptiveBackdropAlpha(
            coverLuminance = 0.92,
            tintColor = darkTint,
            textColor = lightText,
            minAlpha = 0.62f,
            maxAlpha = 0.90f,
        )

        darkCoverAlpha shouldBe 0.62f
        brightCoverAlpha shouldBeGreaterThan darkCoverAlpha

        val blendedLum = brightCoverAlpha * ColorContrast.relativeLuminance(darkTint) +
            (1.0 - brightCoverAlpha) * 0.92
        ColorContrast.contrastRatioFromLuminance(
            ColorContrast.relativeLuminance(lightText),
            blendedLum,
        ) shouldBeGreaterThanOrEqual ColorContrast.WCAG_AA_NORMAL
    }
}
