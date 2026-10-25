package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.InpaintMath
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RegionReader
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Умный ластик: фрагмент исходника вокруг маски (без чтения всего фото) → предыдущие удаления →
 * 512×512 → LaMa → результат хранится отдельно и накладывается по маске при показе и сохранении.
 * Оригинал не меняется.
 */
object ObjectRemover {
    class Result(val annotation: Annotation.Inpaint, val patch: Bitmap, val modelMs: Long, val totalMs: Long)

    fun remove(
        context: Context,
        uri: Uri,
        source: EditorSource,
        previous: List<Annotation>,
        patches: Map<String, Bitmap>,
        strokes: List<MaskStroke>,
        inpainter: LamaInpainter,
        isCancelled: () -> Boolean = { false },
    ): Result {
        fun checkCancellation() { if (isCancelled()) throw InpaintException("Отменено") }
        checkCancellation()
        val started = System.nanoTime()
        val srcW = source.srcWidth
        val srcH = source.srcHeight
        val n = InpaintMath.region(strokes, srcW, srcH) ?: throw InpaintException("Сначала закрасьте объект кистью")
        // Целые пиксели: модель и наложение используют одну и ту же область.
        val px = Rect(
            floor(n.left * srcW).toInt().coerceIn(0, srcW - 1),
            floor(n.top * srcH).toInt().coerceIn(0, srcH - 1),
            ceil(n.right * srcW).toInt().coerceIn(1, srcW),
            ceil(n.bottom * srcH).toInt().coerceIn(1, srcH),
        )
        val region = NRect(px.left.toFloat() / srcW, px.top.toFloat() / srcH, px.right.toFloat() / srcW, px.bottom.toFloat() / srcH)

        checkCancellation()
        val fragment = RegionReader.read(context, uri, px, srcW, srcH, LamaInpainter.SIZE)
        var input: Bitmap? = null
        try {
            checkCancellation()
            // Предыдущие удаления должны быть видны модели, иначе старый объект «вернётся».
            val earlier = previous.filterIsInstance<Annotation.Inpaint>()
            if (earlier.isNotEmpty()) {
                PhotoRenderer.composite(
                    fragment, earlier, srcW, srcH,
                    regionLeft = px.left.toFloat(), regionTop = px.top.toFloat(),
                    scale = fragment.width.toFloat() / px.width(), inPlace = true, patches = patches,
                )
            }
            input = Bitmap.createScaledBitmap(fragment, LamaInpainter.SIZE, LamaInpainter.SIZE, true)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти для подготовки фрагмента")
        } finally {
            if (input !== fragment) fragment.recycle()
        }
        var mask: Bitmap? = null
        val patch = try {
            checkCancellation()
            mask = PhotoRenderer.modelMask(strokes, region, srcW, srcH, LamaInpainter.SIZE)
            inpainter.inpaint(input!!, mask, isCancelled)
        } finally {
            input?.recycle()
            mask?.recycle()
        }
        val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString())
        return Result(annotation, patch, inpainter.lastRunMs, (System.nanoTime() - started) / 1_000_000)
    }
}
