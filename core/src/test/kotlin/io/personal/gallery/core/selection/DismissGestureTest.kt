package io.personal.gallery.core.selection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DismissGestureTest {
    private val h = 2000f
    private val fling = 2500f

    @Test
    fun classifiesDirection() {
        assertNull(DismissGesture.classify(3f, 4f, 10f))
        assertEquals(true, DismissGesture.classify(5f, 30f, 10f))
        assertEquals(true, DismissGesture.classify(5f, -30f, 10f))
        assertEquals(false, DismissGesture.classify(30f, 12f, 10f))
        // Диагональ — не закрытие.
        assertEquals(false, DismissGesture.classify(25f, 30f, 10f))
    }

    @Test
    fun longDragDismissesBothDirections() {
        assertTrue(DismissGesture.shouldDismiss(500f, 0f, h, fling))
        assertTrue(DismissGesture.shouldDismiss(-500f, 0f, h, fling))
    }

    @Test
    fun interruptedOrMultiFingerGestureCannotDismissEvenAfterLongDrag() {
        assertFalse(DismissGesture.shouldDismiss(700f, 6000f, h, fling, released = false))
        assertFalse(DismissGesture.shouldDismiss(-700f, -6000f, h, fling, released = false))
        assertTrue(DismissGesture.shouldDismiss(700f, 0f, h, fling, released = true))
    }

    @Test
    fun shortSlowDragReturns() {
        assertFalse(DismissGesture.shouldDismiss(150f, 300f, h, fling))
    }

    @Test
    fun fastFlingDismissesEvenIfShort() {
        assertTrue(DismissGesture.shouldDismiss(120f, 4000f, h, fling))
        assertTrue(DismissGesture.shouldDismiss(-120f, -4000f, h, fling))
    }

    @Test
    fun flingBackTowardsCenterDoesNotDismiss() {
        assertFalse(DismissGesture.shouldDismiss(150f, -4000f, h, fling))
    }

    @Test
    fun progressIsClamped() {
        assertEquals(0f, DismissGesture.progress(0f, h))
        assertEquals(0.5f, DismissGesture.progress(500f, h))
        assertEquals(1f, DismissGesture.progress(-5000f, h))
    }
}
