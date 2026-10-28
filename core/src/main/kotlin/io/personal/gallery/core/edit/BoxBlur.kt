package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Размытый фон холста. Один алгоритм для фото и видео, для предпросмотра и экспорта:
 * усреднение до [Params.size] пикселей по длинной стороне → [Params.passes] проходов блочного размытия
 * радиусом [Params.radius] (≈ гауссово) → сглаженное увеличение на весь кадр. Шейдер экспорта видео повторяет эти шаги.
 *
 * Сила 0..1 — радиус размытия в долях длинной стороны, от [MIN_SIGMA] до [MAX_SIGMA] по экспоненте (шаги ползунка
 * равномерны на глаз); сила 0 — фон без размытия (см. [isSharp]). Слабое размытие — на копии [MAX_SIZE] с малым
 * радиусом, сильное — на всё меньшей копии с радиусом [RADIUS].
 */
object BoxBlur {
    /** Длинная сторона копии при наибольшей силе (прежний фон 0.7.0). */
    const val SIZE = 64
    /** Длинная сторона копии при слабом размытии. */
    const val MAX_SIZE = 480
    const val RADIUS = 3
    const val PASSES = 3
    /** Радиус размытия (σ) в долях длинной стороны: сила чуть больше 0 и сила 1. */
    const val MIN_SIGMA = 0.002f
    val MAX_SIGMA: Float = sigma(RADIUS, PASSES) / SIZE

    /** Копия [size] по длинной стороне, [passes] проходов радиусом [radius]; passes = 0 — без размытия. */
    data class Params(val size: Int, val radius: Int, val passes: Int)

    /** Сила 0: фон — само изображение без размытия. */
    fun isSharp(strength: Float): Boolean = strength <= 0f

    /** σ блочного размытия радиусом [radius] за [passes] проходов, пиксели копии. */
    fun sigma(radius: Int, passes: Int): Float = sqrt(passes * radius * (radius + 1) / 3f)

    private val combos = (1..RADIUS).flatMap { r -> (1..PASSES).map { p -> r to p } }

    fun params(strength: Float): Params {
        val s = strength.coerceIn(0f, 1f)
        if (isSharp(s)) return Params(MAX_SIZE, 0, 0)
        val target = MIN_SIGMA * (MAX_SIGMA / MIN_SIGMA).pow(s)
        val size = (sigma(RADIUS, PASSES) / target).roundToInt()
        if (size <= MAX_SIZE) return Params(max(SIZE, size), RADIUS, PASSES)
        val (r, p) = combos.minBy { (r, p) -> abs(ln(sigma(r, p) / (target * MAX_SIZE))) }
        return Params(MAX_SIZE, r, p)
    }

    /** Длинная сторона копии для силы [strength]. */
    fun size(strength: Float): Int = params(strength).size

    /** Размер уменьшенной копии для изображения w×h при силе [strength]. */
    fun smallSize(w: Int, h: Int, strength: Float = 1f): Pair<Int, Int> {
        val k = size(strength).toFloat() / max(w, h)
        return max(1, (w * k).roundToInt()) to max(1, (h * k).roundToInt())
    }

    /** Усреднение ARGB по площади: каждый пиксель результата — среднее всех попавших в него пикселей источника. */
    fun downsample(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int): IntArray {
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val y0 = y * sh / dh
            val y1 = max(y0 + 1, (y + 1) * sh / dh)
            for (x in 0 until dw) {
                val x0 = x * sw / dw
                val x1 = max(x0 + 1, (x + 1) * sw / dw)
                var a = 0L; var r = 0L; var g = 0L; var b = 0L
                for (yy in y0 until y1) {
                    val row = yy * sw
                    for (xx in x0 until x1) {
                        val c = src[row + xx]
                        a += c ushr 24; r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
                    }
                }
                val n = ((x1 - x0) * (y1 - y0)).toLong()
                out[y * dw + x] = ((a / n).toInt() shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return out
    }

    /** Размытие на месте: [passes] раз по горизонтали и вертикали, края — повтор крайнего пикселя. */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int = RADIUS, passes: Int = PASSES) {
        val tmp = IntArray(px.size)
        repeat(passes) {
            pass(px, tmp, w, h, radius, horizontal = true)
            pass(tmp, px, w, h, radius, horizontal = false)
        }
        // Фон всегда непрозрачен: без «дыр» в кадре.
        for (i in px.indices) px[i] = px[i] or (0xFF shl 24)
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val n = 2 * r + 1
        for (line in 0 until lines) {
            fun at(i: Int): Int {
                val c = i.coerceIn(0, len - 1)
                return if (horizontal) src[line * w + c] else src[c * w + line]
            }
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val c = at(i)
                a += c ushr 24; rr += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
            }
            for (i in 0 until len) {
                val value = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
                if (horizontal) dst[line * w + i] = value else dst[i * w + line] = value
                val out = at(i - r)
                val inn = at(i + r + 1)
                a += (inn ushr 24) - (out ushr 24)
                rr += ((inn shr 16) and 255) - ((out shr 16) and 255)
                g += ((inn shr 8) and 255) - ((out shr 8) and 255)
                b += (inn and 255) - (out and 255)
            }
        }
    }
}
