package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test

class FlatSurfaceInpaintTest {
    private val n = 160
    private fun rgb(v: Int) = 0xff000000.toInt() or (v shl 16) or (v shl 8) or v
    private fun mask() = BooleanArray(n * n) { i -> i % n in 20..139 && i / n in 65..84 }

    @Test fun removesSelectedBarAndLettersOnFlatCardAndPreservesEverythingElse() {
        val source = IntArray(n * n) { rgb(32) }
        val hole = mask()
        for (i in source.indices) if (hole[i]) source[i] = if (i % 7 < 3) rgb(240) else 0xffee2233.toInt()
        // Nearby letters are sparse outliers; they must not be painted into the hole or removed.
        for (x in 25..130 step 20) for (y in 50..57) source[y * n + x] = rgb(220)
        val output = source.copyOf()
        assertEquals(hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in source.indices) assertEquals("pixel $i", if (hole[i]) rgb(32) else source[i], output[i])
    }

    @Test fun fitsSlowGradientRatherThanLeavingConstantColourPatch() {
        val clean = IntArray(n * n) { rgb(50 + it % n / 10 + it / n / 20) }
        val hole = mask()
        val source = IntArray(clean.size) { if (hole[it]) rgb(230) else clean[it] }
        val output = source.copyOf()
        assertEquals(hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in output.indices) if (hole[i]) assertEquals((clean[i] and 255).toFloat(), (output[i] and 255).toFloat(), 1f)
    }

    @Test fun texturedOrTwoSurfaceBoundaryKeepsNeuralResult() {
        for (texture in listOf(true, false)) {
            val hole = mask()
            val source = IntArray(n * n) { i -> rgb(if (texture) 20 + (i * 31 + i / n * 47) % 40 else if (i % n < 80) 32 else 64) }
            val output = IntArray(source.size) { rgb(77) }
            assertEquals(0, FlatSurfaceInpaint.restore(source, hole, n, output))
            assertTrue(output.all { it == rgb(77) })
        }
    }

    @Test fun jpegNoiseOnFlatCardDoesNotPreventRestoration() {
        val hole = mask()
        val source = IntArray(n * n) { i -> rgb(if (hole[i]) 220 else 32 + (i * 17 + i / n * 13) % 7 - 3) }
        val output = source.copyOf()
        assertEquals(hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in output.indices) if (hole[i]) assertEquals(32f,(output[i] and 255).toFloat(),1f)
    }

    @Test fun erasedSelectionAndMultipleDifferentCardsStayIndependent() {
        val hole = BooleanArray(n * n) { i -> i % n in 30..120 && (i / n in 25..40 || i / n in 110..130) }
        for (y in 28..36) for (x in 70..78) hole[y * n + x] = false
        val source = IntArray(n * n) { i -> if (hole[i]) rgb(220) else rgb(if (i / n < 80) 32 else 190) }
        val output = source.copyOf()
        assertEquals(hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in source.indices) assertEquals(if (hole[i]) rgb(if (i / n < 80) 32 else 190) else source[i], output[i])
    }
}
