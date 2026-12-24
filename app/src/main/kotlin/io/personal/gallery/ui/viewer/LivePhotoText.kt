package io.personal.gallery.ui.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.personal.gallery.data.smart.OcrEngine
import io.personal.gallery.data.smart.HeavyWork
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** Coordinates always refer to the displayed, EXIF-oriented photo, never the encoded pixel grid. */
internal fun photoFraction(p: Offset, bounds: Rect): Offset? {
    if (!bounds.width.isFinite() || !bounds.height.isFinite() || bounds.width <= 0f || bounds.height <= 0f || !bounds.contains(p)) return null
    return Offset((p.x - bounds.left) / bounds.width, (p.y - bounds.top) / bounds.height)
}

internal fun fittedPhotoBounds(vw: Int, vh: Int, width: Int, height: Int): Rect? {
    if (vw <= 0 || vh <= 0 || width <= 0 || height <= 0) return null
    val scale = minOf(vw.toFloat() / width, vh.toFloat() / height)
    val iw = width * scale; val ih = height * scale
    val x = (vw - iw) / 2f; val y = (vh - ih) / 2f
    return Rect(x, y, x + iw, y + ih)
}

internal data class LiveDocument(val boxes: List<Rect>, val read: Map<Int, String> = emptyMap()) {
    fun hit(p: Offset): Int? = boxes.indices.filter { boxes[it].contains(p) }.minByOrNull { boxes[it].width * boxes[it].height }
    fun complete() = boxes.indices.all { it in read }
    fun allText() = boxes.indices.mapNotNull { read[it]?.takeIf(String::isNotBlank) }.joinToString("\n")
}

/** Only after an explicit hold. Keep geometry and text for this open photo, never its pixels.
 * A targeted request reads one line; select-all reads only the missing lines in detector order. */
private val photoReadLane = Mutex()

internal suspend fun recognizePhoto(
    context: Context, uri: Uri, cached: LiveDocument?, p: Offset, all: Boolean,
): LiveDocument {
    if (cached != null && (if (all) cached.complete() else cached.hit(p)?.let { it in cached.read } != false)) return cached
    return withContext(Dispatchers.Default) {
        photoReadLane.withLock {
            val finish = HeavyWork.begin()
            try {
            currentCoroutineContext().ensureActive()
            val original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { dec, info, _ ->
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val side = max(info.size.width, info.size.height)
                if (side > 2000) {
                    val factor = 2000f / side
                    dec.setTargetSize(max(1, (info.size.width * factor).roundToInt()), max(1, (info.size.height * factor).roundToInt()))
                }
            }
            val bitmap = if (original.config == Bitmap.Config.ARGB_8888) original else try {
                requireNotNull(original.copy(Bitmap.Config.ARGB_8888, false))
            } finally { original.recycle() }
            try {
                val width = bitmap.width.toFloat(); val height = bitmap.height.toFloat()
                currentCoroutineContext().ensureActive()
                OcrEngine(context).use { ocr ->
                    val doc = cached ?: LiveDocument(ocr.detect(bitmap).map { b ->
                        Rect(b.left / width, b.top / height, b.right / width, b.bottom / height)
                    })
                    val result = doc.read.toMutableMap()
                    val indexes = if (all) doc.boxes.indices.toList() else listOfNotNull(doc.hit(p))
                    for (i in indexes) {
                        currentCoroutineContext().ensureActive()
                        if (i in result) continue
                        val b = doc.boxes[i]
                        result[i] = ocr.read(bitmap, listOf(RectF(b.left * width, b.top * height, b.right * width, b.bottom * height))).firstOrNull().orEmpty()
                    }
                    LiveDocument(doc.boxes, result)
                }
            } finally { bitmap.recycle() }
            } finally { finish() }
        }
    }
}
