package io.personal.gallery.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import io.personal.gallery.core.edit.BoxBlur
import kotlin.math.max
import kotlin.math.roundToInt

/** Размытый фон холста из изображения ([BoxBlur]): маленький непрозрачный bitmap, растягиваемый на кадр. */
object BlurBackground {
    /** Размытая копия [src] (≤ [BoxBlur.SIZE] пикселей по длинной стороне). [src] не изменяется. */
    fun fromBitmap(src: Bitmap): Bitmap {
        val (sw, sh) = BoxBlur.smallSize(src.width, src.height)
        // Промежуточное уменьшение в 4 раза крупнее итога — затем точное усреднение по площади.
        val mw = minOf(src.width, sw * 4)
        val mh = minOf(src.height, sh * 4)
        val mid = if (mw == src.width && mh == src.height && src.config == Bitmap.Config.ARGB_8888) src
        else Bitmap.createScaledBitmap(src, mw, mh, true)
        val px = IntArray(mw * mh)
        mid.getPixels(px, 0, mw, 0, 0, mw, mh)
        if (mid !== src) mid.recycle()
        val small = BoxBlur.downsample(px, mw, mh, sw, sh)
        BoxBlur.blur(small, sw, sh)
        return Bitmap.createBitmap(small, sw, sh, Bitmap.Config.ARGB_8888)
    }

    /** Из пикселей ARGB (например, кадра видео, считанного с экрана). */
    fun fromPixels(px: IntArray, w: Int, h: Int, out: IntArray? = null): IntArray {
        val (sw, sh) = BoxBlur.smallSize(w, h)
        val small = BoxBlur.downsample(px, w, h, sw, sh)
        BoxBlur.blur(small, sw, sh)
        if (out != null && out.size == small.size) {
            small.copyInto(out)
            return out
        }
        return small
    }

    /** Часть [small], которая закрывает кадр frameW×frameH без полей (обрезка по центру). */
    fun coverSource(smallW: Int, smallH: Int, frameW: Float, frameH: Float): RectF {
        val frameRatio = frameW / frameH
        val ratio = smallW.toFloat() / smallH
        return if (ratio > frameRatio) {
            val w = smallH * frameRatio
            RectF((smallW - w) / 2, 0f, (smallW + w) / 2, smallH.toFloat())
        } else {
            val h = smallW / frameRatio
            RectF(0f, (smallH - h) / 2, smallW.toFloat(), (smallH + h) / 2)
        }
    }

    /** Рисует фон на весь кадр [dst] со сглаживанием. */
    fun drawCover(canvas: Canvas, small: Bitmap, dst: RectF) {
        val src = coverSource(small.width, small.height, dst.width(), dst.height())
        val s = Rect(src.left.roundToInt(), src.top.roundToInt(), max(src.left.roundToInt() + 1, src.right.roundToInt()),
            max(src.top.roundToInt() + 1, src.bottom.roundToInt()))
        canvas.drawBitmap(small, s, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
    }
}
