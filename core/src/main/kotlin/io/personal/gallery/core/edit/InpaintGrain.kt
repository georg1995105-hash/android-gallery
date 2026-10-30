package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Зерно для заливки ластика: LaMa заполняет дыру гладко, а увеличенная до размера фото заплатка ещё глаже —
 * на зернистом снимке она выглядит мыльным пятном (в дыре мелких деталей вдвое меньше, чем в настоящем фото:
 * tools/segment/lama_resolution.py). В дыру добавляется шум уровня зерна фото вокруг. Шум детерминирован по
 * координатам и ключу заплатки — превью и копия совпадают, плитки стыкуются. Как add_grain в segment_eval.py.
 */
object InpaintGrain {
    /** Доля зерна фото, которая добавляется в заливку (в ней немного своего шума). */
    const val SHARE = 0.8f

    /**
     * Наибольший уровень зерна (СКО): шум камеры на полном разрешении. Оценка по краям области захватывает и
     * настоящую текстуру (трава, ткань) — без предела заливка покрылась бы крапом.
     */
    const val MAX_SIGMA = 5f

    /**
     * Уровень зерна (устойчивое СКО мелких деталей по каналам R, G, B) в прямоугольнике [w]×[h] пикселей
     * ARGB [pixels]: разность с размытием 3×3, медиана отклонений × 1,4826.
     */
    fun level(pixels: IntArray, w: Int, h: Int): FloatArray {
        if (w < 3 || h < 3) return FloatArray(3)
        val hist = Array(3) { IntArray(255 * 16 + 1) }
        var count = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            for (c in 0 until 3) {
                val shift = 16 - 8 * c
                var sum = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val k = (if (dx == 0) 2 else 1) * (if (dy == 0) 2 else 1)
                    sum += k * ((pixels[(y + dy) * w + x + dx] shr shift) and 255)
                }
                val v = (pixels[y * w + x] shr shift) and 255
                hist[c][abs(v * 16 - sum)]++
            }
            count++
        }
        return FloatArray(3) { c ->
            var acc = 0
            var v = 0
            while (v < 255 * 16 && acc + hist[c][v] <= count / 2) { acc += hist[c][v]; v++ }
            // Медиана |отклонения| нормального шума = 0,674σ; разность с размытием 3×3 оставляет 0,8σ.
            v / 16f * 1.4826f * 1.25f
        }
    }

    /** Нормальный шум (среднее 0, СКО ≈ 1) в точке ([x], [y]) для заплатки [seed]. */
    fun noise(x: Int, y: Int, seed: Int): Float {
        var sum = 0f
        for (k in 0 until 4) sum += unit(hash(x, y, seed + k * 0x9E3779B9.toInt()))
        return (sum - 2f) * sqrt(3f)
    }

    /** Добавляет зерно [sigma] (по каналам) в пиксели [pixels] (ширина [w]), где [inside]; [left]/[top] — сдвиг плитки. */
    fun apply(pixels: IntArray, w: Int, inside: (Int) -> Boolean, sigma: FloatArray, left: Int, top: Int, seed: Int,
        amount: Float = 1f) {
        val gain = if (amount.isFinite()) amount.coerceIn(0f, 2f) else 1f
        if (gain == 0f || sigma.all { it < 0.5f }) return
        for (i in pixels.indices) {
            if (!inside(i)) continue
            val n = noise(left + i % w, top + i / w, seed)
            val p = pixels[i]
            val r = (((p shr 16) and 255) + n * sigma[0].coerceIn(0f, MAX_SIGMA) * SHARE * gain).roundToInt().coerceIn(0, 255)
            val g = (((p shr 8) and 255) + n * sigma[1].coerceIn(0f, MAX_SIGMA) * SHARE * gain).roundToInt().coerceIn(0, 255)
            val b = ((p and 255) + n * sigma[2].coerceIn(0f, MAX_SIGMA) * SHARE * gain).roundToInt().coerceIn(0, 255)
            pixels[i] = (p and -0x1000000) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun hash(x: Int, y: Int, seed: Int): Int {
        var h = seed xor (x * 0x27D4EB2D) xor (y * 0x165667B1)
        h = (h xor (h ushr 15)) * 0x2C1B3C6D
        h = (h xor (h ushr 12)) * 0x297A2D39
        return h xor (h ushr 15)
    }

    private fun unit(h: Int): Float = (h ushr 8) / 16777216f
}
