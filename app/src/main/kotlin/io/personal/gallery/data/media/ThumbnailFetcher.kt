package io.personal.gallery.data.media

import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options

/**
 * Миниатюра из системного кэша Android (ContentResolver.loadThumbnail).
 * Оригинал не декодируется целиком: 200 МП фото не попадают в память ради плитки.
 * Смена поколения или пересоздание базы обновляет кэш даже при неизменной дате файла.
 */
data class ThumbRequest(val uri: Uri, val version: Long, val sizePx: Int, val revision: String = "") {
    constructor(item: io.personal.gallery.core.MediaItem, sizePx: Int) :
        this(MediaStoreSource.uriOf(item), item.dateModifiedSec, sizePx, item.cacheRevision)
}

class ThumbnailKeyer : Keyer<ThumbRequest> {
    override fun key(data: ThumbRequest, options: Options): String =
        "thumb:${data.uri}:${data.version}:${data.sizePx}:${data.revision}"
}

class ThumbnailFetcher(
    private val data: ThumbRequest,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val resolver = options.context.contentResolver
        val signal = CancellationSignal()
        val bitmap = cancellableThumbnail(
            cancelLoad = signal::cancel,
            discardUndelivered = { it: android.graphics.Bitmap -> it.recycle() },
        ) { resolver.loadThumbnail(data.uri, Size(data.sizePx, data.sizePx), signal) }
        return ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    class Factory : Fetcher.Factory<ThumbRequest> {
        override fun create(data: ThumbRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            ThumbnailFetcher(data, options)
    }
}
