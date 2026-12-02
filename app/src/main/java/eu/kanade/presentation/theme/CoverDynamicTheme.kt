package eu.kanade.presentation.theme

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.presentation.theme.colorscheme.BaseColorScheme
import eu.kanade.presentation.theme.colorscheme.ColorContrast
import eu.kanade.presentation.theme.colorscheme.CoverColorExtractor
import eu.kanade.presentation.theme.colorscheme.CoverPalette
import eu.kanade.presentation.theme.colorscheme.CoverPaletteCache
import eu.kanade.presentation.theme.colorscheme.MonetCompatColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.model.Manga

internal val LocalCoverPalette = compositionLocalOf<CoverPalette?> { null }

private const val COVER_SAMPLE_SIZE_PX = 64
private const val SCHEME_TRANSITION_MS = 300

/**
 * Wraps [content] in a [MaterialExpressiveTheme] whose [ColorScheme] adapts smoothly to the
 * quantized seed color of [manga]'s cover while enforcing WCAG AA contrast and respecting dark/AMOLED modes.
 */
@Composable
internal fun CoverDynamicTheme(
    manga: Manga,
    content: @Composable () -> Unit,
) {
    val palette = rememberCoverPalette(manga)
    val baseScheme = MaterialTheme.colorScheme
    val isDark = isSystemInDarkTheme()
    val isAmoled = LocalAmoledEnabled.current

    val targetScheme = remember(palette, baseScheme, isDark, isAmoled) {
        if (palette == null || !palette.isChromatic) {
            baseScheme
        } else {
            val generated = MonetCompatColorScheme.generateColorSchemeFromSeed(
                seed = palette.seedColor,
                dark = isDark,
            )
            val themed = if (isDark && isAmoled) {
                BaseColorScheme.applyAmoledOverrides(
                    scheme = generated,
                    overrideDarkSurfaceContainers = true,
                )
            } else {
                generated
            }
            ColorContrast.enforceSchemeContrast(themed)
        }
    }

    val animatedScheme = animateCoverColorScheme(targetScheme)
    CompositionLocalProvider(LocalCoverPalette provides palette) {
        MaterialExpressiveTheme(
            colorScheme = animatedScheme,
            content = content,
        )
    }
}

@Composable
private fun rememberCoverPalette(manga: Manga): CoverPalette? {
    val context = LocalContext.current
    val cacheKey = remember(manga.id, manga.thumbnailUrl, manga.coverLastModified) {
        "${manga.id};${manga.thumbnailUrl.orEmpty()};${manga.coverLastModified}"
    }
    var palette by remember(cacheKey) { mutableStateOf(CoverPaletteCache.Shared.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (palette != null) return@LaunchedEffect

        val extracted = withContext(Dispatchers.Default) {
            val request = ImageRequest.Builder(context)
                .data(manga)
                .size(COVER_SAMPLE_SIZE_PX, COVER_SAMPLE_SIZE_PX)
                .allowHardware(false)
                // Avoid polluting display memory cache with tiny downsampled analysis bitmaps.
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()

            val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
                ?: return@withContext null

            val rawBitmap = result.image.toBitmap()
            val softwareBitmap = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                rawBitmap.config == Bitmap.Config.HARDWARE
            ) {
                rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                rawBitmap
            } ?: return@withContext null

            try {
                val width = softwareBitmap.width
                val height = softwareBitmap.height
                if (width <= 0 || height <= 0) return@withContext null
                val pixels = IntArray(width * height)
                softwareBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                CoverColorExtractor.extract(pixels, width, height)
            } finally {
                if (softwareBitmap !== rawBitmap) {
                    softwareBitmap.recycle()
                }
            }
        }

        if (extracted != null) {
            CoverPaletteCache.Shared.put(cacheKey, extracted)
            palette = extracted
        }
    }

    return palette
}

@Composable
private fun animateCoverColorScheme(target: ColorScheme): ColorScheme {
    val spec: AnimationSpec<Color> = remember { tween(durationMillis = SCHEME_TRANSITION_MS) }

    @Composable
    fun Color.animated(): Color = animateColorAsState(
        targetValue = this,
        animationSpec = spec,
        label = "CoverDynamicColor",
    ).value

    return target.copy(
        primary = target.primary.animated(),
        onPrimary = target.onPrimary.animated(),
        primaryContainer = target.primaryContainer.animated(),
        onPrimaryContainer = target.onPrimaryContainer.animated(),
        secondary = target.secondary.animated(),
        onSecondary = target.onSecondary.animated(),
        secondaryContainer = target.secondaryContainer.animated(),
        onSecondaryContainer = target.onSecondaryContainer.animated(),
        tertiary = target.tertiary.animated(),
        onTertiary = target.onTertiary.animated(),
        tertiaryContainer = target.tertiaryContainer.animated(),
        onTertiaryContainer = target.onTertiaryContainer.animated(),
        background = target.background.animated(),
        onBackground = target.onBackground.animated(),
        surface = target.surface.animated(),
        onSurface = target.onSurface.animated(),
        surfaceVariant = target.surfaceVariant.animated(),
        onSurfaceVariant = target.onSurfaceVariant.animated(),
        surfaceTint = target.surfaceTint.animated(),
        outline = target.outline.animated(),
        outlineVariant = target.outlineVariant.animated(),
        surfaceContainerLowest = target.surfaceContainerLowest.animated(),
        surfaceContainerLow = target.surfaceContainerLow.animated(),
        surfaceContainer = target.surfaceContainer.animated(),
        surfaceContainerHigh = target.surfaceContainerHigh.animated(),
        surfaceContainerHighest = target.surfaceContainerHighest.animated(),
    )
}
