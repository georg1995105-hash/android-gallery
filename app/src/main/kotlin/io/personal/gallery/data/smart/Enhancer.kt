package io.personal.gallery.data.smart

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import io.personal.gallery.core.edit.AdjustMath
import io.personal.gallery.core.search.EnhanceTiles
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * «Улучшить»: повышение разрешения в [scale] раз (2 или 4) с восстановлением деталей (модели — tools/enhance) окнами
 * 512×512 с перекрытием. Текст модель не трогает: строки, найденные детектором OCR, берутся из точного увеличения
 * с лёгкой резкостью — GAN-модели на мелком тексте придумывают несуществующие буквы.
 */
class Enhancer(context: Context, val scale: Int = 2) : Closeable {
    companion object {
        /** Окно модели (tools/smart/export_enhance.py, ENHANCE_TILE). */
        const val TILE = 512
        const val OVERLAP = 16
        /**
         * Длинная сторона входа 2×: 4 окна по ширине (2·OVERLAP + 4·(TILE − 2·OVERLAP)), фото 4:3 — 3 окна по высоте,
         * всего 12 окон вместо 20 при 2048 px. Результат 3904×2928 (11,4 Мп).
         */
        const val MAX_INPUT = 2 * OVERLAP + 4 * (TILE - 2 * OVERLAP)
        /** Длинная сторона входа 4×: 2×2 окна, результат 3968×2976. */
        const val MAX_INPUT_X4 = 2 * OVERLAP + 2 * (TILE - 2 * OVERLAP)

        fun maxInput(scale: Int) = if (scale >= 4) MAX_INPUT_X4 else MAX_INPUT
    }

    private val session = SmartAssets.session(context, if (scale >= 4) SmartAssets.ENHANCE4 else SmartAssets.ENHANCE, threads = 4)
    private val env = OrtEnvironment.getEnvironment()

    /** [input] ARGB_8888 не больше [maxInput]; [text] — строки текста в координатах [input]. */
    fun enhance(input: Bitmap, text: List<RectF>, progress: (Int, Int) -> Unit, cancelled: () -> Boolean): Bitmap {
        val w = input.width
        val h = input.height
        // Модель принимает только окно TILE×TILE: маленькие снимки дополняются продолжением краёв.
        val src = if (w >= TILE && h >= TILE) input else padded(input)
        val s = scale
        val ot = s * TILE
        val out = Bitmap.createBitmap(s * w, s * h, Bitmap.Config.ARGB_8888)
        try {
            val tiles = EnhanceTiles.plan(src.width, src.height, TILE, OVERLAP)
            val px = IntArray(TILE * TILE)
            val buf = ByteBuffer.allocateDirect(3 * TILE * TILE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val stripe = IntArray(ot * EnhanceOutputRows.ROWS)
            tiles.forEachIndexed { k, t ->
                if (cancelled()) throw kotlinx.coroutines.CancellationException()
                src.getPixels(px, 0, TILE, t.x, t.y, TILE, TILE)
                buf.clear()
                for (c in 0..2) {
                    val shift = 16 - 8 * c
                    for (i in px.indices) buf.put(((px[i] shr shift) and 255) / 255f)
                }
                buf.rewind()
                OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, TILE.toLong(), TILE.toLong())).use { tensor ->
                    session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                        val fb = (result[0] as OnnxTensor).floatBuffer
                        val left = t.coreLeft
                        val top = t.coreTop
                        val width = (min(t.coreRight, w) - left) * s
                        val height = (min(t.coreBottom, h) - top) * s
                        val ox = (left - t.x) * s
                        val oy = (top - t.y) * s
                        var row = 0
                        while (width > 0 && row < height) {
                            if (cancelled()) throw kotlinx.coroutines.CancellationException()
                            val rows = min(EnhanceOutputRows.ROWS, height - row)
                            EnhanceOutputRows.pack(fb, ot, ox, oy + row, width, rows, stripe)
                            out.setPixels(stripe, 0, width, s * left, s * top + row, width, rows)
                            row += rows
                        }
                    }
                }
                progress(k + 1, tiles.size)
            }
            protectText(input, out, text)
            return out
        } catch (t: Throwable) {
            out.recycle()
            throw t
        } finally {
            if (src !== input) src.recycle()
        }
    }

    /** Строки текста — точным увеличением с лёгкой резкостью, с мягким переходом 8 px к результату модели. */
    private fun protectText(input: Bitmap, out: Bitmap, text: List<RectF>) {
        val feather = 8
        for (box in text) {
            val k = scale
            val inner = Rect(floor(box.left * k - 2 * k).toInt(), floor(box.top * k - 2 * k).toInt(), ceil(box.right * k + 2 * k).toInt(), ceil(box.bottom * k + 2 * k).toInt())
            val area = Rect(inner.left - feather, inner.top - feather, inner.right + feather, inner.bottom + feather)
            if (!area.intersect(0, 0, out.width, out.height)) continue
            val aw = area.width()
            val ah = area.height()
            val safe = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888)
            // Источник — целые пиксели входа, накрывающие область; лишнее по краям уходит за пределы холста.
            val sl = area.left / k
            val st = area.top / k
            val sr = (area.right + k - 1) / k
            val sb = (area.bottom + k - 1) / k
            Canvas(safe).drawBitmap(input, Rect(sl, st, sr, sb),
                RectF((sl * k - area.left).toFloat(), (st * k - area.top).toFloat(), (sr * k - area.left).toFloat(), (sb * k - area.top).toFloat()),
                Paint(Paint.FILTER_BITMAP_FLAG))
            val s = IntArray(aw * ah).also { safe.getPixels(it, 0, aw, 0, 0, aw, ah) }
            safe.recycle()
            AdjustMath.sharpen(s, aw, ah, 0.5f)
            val m = IntArray(aw * ah).also { out.getPixels(it, 0, aw, area.left, area.top, aw, ah) }
            for (y in 0 until ah) for (x in 0 until aw) {
                val gx = area.left + x
                val gy = area.top + y
                val dx = max(max(inner.left - gx, gx - (inner.right - 1)), 0)
                val dy = max(max(inner.top - gy, gy - (inner.bottom - 1)), 0)
                val d = max(dx, dy)
                val wgt = if (d == 0) 1f else (1f - d / feather.toFloat()).coerceIn(0f, 1f)
                if (wgt <= 0f) continue
                val i = y * aw + x
                val a = m[i]
                val b = s[i]
                fun mix(shift: Int) = ((((a shr shift) and 255) * (1 - wgt)) + (((b shr shift) and 255) * wgt)).roundToInt()
                m[i] = (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
            out.setPixels(m, 0, aw, area.left, area.top, aw, ah)
        }
    }

    private fun padded(input: Bitmap): Bitmap {
        val pw = max(TILE, input.width)
        val ph = max(TILE, input.height)
        val p = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val c = Canvas(p)
        val w = input.width
        val h = input.height
        c.drawBitmap(input, 0f, 0f, null)
        // Продолжение крайнего столбца, строки и угла.
        if (pw > w) c.drawBitmap(input, Rect(w - 1, 0, w, h), Rect(w, 0, pw, h), null)
        if (ph > h) c.drawBitmap(input, Rect(0, h - 1, w, h), Rect(0, h, w, ph), null)
        if (pw > w && ph > h) c.drawBitmap(input, Rect(w - 1, h - 1, w, h), Rect(w, h, pw, ph), null)
        return p
    }

    override fun close() = session.close()
}
