package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VitTrackerTest {
    @Test
    fun cropAndClipMatchOpenCv() {
        // crop_image: сторона ceil(sqrt(40·10)·4) = 80, угол — целочисленно к центру рамки.
        assertEquals(VitTracker.Crop(-10, -30, 80), VitTracker.crop(VitTracker.Box(10, 5, 40, 10), 4))
        assertEquals(VitTracker.Crop(-11, -11, 41), VitTracker.crop(VitTracker.Box(-1, -1, 21, 20), 2))
        // clipRect: внутрь кадра, не меньше 10 px.
        assertEquals(VitTracker.Box(90, 0, 10, 15), VitTracker.clip(VitTracker.Box(95, -5, 3, 20), 100, 50, 10))
    }

    @Test
    fun hannIsSymmetricAndPeaksInCentre() {
        val h = VitTracker.HANN
        assertEquals(h[0], h[255], 1e-7f)
        assertEquals(h[5 * 16 + 3], h[3 * 16 + 5], 1e-7f)
        assertEquals(h.max(), h[7 * 16 + 7], 1e-6f)
    }

    @Test
    fun blobIsBgrNormalisedWithBlackOutsideFrame() {
        val w = 8
        val h = 8
        val px = IntArray(w * h) { 0xFF0A141E.toInt() } // R=10, G=20, B=30
        val b = VitTracker.blob(px, w, h, VitTracker.Crop(-8, 0, 16), 16)
        val plane = 256
        // Внутри кадра: канал 0 — синий.
        assertEquals((30 - 0.485f * 255) / (0.229f * 255), b[0 * plane + 4 * 16 + 12], 1e-4f)
        assertEquals((10 - 0.406f * 255) / (0.225f * 255), b[2 * plane + 4 * 16 + 12], 1e-4f)
        // Левее кадра — чёрный.
        assertEquals((0 - 0.485f * 255) / (0.229f * 255), b[4 * 16 + 2], 1e-4f)
    }

    @Test
    fun updateDecodesPeakIntoFrameBoxAndRejectsLowScore() {
        var conf = 0.9f
        val tracker = VitTracker { _, _ ->
            val c = FloatArray(256)
            c[8 * 16 + 8] = conf / VitTracker.HANN[8 * 16 + 8]
            val size = FloatArray(512).also { it[8 * 16 + 8] = 0.25f; it[256 + 8 * 16 + 8] = 0.25f }
            val off = FloatArray(512).also { it[8 * 16 + 8] = 0.25f }
            VitTracker.Output(c, size, off)
        }
        val w = 400
        val h = 400
        val px = IntArray(w * h)
        tracker.init(px, w, h, VitTracker.Box(100, 100, 50, 50))
        // Область поиска 200 px с углом (25, 25); пик в (8/16, 8/16) со смещением (0,25; 0) клетки,
        // размер 0,25 → 50 px с центром (125 + 200·0,25/16, 125).
        assertEquals(VitTracker.Box(103, 100, 50, 50), tracker.update(px, w, h))
        conf = 0.1f
        assertNull(tracker.update(px, w, h))
        assertEquals(VitTracker.Box(103, 100, 50, 50), tracker.rect)
    }
}
