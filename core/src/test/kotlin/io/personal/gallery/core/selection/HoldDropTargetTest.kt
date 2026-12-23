package io.personal.gallery.core.selection
import org.junit.Assert.assertEquals
import org.junit.Test
class HoldDropTargetTest {
    private fun choice(dx:Float,dy:Float,x:Float=150f,y:Float=250f) =
        HoldDropTarget.choice(dx,dy,28f,x,y,100f,90f,210f,50f,90f,210f,450f)
    @Test fun bottomTrashesTopKeepsOnlyInsideTargetAndReturningCancels() {
        assertEquals(HoldReview.Choice.NEUTRAL,choice(0f,50f,y=300f))
        assertEquals(HoldReview.Choice.TRASH,choice(0f,100f,y=350f))
        assertEquals(HoldReview.Choice.KEEP,choice(0f,-100f,y=150f))
        assertEquals(HoldReview.Choice.NEUTRAL,choice(0f,100f,x=300f,y=350f))
        assertEquals(HoldReview.Choice.NEUTRAL,choice(0f,0f))
        assertEquals(HoldReview.Choice.NEUTRAL,choice(130f,100f,y=350f))
        assertEquals(HoldReview.Choice.NEUTRAL,choice(0f,Float.NaN))
    }
}
