package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoEditTest {
    private fun assertPoint(expected: Pair<Float, Float>, actual: Pair<Float, Float>) {
        assertEquals(expected.first, actual.first, 0.01f)
        assertEquals(expected.second, actual.second, 0.01f)
    }

    @Test
    fun maskDraftIsUnsavedWorkButNotAnEdit() {
        val draft = PhotoEditState(maskStrokes = listOf(MaskStroke(listOf(NPoint(.5f, .5f)), .03f, erase = false)))
        assertTrue("Маска не попадает в копию", draft.isUnchanged)
        assertTrue("Выход с маской должен спрашивать", draft.hasUnsavedWork)
        assertFalse(PhotoEditState().hasUnsavedWork)
        assertTrue(PhotoEditState(outputScale = .5f).hasUnsavedWork)
    }

    @Test
    fun rotationSnapsToStraightAnglesAndWholeDegrees() {
        assertEquals(0f, RotationSnap.snap(3.6f), 0f)
        assertEquals(0f, RotationSnap.snap(-2.2f), 0f)
        assertEquals(90f, RotationSnap.snap(86.4f), 0f)
        assertEquals(-180f, RotationSnap.snap(-176.6f), 0f)
        assertEquals(15f, RotationSnap.snap(14.6f), 0f)
        assertEquals(-5f, RotationSnap.snap(-5.4f), 0f)
    }

    @Test
    fun identityGeometryKeepsSize() {
        val g = EditGeometry.of(4000, 3000, CropState())
        assertEquals(4000, g.outWidth)
        assertEquals(3000, g.outHeight)
        assertPoint(10f to 20f, g.transform.map(10f, 20f))
    }

    @Test
    fun quarterTurnsSwapSizeAndMapCorners() {
        val g1 = EditGeometry.of(400, 300, CropState(quarterTurns = 1))
        assertEquals(300, g1.outWidth)
        assertEquals(400, g1.outHeight)
        // По часовой: левый верхний угол уходит в правый верхний.
        assertPoint(300f to 0f, g1.transform.map(0f, 0f))
        val g2 = EditGeometry.of(400, 300, CropState(quarterTurns = 2))
        assertPoint(400f to 300f, g2.transform.map(0f, 0f))
        val g3 = EditGeometry.of(400, 300, CropState(quarterTurns = 3))
        assertPoint(0f to 400f, g3.transform.map(0f, 0f))
    }

    @Test
    fun cropTranslatesAndSizes() {
        val g = EditGeometry.of(1000, 500, CropState(crop = NRect(0.5f, 0f, 1f, 1f)))
        assertEquals(500, g.outWidth)
        assertEquals(500, g.outHeight)
        assertPoint(0f to 0f, g.transform.map(500f, 0f))
    }

    @Test
    fun outputScaleReducesSize() {
        val g = EditGeometry.of(1000, 500, CropState(), outputScale = 0.5f)
        assertEquals(500, g.outWidth)
        assertEquals(250, g.outHeight)
    }

    @Test
    fun straightenCoversFrameWithoutEmptyCorners() {
        val w = 400
        val h = 300
        val g = EditGeometry.of(w, h, CropState(straightenDeg = 10f))
        val inv = g.transform.inverse()
        // Все углы результата должны попадать внутрь исходного изображения.
        listOf(0f to 0f, w.toFloat() to 0f, 0f to h.toFloat(), w.toFloat() to h.toFloat()).forEach { (x, y) ->
            val (sx, sy) = inv.map(x, y)
            assertTrue("x=$sx", sx >= -0.5f && sx <= w + 0.5f)
            assertTrue("y=$sy", sy >= -0.5f && sy <= h + 0.5f)
        }
    }

    @Test
    fun inverseRoundTrip() {
        val g = EditGeometry.of(640, 480, CropState(NRect(0.1f, 0.2f, 0.9f, 0.8f), quarterTurns = 1, straightenDeg = -7f))
        val (x, y) = g.transform.map(123f, 321f)
        assertPoint(123f to 321f, g.transform.inverse().map(x, y))
    }

    @Test
    fun aspectFitIsCenteredAndCorrectRatio() {
        val r = CropMath.fitAspect(4000, 3000, 1f)
        assertEquals(0.125f, r.left, 0.001f)
        assertEquals(0.875f, r.right, 0.001f)
        assertEquals(1f, r.height, 0.001f)
        val wide = CropMath.fitAspect(4000, 3000, 16f / 9f)
        assertEquals(16f / 9f, wide.width * 4000 / (wide.height * 3000), 0.01f)
    }

    @Test
    fun clampKeepsInside() {
        val r = CropMath.clamp(NRect(0.9f, -0.2f, 1.4f, 0.3f))
        assertTrue(r.left >= 0f && r.right <= 1f && r.top >= 0f && r.bottom <= 1f)
    }

    @Test
    fun historyUndoRedo() {
        val h = EditHistory()
        val a = PhotoEditState(outputScale = 0.5f)
        val b = PhotoEditState(outputScale = 0.25f)
        h.push(a)
        h.push(b)
        assertEquals(a, h.undo())
        assertTrue(h.canRedo)
        assertEquals(b, h.redo())
        h.undo()
        h.push(PhotoEditState(outputScale = 0.75f))
        assertFalse(h.canRedo)
    }

    @Test
    fun exportMemoryScale() {
        // 200 МП: ~800 МБ на источник и столько же на результат.
        val s = ExportMemory.maxScale(16320, 12240, 16320, 12240, 1_000_000_000L)
        assertTrue(s < 1f)
        assertEquals(1f, ExportMemory.maxScale(4000, 3000, 4000, 3000, 1_000_000_000L))
        // Временные слои ластика учитываются в бюджете.
        assertTrue(ExportMemory.maxScale(4000, 3000, 4000, 3000, 100_000_000L, extraBytes = 60_000_000L) <
            ExportMemory.maxScale(4000, 3000, 4000, 3000, 100_000_000L))
    }

    @Test
    fun inpaintRegionHasContextAndStaysInside() {
        val stroke = MaskStroke(listOf(NPoint(0.5f, 0.5f), NPoint(0.52f, 0.5f)), width = 0.01f, erase = false)
        val r = InpaintMath.region(listOf(stroke), 4000, 3000)!!
        assertTrue(r.left >= 0f && r.top >= 0f && r.right <= 1f && r.bottom <= 1f)
        // Объект ~120×40 px; квадратная область со стороной в 3 раза больше объекта (контекст для модели).
        assertEquals(360f / 4000, r.width, 0.001f)
        assertEquals(360f / 3000, r.height, 0.001f)
        // Маленький объект — не меньше 256 px.
        val dot = InpaintMath.region(listOf(MaskStroke(listOf(NPoint(0.5f, 0.5f)), 0.005f, false)), 4000, 3000)!!
        assertEquals(256f / 4000, dot.width, 0.001f)
        // Центр области — у объекта.
        assertEquals(0.51f, (r.left + r.right) / 2, 0.01f)
    }

    @Test
    fun inpaintRegionClampsAtEdgesAndIgnoresErase() {
        val edge = MaskStroke(listOf(NPoint(0.99f, 0.02f)), width = 0.05f, erase = false)
        val erase = MaskStroke(listOf(NPoint(0.1f, 0.9f)), width = 0.2f, erase = true)
        val r = InpaintMath.region(listOf(edge, erase), 1000, 800)!!
        assertEquals(1f, r.right, 0.0001f)
        assertEquals(0f, r.top, 0.0001f)
        assertEquals(null, InpaintMath.region(listOf(erase), 1000, 800))
    }
}
