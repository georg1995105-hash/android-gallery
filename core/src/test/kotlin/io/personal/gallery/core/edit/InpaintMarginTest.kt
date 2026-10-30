package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

class InpaintMarginTest {
    private val size = 128

    private fun gray(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    /** Квадрат-объект 40×40 в центре (дыра), фон [bg] (i → цвет). */
    private fun scene(bg: (Int) -> Int): Pair<IntArray, BooleanArray> {
        val hole = BooleanArray(size * size) { val x = it % size; val y = it / size; x in 44 until 84 && y in 44 until 84 }
        val px = IntArray(size * size) { if (hole[it]) gray(220) else bg(it) }
        return px to hole
    }

    @Test
    fun distanceIsEuclidean() {
        val rnd = Random(3)
        val n = 24
        val hole = BooleanArray(n * n) { rnd.nextInt(40) == 0 }
        val d = InpaintMargin.distance(hole, n)
        for (i in hole.indices) {
            var best = Float.MAX_VALUE
            for (j in hole.indices) if (hole[j]) best = minOf(best, hypot((i % n - j % n).toFloat(), (i / n - j / n).toFloat()))
            assertEquals(best, d[i], 1e-3f)
        }
    }

    @Test
    fun flatSurfaceGetsWideMargin() {
        val rnd = Random(1)
        val (px, hole) = scene { gray(100 + rnd.nextInt(3)) }
        val out = InpaintMargin.grow(px, hole, size, halo = 0f)
        // Сторона 40 → до 5,6 px по ровному фону.
        assertTrue(out[64 * size + 44 - 5])
        assertTrue(out[64 * size + 83 + 5])
        assertFalse(out[64 * size + 44 - 8])
    }

    @Test
    fun textureKeepsNarrowMargin() {
        val rnd = Random(2)
        val (px, hole) = scene { gray(60 + rnd.nextInt(80)) }
        val out = InpaintMargin.grow(px, hole, size, halo = 0f)
        var added = 0
        for (i in out.indices) if (out[i] && !hole[i]) added++
        // Периметр 160 px: в среднем не больше 2 px вширь (полоса у края, заполненная фоном при оценке).
        assertTrue("на текстуре дыра выросла на $added px", added < 320)
    }

    @Test
    fun glowAroundObjectIsTaken() {
        // Светлая кайма 3 px вокруг объекта на ровном тёмном фоне; рост по ровному выключен.
        val (px, hole) = scene { i ->
            val x = i % size
            val y = i / size
            if (x in 41 until 87 && y in 41 until 87) gray(170) else gray(40)
        }
        val out = InpaintMargin.grow(px, hole, size, flatReach = 0f)
        assertTrue(out[64 * size + 42])
        assertTrue(out[42 * size + 64])
        assertFalse(out[64 * size + 38])
    }

    @Test
    fun captionLineDoesNotEatNeighbouringFlatFabric() {
        // Тонкая длинная дыра (строка надписи) над ровной тёмной тканью: запас — от толщины строки, не от длины.
        val n = 256
        val hole = BooleanArray(n * n) { val x = it % n; val y = it / n; x in 20..236 && y in 120..135 }
        val px = IntArray(n * n) { val y = it / n; if (y > 135) gray(40) else gray(170) }
        val out = InpaintMargin.grow(px, hole, n)
        var deepest = 0
        for (i in out.indices) if (out[i] && !hole[i]) deepest = maxOf(deepest, i / n - 135)
        assertTrue("Margin went $deepest rows into the fabric", deepest <= 8)
        assertEquals(32, InpaintMargin.extent(hole, n))
    }

    /** Белый значок на тёмной шерсти: мягкий светлый край (3 px) вокруг дыры, кольцо за краем — фон. */
    private fun edgeScene(edge: IntArray, seed: Int = 5): Pair<IntArray, BooleanArray> {
        val rnd = Random(seed)
        val (px, hole) = scene { gray(40 + rnd.nextInt(60)) }
        val d = InpaintMargin.distance(hole, size)
        for (i in px.indices) {
            val k = kotlin.math.ceil(d[i]).toInt()
            if (k in 1..edge.size) {
                val v = (((px[i] shr 8) and 255) + edge[k - 1]).coerceIn(0, 255)
                px[i] = gray(v)
            }
        }
        return px to hole
    }

    @Test
    fun softBrightEdgeOfWhiteIconIsTakenOnTexture() {
        val (px, hole) = edgeScene(intArrayOf(90, 55, 25))
        assertTrue(InpaintMargin.edgeWidth(px, hole, size) in 2..4)
        val out = InpaintMargin.grow(px, hole, size, halo = 0f, flatReach = 0f)
        // Край 3 px — по всему контуру, дальше (7 px) — фон.
        for (x in listOf(44 - 3, 83 + 3)) assertTrue("edge at x=$x not taken", out[64 * size + x])
        assertFalse(out[64 * size + 44 - 7])
        assertFalse(out[64 * size + 83 + 7])
    }

    @Test
    fun darkShadowPlainTextureAndWideBandDoNotGrow() {
        fun unchanged(pair: Pair<IntArray, BooleanArray>) =
            assertTrue(InpaintMargin.grow(pair.first, pair.second, size, halo = 0f, flatReach = 0f).contentEquals(pair.second))
        // Тень белого значка (темнее фона): заливка по тени ухудшала результат.
        unchanged(edgeScene(intArrayOf(-35, -25, -12)))
        // Без каймы.
        unchanged(edgeScene(IntArray(0)))
        // Светлая полоса шире 5 клеток (дыра внутри плашки другого цвета) — не кайма.
        unchanged(edgeScene(IntArray(9) { 60 }))
    }
}
