package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MosaicTrackingTest {
    private fun box(cx: Float, cy: Float, w: Float, h: Float) = NRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)

    @Test
    fun regionFollowsBoxKeepingOffsetAndUserChosenSize() {
        // Область чуть правее рамки трекера; объект уходит вправо и растёт вдвое по высоте.
        val pose = MosaicKey(1000, 0.32f, 0.5f, 1f)
        val samples = listOf(
            MosaicTracking.Sample(1000, box(0.3f, 0.5f, 0.1f, 0.1f)),
            MosaicTracking.Sample(1040, box(0.4f, 0.5f, 0.1f, 0.1f)),
            MosaicTracking.Sample(1080, box(0.5f, 0.5f, 0.12f, 0.2f)),
        )
        val keys = MosaicTracking.follow(pose, samples)
        assertEquals(3, keys.size)
        assertEquals(0.32f, keys[0].cx, 1e-5f)
        assertEquals(1f, keys[0].scale, 1e-5f)
        assertEquals(0.42f, keys[1].cx, 1e-5f)
        assertEquals(1f, keys[2].scale, 1e-4f)
        assertEquals(0.52f, keys[2].cx, 1e-4f)
    }

    @Test
    fun mosaicHidesWhileObjectIsGoneAndReturnsWithIt() {
        val pose = MosaicKey(0, 0.5f, 0.5f)
        val samples = listOf(
            MosaicTracking.Sample(0, box(0.5f, 0.5f, 0.1f, 0.1f)),
            MosaicTracking.Sample(100, box(0.6f, 0.5f, 0.1f, 0.1f)),
            MosaicTracking.Sample(200, null),
            MosaicTracking.Sample(300, null),
            MosaicTracking.Sample(400, null),
            MosaicTracking.Sample(500, null),
            MosaicTracking.Sample(600, box(0.2f, 0.3f, 0.1f, 0.1f)),
            MosaicTracking.Sample(700, box(0.25f, 0.3f, 0.1f, 0.1f)),
        )
        val keys = MosaicTracking.follow(pose, samples)
        assertEquals(listOf(true, true, false, false, false, false, true, true), keys.map { it.visible })
        val region = MosaicRegion(1, MosaicShape.RECT, 0.1f, 0.1f, keys = MosaicTracking.simplify(keys), startMs = 0, endMs = 800)
        // Объект ушёл — мозаики нет; вернулся в другом месте — мозаика там, без «перелёта» через кадр.
        assertTrue(MosaicMath.pose(region, 150) != null)
        for (t in listOf(200L, 350L, 599L)) assertEquals(null, MosaicMath.pose(region, t))
        assertEquals(0.2f, MosaicMath.pose(region, 600)!!.cx, 1e-4f)
        assertEquals(1f, keys[6].scale, 1e-4f)
        assertEquals(listOf(200L..500L), MosaicTracking.lostRanges(samples))
        assertTrue(MosaicTracking.lostRanges(samples, minMs = 400).isEmpty())
    }

    @Test
    fun hiddenKeyBeforeFirstVisibleHidesFromStart() {
        val keys = listOf(MosaicKey(0, 0.5f, 0.5f, visible = false), MosaicKey(1000, 0.4f, 0.4f))
        val region = MosaicRegion(1, MosaicShape.RECT, 0.1f, 0.1f, keys = keys, startMs = 0, endMs = 2000)
        assertEquals(null, MosaicMath.pose(region, 500))
        assertEquals(0.4f, MosaicMath.pose(region, 1500)!!.cx, 1e-5f)
    }

    @Test
    fun backwardTrackingDoesNotMergeNeighbourBoxesOrIncreaseSize() {
        val pose = MosaicKey(500, 0.5f, 0.5f)
        // Слежение назад по времени: моменты по убыванию.
        val samples = (0..5).map { i -> MosaicTracking.Sample(500L - i * 100, box(0.5f - i * 0.05f, 0.5f, 0.1f, 0.1f)) }
        val keys = MosaicTracking.follow(pose, samples)
        assertEquals(1f, keys[2].scale, 1e-4f)
        assertEquals(0.4f, keys[2].cx, 1e-4f)
    }

    @Test
    fun driftingTrackerCannotExpandSmallMosaicToFillFrame() {
        val pose = MosaicKey(0, .3f, .5f, 1.25f)
        val samples = listOf(MosaicTracking.Sample(0, box(.3f, .5f, .05f, .08f)),
            MosaicTracking.Sample(2000, box(.3f, .5f, .8f, .9f)),
            MosaicTracking.Sample(4000, null), MosaicTracking.Sample(6000, box(.7f, .2f, .5f, .8f)))
        val region = MosaicRegion(1, MosaicShape.RECT, .05f, .08f,
            keys = MosaicTracking.follow(pose, samples), startMs = 0, endMs = 7000)
        for (time in 0L..6999L step 17) {
            val p = MosaicMath.pose(region, time) ?: continue
            assertEquals(pose.scale, p.scale, 0f)
            val b = MosaicMath.bounds(region, p, 360f, 640f)
            assertEquals(.05f * pose.scale, b.width, 1e-6f)
            assertEquals(.08f * pose.scale, b.height, 1e-6f)
        }
    }

    @Test
    fun simplifyDropsPointsOnStraightMotionButKeepsTurns() {
        val straight = (0..10).map { MosaicKey(it * 100L, 0.1f + it * 0.05f, 0.5f) }
        assertEquals(2, MosaicTracking.simplify(straight).size)
        val turn = (0..10).map { MosaicKey(it * 100L, 0.1f + it * 0.05f, if (it <= 5) 0.5f else 0.5f + (it - 5) * 0.05f) }
        val s = MosaicTracking.simplify(turn)
        assertEquals(3, s.size)
        assertEquals(500L, s[1].timeMs)
        // Упрощённые точки дают то же движение с точностью допуска.
        for (k in turn) {
            val p = MosaicMath.interpolate(s, k.timeMs)
            assertTrue(kotlin.math.abs(p.cx - k.cx) <= 0.002f && kotlin.math.abs(p.cy - k.cy) <= 0.002f)
        }
    }

    @Test
    fun applyReplacesOnlyTrackedSpan() {
        val r = MosaicRegion(1, MosaicShape.RECT, 0.1f, 0.1f, keys = listOf(MosaicKey(0, 0.1f, 0.1f), MosaicKey(5000, 0.9f, 0.9f)),
            startMs = 0, endMs = 6000)
        val tracked = listOf(MosaicKey(1000, 0.2f, 0.2f), MosaicKey(2000, 0.3f, 0.3f))
        val out = MosaicTracking.apply(r, tracked, 1000, 2000)
        assertEquals(listOf(0L, 1000L, 2000L, 5000L), out.keys.map { it.timeMs })
    }
}
