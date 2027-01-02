package io.personal.gallery.data.media

import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import io.personal.gallery.core.FaceBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** A bounded crop from the original, in the same oriented coordinates used by the detector.
 * Coil's existing memory cache only; never writes biometric crops to disk. */
internal data class FaceCoverRequest(val uri: Uri, val version: Long, val bytes: Long,
    val bounds: FaceBounds, val sizePx: Int = 480, val orientation: Int = 0, val revision: String = "")

internal class FaceCoverKeyer : Keyer<FaceCoverRequest> {
    override fun key(data: FaceCoverRequest, options: Options): String =
        "face-crop:${data.uri}:${data.version}:${data.bytes}:${data.bounds}:${data.sizePx}:${data.orientation}:${data.revision}"
}

internal class FaceCoverFetcher(private val data: FaceCoverRequest, private val options: Options) : Fetcher {
    override suspend fun fetch(): ImageFetchResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(options.context.contentResolver, data.uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val original = requireNotNull(data.bounds.crop(w,h)) { "Invalid face crop" }
            val scale = minOf(1f, 3072f / max(w,h), data.sizePx.coerceIn(96,640).toFloat()/max(original.width,original.height))
            val tw = max(1,(w*scale).roundToInt())
            val th = max(1,(h*scale).roundToInt())
            val crop = requireNotNull(data.bounds.crop(tw,th))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw,th)
            decoder.setCrop(Rect(crop.left,crop.top,crop.right,crop.bottom))
        }
        try {
            currentCoroutineContext().ensureActive()
            ImageFetchResult(image=bitmap.asImage(), isSampled=true, dataSource=DataSource.DISK)
        } catch (e: Exception) { bitmap.recycle(); throw e }
    }
    class Factory : Fetcher.Factory<FaceCoverRequest> {
        override fun create(data: FaceCoverRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            FaceCoverFetcher(data,options)
    }
}
