package io.personal.gallery.core.cleanup

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Отпечаток кадра для поиска похожих: dHash 64 бита (9×8 градаций серого) и серая копия 16×16 для проверки
 * (dHash ровных кадров — документ, скриншот, небо — совпадает и у разных снимков; корреляция 16×16 — нет).
 */
class Fingerprint(val dHash: Long, val gray16: ByteArray) {
    init { require(gray16.size == 256) }
}

object Similarity {
    /** dHash по серой картинке [gray] (значения 0..255) размера [w]×[h]: усреднение в 9×8, сравнение соседей. */
    fun dHash(gray: IntArray, w: Int, h: Int): Long {
        val small = resample(gray, w, h, 9, 8)
        var bits = 0L
        var k = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (small[y * 9 + x] > small[y * 9 + x + 1]) bits = bits or (1L shl k)
            k++
        }
        return bits
    }

    fun gray16(gray: IntArray, w: Int, h: Int): ByteArray {
        val small = resample(gray, w, h, 16, 16)
        return ByteArray(256) { small[it].toInt().coerceIn(0, 255).toByte() }
    }

    fun fingerprint(gray: IntArray, w: Int, h: Int) = Fingerprint(dHash(gray, w, h), gray16(gray, w, h))

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Корреляция (нормированная) серых копий 16×16: 1 — одинаковые с точностью до яркости и контраста. */
    fun correlation(a: ByteArray, b: ByteArray): Double {
        var ma = 0.0
        var mb = 0.0
        for (i in 0 until 256) { ma += a[i].toInt() and 255; mb += b[i].toInt() and 255 }
        ma /= 256; mb /= 256
        var sab = 0.0
        var saa = 0.0
        var sbb = 0.0
        for (i in 0 until 256) {
            val x = (a[i].toInt() and 255) - ma
            val y = (b[i].toInt() and 255) - mb
            sab += x * y; saa += x * x; sbb += y * y
        }
        // Оба кадра почти ровные (лист бумаги, небо): сравниваются средние яркости.
        if (saa < 256 * 4.0 && sbb < 256 * 4.0) return if (abs(ma - mb) < 6) 0.95 else 0.0
        if (saa < 1e-9 || sbb < 1e-9) return 0.0
        return sab / sqrt(saa * sbb)
    }

    /** Похожие кадры: один сюжет (сдвиг, другая экспозиция, пережатие), не просто «тоже белый лист». */
    fun similar(a: Fingerprint, b: Fingerprint, maxHamming: Int = SIMILAR_HAMMING, minCorrelation: Double = SIMILAR_CORRELATION): Boolean =
        hamming(a.dHash, b.dHash) <= maxHamming && correlation(a.gray16, b.gray16) >= minCorrelation

    const val SIMILAR_HAMMING = 10
    const val SIMILAR_CORRELATION = 0.93
    /** Серия: соседние по времени кадры; сюжет может немного меняться (движение, поворот головы). */
    const val SERIES_HAMMING = 18
    const val SERIES_CORRELATION = 0.85

    private fun resample(gray: IntArray, w: Int, h: Int, tw: Int, th: Int): DoubleArray {
        val out = DoubleArray(tw * th)
        for (ty in 0 until th) {
            val y0 = ty * h / th
            val y1 = max(y0 + 1, (ty + 1) * h / th)
            for (tx in 0 until tw) {
                val x0 = tx * w / tw
                val x1 = max(x0 + 1, (tx + 1) * w / tw)
                var s = 0L
                for (y in y0 until y1) for (x in x0 until x1) s += gray[y * w + x]
                out[ty * tw + tx] = s.toDouble() / ((y1 - y0) * (x1 - x0))
            }
        }
        return out
    }
}

/** Оценка кадра для выбора лучшего в группе похожих. */
data class ShotQuality(
    /** Дисперсия лапласиана серой копии ~512 px: больше — резче (меньше смаза и расфокуса). */
    val sharpness: Double,
    /** Средняя яркость 0..1. */
    val meanLuma: Double,
    /** Доля почти чёрных и почти белых пикселей. */
    val clipped: Double,
    /** Найдено лиц и их суммарная уверенность (0, если лиц нет). */
    val faces: Int = 0,
    val faceConfidence: Double = 0.0,
    /** Резкость в области лиц (0, если лиц нет). */
    val faceSharpness: Double = 0.0,
)

object ShotScore {
    /** Лапласиан 4-соседей; дисперсия по [gray] [w]×[h]. */
    fun sharpness(gray: IntArray, w: Int, h: Int, x0: Int = 0, y0: Int = 0, x1: Int = w, y1: Int = h): Double {
        var s = 0.0
        var s2 = 0.0
        var n = 0
        for (y in maxOf(1, y0) until minOf(h - 1, y1)) for (x in maxOf(1, x0) until minOf(w - 1, x1)) {
            val i = y * w + x
            val l = 4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
            s += l; s2 += l.toDouble() * l; n++
        }
        if (n == 0) return 0.0
        val m = s / n
        return s2 / n - m * m
    }

    fun exposure(gray: IntArray): Pair<Double, Double> {
        var sum = 0L
        var clip = 0
        for (v in gray) { sum += v; if (v <= 4 || v >= 251) clip++ }
        return sum / (255.0 * gray.size) to clip.toDouble() / gray.size
    }

    /**
     * Баллы кадров группы (одинаковой длины с [shots]): резкость (логарифм, относительно лучшей в группе),
     * лица (есть ли, уверенность и их резкость), экспозиция (провал в тени/пересвет и далёкость от середины).
     */
    fun scores(shots: List<ShotQuality>): DoubleArray {
        val maxSharp = shots.maxOf { it.sharpness }.coerceAtLeast(1.0)
        val anyFaces = shots.any { it.faces > 0 }
        val maxFaceSharp = shots.maxOf { it.faceSharpness }.coerceAtLeast(1.0)
        return DoubleArray(shots.size) { k ->
            val s = shots[k]
            var score = 3.0 * (ln(s.sharpness.coerceAtLeast(1.0)) - ln(maxSharp))
            score -= 6.0 * max(0.0, s.clipped - 0.02)
            score -= 2.5 * max(0.0, abs(s.meanLuma - 0.46) - 0.18)
            if (anyFaces) {
                score += if (s.faces > 0) 1.0 + 0.5 * s.faceConfidence.coerceAtMost(2.0) else -1.5
                if (s.faces > 0) score += 2.0 * (ln(s.faceSharpness.coerceAtLeast(1.0)) - ln(maxFaceSharp))
            }
            score
        }
    }

    /** Почему кадр лучший — для подписи. */
    fun reasons(best: ShotQuality, others: List<ShotQuality>): List<String> = buildList {
        if (others.isEmpty()) return@buildList
        if (best.sharpness >= others.maxOf { it.sharpness } * 1.15) add("резче")
        if (best.faces > 0 && others.any { it.faces == 0 || it.faceSharpness < best.faceSharpness * 0.85 }) add("лица чётче")
        if (best.clipped + 0.01 < others.minOf { it.clipped }) add("лучше экспозиция")
    }
}
