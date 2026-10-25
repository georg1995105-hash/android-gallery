package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test

class PhotoViewportTest {
    @Test
    fun pinchKeepsPointUnderFingersAndPanFollowsFingers() {
        val center = NPoint(210f, 190f)
        val viewport = PhotoViewport().transform(center, NPoint(0f, 0f), 2f, 400f, 400f, 400f, 400f)
        assertEquals(center.x, viewport.toView(center, 400f, 400f).x, .001f)
        assertEquals(center.y, viewport.toView(center, 400f, 400f).y, .001f)
        val moved = viewport.transform(center, NPoint(30f, -15f), 1f, 400f, 400f, 400f, 400f)
        assertEquals(center.x + 30, moved.toView(center, 400f, 400f).x, .001f)
        assertEquals(center.y - 15, moved.toView(center, 400f, 400f).y, .001f)
    }

    @Test
    fun normalizedBrushCoordinatesRoundTripWithCropRotationZoomAndPan() {
        val g = EditGeometry.of(4000, 3000, CropState(NRect(.1f, .2f, .9f, .8f), 1, -5f))
        val viewport = PhotoViewport(3.5f, 40f, -35f)
        val n = NPoint(.35f, .45f)
        val frame = g.transform.map(n.x * 4000, n.y * 3000)
        val base = NPoint(20 + frame.first * .1f, 30 + frame.second * .1f)
        val screen = viewport.toView(base, 450f, 600f)
        val restored = viewport.toBase(screen, 450f, 600f)
        val source = g.transform.inverse().map((restored.x - 20) / .1f, (restored.y - 30) / .1f)
        assertEquals(n.x, source.first / 4000, .00001f)
        assertEquals(n.y, source.second / 3000, .00001f)
    }

    @Test
    fun zoomAndPanStayWithinImageAndReturnToFit() {
        val large = PhotoViewport().transform(NPoint(200f, 300f), NPoint(10000f, -10000f), 100f,
            400f, 600f, 400f, 200f)
        assertEquals(8f, large.zoom, 0f)
        assertEquals(1400f, large.panX, 0f)
        assertEquals(-500f, large.panY, 0f)
        val fit = large.transform(NPoint(200f, 300f), NPoint(0f, 0f), .001f, 400f, 600f, 400f, 200f)
        assertEquals(PhotoViewport(), fit)
    }
}
