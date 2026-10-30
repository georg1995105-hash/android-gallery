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
import io.personal.gallery.core.edit.PoissonBlend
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
        // Запас дыры и полоса перехода — не больше доли толщины выделения: у строки списка размер области
        // (втрое шире строки) давал 13–18 px и задевал соседние строки (фото владельца 30.10.2026).
        val half = selectionHalfThickness(strokes, region, srcW, srcH)
        var spread = minOf(InpaintMath.spreadPx(side), maxOf(1.5f, half * 0.35f))
        var grow = minOf(InpaintMath.dilationPx(side), maxOf(3f, half * 0.75f))
        var margin = emptyList<MaskStroke>()
        var guard = emptyList<MaskStroke>()
        val patch = try {
            checkCancellation()
            // Larger model-only hole suppresses halo/letter hallucinations. The margin is also replaced on screen:
            // otherwise a letter outline just outside the selection stays where the text was erased.
            val margins = margin(input!!, strokes, region, srcW, srcH, grow, spread)
            margin = margins.halo
            guard = margins.guard
            // Сглаженный светлый край белых значков и цифр поверх видео шире запаса: его ширина прибавляется к дыре
            // и полосе наложения простым числом (без лишних контуров — наложение не дорожает). Только без «защиты»
            // чужих деталей рядом: её контуры растут на тот же запас и выели бы дыру (белые пятна на эмуляторе).
            if (guard.isEmpty()) {
                val edge = edgePx(input!!, strokes, region, srcW, srcH, grow)
                grow += edge
                spread += edge
            }
            val used = margins.model + strokes + guard
            mask = PhotoRenderer.maskBitmap(used, region, srcW, srcH, LamaInpainter.SIZE, LamaInpainter.SIZE, grow)
            if (cloud != null) {
                input?.recycle(); input = null
                return removeCloud(context, uri, source, previous, patches, strokes, margin, guard, spread,
                    grow, cloud, started, isCancelled)
            }
            tiledPlan(mask!!, px, srcW, srcH)?.let { (plan, box) ->
                input?.recycle(); input = null
                mask?.recycle(); mask = null
                return removeTiled(context, uri, source, previous, patches, strokes, margins.model, margin, guard, spread,
                    grow, plan, box, inpainter, started, isCancelled)
            }
            coverMask = PhotoRenderer.maskBitmap(margin + strokes + guard, region, srcW, srcH, LamaInpainter.SIZE, LamaInpainter.SIZE, spread)
            val size = LamaInpainter.SIZE
            val before = IntArray(size * size).also { input!!.getPixels(it, 0, size, 0, 0, size, size) }
            val out = inpainter.inpaint(input!!, mask!!, isCancelled, surfaceHole = coverMask)
            if (inpainter.lastSurfaceComplete) out else blended(out, before, cells(mask!!, size, size))
        } finally {
            input?.recycle()
            mask?.recycle()
            coverMask?.recycle()
        }
        val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
            feather = !inpainter.lastSurfaceComplete, margin = margin, spread = spread, guard = guard)
        return Result(annotation, patch, inpainter.lastRunMs, (System.nanoTime() - started) / 1_000_000)
    }

    /** Наибольшая сторона фрагмента для облака: детали лучше 512 у LaMa, запрос остаётся небольшим. */
    private const val CLOUD_SIDE = 1536

    /**
     * Облачное удаление ([CloudEraser]): фрагмент вокруг дыры с контекстом в половину её размера (до [CLOUD_SIDE]),
     * та же дыра (маска с запасом), что у LaMa. Облако может слегка сдвинуть цвета — результат согласуется
     * с окружением ([PoissonBlend]), чтобы на краю наложения не было ступеньки.
     */
    private fun removeCloud(
        context: Context,
        uri: Uri,
        source: EditorSource,
        previous: List<Annotation>,
        patches: Map<String, Bitmap>,
        strokes: List<MaskStroke>,
        margin: List<MaskStroke>,
        guard: List<MaskStroke>,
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
            val holeBitmap = PhotoRenderer.maskBitmap(margin + strokes + guard, region, srcW, srcH, cw, ch, grow)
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
            PoissonBlend.correct(before, after, cw, ch, hole)
            result.setPixels(after, 0, cw, 0, 0, cw, ch)
            val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
                margin = margin, spread = spread, guard = guard)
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
     * Заливка LaMa, согласованная с окружением ([PoissonBlend]): на крупной дыре модель уводит тон середины,
     * и при увеличении место удаления видно пятном.
     */
    private fun blended(out: Bitmap, original: IntArray, hole: BooleanArray): Bitmap {
        val w = out.width
        val h = out.height
        val px = IntArray(w * h).also { out.getPixels(it, 0, w, 0, 0, w, h) }
        if (!PoissonBlend.correct(original, px, w, h, hole)) return out
        out.recycle()
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Наибольшая полутолщина видимого выделения (без запаса), пиксели исходника; по сетке 512 области [region]. */
    /** Ширина каймы цвета объекта вокруг дыры (selection + [grow]) в пикселях исходника ([InpaintMargin.edgeWidth]). */
    private fun edgePx(input: Bitmap, strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int, grow: Float): Float {
        val size = LamaInpainter.SIZE
        val m = PhotoRenderer.maskBitmap(strokes, region, srcW, srcH, size, size, grow)
        val hole = try { cells(m, size, size) } finally { m.recycle() }
        if (hole.none { it }) return 0f
        val pixels = IntArray(size * size).also { input.getPixels(it, 0, size, 0, 0, size, size) }
        val cells = InpaintMargin.edgeWidth(pixels, hole, size)
        // Плюс клетка: край у границы ширины ещё светлее фона (на фото владельца без неё оставался бледный контур «9»).
        return if (cells == 0) 0f else (cells + 1) * maxOf(region.width * srcW, region.height * srcH) / size
    }

    private fun selectionHalfThickness(strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int): Float {
        val size = LamaInpainter.SIZE
        val m = PhotoRenderer.maskBitmap(strokes.map { it.copy(exact = true) }, region, srcW, srcH, size, size, 0f)
        val hole = try { cells(m, size, size) } finally { m.recycle() }
        // Область не квадратная: клетки по осям разные; меньшая — без завышения толщины тонкой строки.
        val cell = minOf(region.width * srcW, region.height * srcH) / size
        return InpaintTiling.halfThickness(hole, size, size) * cell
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
        guard: List<MaskStroke>,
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
            val holeBitmap = PhotoRenderer.maskBitmap(modelMargin + strokes + guard, region, srcW, srcH, cw, ch, grow)
            val hole = try { cells(holeBitmap, cw, ch) } finally { holeBitmap.recycle() }
            val todo = hole.copyOf()
            val pixels = IntArray(cw * ch)
            canvas.getPixels(pixels, 0, cw, 0, 0, cw, ch)
            val original = pixels.copyOf()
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
            if (!surface) PoissonBlend.correct(original, pixels, cw, ch, hole)
            canvas.setPixels(pixels, 0, cw, 0, 0, cw, ch)
            val annotation = Annotation.Inpaint(region, strokes, UUID.randomUUID().toString(),
                feather = !surface, margin = margin, spread = spread, guard = guard)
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
    private class Margins(val model: List<MaskStroke>, val halo: List<MaskStroke>, val guard: List<MaskStroke>)

    /**
     * Запас вокруг маски [strokes] на сетке модели: свечение, тень, мягкий край объекта и ровная поверхность рядом
     * ([InpaintMargin.grow]) — без него LaMa продолжает ореол внутрь дыры («призрак» объекта). Возвращает точные
     * закрашенные контуры в долях исходника: весь запас для модели, только кайму (обводка букв, ореол) для
     * наложения и «защиту» — чужие детали рядом (соседние строки списка, буквы, предметы), не касающиеся
     * выделения: они не входят ни в дыру модели (остаются ей контекстом), ни в наложение.
     */
    private fun margin(input: Bitmap, strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int, grow: Float, spread: Float): Margins {
        val size = LamaInpainter.SIZE
        val holeMask = PhotoRenderer.maskBitmap(strokes, region, srcW, srcH, size, size, grow)
        val grownHole = try { cells(holeMask, size, size) } finally { holeMask.recycle() }
        if (grownHole.none { it }) return Margins(emptyList(), emptyList(), emptyList())
        val selMask = PhotoRenderer.maskBitmap(strokes.map { it.copy(exact = true) }, region, srcW, srcH, size, size, 0f)
        val selection = try { cells(selMask, size, size) } finally { selMask.recycle() }
        val erased = strokes.filter { it.erase }
        val pixels = IntArray(size * size)
        input.getPixels(pixels, 0, size, 0, 0, size, size)
        val foreign = foreignDetails(pixels, selection, grownHole, size)
        val blocked = BooleanArray(size * size) { foreign[it] }
        if (erased.isNotEmpty()) {
            val m = PhotoRenderer.modelMask(erased.map { it.copy(erase = false, exact = true) }, region, srcW, srcH, size)
            val e = try { cells(m, size, size) } finally { m.recycle() }
            for (i in e.indices) if (e[i]) blocked[i] = true
        }
        val hole = BooleanArray(size * size) { grownHole[it] && !foreign[it] }
        // Ширина обводки — пиксель сетки модели в долях длинной стороны исходника.
        val width = region.width * srcW / size / maxOf(srcW, srcH)
        fun polygons(mask: BooleanArray, erase: Boolean): List<MaskStroke> =
            ObjectMask.outlines(mask, size, size).filter { it.size >= 3 }.map { outline ->
                MaskStroke(outline.map { NPoint(region.left + it.x * region.width, region.top + it.y * region.height) },
                    width, erase = erase, fill = true, exact = true)
            }
        fun outlines(grown: BooleanArray): List<MaskStroke> = if (grown.contentEquals(hole)) emptyList() else polygons(grown, false)
        val model = outlines(InpaintMargin.grow(pixels, hole, size, blocked))
        // On screen only a narrow rim (twice the blend band): a letter outline or glow, never a neighbouring surface
        // whose colour merely differs from the ring median far away.
        val side = InpaintMargin.extent(hole, size).coerceAtLeast(1)
        val regionSide = maxOf(region.width * srcW, region.height * srcH)
        val rim = 2 * spread * size / regionSide
        val halo = outlines(InpaintMargin.grow(pixels, hole, size, blocked, halo = minOf(InpaintMargin.HALO, rim / side), flatReach = 0f))
        val guard = if (foreign.none { it }) emptyList() else polygons(foreign, true)
        return Margins(model, halo, guard)
    }

    /**
     * Детали (заметно отличаются от фона вокруг выделения), которые попали в зону запаса [near], но не касаются
     * самого выделения [selection]: соседние буквы и предметы. Свои обводка и ореол выделения его касаются.
     * Захватывается и сглаженный край деталей (1 клетка).
     */
    private fun foreignDetails(pixels: IntArray, selection: BooleanArray, near: BooleanArray, size: Int): BooleanArray {
        val n = size * size
        val out = BooleanArray(n)
        // Фон — медиана кольца 2..8 клеток вокруг выделения.
        val dist = IntArray(n) { if (selection[it]) 0 else Int.MAX_VALUE }
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        for (i in 0 until n) if (selection[i]) queue[tail++] = i
        while (head < tail) {
            val i = queue[head++]
            val d = dist[i] + 1
            if (d > 8) continue
            val x = i % size
            val y = i / size
            if (x > 0 && dist[i - 1] > d) { dist[i - 1] = d; queue[tail++] = i - 1 }
            if (x < size - 1 && dist[i + 1] > d) { dist[i + 1] = d; queue[tail++] = i + 1 }
            if (y > 0 && dist[i - size] > d) { dist[i - size] = d; queue[tail++] = i - size }
            if (y < size - 1 && dist[i + size] > d) { dist[i + size] = d; queue[tail++] = i + size }
        }
        val hist = Array(3) { IntArray(256) }
        var count = 0
        for (i in 0 until n) if (dist[i] in 2..8) {
            val p = pixels[i]; hist[0][(p shr 16) and 255]++; hist[1][(p shr 8) and 255]++; hist[2][p and 255]++; count++
        }
        if (count < 32) return out
        val med = IntArray(3) { ch -> var acc = 0; var v = 0; while (v < 255 && acc + hist[ch][v] <= count / 2) { acc += hist[ch][v]; v++ }; v }
        val detail = BooleanArray(n) { i ->
            !selection[i] && pixels[i].let { p ->
                maxOf(kotlin.math.abs(((p shr 16) and 255) - med[0]), kotlin.math.abs(((p shr 8) and 255) - med[1]), kotlin.math.abs((p and 255) - med[2])) > 40
            }
        }
        // Компоненты деталей (8 соседей); касается выделения — своя, иначе чужая (если заходит в зону [near]).
        val label = IntArray(n)
        var current = 0
        val members = IntArray(n)
        for (start in 0 until n) {
            if (!detail[start] || label[start] != 0) continue
            current++
            var top = 0
            var m = 0
            queue[top++] = start
            label[start] = current
            var touches = false
            var inNear = false
            while (top > 0) {
                val i = queue[--top]
                members[m++] = i
                if (near[i]) inNear = true
                val x = i % size
                val y = i / size
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    val j = ny * size + nx
                    if (selection[j]) touches = true
                    if (detail[j] && label[j] == 0) { label[j] = current; queue[top++] = j }
                }
            }
            if (touches || !inNear) continue
            for (k in 0 until m) {
                val i = members[k]
                val x = i % size
                val y = i / size
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    val j = ny * size + nx
                    if (!selection[j]) out[j] = true
                }
            }
        }
        return out
    }
}
