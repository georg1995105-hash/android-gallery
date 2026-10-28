package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

class InpaintGrainTest {
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test
    fun levelMeasuresPhotoGrainAndIgnoresSmoothGradient() {
        val w = 120
        val h = 80
        val random = Random(1)
        val noisy = IntArray(w * h) { gray((128 + random.nextGaussian(6.0)).toInt().coerceIn(0, 255)) }
        val level = InpaintGrain.level(noisy, w, h)
        assertTrue("Зерно σ=6 оценено как ${level.toList()}", level.all { it in 4.5f..7.5f })
        val gradient = IntArray(w * h) { gray(40 + 160 * (it % w) / w) }
        assertTrue(InpaintGrain.level(gradient, w, h).all { it < 0.5f })
    }

    @Test
    fun noiseIsDeterministicUnitAndOnlyInsideHole() {
        var sum = 0.0
        var sq = 0.0
        val n = 20000
        for (i in 0 until n) {
            val v = InpaintGrain.noise(i % 200, i / 200, 7).toDouble()
            sum += v
            sq += v * v
        }
        val mean = sum / n
        val sd = sqrt(sq / n - mean * mean)
        assertTrue("Среднее $mean", kotlin.math.abs(mean) < 0.05)
        assertTrue("СКО $sd", sd in 0.9..1.1)
        assertEquals(InpaintGrain.noise(13, 21, 5), InpaintGrain.noise(13, 21, 5))

        val w = 40
        val px = IntArray(w * w) { gray(128) }
        InpaintGrain.apply(px, w, { (it % w) in 10..29 }, floatArrayOf(5f, 5f, 5f), 100, 200, 3)
        assertTrue("Изменено вне дыры", px.indices.all { (it % w) in 10..29 || px[it] == gray(128) })
        assertTrue("Зерно не добавлено", px.indices.count { (it % w) in 10..29 && px[it] != gray(128) } > 500)
        // Текстура вместо зерна (σ = 40) — не больше предела: заливка не покрывается крапом.
        val strong = IntArray(w * w) { gray(128) }
        InpaintGrain.apply(strong, w, { true }, floatArrayOf(40f, 40f, 40f), 0, 0, 3)
        val worst = strong.maxOf { kotlin.math.abs(((it shr 16) and 255) - 128) }
        assertTrue("Зерно сильнее предела: $worst", worst <= (InpaintGrain.MAX_SIGMA * InpaintGrain.SHARE * 3.5f).toInt() + 1)
        val again = IntArray(w * w) { gray(128) }
        InpaintGrain.apply(again, w, { (it % w) in 10..29 }, floatArrayOf(5f, 5f, 5f), 100, 200, 3)
        assertEquals(px.toList(), again.toList())
    }

    private fun Random.nextGaussian(sd: Double): Double {
        val u = nextDouble().coerceAtLeast(1e-12)
        val v = nextDouble()
        return sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v) * sd
    }
}
