package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InpaintTilingTest {
    @Test
    fun captionLineUsesNativeResolutionWindows() {
        // Строка надписи 1100×140 px на фото 3000 px: обычная область — всё фото, сжатое до 512.
        val plan = InpaintTiling.plan(1100f, 140f, 70f, 512f / 3000) { InpaintTiling.windowCount(1100f, 140f, it) }
        assertNotNull(plan)
        assertEquals(1f, plan!!.scale, 1e-6f)
        assertEquals(5, plan.windows)
    }

    @Test
    fun thickObjectKeepsSingleRegion() {
        // Толстый объект: полутолщина 600 px — окна дали бы разрешение не выше обычной области.
        assertNull(InpaintTiling.plan(1500f, 1500f, 600f, 512f / 3000) { InpaintTiling.windowCount(1500f, 1500f, it) })
    }

    @Test
    fun smallMaskKeepsSingleRegion() {
        // Небольшая маска уже обрабатывается почти в исходном разрешении.
        assertNull(InpaintTiling.plan(100f, 60f, 30f, 512f / 300) { InpaintTiling.windowCount(100f, 60f, it) })
    }

    @Test
    fun windowLimitLowersScale() {
        val plan = InpaintTiling.plan(2800f, 2800f, 20f, 512f / 3000) { InpaintTiling.windowCount(2800f, 2800f, it) }
        assertNotNull(plan)
        assertTrue(plan!!.windows <= InpaintTiling.MAX_WINDOWS)
        assertTrue(plan.scale < 1f)
    }

    @Test
    fun windowsCoverEveryHoleCellWithContext() {
        val w = 1400
        val h = 600
        // Диагональная полоса толщиной 30 клеток.
        val hole = BooleanArray(w * h) { val x = it % w; val y = it / w; x in 150..1250 && kotlin.math.abs(y - 150 - (x - 150) * 300 / 1100) < 15 }
        val windows = InpaintTiling.windows(hole, w, h)
        val covered = BooleanArray(w * h)
        for (win in windows) {
            assertEquals(InpaintTiling.WINDOW, win.window.width)
            assertEquals(InpaintTiling.WINDOW, win.window.height)
            assertTrue(win.window.left <= win.core.left && win.window.right >= win.core.right)
            assertTrue(win.window.top <= win.core.top && win.window.bottom >= win.core.bottom)
            for (y in win.core.top until win.core.bottom) for (x in win.core.left until win.core.right) covered[y * w + x] = true
        }
        for (i in hole.indices) if (hole[i]) assertTrue("cell $i", covered[i])
        // Ядра без дыры пропущены.
        assertTrue(windows.size < InpaintTiling.windowCount(1101f, 330f, 1f) + 1)
    }

    @Test
    fun smallCanvasUsesWholeDimension() {
        val w = 900
        val h = 300
        val hole = BooleanArray(w * h) { val x = it % w; val y = it / w; x in 100..800 && y in 130..170 }
        val windows = InpaintTiling.windows(hole, w, h)
        assertTrue(windows.isNotEmpty())
        for (win in windows) {
            assertEquals(300, win.window.height)
            assertEquals(0, win.window.top)
        }
    }

    @Test
    fun halfThicknessOfStripe() {
        val w = 50
        val h = 50
        val hole = BooleanArray(w * h) { val y = it / w; y in 20 until 30 }
        assertEquals(5, InpaintTiling.halfThickness(hole, w, h))
        assertEquals(0, InpaintTiling.halfThickness(BooleanArray(w * h), w, h))
    }

    @Test
    fun spreadKeepsBlendInsideModelHole() {
        for (side in listOf(200f, 512f, 1500f, 4000f)) {
            val spread = InpaintMath.spreadPx(side)
            assertTrue(spread < InpaintMath.dilationPx(side))
            assertTrue(InpaintMath.blendPx(side, spread) <= spread / 2 + 1e-6f)
        }
    }
}
