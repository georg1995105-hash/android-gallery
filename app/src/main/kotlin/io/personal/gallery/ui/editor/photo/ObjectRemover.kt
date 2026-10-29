package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.InpaintMargin
import io.personal.gallery.core.edit.InpaintMath
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RegionReader
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Умный ластик: фрагмент исходника вокруг маски (без чтения всего фото) → предыдущие удаления →
 * 512×512 → запас вокруг объекта ([InpaintMargin]) → LaMa → результат хранится отдельно и накладывается по маске
 * при показе и сохранении.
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
        var visibleMask: Bitmap? = null
        val patch = try {
            checkCancellation()
            // Larger model-only hole suppresses halo/letter hallucinations. It is never the compositing mask.
            val used = margin(input!!, strokes, region, srcW, srcH) + strokes
            mask = PhotoRenderer.modelMask(used, region, srcW, srcH, LamaInpainter.SIZE)
            visibleMask = PhotoRenderer.modelMask(strokes.map { it.copy(exact = true) }, region, srcW, srcH, LamaInpainter.SIZE)
            inpainter.inpaint(input!!, mask, isCancelled, surfaceHole = visibleMask)
        } finally {
            input?.recycle()
            mask?.recycle()
            visibleMask?.recycle()
        }
        // The extra model context is never permission to alter pixels outside the displayed selection.
        val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(), feather = !inpainter.lastSurfaceComplete)
        return Result(annotation, patch, inpainter.lastRunMs, (System.nanoTime() - started) / 1_000_000)
    }

    /**
     * Запас вокруг маски [strokes] на сетке модели: свечение, тень, мягкий край объекта и ровная поверхность рядом
     * ([InpaintMargin.grow]) — без него LaMa продолжает ореол внутрь дыры («призрак» объекта). Возвращает точные
     * закрашенные контуры в долях исходника (пусто — расти некуда).
     */
    private fun margin(input: Bitmap, strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int): List<MaskStroke> {
        val size = LamaInpainter.SIZE
        fun cells(m: Bitmap): BooleanArray {
            val bytes = ByteBuffer.allocate(m.rowBytes * m.height).also { m.copyPixelsToBuffer(it) }
            return BooleanArray(size * size) { (bytes.get((it / size) * m.rowBytes + it % size).toInt() and 0xFF) > 127 }
        }
        val holeMask = PhotoRenderer.modelMask(strokes, region, srcW, srcH, size)
        val hole = try { cells(holeMask) } finally { holeMask.recycle() }
        if (hole.none { it }) return emptyList()
        val erased = strokes.filter { it.erase }
        val blocked = if (erased.isEmpty()) null else {
            val m = PhotoRenderer.modelMask(erased.map { it.copy(erase = false, exact = true) }, region, srcW, srcH, size)
            try { cells(m) } finally { m.recycle() }
        }
        val pixels = IntArray(size * size)
        input.getPixels(pixels, 0, size, 0, 0, size, size)
        val grown = InpaintMargin.grow(pixels, hole, size, blocked)
        if (grown.contentEquals(hole)) return emptyList()
        // Ширина обводки — пиксель сетки модели в долях длинной стороны исходника.
        val width = region.width * srcW / size / maxOf(srcW, srcH)
        return ObjectMask.outlines(grown, size, size).filter { it.size >= 3 }.map { outline ->
            MaskStroke(outline.map { NPoint(region.left + it.x * region.width, region.top + it.y * region.height) },
                width, erase = false, fill = true, exact = true)
        }
    }
}
