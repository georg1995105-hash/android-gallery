package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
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
import android.net.Uri
import java.nio.ByteBuffer
import io.personal.gallery.core.edit.Affine
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.EditGeometry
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

        // 1. Замазывание — по реальным пикселям; результат непрозрачен и сводится в один слой.
        annotations.filterIsInstance<Annotation.Redaction>().forEach { r ->
            val rect = RectF(r.rect.left * srcW, r.rect.top * srcH, r.rect.right * srcW, r.rect.bottom * srcH)
            srcToBmp.mapRect(rect)
            redact(out, canvas, rect, r, maxSide * scale)
        }

        canvas.save()
        canvas.concat(srcToBmp)
        // 2. Штрихи и фигуры.
        annotations.filterIsInstance<Annotation.Stroke>().forEach { s -> drawStroke(canvas, s, srcW, srcH, maxSide) }
        // 3. Текст.
        annotations.filterIsInstance<Annotation.Text>().forEach { t -> drawText(canvas, t, srcW, srcH, maxSide) }
        canvas.restore()
        return out
    }

    /** Сторона области ластика в пикселях исходника. */
    private fun regionSide(region: NRect, srcW: Int, srcH: Int) = max(region.width * srcW, region.height * srcH)

    /**
     * Мазки маски. Закрашивающие расширяются на [grow] пикселей исходника с каждой стороны, стирающие — нет.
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
            val widthSrc = s.width * maxSide + if (s.erase) 0f else 2 * grow
            val path = Path().apply {
                moveTo(s.points[0].x * srcW, s.points[0].y * srcH)
                // Точка — короткий отрезок, чтобы круглые концы дали круг.
                if (s.points.size == 1) lineTo(s.points[0].x * srcW + 0.01f, s.points[0].y * srcH)
                for (i in 1 until s.points.size) lineTo(s.points[i].x * srcW, s.points[i].y * srcH)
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

    /** Маска для модели: [size]×[size], альфа 255 — «удалить». Совпадает с тем, что затем смешивается. */
    fun modelMask(strokes: List<MaskStroke>, region: NRect, srcW: Int, srcH: Int, size: Int): Bitmap {
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        val left = region.left * srcW
        val top = region.top * srcH
        val m = Matrix().apply {
            setTranslate(-left, -top)
            postScale(size / (region.width * srcW), size / (region.height * srcH))
        }
        val side = regionSide(region, srcW, srcH)
        drawMaskStrokes(Canvas(mask), strokes, srcW, srcH, m, 1f, InpaintMath.dilationPx(side), 0f)
        return mask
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
        val feather = InpaintMath.featherPx(side)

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
            var mask: Bitmap? = null
            var layer: Bitmap? = null
            var coverage: Bitmap? = null
            try {
                // Binary hole: a pixel belongs to it only if its centre is inside the dilated strokes.
                // Antialiased edge pixels (partial coverage) are outside the hole and must stay exact;
                // their coverage also depends on float rounding of the region→tile transform.
                drawMaskStrokes(Canvas(hard), a.strokes, srcW, srcH, local, scale,
                    InpaintMath.dilationPx(side), 0f, antiAlias = false)
                val offset = IntArray(2)
                mask = hard.extractAlpha(Paint().apply {
                    maskFilter = BlurMaskFilter(max(0.5f, feather * scale), BlurMaskFilter.Blur.INNER)
                }, offset)
                layer = Bitmap.createBitmap(area.width(), area.height(), out.config ?: Bitmap.Config.ARGB_8888,
                    true, out.colorSpace ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                val lc = Canvas(layer)
                lc.drawBitmap(patch, null, RectF(r).apply { offset(-area.left.toFloat(), -area.top.toFloat()) }, Paint(Paint.FILTER_BITMAP_FLAG))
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
                    val inside = (hardBytes.get(y * hard.rowBytes + x).toInt() and 255) != 0
                    val alpha = if (inside) ((soft - 128) * 255 + 63).div(127).coerceIn(0, 255) else 0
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
                mask?.recycle()
                layer?.recycle()
                coverage?.recycle()
            }
        }
    }

    /** Peak bounded mask + layer buffers, including inward feather overlap. */
    fun inpaintTempBytes(annotations: List<Annotation>, srcW: Int, srcH: Int): Long =
        annotations.filterIsInstance<Annotation.Inpaint>().maxOfOrNull {
            val side = regionSide(it.region, srcW, srcH)
            val edge = 512 + 2 * ceil(InpaintMath.featherPx(side) * 3 + 2).toInt()
            minOf(edge, ceil(it.region.width * srcW).toInt()).toLong() *
                minOf(edge, ceil(it.region.height * srcH).toInt()) * 24
        } ?: 0L

    private fun redact(bitmap: Bitmap, canvas: Canvas, rectF: RectF, r: Annotation.Redaction, maxSidePx: Float) {
        val rect = Rect(
            floor(rectF.left).toInt().coerceIn(0, bitmap.width),
            floor(rectF.top).toInt().coerceIn(0, bitmap.height),
            ceil(rectF.right).toInt().coerceIn(0, bitmap.width),
            ceil(rectF.bottom).toInt().coerceIn(0, bitmap.height),
        )
        if (rect.width() < 1 || rect.height() < 1) return
        when (r.mode) {
            RedactMode.FILL -> canvas.drawRect(rect, Paint().apply { color = r.color or 0xFF000000.toInt() })
            RedactMode.PIXELATE -> {
                val block = max(4f, maxSidePx * 0.02f)
                val w = max(1, (rect.width() / block).roundToInt())
                val h = max(1, (rect.height() / block).roundToInt())
                val part = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
                val small = Bitmap.createScaledBitmap(part, w, h, true)
                canvas.drawBitmap(small, null, rect, Paint())  // без фильтрации — чёткие блоки
                part.recycle()
                small.recycle()
            }
            RedactMode.BLUR -> {
                // Сильное размытие: двойное уменьшение и увеличение с фильтрацией.
                val factor = max(8f, maxSidePx * 0.03f)
                val w = max(1, (rect.width() / factor).roundToInt())
                val h = max(1, (rect.height() / factor).roundToInt())
                val part = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width(), rect.height())
                val small = Bitmap.createScaledBitmap(part, w, h, true)
                val mid = Bitmap.createScaledBitmap(small, max(1, w * 3), max(1, h * 3), true)
                val tiny = Bitmap.createScaledBitmap(mid, w, h, true)
                canvas.drawBitmap(tiny, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
                listOf(part, small, mid, tiny).forEach { it.recycle() }
            }
        }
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

    fun textPaint(t: Annotation.Text, maxSide: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = t.color
        textSize = t.size * maxSide
        textAlign = Paint.Align.CENTER
        isSubpixelText = true
    }

    /** Габариты надписи в пикселях исходника (без поворота) — для попадания пальцем. */
    fun textBounds(t: Annotation.Text, maxSide: Float): RectF {
        val paint = textPaint(t, maxSide)
        val lines = t.text.split('\n')
        val width = lines.maxOf { paint.measureText(it) }
        val lineHeight = paint.fontSpacing
        val pad = paint.textSize * 0.3f
        return RectF(-width / 2 - pad, -lineHeight * lines.size / 2 - pad, width / 2 + pad, lineHeight * lines.size / 2 + pad)
    }

    fun drawText(canvas: Canvas, t: Annotation.Text, srcW: Int, srcH: Int, maxSide: Float) {
        if (t.text.isBlank()) return
        val paint = textPaint(t, maxSide)
        val lines = t.text.split('\n')
        val lineHeight = paint.fontSpacing
        canvas.save()
        canvas.translate(t.center.x * srcW, t.center.y * srcH)
        canvas.rotate(t.rotationDeg)
        if (t.background) {
            val b = textBounds(t, maxSide)
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (luminance(t.color) > 0.5f) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
            }
            canvas.drawRoundRect(b, paint.textSize * 0.25f, paint.textSize * 0.25f, bg)
        }
        val firstBaseline = -lineHeight * lines.size / 2 - paint.ascent() - (lineHeight - (paint.descent() - paint.ascent())) / 2
        lines.forEachIndexed { i, line -> canvas.drawText(line, 0f, firstBaseline + i * lineHeight, paint) }
        canvas.restore()
    }

    private fun luminance(color: Int): Float {
        val r = (color shr 16 and 0xFF) / 255f
        val g = (color shr 8 and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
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
