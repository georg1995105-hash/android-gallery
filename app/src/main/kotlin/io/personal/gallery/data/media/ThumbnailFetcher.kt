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
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/**
 * Миниатюра из системного кэша Android (ContentResolver.loadThumbnail).
 * Оригинал не декодируется целиком: 200 МП фото не попадают в память ради плитки.
 * [version] — DATE_MODIFIED: после изменения файла кэш автоматически обновится.
 */
data class ThumbRequest(val uri: Uri, val version: Long, val sizePx: Int)

class ThumbnailKeyer : Keyer<ThumbRequest> {
    override fun key(data: ThumbRequest, options: Options): String =
        "thumb:${data.uri}:${data.version}:${data.sizePx}"
}

class ThumbnailFetcher(
    private val data: ThumbRequest,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val resolver = options.context.contentResolver
        val signal = CancellationSignal()
        // Ячейка ушла с экрана — Coil отменяет корутину, а мы отменяем системный запрос.
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { signal.cancel() }
        val bitmap = try {
            resolver.loadThumbnail(data.uri, Size(data.sizePx, data.sizePx), signal)
        } finally {
            handle?.dispose()
        }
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
