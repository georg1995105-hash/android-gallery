package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import java.nio.ByteBuffer
import io.personal.gallery.core.edit.Affine
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.CanvasMath
import io.personal.gallery.core.edit.BoxBlur
import io.personal.gallery.core.edit.CanvasState
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.ui.editor.BlurBackground
import io.personal.gallery.ui.editor.TextRenderer
import io.personal.gallery.core.edit.EditGeometry
import io.personal.gallery.core.edit.FilmGrain
import io.personal.gallery.core.edit.InpaintGrain
import io.personal.gallery.core.edit.InpaintMath
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.RedactMode
import io.personal.gallery.core.edit.StrokeKind
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Источник для редактора: размеры исходника после EXIF-ориентации и уменьшенная копия для экрана. */
class EditorSource(
    val srcWidth: Int,
    val srcHeight: Int,
    val preview: Bitmap,
    val mimeType: String?,
    val hasGainmap: Boolean,
    val hdrTransfer: Boolean = false,
) {
    /** Пикселей превью на пиксель исходника. */
    val previewScale: Float get() = preview.width.toFloat() / srcWidth
}

/**
 * Отрисовка правок. Одна и та же функция используется для превью и для экспорта полного разрешения,
 * поэтому результат на экране и в файле совпадает (с точностью до масштаба).
 */
object PhotoRenderer {
    private const val PREVIEW_MAX_SIDE = 2048

    fun loadPreview(context: Context, uri: Uri, mimeType: String?): EditorSource {
        var srcW = 0
        var srcH = 0
        var hdrTransfer = false
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            srcW = info.size.width
            srcH = info.size.height
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                hdrTransfer = info.colorSpace == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_HLG) ||
                    info.colorSpace == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_PQ)
                if (hdrTransfer) decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            }
            val scale = minOf(1f, PREVIEW_MAX_SIDE.toFloat() / max(srcW, srcH))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Keep gainmap metadata for the explicit SDR export warning.
            decoder.setTargetSize((srcW * scale).roundToInt().coerceAtLeast(1), (srcH * scale).roundToInt().coerceAtLeast(1))
        }
        val gainmap = android.os.Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()
        return EditorSource(srcW, srcH, bitmap, mimeType, gainmap || hdrTransfer, hdrTransfer)
    }

    /**
     * Копия [base] (фрагмент исходника с началом [regionLeft],[regionTop] в пикселях исходника, масштаб [scale])
     * с нанесёнными правками. [base] не изменяется (кроме [inPlace]). [patches] — результаты умного ластика.
     */
    fun composite(
        base: Bitmap,
        annotations: List<Annotation>,
        srcW: Int,
        srcH: Int,
        regionLeft: Float = 0f,
        regionTop: Float = 0f,
        scale: Float,
        inPlace: Boolean = false,
        patches: Map<String, Bitmap> = emptyMap(),
    ): Bitmap {
        val out = if (inPlace && base.isMutable) base else base.copy(base.config ?: Bitmap.Config.ARGB_8888, true)
        if (android.os.Build.VERSION.SDK_INT >= 34 && out.hasGainmap()) out.setGainmap(null)
        if (annotations.isEmpty()) return out
        val canvas = Canvas(out)
        val srcToBmp = Matrix().apply {
            setTranslate(-regionLeft, -regionTop)
            postScale(scale, scale)
        }
        val maxSide = max(srcW, srcH).toFloat()

        // 0. Удаление объектов — по порядку, каждое видит результат предыдущих.
        annotations.filterIsInstance<Annotation.Inpaint>().forEach { a ->
            patches[a.patchKey]?.let { applyInpaint(out, canvas, a, it, srcW, srcH, srcToBmp, scale) }
        }

        // 0а. Замена цвета областей и коррекция всего фото — до замазывания, текста и набросков.
        annotations.filterIsInstance<Annotation.Recolor>().forEach { applyRecolor(out, canvas, it, srcW, srcH, srcToBmp, scale) }
        annotations.filterIsInstance<Annotation.Adjust>().lastOrNull()?.let { applyAdjust(out, it.values) }

        // 1. Замазывание — по реальным пикселям, в порядке нанесения; результат непрозрачен и сводится в один слой.
        annotations.forEach { a ->
            when (a) {
                is Annotation.Redaction -> {
                    val rect = RectF(a.rect.left * srcW, a.rect.top * srcH, a.rect.right * srcW, a.rect.bottom * srcH)
                    srcToBmp.mapRect(rect)
                    redact(out, canvas, rect, a.mode, a.color, a.strength, maxSide * scale)
                }
                is Annotation.RedactStroke -> redactStroke(out, canvas, a, srcToBmp, srcW, srcH, maxSide, scale)
                else -> Unit
            }
        }

        // 1а. Плёночное зерно всего фото — по полосам, без второго полноразмерного буфера.
        annotations.filterIsInstance<Annotation.FilmGrain>().lastOrNull()?.let { g ->
            val rows = maxOf(1, (1 shl 20) / maxOf(1, out.width))
            val px = IntArray(out.width * rows)
            var y = 0
            while (y < out.height) {
                val h = minOf(rows, out.height - y)
                out.getPixels(px, 0, out.width, 0, y, out.width, h)
                val band = if (h == rows) px else px.copyOf(out.width * h)
                FilmGrain.apply(band, out.width, regionLeft, regionTop + y / scale, scale, g.amount, srcW, srcH)
                out.setPixels(band, 0, out.width, 0, y, out.width, h)
                y += h
            }
        }

        canvas.save()
        canvas.concat(srcToBmp)
        // 2. Штрихи и фигуры. Надписи рисуются позже — в координатах итогового кадра.
        annotations.filterIsInstance<Annotation.Stroke>().forEach { s -> drawStroke(canvas, s, srcW, srcH, maxSide) }
        canvas.restore()
        return out
    }

    /** Сторона области ластика в пикселях исходника. */
    private fun regionSide(region: NRect, srcW: Int, srcH: Int) = max(region.width * srcW, region.height * srcH)

    /**
     * Мазки маски. Закрашивающие расширяются на [grow] пикселей исходника с каждой стороны, стирающие и точные
     * ([MaskStroke.exact]) — нет.
     * [blurPx] > 0 — мягкий край (в пикселях холста; тогда [srcToCanvas] должен быть равномерным масштабом [pxPerSrc]).
     */
    private fun drawMaskStrokes(
        canvas: Canvas,
        strokes: List<MaskStroke>,
        srcW: Int,
        srcH: Int,
        srcToCanvas: Matrix,
        pxPerSrc: Float,
        grow: Float,
        blurPx: Float,
        antiAlias: Boolean = true,
    ) {
        val maxSide = max(srcW, srcH).toFloat()
        val blur = if (blurPx >= 0.5f) BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL) else null
        val draw = Paint(if (antiAlias) Paint.ANTI_ALIAS_FLAG else 0).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            maskFilter = blur
        }
        val erase = Paint(draw).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        for (s in strokes) {
            if (s.points.isEmpty()) continue
            val paint = if (s.erase) erase else draw
            // Контур найденного объекта закрашивается целиком и обводится — обводка расширяет его, как мазок.
            paint.style = if (s.fill) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
            val widthSrc = s.width * maxSide + if (s.erase || s.exact) 0f else 2 * grow
            val path = Path().apply {
                moveTo(s.points[0].x * srcW, s.points[0].y * srcH)
                // Точка — короткий отрезок, чтобы круглые концы дали круг.
                if (s.points.size == 1) lineTo(s.points[0].x * srcW + 0.01f, s.points[0].y * srcH)
                for (i in 1 until s.points.size) lineTo(s.points[i].x * srcW, s.points[i].y * srcH)
                if (s.fill) close()
            }
            if (blur != null) {
                path.transform(srcToCanvas)
                paint.strokeWidth = widthSrc * pxPerSrc
                canvas.drawPath(path, paint)
            } else {
                paint.strokeWidth = widthSrc
                canvas.save()
                canvas.concat(srcToCanvas)
                canvas.drawPath(path, paint)
                canvas.restore()
            }
        }
    }

    /** Model context mask: [size]×[size], alpha 255 means a hole. Final compositing uses the visible strokes without growth. */
    fun modelMask(strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int, size: Int): Bitmap =
        maskBitmap(strokes, region, srcW, srcH, size, size, InpaintMath.dilationPx(regionSide(region, srcW, srcH)))

    /** Mask of [region] drawn at [width]×[height], ordinary strokes grown by [grow] source pixels. */
    fun maskBitmap(strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int, width: Int, height: Int, grow: Float,
        guard: List<MaskStroke> = emptyList()): Bitmap {
        val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val left = region.left * srcW
        val top = region.top * srcH
        val m = Matrix().apply {
            setTranslate(-left, -top)
            postScale(width / (region.width * srcW), height / (region.height * srcH))
        }
        drawMaskStrokes(Canvas(mask), strokes, srcW, srcH, m, 1f, grow, 0f)
        clearProtected(Canvas(mask), guard, srcW, srcH, m)
        return mask
    }

    /** Protection is one mask with holes, not a union of filled outer contours. */
    private fun clearProtected(canvas: Canvas, guard: List<MaskStroke>, srcW: Int, srcH: Int, transform: Matrix) {
        if (guard.isEmpty()) return
        val path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            for (stroke in guard) {
                if (stroke.points.size < 3) continue
                moveTo(stroke.points[0].x * srcW, stroke.points[0].y * srcH)
                for (p in stroke.points.drop(1)) lineTo(p.x * srcW, p.y * srcH)
                close()
            }
            transform(transform)
        }
        canvas.drawPath(path, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
    }

    /**
     * Результат модели ([patch] — вся область [Annotation.Inpaint.region]) накладывается только по маске
     * с мягким краем; вне маски остаются пиксели под ней.
     */
    private fun applyInpaint(
        out: Bitmap,
        canvas: Canvas,
        a: Annotation.Inpaint,
        patch: Bitmap,
        srcW: Int,
        srcH: Int,
        srcToBmp: Matrix,
        scale: Float,
    ) {
        val r = RectF(a.region.left * srcW, a.region.top * srcH, a.region.right * srcW, a.region.bottom * srcH)
        srcToBmp.mapRect(r)
        val c = Rect(floor(r.left).toInt(), floor(r.top).toInt(), ceil(r.right).toInt(), ceil(r.bottom).toInt())
        if (!c.intersect(0, 0, out.width, out.height)) return
        val side = regionSide(a.region, srcW, srcH)
        val spread = a.spread > 0f
        val feather = if (spread) InpaintMath.blendPx(side, a.spread) else InpaintMath.featherPx(side)
        // Зерно фото вокруг (края области — там объекта нет): заливка не должна быть глаже снимка.
        val grain = if (a.grainAmount > 0f) grainAround(out, c) else FloatArray(3)
        val seed = a.patchKey.hashCode()

        // Bounded tiles: a large mask must not allocate another full-resolution region.
        // Blur the union inward; never blend low-resolution model context outside its hole.
        val padding = ceil(max(0.5f, feather * scale) * 3 + 2).toInt()
        for (top in c.top until c.bottom step 512) for (left in c.left until c.right step 512) {
            val tile = Rect(left, top, minOf(left + 512, c.right), minOf(top + 512, c.bottom))
            val area = Rect(tile).apply {
                inset(-padding, -padding)
                intersect(c)
            }
            val local = Matrix(srcToBmp).apply { postTranslate(-area.left.toFloat(), -area.top.toFloat()) }
            val hard = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ALPHA_8)
            var cover: Bitmap? = null
            var mask: Bitmap? = null
            var layer: Bitmap? = null
            var coverage: Bitmap? = null
            try {
                // Binary hole: a pixel belongs to it only if its centre is inside the visible strokes.
                // Antialiased edge pixels (partial coverage) are outside the hole and must stay exact;
                // their coverage also depends on float rounding of the region→tile transform.
                drawMaskStrokes(Canvas(hard), a.strokes, srcW, srcH, local, scale,
                    0f, 0f, antiAlias = false)
                // Spread: the replaced area is the visible selection grown by [Annotation.Inpaint.spread] plus the
                // object margin the model also filled (letter outline, halo). The selection itself is opaque.
                val replaced = if (!spread) hard else Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ALPHA_8).also {
                    cover = it
                    val cv = Canvas(it)
                    drawMaskStrokes(cv, a.margin, srcW, srcH, local, scale, 0f, 0f, antiAlias = false)
                    drawMaskStrokes(cv, a.strokes, srcW, srcH, local, scale, a.spread, 0f, antiAlias = false)
                    clearProtected(cv, a.guard, srcW, srcH, local)
                }
                val offset = IntArray(2)
                mask = replaced.extractAlpha(Paint().apply {
                    maskFilter = BlurMaskFilter(max(0.5f, feather * scale), BlurMaskFilter.Blur.INNER)
                }, offset)
                layer = Bitmap.createBitmap(area.width(), area.height(), out.config ?: Bitmap.Config.ARGB_8888,
                    true, out.colorSpace ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                val lc = Canvas(layer)
                lc.drawBitmap(patch, null, RectF(r).apply { offset(-area.left.toFloat(), -area.top.toFloat()) }, Paint(Paint.FILTER_BITMAP_FLAG))
                val replacedBytes = ByteBuffer.allocate(replaced.rowBytes * replaced.height).also { replaced.copyPixelsToBuffer(it) }
                if (grain.any { it >= 0.5f }) {
                    val px = IntArray(area.width() * area.height())
                    layer.getPixels(px, 0, area.width(), 0, 0, area.width(), area.height())
                    InpaintGrain.apply(px, area.width(), { i ->
                        (replacedBytes.get((i / area.width()) * replaced.rowBytes + i % area.width()).toInt() and 255) != 0
                    }, grain, area.left, area.top, seed, a.grainAmount)
                    layer.setPixels(px, 0, area.width(), 0, 0, area.width(), area.height())
                }
                // ALPHA_8 is a coverage mask in Canvas, not an RGBA source image:
                // drawing it with DST_IN does not clear uncovered destination pixels.
                // Materialize the alpha in RGBA and cover the whole tile, including alpha=0.
                coverage = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
                val hardBytes = ByteBuffer.allocate(hard.rowBytes * hard.height).also { hard.copyPixelsToBuffer(it) }
                val softBytes = ByteBuffer.allocate(mask.rowBytes * mask.height).also { mask.copyPixelsToBuffer(it) }
                val rgba = IntArray(area.width() * area.height())
                for (y in 0 until area.height()) for (x in 0 until area.width()) {
                    val mx = x - offset[0]
                    val my = y - offset[1]
                    val soft = if (mx in 0 until mask.width && my in 0 until mask.height)
                        softBytes.get(my * mask.rowBytes + mx).toInt() and 255 else 0
                    // The inner blur is ~50% at the hole boundary; rescale 50..100% to 0..100% so the
                    // feather reaches zero exactly at the binary edge (no step, no change outside).
                    val selected = (hardBytes.get(y * hard.rowBytes + x).toInt() and 255) != 0
                    val inside = (replacedBytes.get(y * replaced.rowBytes + x).toInt() and 255) != 0
                    val alpha = when {
                        !inside -> 0
                        !a.feather || (spread && selected) -> 255
                        else -> ((soft - 128) * 255 + 63).div(127).coerceIn(0, 255)
                    }
                    rgba[y * area.width() + x] = (alpha shl 24) or 0x00FFFFFF
                }
                coverage.setPixels(rgba, 0, area.width(), 0, 0, area.width(), area.height())
                lc.drawBitmap(coverage, null, Rect(0, 0, area.width(), area.height()), Paint().apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                })
                canvas.save()
                canvas.clipRect(tile)
                // Explicit pixel bounds also prevent bitmap-density scaling.
                canvas.drawBitmap(layer, null, area, null)
                canvas.restore()
            } finally {
                hard.recycle()
                cover?.recycle()
                mask?.recycle()
                layer?.recycle()
                coverage?.recycle()
            }
        }
    }

    /** Коррекция полосами строк (без второго полноразмерного буфера); резкость — вторым проходом с перекрытием. */
    private fun applyAdjust(out: Bitmap, values: io.personal.gallery.core.edit.Adjustments) {
        if (values.isIdentity) return
        val w = out.width
        val rows = maxOf(1, (1 shl 20) / maxOf(1, w))
        val curve = io.personal.gallery.core.edit.AdjustMath.toneCurve(values)
        val tone = values.copy(sharpness = 0f)
        if (!tone.isIdentity) {
            val px = IntArray(w * rows)
            var y = 0
            while (y < out.height) {
                val h = minOf(rows, out.height - y)
                val band = if (h == rows) px else IntArray(w * h)
                out.getPixels(band, 0, w, 0, y, w, h)
                io.personal.gallery.core.edit.AdjustMath.apply(band, tone, curve)
                out.setPixels(band, 0, w, 0, y, w, h)
                y += h
            }
        }
        if (values.sharpness > 0f) {
            var y = 0
            var prev: IntArray? = null // строка над полосой — исходная, до резкости
            while (y < out.height) {
                val h = minOf(rows, out.height - y)
                val top = if (y > 0) 1 else 0
                val bottom = if (y + h < out.height) 1 else 0
                val band = IntArray(w * (h + top + bottom))
                if (top == 1) System.arraycopy(prev!!, 0, band, 0, w)
                out.getPixels(band, top * w, w, 0, y, w, h + bottom)
                prev = band.copyOfRange((h + top - 1) * w, (h + top) * w)
                io.personal.gallery.core.edit.AdjustMath.sharpen(band, w, h + top + bottom, values.sharpness)
                out.setPixels(band, top * w, w, 0, y, w, h)
                y += h
            }
        }
    }

    /** Замена цвета: маска мазков с мягким краем (1 px), только в рамке маски. */
    private fun applyRecolor(out: Bitmap, canvas: Canvas, a: Annotation.Recolor, srcW: Int, srcH: Int, srcToBmp: Matrix, scale: Float) {
        val drawn = a.strokes.filter { !it.erase && it.points.isNotEmpty() }
        if (drawn.isEmpty()) return
        val maxSide = max(srcW, srcH).toFloat()
        val bounds = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (s in drawn) {
            val r = s.width * maxSide / 2 + 2
            for (p in s.points) {
                bounds.left = minOf(bounds.left, p.x * srcW - r); bounds.top = minOf(bounds.top, p.y * srcH - r)
                bounds.right = maxOf(bounds.right, p.x * srcW + r); bounds.bottom = maxOf(bounds.bottom, p.y * srcH + r)
            }
        }
        srcToBmp.mapRect(bounds)
        val area = Rect(floor(bounds.left).toInt(), floor(bounds.top).toInt(), ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt())
        if (!area.intersect(0, 0, out.width, out.height)) return
        val mask = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ALPHA_8)
        try {
            val local = Matrix(srcToBmp).apply { postTranslate(-area.left.toFloat(), -area.top.toFloat()) }
            drawMaskStrokes(Canvas(mask), a.strokes, srcW, srcH, local, scale, 0f, max(0.6f, scale))
            val bytes = ByteBuffer.allocate(mask.rowBytes * mask.height).also { mask.copyPixelsToBuffer(it) }
            val px = IntArray(area.width() * area.height())
            out.getPixels(px, 0, area.width(), area.left, area.top, area.width(), area.height())
            val target = io.personal.gallery.core.edit.Recolor.toOklab(a.color)
            for (i in px.indices) {
                val wgt = (bytes.get((i / area.width()) * mask.rowBytes + i % area.width()).toInt() and 255) / 255f
                if (wgt > 0f) px[i] = io.personal.gallery.core.edit.Recolor.pixel(px[i], target, a.meanL, a.meanC, wgt)
            }
            out.setPixels(px, 0, area.width(), area.left, area.top, area.width(), area.height())
        } finally {
            mask.recycle()
        }
    }

    /**
     * Зерно снимка вокруг заливки: уровень по четырём полосам по краям области [c] (объект в середине),
     * по каналам — среднее двух средних значений из четырёх, чтобы полоса с посторонним не сбивала оценку.
     */
    private fun grainAround(out: Bitmap, c: Rect): FloatArray {
        val band = minOf(24, c.width() / 6, c.height() / 6)
        if (band < 4) return FloatArray(3)
        val strips = listOf(
            Rect(c.left, c.top, c.right, c.top + band), Rect(c.left, c.bottom - band, c.right, c.bottom),
            Rect(c.left, c.top + band, c.left + band, c.bottom - band), Rect(c.right - band, c.top + band, c.right, c.bottom - band),
        ).filter { it.width() >= 3 && it.height() >= 3 }
        if (strips.size < 4) return FloatArray(3)
        val levels = strips.map { s ->
            val px = IntArray(s.width() * s.height())
            out.getPixels(px, 0, s.width(), s.left, s.top, s.width(), s.height())
            InpaintGrain.level(px, s.width(), s.height())
        }
        return FloatArray(3) { ch -> levels.map { it[ch] }.sorted().let { (it[1] + it[2]) / 2 } }
    }

    /** Peak bounded mask + layer buffers, including inward feather overlap. */
    fun inpaintTempBytes(annotations: List<Annotation>, srcW: Int, srcH: Int): Long =
        annotations.filterIsInstance<Annotation.Inpaint>().maxOfOrNull {
            val side = regionSide(it.region, srcW, srcH)
            val edge = 512 + 2 * ceil(InpaintMath.featherPx(side) * 3 + 2).toInt()
            // Spread adds one more ALPHA_8 tile mask.
            minOf(edge, ceil(it.region.width * srcW).toInt()).toLong() *
                minOf(edge, ceil(it.region.height * srcH).toInt()) * (if (it.spread > 0f) 25 else 24)
        } ?: 0L

    private fun redact(bitmap: Bitmap, canvas: Canvas, rectF: RectF, mode: RedactMode, color: Int, strength: Float, maxSidePx: Float) {
        val rect = pixelRect(rectF, bitmap) ?: return
        if (mode == RedactMode.FILL) {
            canvas.drawRect(rect, Paint().apply { this.color = color or 0xFF000000.toInt() })
            return
        }
        val effect = effectBitmap(bitmap, rect, mode, strength, maxSidePx)
        canvas.drawBitmap(effect, null, rect, null)
        effect.recycle()
    }

    private fun pixelRect(rectF: RectF, bitmap: Bitmap): Rect? {
        val rect = Rect(
            floor(rectF.left).toInt().coerceIn(0, bitmap.width),
            floor(rectF.top).toInt().coerceIn(0, bitmap.height),
            ceil(rectF.right).toInt().coerceIn(0, bitmap.width),
            ceil(rectF.bottom).toInt().coerceIn(0, bitmap.height),
        )
        return if (rect.width() < 1 || rect.height() < 1) null else rect
    }

    /** Размер блока мозаики и сила размытия: [strength] 0,5 — прежние значения по умолчанию. */
    fun pixelateBlock(strength: Float, maxSidePx: Float) = max(4f, maxSidePx * (0.006f + 0.028f * strength.coerceIn(0f, 1f)))
    private fun blurFactor(strength: Float, maxSidePx: Float) = max(6f, maxSidePx * (0.008f + 0.044f * strength.coerceIn(0f, 1f)))

    /** Область [rect] с эффектом (мозаика или размытие) — отдельный bitmap того же размера. */
    private fun effectBitmap(bitmap: Bitmap, rect: Rect, mode: RedactMode, strength: Float, maxSidePx: Float): Bitmap {
        val part = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
        val out = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val dst = Rect(0, 0, rect.width(), rect.height())
        if (mode == RedactMode.PIXELATE) {
            val block = pixelateBlock(strength, maxSidePx)
            val w = max(1, (rect.width() / block).roundToInt())
            val h = max(1, (rect.height() / block).roundToInt())
            val small = Bitmap.createScaledBitmap(part, w, h, true)
            c.drawBitmap(small, null, dst, Paint())  // без фильтрации — чёткие блоки
            small.recycle()
        } else {
            // Сильное размытие: двойное уменьшение и увеличение с фильтрацией.
            val factor = blurFactor(strength, maxSidePx)
            val w = max(1, (rect.width() / factor).roundToInt())
            val h = max(1, (rect.height() / factor).roundToInt())
            val small = Bitmap.createScaledBitmap(part, w, h, true)
            val mid = Bitmap.createScaledBitmap(small, max(1, w * 3), max(1, h * 3), true)
            val tiny = Bitmap.createScaledBitmap(mid, w, h, true)
            c.drawBitmap(tiny, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            listOf(small, mid, tiny).forEach { it.recycle() }
        }
        part.recycle()
        return out
    }

    /** Замазывание кистью: эффект считается для габарита мазка и наносится только по самому мазку. */
    private fun redactStroke(
        bitmap: Bitmap, canvas: Canvas, s: Annotation.RedactStroke, srcToBmp: Matrix, srcW: Int, srcH: Int, maxSide: Float, scale: Float,
    ) {
        if (s.points.isEmpty()) return
        val path = Path().apply {
            moveTo(s.points[0].x * srcW, s.points[0].y * srcH)
            if (s.points.size == 1) lineTo(s.points[0].x * srcW + 0.01f, s.points[0].y * srcH)
            for (i in 1 until s.points.size) lineTo(s.points[i].x * srcW, s.points[i].y * srcH)
            transform(srcToBmp)
        }
        val width = max(1f, s.width * maxSide * scale)
        val bounds = RectF().also { path.computeBounds(it, true) }
        bounds.inset(-width / 2 - 2, -width / 2 - 2)
        val rect = pixelRect(bounds, bitmap) ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        if (s.mode == RedactMode.FILL) {
            paint.color = s.color or 0xFF000000.toInt()
            canvas.drawPath(path, paint)
            return
        }
        val effect = effectBitmap(bitmap, rect, s.mode, s.strength, maxSide * scale)
        paint.shader = BitmapShader(effect, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setTranslate(rect.left.toFloat(), rect.top.toFloat()) })
        }
        canvas.drawPath(path, paint)
        effect.recycle()
    }

    private fun strokePaint(color: Int, widthPx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun drawStroke(canvas: Canvas, s: Annotation.Stroke, srcW: Int, srcH: Int, maxSide: Float) {
        if (s.points.isEmpty()) return
        val widthPx = s.width * maxSide
        val paint = strokePaint(s.color, widthPx)
        fun px(p: NPoint) = (p.x * srcW) to (p.y * srcH)
        val (x0, y0) = px(s.points.first())
        val (x1, y1) = px(s.points.last())
        when (s.kind) {
            StrokeKind.FREE -> {
                if (s.points.size == 1) {
                    canvas.drawPoint(x0, y0, paint)
                } else {
                    val path = Path().apply {
                        moveTo(x0, y0)
                        for (i in 1 until s.points.size) {
                            val (x, y) = px(s.points[i])
                            lineTo(x, y)
                        }
                    }
                    canvas.drawPath(path, paint)
                }
            }
            StrokeKind.LINE -> canvas.drawLine(x0, y0, x1, y1, paint)
            StrokeKind.ARROW -> {
                canvas.drawLine(x0, y0, x1, y1, paint)
                val angle = atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())
                val head = max(widthPx * 4f, maxSide * 0.02f)
                for (sign in listOf(-1, 1)) {
                    val a = angle + Math.PI + sign * Math.toRadians(28.0)
                    canvas.drawLine(x1, y1, x1 + (head * cos(a)).toFloat(), y1 + (head * sin(a)).toFloat(), paint)
                }
            }
            StrokeKind.OVAL -> canvas.drawOval(RectF(x0, y0, x1, y1).apply { sort() }, paint)
            StrokeKind.RECT -> canvas.drawRect(RectF(x0, y0, x1, y1).apply { sort() }, paint)
        }
    }

    /**
     * Применение геометрии: [composite] — фрагмент исходника (начало [regionLeft],[regionTop], масштаб [scale]).
     * Результат — изображение geometry.out × [scale].
     */
    fun transform(
        composite: Bitmap,
        geometry: EditGeometry,
        regionLeft: Float,
        regionTop: Float,
        scale: Float,
        withAlpha: Boolean,
    ): Bitmap {
        val outW = max(1, (geometry.outWidth * scale).roundToInt())
        val outH = max(1, (geometry.outHeight * scale).roundToInt())
        if (geometry.transform == Affine.IDENTITY && regionLeft == 0f && regionTop == 0f &&
            outW == composite.width && outH == composite.height && (withAlpha || !composite.hasAlpha())) return composite
        val colorSpace = composite.colorSpace ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        val out = Bitmap.createBitmap(outW, outH, composite.config ?: Bitmap.Config.ARGB_8888, withAlpha, colorSpace)
        if (!withAlpha) out.eraseColor(0xFF000000.toInt())
        val bmpToSrc = Affine.scale(1f / scale).then(Affine.translate(regionLeft, regionTop))
        val full = bmpToSrc.then(geometry.transform).then(Affine.scale(scale))
        val matrix = Matrix().apply { setValues(full.toMatrixValues()) }
        Canvas(out).drawBitmap(composite, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        return out
    }

    /**
     * Итоговый кадр экспорта: [composite] (фрагмент исходника, как в [transform]) → геометрия → холст с размытым
     * фоном [blur] → надписи. Тот же порядок и те же функции, что у предпросмотра на экране.
     */
    fun composeFrame(
        composite: Bitmap,
        geometry: EditGeometry,
        regionLeft: Float,
        regionTop: Float,
        scale: Float,
        canvasState: CanvasState,
        texts: List<TextItem>,
        blur: Bitmap?,
        withAlpha: Boolean,
    ): Bitmap {
        if (canvasState.isIdentity) {
            val out = transform(composite, geometry, regionLeft, regionTop, scale, withAlpha)
            if (texts.isNotEmpty()) {
                val target = if (out.isMutable) out else out.copy(out.config ?: Bitmap.Config.ARGB_8888, true).also {
                    if (out !== composite) out.recycle()
                }
                val c = Canvas(target)
                texts.forEach { TextRenderer.draw(c, it, target.width.toFloat(), target.height.toFloat()) }
                return target
            }
            return out
        }
        val imgW = max(1, (geometry.outWidth * scale).roundToInt())
        val imgH = max(1, (geometry.outHeight * scale).roundToInt())
        val (fw, fh) = CanvasMath.frameSize(imgW, imgH, canvasState.aspect)
        val colorSpace = composite.colorSpace ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        val out = Bitmap.createBitmap(fw, fh, composite.config ?: Bitmap.Config.ARGB_8888, withAlpha, colorSpace)
        val c = Canvas(out)
        val frame = RectF(0f, 0f, fw.toFloat(), fh.toFloat())
        if (blur != null) BlurBackground.drawCover(c, blur, frame) else out.eraseColor(0xFF000000.toInt())
        val p = CanvasMath.placement(imgW.toFloat(), imgH.toFloat(), fw.toFloat(), fh.toFloat(), canvasState)
        val k = p.width / imgW
        val full = Affine.scale(1f / scale).then(Affine.translate(regionLeft, regionTop))
            .then(geometry.transform).then(Affine.scale(scale * k)).then(Affine.translate(p.left, p.top))
        c.save()
        c.clipRect(RectF(p.left, p.top, p.right, p.bottom))
        c.drawBitmap(composite, Matrix().apply { setValues(full.toMatrixValues()) },
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG))
        c.restore()
        texts.forEach { TextRenderer.draw(c, it, fw.toFloat(), fh.toFloat()) }
        return out
    }

    /**
     * Фон холста для состояния [state]: из того же уменьшенного кадра, что и предпросмотр. Сила размытия 0 —
     * сам этот кадр без размытия.
     */
    fun canvasBlur(source: EditorSource, state: PhotoEditState, patches: Map<String, Bitmap>): Bitmap {
        val preview = renderPreview(source, PhotoEditState(crop = state.crop, annotations = state.annotations), patches = patches)
        if (BoxBlur.isSharp(state.canvas.blur)) return preview
        return try { BlurBackground.fromBitmap(preview, state.canvas.blur) } finally { preview.recycle() }
    }

    /** Превью результата целиком (с геометрией) из уменьшенной копии. */
    fun renderPreview(source: EditorSource, state: PhotoEditState, composite: Bitmap? = null, patches: Map<String, Bitmap> = emptyMap()): Bitmap {
        val ps = source.previewScale
        val comp = composite ?: composite(source.preview, state.annotations, source.srcWidth, source.srcHeight, scale = ps, patches = patches)
        val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
        var result: Bitmap? = null
        return try {
            transform(comp, geometry, 0f, 0f, ps, withAlpha = false).also { result = it }
        } finally {
            if (composite == null && result !== comp) comp.recycle()
        }
    }
}
