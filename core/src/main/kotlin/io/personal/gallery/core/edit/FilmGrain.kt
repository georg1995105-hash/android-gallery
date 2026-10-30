package io.personal.gallery.core.edit

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Плёночное зерно на всём фото — отдельный инструмент «Зерно» (не зерно заливки ластика, [InpaintGrain]).
 * Монохромный шум яркости, как у плёнки: сильнее в средних тонах, слабее в светах и тенях. Шум задан в
 * координатах исходника (зерно размером ≈1/1500 большей стороны), поэтому превью, детальное превью и сохранённая
 * копия совпадают по рисунку; в уменьшенном превью размах ослабляется так же, как при уменьшении готового фото.
 */
object FilmGrain {
    /** СКО шума (уровни 0..255) при amount = 1 в средних тонах. */
    const val MAX_SIGMA = 16f

    /** Доля шума в светах и тенях относительно средних тонов. */
    private const val EDGE_SHARE = 0.4f

    /** Сторона зерна в пикселях исходника. */
    fun cellPx(srcW: Int, srcH: Int): Float = max(1f, max(srcW, srcH) / 1500f)

    /**
     * Наносит зерно на строки ARGB [pixels] шириной [width]. Пиксель (x, y) соответствует точке исходника
     * ([left] + (x + 0,5) / [scale], [top] + (y + 0,5) / [scale]). Прозрачность не меняется.
     */
    fun apply(pixels: IntArray, width: Int, left: Float, top: Float, scale: Float, amount: Float, srcW: Int, srcH: Int) {
        if (amount <= 0f || width <= 0) return
        val cell = cellPx(srcW, srcH)
        // Уменьшение усредняет (cell·scale)² зёрен на пиксель: размах падает так же, как у уменьшенной копии.
        val sigma = MAX_SIGMA * amount.coerceAtMost(1f) * min(1f, cell * scale)
        if (sigma < 0.05f) return
        val rows = pixels.size / width
        for (y in 0 until rows) {
            val v = (top + (y + 0.5f) / scale) / cell
            for (x in 0 until width) {
                val i = y * width + x
                val p = pixels[i]
                val u = (left + (x + 0.5f) / scale) / cell
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val l = (r * 77 + g * 150 + b * 29) / (255f * 256f)
                val weight = EDGE_SHARE + (1 - EDGE_SHARE) * 4 * l * (1 - l)
                val n = noise(u, v) * sigma * weight
                pixels[i] = (p and -0x1000000) or (shift(r, n) shl 16) or (shift(g, n) shl 8) or shift(b, n)
            }
        }
    }

    private fun shift(c: Int, n: Float): Int = (c + n).roundToInt().coerceIn(0, 255)

    /** Сглаженный шум со средним 0 и СКО ≈ 1 (билинейная интерполяция случайных значений в узлах). */
    fun noise(u: Float, v: Float): Float {
        val x0 = floor(u)
        val y0 = floor(v)
        val fx = u - x0
        val fy = v - y0
        val ix = x0.toInt()
        val iy = y0.toInt()
        val a = lattice(ix, iy) + (lattice(ix + 1, iy) - lattice(ix, iy)) * fx
        val b = lattice(ix, iy + 1) + (lattice(ix + 1, iy + 1) - lattice(ix, iy + 1)) * fx
        // Интерполяция уменьшает СКО в среднем до 2/3 — возвращаем.
        return (a + (b - a) * fy) * 1.5f
    }

    /** Значение в узле: сумма трёх равномерных, СКО 1. */
    private fun lattice(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        val a = (h and 1023) / 1023f
        val b = ((h ushr 10) and 1023) / 1023f
        val c = ((h ushr 20) and 1023) / 1023f
        return (a + b + c - 1.5f) * 2f
    }
}
