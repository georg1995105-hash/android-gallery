package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test

class MosaicRotationTest {
    private fun region() = MosaicRegion(3, MosaicShape.RECT, .2f, .4f,
        keys = listOf(MosaicKey(0, .25f, .65f), MosaicKey(1000, .7f, .3f, 1.2f, visible = false)),
        startMs = 0, endMs = 2000)

    @Test fun rectangleAndAllMotionKeysFollowClockwiseRotation() {
        val r = region()
        val rotated = MosaicMath.rotated(r, 1)
        assertEquals(r.height, rotated.width)
        assertEquals(r.width, rotated.height)
        assertEquals(.35f, rotated.keys[0].cx, 1e-6f)
        assertEquals(.25f, rotated.keys[0].cy, 1e-6f)
        assertEquals(.7f, rotated.keys[1].cx, 1e-6f)
        assertEquals(.7f, rotated.keys[1].cy, 1e-6f)
        assertFalse(rotated.keys[1].visible)
        assertEquals(r.keys[1].scale, rotated.keys[1].scale)
        assertEquals(r.endMs, rotated.endMs)
    }

    @Test fun brushBoundsRotateCorrectlyOnANonSquareFrame() {
        val r = MosaicMath.brushRegion(1, listOf(MaskStroke(listOf(NPoint(.2f, .3f), NPoint(.4f, .6f)), .08f, false)),
            0, 0, 2000, .03f)!!
        val b = MosaicMath.bounds(r, r.keys.single(), 640f, 360f)
        val rotated = MosaicMath.rotated(r, 1)
        val rb = MosaicMath.bounds(rotated, rotated.keys.single(), 360f, 640f)
        assertEquals(1f - b.bottom, rb.left, 1e-6f)
        assertEquals(b.left, rb.top, 1e-6f)
        assertEquals(1f - b.top, rb.right, 1e-6f)
        assertEquals(b.right, rb.bottom, 1e-6f)
    }

    @Test fun inverseAndFourTurnsPreserveTheRegion() {
        val r = region()
        assertSame(r, MosaicMath.rotated(r, 4))
        for (turns in 1..3) {
            val restored = MosaicMath.rotated(MosaicMath.rotated(r, turns), -turns)
            assertEquals(r.width, restored.width)
            assertEquals(r.height, restored.height)
            r.keys.zip(restored.keys).forEach { (a, b) ->
                assertEquals(a.cx, b.cx, 1e-6f)
                assertEquals(a.cy, b.cy, 1e-6f)
                assertEquals(a.visible, b.visible)
            }
        }
    }
}
