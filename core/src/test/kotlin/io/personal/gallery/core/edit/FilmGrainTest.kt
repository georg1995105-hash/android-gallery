package io.personal.gallery.core.edit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class FilmGrainTest {
    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun stats(px: IntArray, base: Int): Pair<Double, Double> {
        val d = px.map { ((it shr 8) and 255) - base }
        val mean = d.average()
        return mean to sqrt(d.sumOf { (it - mean) * (it - mean) } / d.size)
    }

    @Test
    fun visibleUnbiasedGrainAtFullResolution() {
        val w = 600
        val px = IntArray(w * 600) { gray(128) }
        FilmGrain.apply(px, w, 0f, 0f, 1f, 1f, 1500, 1000)
        val (mean, sd) = stats(px, 128)
        assertTrue("mean $mean", abs(mean) < 0.3)
        assertTrue("sd $sd", sd > 10 && sd < 20)
    }

    @Test
    fun zeroAmountAndAlphaAreUntouched() {
        val px = IntArray(100) { (0x80 shl 24) or 0x404040 }
        val copy = px.copyOf()
        FilmGrain.apply(px, 10, 0f, 0f, 1f, 0f, 100, 100)
        assertArrayEquals(copy, px)
        FilmGrain.apply(px, 10, 0f, 0f, 1f, 1f, 100, 100)
        assertTrue(px.all { (it ushr 24) == 0x80 })
    }

    @Test
    fun previewMatchesSourcePatternAndWeakensWithDownscale() {
        // Одинаковая точка исходника даёт одинаковый шум в превью и в копии (рисунок привязан к исходнику).
        assertEquals(FilmGrain.noise(10.25f, 3.5f), FilmGrain.noise(10.25f, 3.5f), 0f)
        val full = IntArray(400 * 400) { gray(128) }
        FilmGrain.apply(full, 400, 0f, 0f, 1f, 1f, 6000, 4000)
        val small = IntArray(400 * 400) { gray(128) }
        FilmGrain.apply(small, 400, 0f, 0f, 0.1f, 1f, 6000, 4000)
        assertTrue(stats(small, 128).second < stats(full, 128).second)
    }

    @Test
    fun highlightsGetLessGrainThanMidtones() {
        val mid = IntArray(200 * 200) { gray(128) }
        val bright = IntArray(200 * 200) { gray(235) }
        FilmGrain.apply(mid, 200, 0f, 0f, 1f, 1f, 1500, 1500)
        FilmGrain.apply(bright, 200, 0f, 0f, 1f, 1f, 1500, 1500)
        assertTrue(stats(bright, 235).second < stats(mid, 128).second)
    }
}
