package eu.kanade.presentation.util

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

val LocalRootNavAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

// Scoped to lists with unique manga IDs on the active page so duplicate covers never share a key
val LocalSharedCoverEnabled = compositionLocalOf { false }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedMangaCover(
    mangaId: Long,
    requireEnabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
): Modifier {
    if (mangaId <= 0L || (requireEnabled && !LocalSharedCoverEnabled.current)) return this
    val sharedScope = LocalSharedTransitionScope.current ?: return this
    val animatedScope = LocalRootNavAnimatedVisibilityScope.current ?: return this
    return with(sharedScope) {
        this@sharedMangaCover.sharedElement(
            sharedContentState = rememberSharedContentState(key = "manga-cover-$mangaId"),
            animatedVisibilityScope = animatedScope,
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}
