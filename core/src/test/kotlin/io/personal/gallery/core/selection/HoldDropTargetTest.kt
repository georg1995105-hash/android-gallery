package io.personal.gallery.core.selection

import org.junit.Assert.*
import org.junit.Test

class HoldDropTargetTest {
    private val none = HoldReview.Choice.NEUTRAL
    private fun drop(dx: Float, dy: Float, x: Float = 150f, y: Float = 250f) =
        HoldReview.drop(dx,dy,8f,x,y,60f,100f,90f,210f,134f,90f,210f,366f)

    @Test fun firstEdgeContactCountsInEitherDirectionAndAcrossTheCardWidth() {
        assertEquals(none, drop(0f,-15f,y=235f))
        assertEquals(HoldReview.Choice.TRASH, drop(0f,-16f,y=234f))
        assertEquals(none, drop(0f,15f,y=265f))
        assertEquals(HoldReview.Choice.KEEP, drop(0f,16f,y=266f))
        assertEquals(HoldReview.Choice.TRASH, drop(0f,-16f,x=30f,y=234f))
        assertEquals(none, drop(0f,-16f,x=29f,y=234f))
        assertEquals(HoldReview.Choice.KEEP, drop(0f,16f,x=270f,y=266f))
        assertEquals(none, drop(0f,16f,x=271f,y=266f))
    }

    @Test fun neutralHorizontalInvalidOrReturnFromTargetNeverArmsTrash() {
        assertEquals(none,drop(0f,0f))
        assertEquals(none,drop(0f,-7f,y=234f))
        assertEquals(none,drop(48f,-16f,y=234f))
        assertEquals(none,drop(Float.NaN,-16f,y=234f))
        assertEquals(none,drop(0f,-16f,x=Float.NaN,y=234f))
        assertEquals(none,drop(0f,-16f,y=Float.POSITIVE_INFINITY))
    }

    @Test fun lowerHalfPreviewsAndUpperHalfSelectsAtEitherHorizontalEdge() {
        for (height in listOf(70f,112f,200f,480f)) {
            assertFalse(HoldReview.inPreviewHalf(0f,height))
            assertFalse(HoldReview.inPreviewHalf(height/2f-.01f,height))
            assertTrue(HoldReview.inPreviewHalf(height/2f,height))
            assertTrue(HoldReview.inPreviewHalf(height,height))
            assertFalse(HoldReview.inPreviewHalf(height+1f,height))
            assertFalse(HoldReview.inPreviewHalf(-1f,height))
        }
        assertFalse(HoldReview.inPreviewHalf(Float.NaN,200f))
        assertFalse(HoldReview.inPreviewHalf(0f,0f))
    }

    @Test fun previewAvailabilityRespectsGlobalToggleSelectionAndTrash() {
        for (enabled in listOf(false, true)) for (selection in listOf(false, true))
            for (trash in listOf(false, true))
                assertEquals(enabled && !selection && !trash, HoldPreviewZone.allowed(enabled, selection, trash))
    }
}
