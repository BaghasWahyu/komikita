package eu.kanade.presentation.manga.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size
import tachiyomi.domain.manga.model.Manga

@Composable
internal fun MangaGlassBackdrop(manga: Manga, tint: Brush, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Blurred backdrops don't need full cover resolution; decoding a small bitmap cuts memory and work.
    val request = remember(context, manga.id, manga.thumbnailUrl, manga.coverLastModified) {
        ImageRequest.Builder(context)
            .data(manga)
            .size(BackdropDecodeSize)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .drawWithContent {
                drawContent()
                drawRect(tint)
            }
            .blur(16.dp),
    )
}

private val BackdropDecodeSize = Size(128, 128)
