package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Коррекция всего фото. Все значения −1..1 (резкость 0..1), 0 — без изменений. Работает мягко: крайние значения
 * дают заметный, но естественный результат (экспозиция ±1,5 ступени, без пересветов «в пластик»).
 */
data class Adjustments(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val saturation: Float = 0f,
    val temperature: Float = 0f,
    val sharpness: Float = 0f,
) {
    val isIdentity: Boolean get() = exposure == 0f && contrast == 0f && highlights == 0f && shadows == 0f &&
        saturation == 0f && temperature == 0f && sharpness == 0f
}

object AdjustMath {
    private val toLinear = FloatArray(256) { v -> val c = v / 255f; if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f) }

    private fun toGamma(l: Float): Float {
        val c = l.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1 / 2.4f) - 0.055f
    }

    /** Тоновая кривая по светлоте (гамма 0..1): контраст, света, тени. Возвращает таблицу на 1024 значения. */
    fun toneCurve(a: Adjustments): FloatArray = FloatArray(1024) { k ->
        val y = k / 1023f
        var v = y
        // Тени: подъём/провал нижней части, плавно гаснет к средним тонам.
        val sh = exp(-(v / 0.28f).pow(2))
        v += a.shadows * 0.28f * sh * (1 - v)
        // Света: восстановление/усиление верхней части.
        val hi = exp(-((1 - v) / 0.3f).pow(2))
        v += a.highlights * 0.25f * hi * (if (a.highlights < 0) v else (1 - v))
        // Контраст: S-кривая вокруг середины, мягкая у краёв.
        val c = a.contrast * 0.55f
        val s = v - 0.5f
        v = 0.5f + s * (1 + c) - c * 4 * s * s * s * (if (c > 0) 1f else 0.6f)
        v.coerceIn(0f, 1f)
    }

    /**
     * Применяет [a] к ARGB [pixels]. Экспозиция и температура — в линейном свете; тон — по светлоте с сохранением
     * оттенка; насыщенность — мягко (сильнее у ненасыщенных цветов, кожа не «горит»). Резкость — отдельно ([sharpen]).
     */
    fun apply(pixels: IntArray, a: Adjustments, curve: FloatArray = toneCurve(a)) {
        if (a.isIdentity) return
        val gain = 2f.pow(a.exposure * 1.5f)
        val rGain = gain * (1 + 0.10f * a.temperature)
        val bGain = gain * (1 - 0.10f * a.temperature)
        val gGain = gain * (1 + 0.015f * a.temperature)
        val sat = a.saturation
        // Экспозиция и температура по каналу зависят только от его 8-битного значения: таблицы на 256 значений.
        // Мягкое плечо: пересвет после усиления экспозиции сворачивается, а не обрезается.
        fun table(k: Float) = FloatArray(256) { v -> val l = toLinear[v] * k; toGamma(if (gain > 1f) shoulder(l) else l) }
        val rt = table(rGain)
        val gt = table(gGain)
        val bt = table(bGain)
        for (i in pixels.indices) {
            val p = pixels[i]
            var gr = rt[(p shr 16) and 255]
            var gg = gt[(p shr 8) and 255]
            var gb = bt[p and 255]
            val y = 0.2126f * gr + 0.7152f * gg + 0.0722f * gb
            val ty = curve[(y * 1023).roundToInt().coerceIn(0, 1023)]
            if (y > 1e-4f) {
                // Светлота — по кривой; отличие канала от светлоты (цвет) растёт не больше чем в 1,25 раза.
                // При пропорциональном умножении подъём почти чёрного (k ≈ 20–30) превращал шум JPEG в чёрной
                // одежде в красные и фиолетовые пятна. При затемнении (k ≤ 1) — ровно пропорционально, как раньше.
                val k = ty / y
                val c = if (k <= 1f) k else min(k, 1.25f)
                gr = ty + (gr - y) * c; gg = ty + (gg - y) * c; gb = ty + (gb - y) * c
            } else { gr = ty; gg = ty; gb = ty }
            if (sat != 0f) {
                val m = 0.2126f * gr + 0.7152f * gg + 0.0722f * gb
                val chroma = max(gr, max(gg, gb)) - min(gr, min(gg, gb))
                // Насыщенные цвета усиливаются меньше (как «вибрация»): без кислотных оттенков. В глубоких тенях
                // усиление гаснет — там «цвет» обычно шум.
                val dark = ((m - 0.04f) / 0.12f).coerceIn(0f, 1f)
                val f = if (sat > 0) 1 + sat * 0.75f * (1 - chroma.coerceIn(0f, 1f)) * dark else 1 + sat
                gr = m + (gr - m) * f; gg = m + (gg - m) * f; gb = m + (gb - m) * f
            }
            pixels[i] = (p and -0x1000000) or (q(gr) shl 16) or (q(gg) shl 8) or q(gb)
        }
    }

    private fun shoulder(x: Float): Float = if (x <= 0.8f) x else 0.8f + 0.2f * (1 - exp(-(x - 0.8f) / 0.2f))

    private fun q(v: Float) = (v * 255f).roundToInt().coerceIn(0, 255)

    /**
     * Нерезкое маскирование по яркости: [pixels] [w]×[h], радиус 1 (3×3), сила [amount] 0..1; без ореолов на ровном.
     * Одна и та же добавка ко всем каналам — цветовой шум (JPEG в тенях) не усиливается.
     */
    fun sharpen(pixels: IntArray, w: Int, h: Int, amount: Float) {
        if (amount <= 0f || w < 3 || h < 3) return
        val luma = IntArray(w * h) { i -> val p = pixels[i]; (((p shr 16) and 255) * 54 + ((p shr 8) and 255) * 183 + (p and 255) * 19) shr 8 }
        val k = amount * 1.2f
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            var s = 0
            for (dy in -1..1) for (dx in -1..1) s += luma[i + dy * w + dx]
            val detail = luma[i] - s / 9f
            // Порог шума: мелкие колебания (зерно, JPEG) не усиливаются.
            if (abs(detail) < 2f) continue
            val add = k * detail
            val p = pixels[i]
            fun ch(shift: Int) = ((((p shr shift) and 255) + add).roundToInt().coerceIn(0, 255)) shl shift
            pixels[i] = (p and -0x1000000) or ch(16) or ch(8) or ch(0)
        }
    }

    /**
     * «Авто»: исправляет только то, что на снимке не так, по гистограмме светлоты и средним каналам превью.
     * Тёмный снимок — светлее и с поднятыми тенями; пересвеченный — восстановление светов; блёклый (узкий диапазон) —
     * растяжка; явный оттенок — к нейтральному. Чёрная одежда и ночь на нормальном снимке остаются чёрными. Всегда —
     * лёгкие контраст, насыщенность и резкость, чтобы хорошее фото стало чуть ярче, а не другим.
     */
    fun auto(pixels: IntArray): Adjustments {
        if (pixels.isEmpty()) return Adjustments()
        val hist = IntArray(256)
        var sr = 0.0
        var sb = 0.0
        var sg = 0.0
        for (p in pixels) {
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            hist[(r * 54 + g * 183 + b * 19) shr 8]++
            sr += toLinear[r]; sg += toLinear[g]; sb += toLinear[b]
        }
        fun pct(q: Double): Int { var acc = 0; val target = q * pixels.size; for (v in 0..255) { acc += hist[v]; if (acc >= target) return v }; return 255 }
        val lo = pct(0.01)
        val mid = pct(0.5)
        val hiP = pct(0.99)
        val clippedHigh = hist.sliceArray(250..255).sum().toDouble() / pixels.size
        // Экспозиция: только если середина тонов вне 105..145 (из 255), 70 % пути к ближайшей границе.
        val exposure = when {
            mid < 105 -> (ln2(105.0 / max(mid, 8)) / 1.5 * 0.7).toFloat().coerceAtMost(0.5f)
            mid > 145 -> (ln2(145.0 / mid) / 1.5 * 0.7).toFloat().coerceAtLeast(-0.4f)
            else -> 0f
        }
        // Контраст: блёклому снимку — растяжка, остальным — чуть-чуть «объёма».
        val range = (hiP - lo).coerceAtLeast(1)
        val contrast = (0.15f + if (range < 200) (200 - range) / 200f * 0.6f else 0f).coerceIn(0f, 0.45f)
        val highlights = if (clippedHigh > 0.01) (-min(0.6, 0.15 + clippedHigh * 6)).toFloat() else 0f
        // Тени поднимаются только у тёмного снимка: чёрное на нормальном фото должно оставаться чёрным.
        val shadows = if (mid < 80) ((80 - mid) / 80f * 0.4f).coerceIn(0.1f, 0.35f) else 0f
        // Баланс белого — только явный оттенок; закат и тёплый свет остаются тёплыми.
        val warm = (sr - sb) / max(1e-6, (sr + sb) / 2)
        val temperature = if (abs(warm) < 0.25) 0f else (-(warm - 0.25 * kotlin.math.sign(warm)) * 0.3).toFloat().coerceIn(-0.1f, 0.1f)
        return Adjustments(exposure = exposure, contrast = contrast, highlights = highlights, shadows = shadows,
            saturation = 0.2f, temperature = temperature, sharpness = 0.2f)
    }

    private fun ln2(x: Double) = kotlin.math.ln(x) / kotlin.math.ln(2.0)
}

/**
 * Замена цвета области по маске в OKLab: светлота сохраняется (тени, складки, блики, фактура), оттенок — целевой,
 * насыщенность — относительная (ярче там, где исходник был ярче). Средние значения области [meanL]/[meanC]
 * считаются один раз при создании, чтобы превью и копия совпадали.
 */
object Recolor {
    fun toOklab(p: Int): FloatArray {
        val r = lin((p shr 16) and 255); val g = lin((p shr 8) and 255); val b = lin(p and 255)
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        return floatArrayOf(
            0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s,
            1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s,
            0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s,
        )
    }

    fun fromOklab(lab: FloatArray, alpha: Int = 255): Int {
        val l = lab[0] + 0.3963377774f * lab[1] + 0.2158037573f * lab[2]
        val m = lab[0] - 0.1055613458f * lab[1] - 0.0638541728f * lab[2]
        val s = lab[0] - 0.0894841775f * lab[1] - 1.2914855480f * lab[2]
        val l3 = l * l * l; val m3 = m * m * m; val s3 = s * s * s
        val r = 4.0767416621f * l3 - 3.3077115913f * m3 + 0.2309699292f * s3
        val g = -1.2684380046f * l3 + 2.6097574011f * m3 - 0.3413193965f * s3
        val b = -0.0041960863f * l3 - 0.7034186147f * m3 + 1.7076147010f * s3
        return (alpha shl 24) or (gam(r) shl 16) or (gam(g) shl 8) or gam(b)
    }

    private fun lin(v: Int): Float { val c = v / 255f; return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f) }
    private fun gam(x: Float): Int {
        val c = x.coerceIn(0f, 1f)
        val v = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1 / 2.4f) - 0.055f
        return (v * 255).roundToInt().coerceIn(0, 255)
    }

    /** Средние светлота и насыщенность (хрома) пикселей [inside]. */
    fun stats(pixels: IntArray, inside: (Int) -> Boolean): Pair<Float, Float> {
        var sl = 0.0; var sc = 0.0; var n = 0
        for (i in pixels.indices) if (inside(i)) {
            val lab = toOklab(pixels[i]); sl += lab[0]; sc += sqrt(lab[1] * lab[1] + lab[2] * lab[2]); n++
        }
        return if (n == 0) 0.5f to 0f else (sl / n).toFloat() to (sc / n).toFloat()
    }

    /**
     * Новый цвет пикселя [p] при целевом цвете [target] и средних области [meanL]/[meanC]; [weight] 0..1 — доля
     * (мягкий край маски).
     */
    fun pixel(p: Int, target: FloatArray, meanL: Float, meanC: Float, weight: Float): Int {
        if (weight <= 0f) return p
        val lab = toOklab(p)
        val tc = sqrt(target[1] * target[1] + target[2] * target[2])
        val hue = atan2(target[2], target[1])
        val c = sqrt(lab[1] * lab[1] + lab[2] * lab[2])
        val rel = if (meanC < 0.02f) 1f else (c / meanC).coerceIn(0f, 2f)
        val nc = tc * (0.35f + 0.65f * rel)
        // Светлота сдвигается к цели, сохраняя перепады (тени и блики остаются на месте).
        val nl = (lab[0] + (target[0] - meanL) * 0.8f).coerceIn(0f, 1f)
        val out = floatArrayOf(nl, nc * cos(hue), nc * sin(hue))
        val recolored = fromOklab(out, (p ushr 24) and 255)
        if (weight >= 1f) return recolored
        fun mix(shift: Int) = ((((p shr shift) and 255) * (1 - weight)) + (((recolored shr shift) and 255) * weight)).roundToInt()
        return (p and -0x1000000) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
