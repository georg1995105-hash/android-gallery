package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorMathTest {
    @Test
    fun textFillCyclesExactlyThreeStates() {
        assertEquals(TextFill.BLACK, TextFill.NONE.next())
        assertEquals(TextFill.WHITE, TextFill.BLACK.next())
        assertEquals(TextFill.NONE, TextFill.WHITE.next())
        assertEquals(TextFill.NONE, TextItem("a").fill)
    }

    @Test
    fun textGestureMovesScalesRotatesAndSnaps() {
        val t = TextItem("a", x = 0.3f, y = 0.4f, size = 0.05f, rotationDeg = 170f)
        val moved = TextMath.transform(t, 0.1f, -0.1f, 2f, 20f)
        assertEquals(0.4f, moved.x, 1e-6f)
        assertEquals(0.3f, moved.y, 1e-6f)
        assertEquals(0.1f, moved.size, 1e-6f)
        assertEquals(-170f, moved.rotationDeg, 1e-4f)
        // Размер ограничен.
        assertEquals(TextItem.MAX_SIZE, TextMath.transform(t, 0f, 0f, 1000f, 0f).size, 0f)
        val near = TextMath.snapCenter(t.copy(x = 0.505f, y = 0.47f), 0.01f, 0.01f)
        assertTrue(near.centerX)
        assertFalse(near.centerY)
        assertEquals(0.5f, near.item.x, 0f)
        assertEquals(0.47f, near.item.y, 0f)
        assertEquals(90f, TextMath.snapRotation(87f), 0f)
        assertEquals(0f, TextMath.snapRotation(-3.5f), 0f)
        assertEquals(180f, TextMath.snapRotation(-178f), 0f)
        assertEquals(33.3f, TextMath.snapRotation(33.3f), 1e-4f)
    }

    @Test
    fun canvasFrameKeepsResolutionAndFitsImage() {
        assertEquals(4000 to 3000, CanvasMath.frameSize(4000, 3000, CanvasAspect.ORIGINAL))
        assertEquals(4000 to 4000, CanvasMath.frameSize(4000, 3000, CanvasAspect.SQUARE))
        // 9:16 для горизонтального 4K: длинная сторона кадра не больше длинной стороны видео, размеры чётные.
        val (w, h) = CanvasMath.frameSize(3840, 2160, CanvasAspect.R9_16, even = true)
        assertEquals(2160, w)
        assertEquals(3840, h)
        val p = CanvasMath.placement(3840f, 2160f, 2160f, 3840f, CanvasState(CanvasAspect.R9_16))
        assertEquals(0f, p.left, 0.01f)
        assertEquals(2160f, p.width, 0.01f)
        assertEquals((3840f - 1215f) / 2, p.top, 0.01f)
        assertFalse(p.covers(2160f, 3840f))
        val cover = CanvasMath.coverScale(3840f, 2160f, 2160f, 3840f)
        assertTrue(CanvasMath.placement(3840f, 2160f, 2160f, 3840f, CanvasState(CanvasAspect.R9_16, cover)).covers(2160f, 3840f))
    }

    @Test
    fun canvasPinchKeepsPointUnderFingersAndSnaps() {
        val s0 = CanvasState(CanvasAspect.SQUARE)
        val s1 = CanvasMath.gesture(s0, 400f, 300f, 400f, 400f, 0.75f, 0.5f, 0f, 0f, 2f)
        // Точка изображения под пальцами (0.75 кадра) осталась там же.
        val p0 = CanvasMath.placement(400f, 300f, 400f, 400f, s0)
        val p1 = CanvasMath.placement(400f, 300f, 400f, 400f, s1)
        val u0 = (300f - p0.left) / p0.width
        val u1 = (300f - p1.left) / p1.width
        assertEquals(u0, u1, 1e-4f)
        val (snapped, engaged) = CanvasMath.snap(s0.copy(scale = 1.01f, offsetX = 0.004f), 400f, 300f, 400f, 400f, 0.01f)
        assertTrue(engaged)
        assertEquals(1f, snapped.scale, 0f)
        assertEquals(0f, snapped.offsetX, 0f)
        // Изображение не уходит из кадра целиком.
        val far = CanvasMath.clamp(s0.copy(offsetX = 5f), 400f, 300f, 400f, 400f)
        assertTrue(far.offsetX < 1f)
    }

    @Test
    fun mosaicInterpolatesBetweenKeysAndHoldsOutside() {
        val r = MosaicRegion(1, MosaicShape.RECT, 0.2f, 0.1f,
            keys = listOf(MosaicKey(1000, 0.2f, 0.5f), MosaicKey(3000, 0.6f, 0.5f, 2f)), startMs = 500, endMs = 4000)
        assertNull(MosaicMath.pose(r, 400))
        assertNull(MosaicMath.pose(r, 4000))
        assertEquals(0.2f, MosaicMath.pose(r, 700)!!.cx, 1e-6f)
        val mid = MosaicMath.pose(r, 2000)!!
        assertEquals(0.4f, mid.cx, 1e-6f)
        assertEquals(1.5f, mid.scale, 1e-6f)
        assertEquals(0.6f, MosaicMath.pose(r, 3500)!!.cx, 1e-6f)
        val replaced = MosaicMath.withKey(r, MosaicKey(1010, 0.3f, 0.5f))
        assertEquals(2, replaced.keys.size)
        assertEquals(0.3f, replaced.keys.first().cx, 0f)
        val added = MosaicMath.withKey(r, MosaicKey(2000, 0.9f, 0.1f))
        assertEquals(listOf(1000L, 2000L, 3000L), added.keys.map { it.timeMs })
        assertEquals(1, MosaicMath.withoutKey(MosaicMath.withoutKey(r, 1000), 3000).keys.size)
        val b = MosaicMath.bounds(r, mid, 1920f, 1080f)
        assertEquals(0.4f - 0.15f, b.left, 1e-6f)
    }

    @Test
    fun placingStaticRegionMovesItWholeAndMovingOneAddsKey() {
        val r = MosaicRegion(1, MosaicShape.RECT, 0.2f, 0.1f, keys = listOf(MosaicKey(1000, 0.2f, 0.5f)), startMs = 0, endMs = 5000)
        val moved = MosaicMath.place(r, MosaicKey(3000, 0.4f, 0.4f))
        assertEquals(listOf(MosaicKey(1000, 0.4f, 0.4f)), moved.keys)
        val two = MosaicMath.withKey(r, MosaicKey(3000, 0.6f, 0.5f))
        val three = MosaicMath.place(two, MosaicKey(2000, 0.5f, 0.2f))
        assertEquals(listOf(1000L, 2000L, 3000L), three.keys.map { it.timeMs })
        val edited = MosaicMath.place(two, MosaicKey(3005, 0.7f, 0.5f))
        assertEquals(0.7f, edited.keys.last().cx, 0f)
        val brush = MosaicMath.brushRegion(2, listOf(MaskStroke(listOf(NPoint(0.5f, 0.5f)), 0.02f, false)), 0, 0, 1000, 0.03f)!!
        val more = MosaicMath.appendStrokes(brush, listOf(MaskStroke(listOf(NPoint(0.6f, 0.5f)), 0.04f, false)), MosaicKey(0, 0.5f, 0.5f, 2f))
        assertEquals(0.05f, more.strokes.last().points.single().x, 1e-6f)
        assertEquals(0.02f, more.strokes.last().width, 1e-6f)
    }

    @Test
    fun brushMosaicStoresStrokesRelativeToCenter() {
        val stroke = MaskStroke(listOf(NPoint(0.2f, 0.2f), NPoint(0.4f, 0.3f)), 0.02f, false)
        val r = MosaicMath.brushRegion(7, listOf(stroke), 1000, 0, 5000, 0.03f)!!
        assertEquals(0.3f, r.keys.single().cx, 1e-6f)
        assertEquals(0.25f, r.keys.single().cy, 1e-6f)
        assertEquals(-0.1f, r.strokes.single().points.first().x, 1e-6f)
        val (hx, hy) = MosaicMath.brushExtent(r, 1000f, 1000f)
        assertEquals(0.11f, hx, 1e-5f)
        assertEquals(0.06f, hy, 1e-5f)
        assertNull(MosaicMath.rectRegion(1, NPoint(0.1f, 0.1f), NPoint(0.105f, 0.3f), 0, 0, 1, 0.03f))
    }

    @Test
    fun frameStepUsesRealTimestamps() {
        // Переменная частота кадров: шаги неравные.
        val frames = longArrayOf(0, 33_366, 66_733, 83_400, 116_766)
        assertEquals(33_366L, TimelineMath.nextFrameUs(frames, 0))
        assertEquals(83_400L, TimelineMath.nextFrameUs(frames, 70_000))
        assertNull(TimelineMath.nextFrameUs(frames, 116_766))
        assertEquals(66_733L, TimelineMath.previousFrameUs(frames, 90_000))
        assertNull(TimelineMath.previousFrameUs(frames, 10_000))
        assertEquals(83_400L, TimelineMath.currentFrameUs(frames, 100_000))
        assertEquals(83L, TimelineMath.seekMsForFrame(83_400))
    }

    @Test
    fun timelineMappingAndRanges() {
        val x = TimelineMath.timeToX(1500, 1000, 0.2f, 400f)
        assertEquals(300f, x, 0f)
        assertEquals(1500L, TimelineMath.xToTime(300f, 1000, 0.2f, 400f, 10_000))
        assertEquals(0L to 100L, TimelineMath.clampRange(-50, 20, 10_000))
        assertEquals(9_000L to 10_000L, TimelineMath.moveRange(8_000, 9_000, 5_000, 10_000))
        assertEquals(400f / 10_000, TimelineMath.clampZoom(0f, 400f, 10_000, 24f), 0f)
    }

    @Test
    fun boxBlurIsSmoothOpaqueAndKeepsFlatColour() {
        val w = 16
        val h = 8
        val flat = IntArray(w * h) { 0xFF336699.toInt() }
        BoxBlur.blur(flat, w, h)
        assertTrue(flat.all { it == 0xFF336699.toInt() })
        val edge = IntArray(w * h) { i -> if (i % w < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        BoxBlur.blur(edge, w, h)
        val row = (0 until w).map { edge[4 * w + it] and 255 }
        assertTrue(row.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(row[w / 2 - 1] in 60..200)
        val small = BoxBlur.downsample(IntArray(4 * 4) { if (it % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, 4, 4, 2, 2)
        assertTrue(small.all { (it and 255) in 126..128 })
        assertEquals(64 to 36, BoxBlur.smallSize(3840, 2160))
        assertEquals(480 to 270, BoxBlur.smallSize(3840, 2160, 0f))
        assertEquals(CanvasState.DEFAULT_BLUR, CanvasState().blur, 0f)
    }

    @Test
    fun blurStrengthGoesFromSharpToStrongSmoothly() {
        // Сила 0 — без размытия; сила 1 — прежний фон (64 px, радиус 3, три прохода).
        assertTrue(BoxBlur.isSharp(0f))
        assertEquals(0, BoxBlur.params(0f).passes)
        assertEquals(BoxBlur.Params(BoxBlur.SIZE, BoxBlur.RADIUS, BoxBlur.PASSES), BoxBlur.params(1f))
        assertEquals(BoxBlur.params(1f), BoxBlur.params(5f))
        // Радиус размытия в долях кадра растёт с силой без провалов и без скачков больше ~1.5 раза на 5 % хода.
        val steps = (1..100).map { it / 100f }
        val sigma = steps.map { s -> BoxBlur.params(s).let { BoxBlur.sigma(it.radius, it.passes) / it.size } }
        assertTrue(sigma.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(sigma.windowed(6).all { it.last() / it.first() < 1.6f })
        assertEquals(BoxBlur.MIN_SIGMA, sigma.first(), BoxBlur.MIN_SIGMA * 0.5f)
        assertEquals(BoxBlur.MAX_SIGMA, sigma.last(), 1e-4f)
        // Полосы: при слабой силе остаются, при сильной — исчезают.
        fun contrastAfter(strength: Float): Int {
            val w = 480
            val h = 8
            val px = IntArray(w * h) { i -> if (i % w / 10 % 2 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
            val p = BoxBlur.params(strength)
            BoxBlur.blur(px, w, h, p.radius, p.passes)
            val row = (0 until w).map { px[4 * w + it] and 255 }
            return row.max() - row.min()
        }
        assertEquals(255, contrastAfter(0f))
        assertTrue(contrastAfter(0.05f) > 200)
    }
}
