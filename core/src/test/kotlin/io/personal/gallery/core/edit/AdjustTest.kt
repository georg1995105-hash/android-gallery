package io.personal.gallery.core.edit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class AdjustTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun luma(p: Int) = ((p shr 16) and 255) * .2126 + ((p shr 8) and 255) * .7152 + (p and 255) * .0722
    private fun ramp() = IntArray(256) { rgb(it, it, it) }
    private fun photo() = IntArray(64 * 64) { i -> val x = i % 64; val y = i / 64; rgb((x * 4).coerceAtMost(255), (y * 3 + 20).coerceAtMost(255), ((x + y) * 2).coerceAtMost(255)) }

    @Test fun identityChangesNothing() {
        val p = photo(); val c = p.copyOf()
        AdjustMath.apply(p, Adjustments())
        assertArrayEquals(c, p)
    }

    @Test fun exposureBrightensWithoutHardClipping() {
        val p = ramp()
        AdjustMath.apply(p, Adjustments(exposure = 1f))
        assertTrue(luma(p[100]) > 140)
        // Shoulder: near-white tones stay distinct instead of all becoming 255.
        assertTrue(luma(p[200]) < luma(p[255]) || luma(p[200]) < 255)
        for (i in 1 until 256) assertTrue("monotonic at $i", luma(p[i]) >= luma(p[i - 1]) - 0.5)
    }

    @Test fun contrastHighlightsShadowsMoveTheRightTones() {
        val c = ramp(); AdjustMath.apply(c, Adjustments(contrast = 1f))
        assertTrue(luma(c[64]) < 64 && luma(c[192]) > 192)
        val h = ramp(); AdjustMath.apply(h, Adjustments(highlights = -1f))
        assertTrue(luma(h[240]) < 236); assertEquals(30.0, luma(h[30]), 2.0)
        val s = ramp(); AdjustMath.apply(s, Adjustments(shadows = 1f))
        assertTrue(luma(s[30]) > 45); assertEquals(230.0, luma(s[230]), 3.0)
    }

    @Test fun saturationAndTemperature() {
        val p = intArrayOf(rgb(180, 90, 60), rgb(120, 120, 120))
        val less = p.copyOf(); AdjustMath.apply(less, Adjustments(saturation = -1f))
        val r = (less[0] shr 16) and 255; val g = (less[0] shr 8) and 255
        assertTrue(abs(r - g) < 6)
        val warm = p.copyOf(); AdjustMath.apply(warm, Adjustments(temperature = 1f))
        assertTrue(((warm[1] shr 16) and 255) > (warm[1] and 255) + 5)
    }

    @Test fun sharpenRaisesEdgesNotFlatNoise() {
        val w = 32; val h = 32
        val px = IntArray(w * h) { i -> if (i % w < 16) rgb(80, 80, 80) else rgb(160, 160, 160) }
        px[5 * w + 5] = rgb(81, 81, 81)
        AdjustMath.sharpen(px, w, h, 1f)
        assertTrue(((px[10 * w + 15] shr 8) and 255) < 80)
        assertTrue(((px[10 * w + 16] shr 8) and 255) > 160)
        assertEquals(81, (px[5 * w + 5] shr 8) and 255)
    }

    @Test fun autoLiftsADarkPhotoAndNeutralisesACast() {
        val dark = IntArray(4096) { i -> val v = 10 + (i % 64); rgb(v + 20, v, v - 5) }
        val a = AdjustMath.auto(dark)
        assertTrue("exposure ${a.exposure}", a.exposure > 0.1f)
        assertTrue("shadows ${a.shadows}", a.shadows > 0f)
        assertTrue("temperature ${a.temperature}", a.temperature < 0f)
        val normal = IntArray(4096) { i -> val v = i % 256; rgb(v, v, v) }
        val n = AdjustMath.auto(normal)
        assertTrue(abs(n.exposure) < 0.15f && abs(n.temperature) < 0.05f)
    }

    private fun chroma(p: Int): Int {
        val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
        return maxOf(r, g, b) - minOf(r, g, b)
    }

    /** Black clothes with JPEG noise on a normal photo, and a whole dark photo: no coloured blotches in the blacks. */
    @Test fun autoNeverTurnsNoiseInBlacksIntoColour() {
        val rnd = java.util.Random(7)
        fun noisy(base: Int) = rgb((base + rnd.nextInt(7) - 3).coerceIn(0, 255), (base + rnd.nextInt(7) - 3).coerceIn(0, 255), (base + rnd.nextInt(7) - 3).coerceIn(0, 255))
        // Normal photo: half beige wall, a black jacket with noise.
        val normal = IntArray(100 * 100) { i -> if (i % 100 < 40) noisy(4) else rgb(205, 180, 150) }
        // Dark photo: everything dim, deep shadows with noise.
        val dark = IntArray(100 * 100) { i -> if (i % 100 < 40) noisy(3) else rgb(60, 50, 40) }
        for ((name, px) in listOf("normal" to normal, "dark" to dark)) {
            val a = AdjustMath.auto(px)
            val out = px.copyOf()
            AdjustMath.apply(out, a)
            AdjustMath.sharpen(out, 100, 100, a.sharpness)
            var worst = 0
            for (i in px.indices) if (i % 100 in 2 until 38 && i / 100 in 2 until 98) worst = maxOf(worst, chroma(out[i]) - chroma(px[i]))
            assertTrue("$name: $a made the blacks coloured: chroma +$worst", worst <= 8)
            if (name == "normal") assertTrue("$name: blacks lifted: $a", out.indices.filter { it % 100 in 2 until 38 }.maxOf { luma(out[it]) } < 20)
        }
    }

    @Test fun recolorKeepsShadingAndChangesHue() {
        // A red object with shading: dark fold, mid tone, highlight.
        val px = intArrayOf(rgb(90, 15, 15), rgb(180, 30, 30), rgb(240, 120, 120))
        val (meanL, meanC) = Recolor.stats(px) { true }
        val blue = Recolor.toOklab(rgb(30, 60, 200))
        val out = px.map { Recolor.pixel(it, blue, meanL, meanC, 1f) }
        // Order of lightness (shading) is preserved.
        assertTrue(luma(out[0]) < luma(out[1]) && luma(out[1]) < luma(out[2]))
        // Hue is now blue: blue channel dominates red.
        for (p in out) assertTrue("not blue: ${Integer.toHexString(p)}", (p and 255) > ((p shr 16) and 255))
        assertEquals(px[1], Recolor.pixel(px[1], blue, meanL, meanC, 0f))
        // OKLab round trip.
        val back = Recolor.fromOklab(Recolor.toOklab(rgb(12, 200, 99)))
        assertTrue(abs(((back shr 8) and 255) - 200) <= 1)
        val c = sqrt(blue[1] * blue[1] + blue[2] * blue[2]); assertTrue(c > 0.1f)
    }
}
