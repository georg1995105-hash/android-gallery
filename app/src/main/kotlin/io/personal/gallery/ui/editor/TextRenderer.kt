package io.personal.gallery.ui.editor

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import io.personal.gallery.core.edit.TextAlignment
import io.personal.gallery.core.edit.TextFill
import io.personal.gallery.core.edit.TextFont
import io.personal.gallery.core.edit.TextItem
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Отрисовка надписи [TextItem] в координатах кадра. Одна функция для экрана (поверх предпросмотра),
 * экспорта фото и экспорта видео — поэтому вид, размер, поворот и положение совпадают.
 */
object TextRenderer {
    private val typefaces = HashMap<TextFont, Typeface>()

    fun typeface(font: TextFont): Typeface = synchronized(typefaces) {
        typefaces.getOrPut(font) {
            when (font) {
                TextFont.BOLD -> Typeface.create("sans-serif", Typeface.BOLD)
                TextFont.REGULAR -> Typeface.create("sans-serif", Typeface.NORMAL)
                TextFont.CONDENSED -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
                TextFont.SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
                TextFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                TextFont.HAND -> Typeface.create("cursive", Typeface.BOLD)
            }
        }
    }

    /** Высота шрифта в пикселях кадра. */
    fun fontPx(t: TextItem, frameW: Float, frameH: Float): Float = max(1f, t.size * min(frameW, frameH))

    class Layout(
        val lines: List<String>,
        val widths: FloatArray,
        val lineHeight: Float,
        val baseline: Float,
        val padH: Float,
        val padV: Float,
        val blockWidth: Float,
        val paint: Paint,
    ) {
        val width: Float get() = blockWidth + 2 * padH
        val height: Float get() = lineHeight * lines.size + 2 * padV

        /** Левый край строки [i] относительно центра надписи. */
        fun lineLeft(i: Int, align: TextAlignment): Float = when (align) {
            TextAlignment.LEFT -> -blockWidth / 2
            TextAlignment.CENTER -> -widths[i] / 2
            TextAlignment.RIGHT -> blockWidth / 2 - widths[i]
        }

        fun lineTop(i: Int): Float = -lineHeight * lines.size / 2 + i * lineHeight
    }

    fun layout(t: TextItem, frameW: Float, frameH: Float): Layout {
        val px = fontPx(t, frameW, frameH)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = t.color
            textSize = px
            typeface = typeface(t.font)
            textAlign = Paint.Align.LEFT
        }
        val lines = t.text.split('\n')
        val widths = FloatArray(lines.size) { paint.measureText(lines[it]) }
        val fm = paint.fontMetrics
        val glyph = fm.descent - fm.ascent
        val lineHeight = glyph * 1.08f
        // Строка — ровно lineHeight; базовая линия так, чтобы глифы были по центру строки.
        val baseline = (lineHeight - glyph) / 2 - fm.ascent
        return Layout(lines, widths, lineHeight, baseline, px * 0.32f, px * 0.14f, widths.maxOrNull() ?: 0f, paint)
    }

    /** Рисует надпись; [canvas] — в пикселях кадра frameW×frameH. */
    fun draw(canvas: Canvas, t: TextItem, frameW: Float, frameH: Float, alpha: Float = 1f) {
        if (t.text.isBlank()) return
        val l = layout(t, frameW, frameH)
        canvas.save()
        canvas.translate(t.x * frameW, t.y * frameH)
        canvas.rotate(t.rotationDeg)
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        if (t.fill != TextFill.NONE) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (t.fill == TextFill.BLACK) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                this.alpha = a
            }
            val radius = l.paint.textSize * 0.22f
            for (i in l.lines.indices) {
                if (l.lines[i].isBlank()) continue
                val left = l.lineLeft(i, t.align) - l.padH
                val top = l.lineTop(i) - if (i == 0) l.padV else 0f
                val bottom = l.lineTop(i) + l.lineHeight + if (i == l.lines.lastIndex) l.padV else 0f
                canvas.drawRoundRect(RectF(left, top, left + l.widths[i] + 2 * l.padH, bottom), radius, radius, bg)
            }
        } else {
            // Без заливки — мягкая тень для читаемости на светлом фоне.
            l.paint.setShadowLayer(l.paint.textSize * 0.06f, 0f, l.paint.textSize * 0.03f, 0x66000000)
        }
        l.paint.alpha = a * (t.color ushr 24) / 255
        for (i in l.lines.indices) {
            canvas.drawText(l.lines[i], l.lineLeft(i, t.align), l.lineTop(i) + l.baseline, l.paint)
        }
        canvas.restore()
    }

    /**
     * Попадание точки кадра ([px], [py]) в надпись с учётом поворота; [slop] — запас в пикселях кадра,
     * чтобы маленькую надпись было легко взять пальцем.
     */
    fun hit(t: TextItem, frameW: Float, frameH: Float, px: Float, py: Float, slop: Float): Boolean {
        val l = layout(t, frameW, frameH)
        val dx = px - t.x * frameW
        val dy = py - t.y * frameH
        val r = Math.toRadians(-t.rotationDeg.toDouble())
        val lx = (dx * cos(r) - dy * sin(r)).toFloat()
        val ly = (dx * sin(r) + dy * cos(r)).toFloat()
        return kotlin.math.abs(lx) <= l.width / 2 + slop && kotlin.math.abs(ly) <= l.height / 2 + slop
    }

    /** Габарит повёрнутой надписи (пиксели кадра) — для растра наложения в видео. */
    fun rotatedBounds(t: TextItem, frameW: Float, frameH: Float): RectF {
        val l = layout(t, frameW, frameH)
        val r = Math.toRadians(t.rotationDeg.toDouble())
        val c = kotlin.math.abs(cos(r)).toFloat()
        val s = kotlin.math.abs(sin(r)).toFloat()
        // Запас под тень и сглаживание.
        val w = l.width * c + l.height * s + l.paint.textSize * 0.2f
        val h = l.width * s + l.height * c + l.paint.textSize * 0.2f
        val cx = t.x * frameW
        val cy = t.y * frameH
        return RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }
}
