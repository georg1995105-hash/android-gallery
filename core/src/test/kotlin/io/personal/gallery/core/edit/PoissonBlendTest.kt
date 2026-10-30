package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class PoissonBlendTest {
    private fun gray(v: Int) = (0xFF shl 24) or (v.coerceIn(0, 255) shl 16) or (v.coerceIn(0, 255) shl 8) or v.coerceIn(0, 255)
    private fun g(p: Int) = (p shr 8) and 255

    @Test
    fun removesToneDriftAndKeepsTexture() {
        val w = 300
        val h = 200
        val random = Random(3)
        val original = IntArray(w * h) { gray(200 + random.nextInt(-6, 7)) }
        val hole = BooleanArray(w * h) { val x = it % w; val y = it / w; x in 60 until 240 && y in 50 until 150 }
        // The model fill: own fine texture plus a drift that grows towards the centre (as LaMa on large holes).
        val texture = IntArray(w * h) { random.nextInt(-4, 5) }
        val patch = IntArray(w * h) { i ->
            if (!hole[i]) original[i] else {
                val x = i % w; val y = i / w
                val centre = 1 - maxOf(abs(x - 150) / 90.0, abs(y - 100) / 50.0)
                gray((200 + 14 * centre + texture[i]).toInt())
            }
        }
        assertTrue(PoissonBlend.correct(original, patch, w, h, hole))
        var sum = 0.0
        var n = 0
        var residual = 0.0
        for (i in hole.indices) if (hole[i]) {
            sum += g(patch[i]) - 200; n++
            residual += (g(patch[i]) - 200 - texture[i]).let { it * it }.toDouble()
        }
        assertEquals("Mean tone after correction", 0.0, sum / n, 2.5)
        // Fine texture survives: what remains after removing it is small.
        assertTrue("texture changed: ${sqrt(residual / n)}", sqrt(residual / n) < 5)
        for (i in hole.indices) if (!hole[i]) assertEquals(original[i], patch[i])
    }

    @Test
    fun matchesAGradientAcrossTheHole() {
        val w = 200
        val h = 120
        val original = IntArray(w * h) { gray(100 + (it % w) / 2) }
        val hole = BooleanArray(w * h) { val x = it % w; val y = it / w; x in 40 until 160 && y in 30 until 90 }
        val patch = IntArray(w * h) { if (hole[it]) gray(150) else original[it] }
        assertTrue(PoissonBlend.correct(original, patch, w, h, hole))
        for (y in 35 until 85 step 10) for (x in 45 until 155 step 10) {
            val i = y * w + x
            assertEquals("at $x,$y", g(original[i]).toDouble(), g(patch[i]).toDouble(), 3.0)
        }
    }

    @Test
    fun noSurroundingsNoChange() {
        val hole = BooleanArray(16) { true }
        val patch = IntArray(16) { gray(10) }
        assertFalse(PoissonBlend.correct(IntArray(16) { gray(200) }, patch, 4, 4, hole))
        assertTrue(patch.all { it == gray(10) })
    }
}
