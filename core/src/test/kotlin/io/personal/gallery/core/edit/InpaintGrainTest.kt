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

    @Test
    fun amountDisablesGrainAndRaisesTextureWithoutDarkeningThePatch() {
        val w = 200
        val base = IntArray(w * 100) { gray(40) }
        val sigma = floatArrayOf(4f, 4f, 4f)
        fun render(amount: Float) = base.copyOf().also {
            InpaintGrain.apply(it, w, { index -> index % w in 20 until 180 }, sigma, 37, 91, 11, amount)
        }
        val off = render(0f)
        assertTrue("Ноль должен полностью выключать добавленное зерно", base.contentEquals(off))
        val automatic = render(1f)
        val strong = render(2f)
        fun energy(pixels: IntArray): Double = pixels.indices.filter { it % w in 20 until 180 }
            .map { ((pixels[it] shr 16) and 255) - 40.0 }.let { values ->
                assertTrue("Зерно затемняет однотонную заливку: ${values.average()}", kotlin.math.abs(values.average()) < .1)
                sqrt(values.sumOf { it * it } / values.size)
            }
        val automaticSd = energy(automatic)
        val strongSd = energy(strong)
        assertTrue("Автозерно не добавилось: $automaticSd", automaticSd > 2.5)
        assertTrue("Усиление не удваивает зерно: $automaticSd → $strongSd", strongSd / automaticSd in 1.9..2.1)
        for (pixels in listOf(automatic, strong)) {
            assertTrue("Ползунок изменил пиксели вне маски", pixels.indices.all { it % w in 20 until 180 || pixels[it] == base[it] })
        }
        assertTrue("Регулировка должна оставаться детерминированной", strong.contentEquals(render(2f)))

        // Export tiles must reproduce the same noise as one full render, including a nonzero origin.
        val tiled = base.copyOf()
        for (top in 0 until 100 step 20) {
            val tile = IntArray(w * 20) { gray(40) }
            InpaintGrain.apply(tile, w, { it % w in 20 until 180 }, sigma, 37, 91 + top, 11, 2f)
            tile.copyInto(tiled, top * w)
        }
        assertTrue("На границе плитки меняется зерно", strong.contentEquals(tiled))
    }

    private fun Random.nextGaussian(sd: Double): Double {
        val u = nextDouble().coerceAtLeast(1e-12)
        val v = nextDouble()
        return sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v) * sd
    }
}
