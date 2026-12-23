package io.personal.gallery.ui.common

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest

/** A single cache identity for the actual URI and revision, never just a
 * numeric MediaStore id (which can collide across mounted volumes). */
internal fun fullPhotoCacheKey(item: MediaItem): String =
    "full:${MediaStoreSource.uriOf(item)}:${item.dateModifiedSec}:${item.sizeBytes}"

private fun cachedOpeningBitmap(context: Context, item: MediaItem): Bitmap? {
    val cache = SingletonImageLoader.get(context).memoryCache ?: return null
    val uri = MediaStoreSource.uriOf(item)
    val full = fullPhotoCacheKey(item)
    val prefix = "thumb:$uri:${item.dateModifiedSec}:"
    // Read existing bitmap references only; no allocation/copy/decode on UI.
    // The full page (when already displayed) wins, then the best existing grid
    // bucket. ThumbnailFetcher stores BitmapImage; do not convert other types.
    val keys = cache.keys.filter { it.key == full || it.key.startsWith(prefix) }
        .sortedByDescending { if (it.key == full) Int.MAX_VALUE else it.key.removePrefix(prefix).toIntOrNull() ?: 0 }
    for (key in keys) {
        val bitmap = (cache[key]?.image as? BitmapImage)?.bitmap
        if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) return bitmap
    }
    return null
}

/** Synchronous presentation of a bitmap already visible in the grid/viewer,
 * until the caller owns its real preview. Cache miss uses the existing bounded
 * asynchronous thumbnail, never a full decode on the main thread.
 * Original file, cache ownership, gestures and editor state are untouched. */
@Composable
internal fun PhotoOpeningPreview(item: MediaItem, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val uri = remember(item.id, item.volume, item.dateModifiedSec) { MediaStoreSource.uriOf(item) }
    val cached = remember(uri, item.dateModifiedSec, item.sizeBytes) { cachedOpeningBitmap(context, item) }
    if (cached != null) {
        Image(bitmap = remember(cached) { cached.asImageBitmap() }, contentDescription = null,
            contentScale = ContentScale.Fit, modifier = modifier)
    } else {
        AsyncImage(model = remember(uri, item.dateModifiedSec) { ThumbRequest(uri, item.dateModifiedSec, 640) },
            contentDescription = null, contentScale = ContentScale.Fit, modifier = modifier)
    }
}
