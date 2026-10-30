package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.InpaintMargin
import io.personal.gallery.core.edit.InpaintMath
import io.personal.gallery.core.edit.InpaintTiling
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.data.inpaint.RemoteEraser
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RegionReader
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Умный ластик: фрагмент исходника вокруг маски (без чтения всего фото) → предыдущие удаления →
 * 512×512 → запас вокруг объекта ([InpaintMargin]) → LaMa → результат хранится отдельно и накладывается по маске
 * при показе и сохранении. Тонкая длинная маска (строка текста) — окнами в высоком разрешении ([InpaintTiling]).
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
        cloud: RemoteEraser? = null,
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
        var coverMask: Bitmap? = null
        val side = maxOf(px.width(), px.height()).toFloat()
        val spread = InpaintMath.spreadPx(side)
        var margin = emptyList<MaskStroke>()
        val patch = try {
            checkCancellation()
            // Larger model-only hole suppresses halo/letter hallucinations. The margin is also replaced on screen:
            // otherwise a letter outline just outside the selection stays where the text was erased.
            val margins = margin(input!!, strokes, region, srcW, srcH)
            margin = margins.second
            val used = margins.first + strokes
            mask = PhotoRenderer.modelMask(used, region, srcW, srcH, LamaInpainter.SIZE)
            if (cloud != null) {
                input?.recycle(); input = null
                return removeCloud(context, uri, source, previous, patches, strokes, margin, spread,
                    InpaintMath.dilationPx(side), cloud, started, isCancelled)
            }
            tiledPlan(mask!!, px, srcW, srcH)?.let { (plan, box) ->
                input?.recycle(); input = null
                mask?.recycle(); mask = null
                return removeTiled(context, uri, source, previous, patches, strokes, margins.first, margin, spread,
                    InpaintMath.dilationPx(side), plan, box, inpainter, started, isCancelled)
            }
            coverMask = PhotoRenderer.maskBitmap(margin + strokes, region, srcW, srcH, LamaInpainter.SIZE, LamaInpainter.SIZE, spread)
            inpainter.inpaint(input!!, mask!!, isCancelled, surfaceHole = coverMask)
        } finally {
            input?.recycle()
            mask?.recycle()
            coverMask?.recycle()
        }
        val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
            feather = !inpainter.lastSurfaceComplete, margin = margin, spread = spread)
        return Result(annotation, patch, inpainter.lastRunMs, (System.nanoTime() - started) / 1_000_000)
    }

    /** Наибольшая сторона фрагмента для облака: детали лучше 512 у LaMa, запрос остаётся небольшим. */
    private const val CLOUD_SIDE = 1536

    /**
     * Облачное удаление ([CloudEraser]): фрагмент вокруг дыры с контекстом в половину её размера (до [CLOUD_SIDE]),
     * та же дыра (маска с запасом), что у LaMa. Облако может слегка сдвинуть цвета всего кадра — сдвиг измеряется
     * в кольце вокруг дыры и вычитается, чтобы на краю наложения не было ступеньки.
     */
    private fun removeCloud(
        context: Context,
        uri: Uri,
        source: EditorSource,
        previous: List<Annotation>,
        patches: Map<String, Bitmap>,
        strokes: List<MaskStroke>,
        margin: List<MaskStroke>,
        spread: Float,
        grow: Float,
        cloud: RemoteEraser,
        started: Long,
        isCancelled: () -> Boolean,
    ): Result {
        fun checkCancellation() { if (isCancelled()) throw InpaintException("Отменено") }
        val srcW = source.srcWidth
        val srcH = source.srcHeight
        val bounds = InpaintMath.region(margin + strokes, srcW, srcH, context = 0f, minSidePx = 1)
            ?: throw InpaintException("Сначала закрасьте объект кистью")
        val bw = bounds.width * srcW
        val bh = bounds.height * srcH
        val pad = maxOf(maxOf(bw, bh) * 0.5f, 96f)
        val x0 = floor((bounds.left * srcW - pad).coerceAtLeast(0f)).toInt()
        val y0 = floor((bounds.top * srcH - pad).coerceAtLeast(0f)).toInt()
        val x1 = ceil((bounds.right * srcW + pad).coerceAtMost(srcW.toFloat())).toInt()
        val y1 = ceil((bounds.bottom * srcH + pad).coerceAtMost(srcH.toFloat())).toInt()
        val rect = Rect(x0, y0, maxOf(x1, x0 + 1), maxOf(y1, y0 + 1))
        val region = NRect(rect.left.toFloat() / srcW, rect.top.toFloat() / srcH, rect.right.toFloat() / srcW, rect.bottom.toFloat() / srcH)
        val k = minOf(1f, CLOUD_SIDE.toFloat() / maxOf(rect.width(), rect.height()))
        // Стороны кратны 16 — так их принимают модели FLUX без собственного масштабирования.
        val cw = (((rect.width() * k) / 16).roundToInt() * 16).coerceAtLeast(64)
        val ch = (((rect.height() * k) / 16).roundToInt() * 16).coerceAtLeast(64)

        checkCancellation()
        val fragment = RegionReader.read(context, uri, rect, srcW, srcH, maxOf(cw, ch))
        val input = try {
            val earlier = previous.filterIsInstance<Annotation.Inpaint>()
            if (earlier.isNotEmpty()) {
                PhotoRenderer.composite(
                    fragment, earlier, srcW, srcH,
                    regionLeft = rect.left.toFloat(), regionTop = rect.top.toFloat(),
                    scale = fragment.width.toFloat() / rect.width(), inPlace = true, patches = patches,
                )
            }
            if (fragment.width == cw && fragment.height == ch) fragment.copy(Bitmap.Config.ARGB_8888, true)
            else Bitmap.createScaledBitmap(fragment, cw, ch, true)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти для подготовки фрагмента")
        } finally {
            fragment.recycle()
        }
        var result: Bitmap? = null
        var done = false
        try {
            val holeBitmap = PhotoRenderer.maskBitmap(margin + strokes, region, srcW, srcH, cw, ch, grow)
            val hole = try { cells(holeBitmap, cw, ch) } finally { holeBitmap.recycle() }
            val maskPixels = IntArray(cw * ch) { if (hole[it]) -1 else -0x1000000 }
            val mask = Bitmap.createBitmap(maskPixels, cw, ch, Bitmap.Config.ARGB_8888)
            val cloudStarted = System.nanoTime()
            val raw = try { cloud.erase(input, mask, isCancelled) } finally { mask.recycle() }
            val modelMs = (System.nanoTime() - cloudStarted) / 1_000_000
            checkCancellation()
            result = if (raw.width == cw && raw.height == ch) raw
                else Bitmap.createScaledBitmap(raw, cw, ch, true).also { raw.recycle() }
            val before = IntArray(cw * ch).also { input.getPixels(it, 0, cw, 0, 0, cw, ch) }
            val after = IntArray(cw * ch).also { result.getPixels(it, 0, cw, 0, 0, cw, ch) }
            matchRing(before, after, hole, cw, ch)
            result.setPixels(after, 0, cw, 0, 0, cw, ch)
            val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
                margin = margin, spread = spread)
            done = true
            return Result(annotation, result, modelMs, (System.nanoTime() - started) / 1_000_000)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти для обработки")
        } finally {
            input.recycle()
            if (!done) result?.recycle()
        }
    }

    /**
     * Сдвиг цвета результата облака: среднее отличие от исходника по каналам в кольце 3–16 клеток вокруг дыры
     * вычитается из всего результата. Без кольца (дыра на весь кадр) — ничего не меняется.
     */
    private fun matchRing(before: IntArray, after: IntArray, hole: BooleanArray, w: Int, h: Int) {
        val dist = IntArray(w * h) { if (hole[it]) 0 else Int.MAX_VALUE }
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0
        for (i in hole.indices) if (hole[i]) queue[tail++] = i
        while (head < tail) {
            val i = queue[head++]
            val d = dist[i] + 1
            if (d > 16) continue
            val x = i % w
            val y = i / w
            if (x > 0 && dist[i - 1] > d) { dist[i - 1] = d; queue[tail++] = i - 1 }
            if (x < w - 1 && dist[i + 1] > d) { dist[i + 1] = d; queue[tail++] = i + 1 }
            if (y > 0 && dist[i - w] > d) { dist[i - w] = d; queue[tail++] = i - w }
            if (y < h - 1 && dist[i + w] > d) { dist[i + w] = d; queue[tail++] = i + w }
        }
        val sum = LongArray(3)
        var count = 0
        for (i in hole.indices) {
            if (dist[i] !in 3..16) continue
            val a = before[i]
            val b = after[i]
            sum[0] += ((b shr 16) and 255) - ((a shr 16) and 255)
            sum[1] += ((b shr 8) and 255) - ((a shr 8) and 255)
            sum[2] += (b and 255) - (a and 255)
            count++
        }
        if (count < 32) return
        val dr = (sum[0] / count).toInt()
        val dg = (sum[1] / count).toInt()
        val db = (sum[2] / count).toInt()
        if (dr == 0 && dg == 0 && db == 0) return
        for (i in after.indices) {
            val p = after[i]
            val r = (((p shr 16) and 255) - dr).coerceIn(0, 255)
            val g = (((p shr 8) and 255) - dg).coerceIn(0, 255)
            val b = ((p and 255) - db).coerceIn(0, 255)
            after[i] = (p and -0x1000000) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun cells(m: Bitmap, w: Int, h: Int): BooleanArray {
        val bytes = ByteBuffer.allocate(m.rowBytes * m.height).also { m.copyPixelsToBuffer(it) }
        return BooleanArray(w * h) { (bytes.get((it / w) * m.rowBytes + it % w).toInt() and 0xFF) > 127 }
    }

    /**
     * Окна высокого разрешения ([InpaintTiling]) для тонкой длинной дыры [mask] (сетка 512 обычной области [px]):
     * план и рамка дыры в пикселях исходника, либо null — обычной области достаточно.
     */
    private fun tiledPlan(mask: Bitmap, px: Rect, srcW: Int, srcH: Int): Pair<InpaintTiling.Plan, RectF>? {
        val size = LamaInpainter.SIZE
        val hole = cells(mask, size, size)
        val b = InpaintTiling.bounds(hole, size, size) ?: return null
        val cellX = px.width().toFloat() / size
        val cellY = px.height().toFloat() / size
        val box = RectF(px.left + b.left * cellX, px.top + b.top * cellY, px.left + b.right * cellX, px.top + b.bottom * cellY)
        val half = InpaintTiling.halfThickness(hole, size, size) * maxOf(cellX, cellY)
        val single = size / maxOf(px.width(), px.height()).toFloat()
        val plan = InpaintTiling.plan(box.width(), box.height(), half, single) {
            InpaintTiling.windowCount(box.width(), box.height(), it)
        } ?: return null
        return plan to box
    }

    /** Удаление окнами: фрагмент вокруг дыры в масштабе [plan], LaMa по ядрам, результат — одна заплатка. */
    private fun removeTiled(
        context: Context,
        uri: Uri,
        source: EditorSource,
        previous: List<Annotation>,
        patches: Map<String, Bitmap>,
        strokes: List<MaskStroke>,
        modelMargin: List<MaskStroke>,
        margin: List<MaskStroke>,
        spread: Float,
        grow: Float,
        plan: InpaintTiling.Plan,
        box: RectF,
        inpainter: LamaInpainter,
        started: Long,
        isCancelled: () -> Boolean,
    ): Result {
        fun checkCancellation() { if (isCancelled()) throw InpaintException("Отменено") }
        val srcW = source.srcWidth
        val srcH = source.srcHeight
        val k = plan.scale
        val win = InpaintTiling.WINDOW
        // Context around the hole, and at least one full window in each direction where the photo allows.
        val pad = InpaintTiling.CONTEXT / k
        val minSide = win / k
        fun span(a: Float, b: Float, limit: Int): Pair<Int, Int> {
            var lo = a - pad
            var hi = b + pad
            if (hi - lo < minSide) { val c = (lo + hi) / 2; lo = c - minSide / 2; hi = c + minSide / 2 }
            if (lo < 0) { hi -= lo; lo = 0f }
            if (hi > limit) { lo -= hi - limit; hi = limit.toFloat() }
            return floor(lo.coerceAtLeast(0f)).toInt() to ceil(hi.coerceAtMost(limit.toFloat())).toInt()
        }
        val (x0, x1) = span(box.left, box.right, srcW)
        val (y0, y1) = span(box.top, box.bottom, srcH)
        val rect = Rect(x0, y0, x1, y1)
        val region = NRect(x0.toFloat() / srcW, y0.toFloat() / srcH, x1.toFloat() / srcW, y1.toFloat() / srcH)
        val cw = (rect.width() * k).roundToInt().coerceAtLeast(1)
        val ch = (rect.height() * k).roundToInt().coerceAtLeast(1)

        checkCancellation()
        val fragment = RegionReader.read(context, uri, rect, srcW, srcH, maxOf(cw, ch))
        val canvas = try {
            val earlier = previous.filterIsInstance<Annotation.Inpaint>()
            if (earlier.isNotEmpty()) {
                PhotoRenderer.composite(
                    fragment, earlier, srcW, srcH,
                    regionLeft = rect.left.toFloat(), regionTop = rect.top.toFloat(),
                    scale = fragment.width.toFloat() / rect.width(), inPlace = true, patches = patches,
                )
            }
            if (fragment.width == cw && fragment.height == ch) fragment.copy(Bitmap.Config.ARGB_8888, true)
            else Bitmap.createScaledBitmap(fragment, cw, ch, true)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти для подготовки фрагмента")
        } finally {
            fragment.recycle()
        }
        var done = false
        try {
            val holeBitmap = PhotoRenderer.maskBitmap(modelMargin + strokes, region, srcW, srcH, cw, ch, grow)
            val hole = try { cells(holeBitmap, cw, ch) } finally { holeBitmap.recycle() }
            val todo = hole.copyOf()
            val pixels = IntArray(cw * ch)
            canvas.getPixels(pixels, 0, cw, 0, 0, cw, ch)
            var modelMs = 0L
            var surface = true
            val maskBytes = ByteBuffer.allocate(win * win)
            for (w in InpaintTiling.windows(hole, cw, ch)) {
                checkCancellation()
                val ww = w.window.width
                val wh = w.window.height
                val part = IntArray(ww * wh)
                for (y in 0 until wh) System.arraycopy(pixels, (w.window.top + y) * cw + w.window.left, part, y * ww, ww)
                val exact = ww == win && wh == win
                val partBitmap = Bitmap.createBitmap(part, ww, wh, Bitmap.Config.ARGB_8888)
                val input = if (exact) partBitmap else Bitmap.createScaledBitmap(partBitmap, win, win, true).also { partBitmap.recycle() }
                // Every still unfilled hole cell of the window is a hole, so letters of the next core stay hidden.
                for (j in 0 until win) for (i in 0 until win) {
                    val x = w.window.left + i * ww / win
                    val y = w.window.top + j * wh / win
                    maskBytes.put(j * win + i, if (todo[y * cw + x]) 255.toByte() else 0)
                }
                maskBytes.rewind()
                val maskBitmap = Bitmap.createBitmap(win, win, Bitmap.Config.ALPHA_8).also { it.copyPixelsFromBuffer(maskBytes) }
                maskBytes.rewind()
                val out = try {
                    inpainter.inpaint(input, maskBitmap, isCancelled)
                } finally {
                    input.recycle()
                    maskBitmap.recycle()
                }
                modelMs += inpainter.lastRunMs
                surface = surface && inpainter.lastSurfaceComplete
                val scaled = if (exact) out else Bitmap.createScaledBitmap(out, ww, wh, true).also { out.recycle() }
                val result = IntArray(ww * wh)
                scaled.getPixels(result, 0, ww, 0, 0, ww, wh)
                scaled.recycle()
                for (y in w.core.top until w.core.bottom) for (x in w.core.left until w.core.right) {
                    val i = y * cw + x
                    if (!hole[i]) continue
                    pixels[i] = result[(y - w.window.top) * ww + x - w.window.left]
                    todo[i] = false
                }
            }
            canvas.setPixels(pixels, 0, cw, 0, 0, cw, ch)
            val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
                feather = !surface, margin = margin, spread = spread)
            done = true
            return Result(annotation, canvas, modelMs, (System.nanoTime() - started) / 1_000_000)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти для обработки")
        } finally {
            if (!done) canvas.recycle()
        }
    }

    /**
     * Запас вокруг маски [strokes] на сетке модели: свечение, тень, мягкий край объекта и ровная поверхность рядом
     * ([InpaintMargin.grow]) — без него LaMa продолжает ореол внутрь дыры («призрак» объекта). Возвращает точные
     * закрашенные контуры в долях исходника: весь запас для модели и только кайму (обводка букв, ореол) для
     * наложения — ровную поверхность вокруг заменять на экране незачем.
     */
    private fun margin(input: Bitmap, strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int): Pair<List<MaskStroke>, List<MaskStroke>> {
        val size = LamaInpainter.SIZE
        val holeMask = PhotoRenderer.modelMask(strokes, region, srcW, srcH, size)
        val hole = try { cells(holeMask, size, size) } finally { holeMask.recycle() }
        if (hole.none { it }) return emptyList<MaskStroke>() to emptyList()
        val erased = strokes.filter { it.erase }
        val blocked = if (erased.isEmpty()) null else {
            val m = PhotoRenderer.modelMask(erased.map { it.copy(erase = false, exact = true) }, region, srcW, srcH, size)
            try { cells(m, size, size) } finally { m.recycle() }
        }
        val pixels = IntArray(size * size)
        input.getPixels(pixels, 0, size, 0, 0, size, size)
        // Ширина обводки — пиксель сетки модели в долях длинной стороны исходника.
        val width = region.width * srcW / size / maxOf(srcW, srcH)
        fun outlines(grown: BooleanArray): List<MaskStroke> =
            if (grown.contentEquals(hole)) emptyList()
            else ObjectMask.outlines(grown, size, size).filter { it.size >= 3 }.map { outline ->
                MaskStroke(outline.map { NPoint(region.left + it.x * region.width, region.top + it.y * region.height) },
                    width, erase = false, fill = true, exact = true)
            }
        val model = outlines(InpaintMargin.grow(pixels, hole, size, blocked))
        // On screen only a narrow rim (twice the blend band): a letter outline or glow, never a neighbouring surface
        // whose colour merely differs from the ring median far away.
        val side = ObjectMask.side(hole, size, size).coerceAtLeast(1)
        val rim = 2 * InpaintMath.spreadPx(maxOf(region.width * srcW, region.height * srcH)) * size / maxOf(region.width * srcW, region.height * srcH)
        val halo = outlines(InpaintMargin.grow(pixels, hole, size, blocked, halo = minOf(InpaintMargin.HALO, rim / side), flatReach = 0f))
        return model to halo
    }
}
