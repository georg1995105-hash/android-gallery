package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PointFlowTest {
    private val w = 240
    private val h = 180
    private val start = VitTracker.Box(60, 70, 64, 48)
    private fun frame(dx: Float, dy: Float, visible: Boolean = true): IntArray = IntArray(w * h) { i ->
        val x = i % w - start.x - dx
        val y = i / w - start.y - dy
        val v = if (visible && x >= 0 && y >= 0 && x < start.w && y < start.h)
            (125 + 55 * sin(x * .43) * sin(y * .39) + 30 * cos(x * .21 + y * .24)).roundToInt() else 38
        0xff000000.toInt() or (v shl 16) or (v shl 8) or v
    }

    @Test fun followsSubpixelMotionWithoutAccumulatingRoundingError() {
        val f = PointFlow()
        f.init(frame(0f, 0f), w, h, start)
        for (i in 1..45) {
            val pixels = frame(i * 1.3f, i * -.6f)
            val b = f.next(pixels, w, h)
            assertNotNull("motion lost at $i, support ${f.support}", b)
            assertEquals(start.x + i * 1.3f, b!!.x.toFloat(), 1.5f)
            assertEquals(start.y + i * -.6f, b.y.toFloat(), 1.5f)
            assertEquals(start.w, b.w)
            assertEquals(start.h, b.h)
            f.anchor(pixels, w, h, b)
        }
    }

    @Test fun disappearanceCannotTrackFlatBackground() {
        val f = PointFlow()
        f.init(frame(0f, 0f), w, h, start)
        assertNull(f.next(frame(0f, 0f, false), w, h))
        assertEquals(0, f.support)
    }

    @Test fun localMotionRejectsConfidentNeuralExpansionIntoBackground() {
        val tracker = VitTracker { _, _ ->
            val confidence = FloatArray(256); confidence[8 * 16 + 8] = .95f
            VitTracker.Output(confidence, FloatArray(512) { .95f }, FloatArray(512) { .5f })
        }
        val follow = ObjectFollow(tracker)
        follow.init(ObjectFollow.Frame(0,frame(0f,0f),w,h),start)
        for (i in 1..30) {
            val b = follow.next(ObjectFollow.Frame(i*33L,frame(i*1.3f,i*-.6f),w,h)).box!!
            assertEquals((start.x+i*1.3f),b.x.toFloat(),1.5f)
            assertEquals(start.w,b.w)
            assertEquals(start.h,b.h)
        }
    }

    @Test fun canReseedAfterCutAndFollowBackwards() {
        val f = PointFlow()
        f.init(frame(30f, 0f), w, h, start.copy(x = 90))
        for (i in 1..10) {
            val b = f.next(frame(30f - i * 2f, i.toFloat()), w, h)!!
            assertEquals((90 - i * 2).toFloat(), b.x.toFloat(), 1f)
            assertEquals((70 + i).toFloat(), b.y.toFloat(), 1f)
        }
        val pixels = frame(0f, 20f)
        f.anchor(pixels, w, h, start.copy(y = 90))
        assertEquals(64f, f.next(frame(4f, 20f), w, h)!!.x.toFloat(), 1f)
    }

    @Test fun shortOcclusionContinuesMotionInsteadOfFreezingOldMask() {
        val tracker = VitTracker { _, _ -> VitTracker.Output(FloatArray(256),FloatArray(512),FloatArray(512)) }
        val follow = ObjectFollow(tracker)
        follow.init(ObjectFollow.Frame(0,frame(0f,0f),w,h),start)
        for (i in 1..8) follow.next(ObjectFollow.Frame(i*33L,frame(i*3f,0f),w,h))
        for (i in 9..11) {
            val b = follow.next(ObjectFollow.Frame(i*33L,frame(i*3f,0f,false),w,h)).box!!
            assertEquals(start.x+i*3f,b.x.toFloat(),2f)
        }
    }
}
