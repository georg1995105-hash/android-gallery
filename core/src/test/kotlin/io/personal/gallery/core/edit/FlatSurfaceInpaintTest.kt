package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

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

    @Test fun narrowColouredCapsulesUseTheirOwnSurfaceRatherThanTheSurroundingCard() {
        for (colour in listOf(intArrayOf(47,57,69), intArrayOf(30,80,55), intArrayOf(224,216,205))) {
            fun colourAt(i: Int): Int {
                val x = i % n; val y = i / n
                val nearestX = x.coerceIn(24, 135)
                val capsule = (x - nearestX) * (x - nearestX) + (y - 80) * (y - 80) <= 23 * 23
                val shade = if (capsule) 0 else -22
                val noise = (x * 17 + y * 13) % 3 - 1
                return 0xff000000.toInt() or ((colour[0]+shade+noise) shl 16) or
                    ((colour[1]+shade+noise) shl 8) or (colour[2]+shade+noise)
            }
            val clean = IntArray(n*n, ::colourAt)
            val hole = BooleanArray(n*n) { i -> i % n in 24..135 && i / n in 65..95 }
            val source = IntArray(clean.size) { i -> if (hole[i]) rgb(if (i % 7 < 3) 235 else 70) else clean[i] }
            val output = IntArray(clean.size) { rgb(8) } // stand-in for a dark, hallucinated neural patch
            assertEquals("capsule ${colour.toList()}", hole.count { it }, FlatSurfaceInpaint.restore(source,hole,n,output))
            for (i in output.indices) {
                if (!hole[i]) assertEquals("outside selection $i", rgb(8), output[i])
                else for (shift in listOf(0,8,16)) assertTrue("capsule colour at $i",
                    abs(((output[i] ushr shift) and 255) - ((clean[i] ushr shift) and 255)) <= 2)
            }
        }
    }

    @Test fun selectionCrossingCapsuleBorderKeepsNeuralGeometry() {
        val hole = BooleanArray(n*n) { i -> i % n in 24..135 && i / n in 49..76 }
        val source = IntArray(n*n) { i ->
            val x = i % n; val y = i / n
            val nearestX = x.coerceIn(24,135)
            rgb(if ((x-nearestX)*(x-nearestX)+(y-80)*(y-80) <= 23*23) 64 else 30)
        }
        val output = IntArray(source.size) { rgb(77) }
        assertEquals(0, FlatSurfaceInpaint.restore(source,hole,n,output))
        assertTrue(output.all { it == rgb(77) })
    }

    @Test fun denseTextListAroundTheHoleStillRestoresThePlainCard() {
        // A list on a cream card: rows of letters right above and below the selected row (owner's screenshot).
        val card = 236
        val source = IntArray(n * n) { rgb(card) }
        val hole = mask()
        for (i in source.indices) if (hole[i]) source[i] = if (i % 5 < 2) rgb(30) else rgb(card)
        for (row in listOf(52..60, 89..97)) for (x in 18..142) for (y in row) {
            // Letters: 3 px strokes with 2 px gaps — many small separate pieces.
            if (x % 5 < 3 && (y + x / 5) % 3 != 0) source[y * n + x] = rgb(25)
        }
        val output = source.copyOf()
        assertEquals(hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in source.indices) assertEquals("pixel $i", if (hole[i]) rgb(card) else source[i], output[i])
    }

    @Test fun lettersJoinedByHalosAndALeaderLineStillRestoreTheCard() {
        // JPEG halos join the letters of the rows above and below into long pieces; a hairline leader continues
        // the selected row to the right. All are thin strokes on the card, not a second surface.
        val card = 236
        val source = IntArray(n * n) { rgb(card) }
        val hole = mask()
        for (i in source.indices) if (hole[i]) source[i] = if (i % 5 < 2) rgb(30) else rgb(card)
        for (row in listOf(52..60, 89..97)) for (x in 18..142) for (y in row) {
            if (x % 5 < 3 && (y + x / 5) % 3 != 0) source[y * n + x] = rgb(25)
            if (y == row.last) source[y * n + x] = rgb(200) // halo joining the letters
        }
        for (x in 141..159) source[75 * n + x] = rgb(40)
        val output = source.copyOf()
        assertEquals(FlatSurfaceInpaint.lastReject ?: "", hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in source.indices) assertEquals("pixel $i", if (hole[i]) rgb(card) else source[i], output[i])
    }

    @Test fun solidBandNextToTheHoleIsASecondSurface() {
        // A dark bar along the selection (another card or a toolbar) must keep the neural result.
        val source = IntArray(n * n) { i -> rgb(if (i / n in 55..64 && i % n in 10..150) 40 else 236) }
        val hole = mask()
        for (i in source.indices) if (hole[i]) source[i] = rgb(30)
        val output = IntArray(source.size) { rgb(77) }
        assertEquals(0, FlatSurfaceInpaint.restore(source, hole, n, output))
    }

    @Test fun rowCrossingTheWholeWindowFillsFromAboveAndBelow() {
        // A high-resolution window in the middle of a long list row: the hole touches the left and right borders.
        val card = 236
        val hole = BooleanArray(n * n) { i -> i / n in 70..84 }
        val source = IntArray(n * n) { i -> if (hole[i]) (if (i % 6 < 3) rgb(30) else rgb(card)) else rgb(card) }
        for (row in listOf(50..60, 94..104)) for (x in 0 until n) for (y in row) if (x % 5 < 3 && (y + x / 5) % 3 != 0) source[y * n + x] = rgb(25)
        val output = source.copyOf()
        assertEquals(FlatSurfaceInpaint.lastReject ?: "", hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        // A two-tone boundary along the row (dark above, light below) is not a flat card.
        val split = IntArray(n * n) { i -> rgb(if (i / n < 77) 40 else 236) }
        assertEquals(0, FlatSurfaceInpaint.restore(split, hole, n, split.copyOf()))
    }

    @Test fun jpegHaloAroundALeaderLineDoesNotRejectTheCard() {
        // A leader line continues the erased row; JPEG leaves a faint halo (7-11 levels) two pixels around it.
        val card = 236
        val hole = mask()
        val source = IntArray(n * n) { i -> if (hole[i]) rgb(30) else rgb(card) }
        for (x in 140..159) for (dy in -3..3) {
            val y = 75 + dy
            source[y * n + x] = rgb(when (abs(dy)) { 0 -> 40; 1 -> 225; 2 -> 227; else -> 229 })
        }
        val output = source.copyOf()
        assertEquals(FlatSurfaceInpaint.lastReject ?: "", hole.count { it }, FlatSurfaceInpaint.restore(source, hole, n, output))
        for (i in source.indices) if (hole[i]) assertEquals(rgb(card), output[i])
    }
}
