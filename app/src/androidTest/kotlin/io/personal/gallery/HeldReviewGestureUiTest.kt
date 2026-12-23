package io.personal.gallery

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.selection.HoldReview
import io.personal.gallery.selection.GridGestureCallbacks
import io.personal.gallery.selection.heldReviewTile
import io.personal.gallery.selection.mediaGridGestures
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Real pointer stream through the production grid/cleanup recognizers. Never opens MediaStore. */
class HeldReviewGestureUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun smartGridKeepsTheOriginalPointer() = exercise(true)
    @Test fun cleanupTileKeepsTheOriginalPointer() = exercise(false)

    private fun exercise(grid: Boolean) {
        val events = mutableListOf<String>()
        val cb = object : GridGestureCallbacks {
            override fun onPreviewStart(id: Long): Boolean { events += "start:$id"; return true }
            override fun onPreviewFinish(id: Long, choice: HoldReview.Choice, stationary: Boolean) {
                events += "finish:$id:$choice:$stationary"
            }
            override fun onTap(id: Long) { events += "tap:$id" }
            override fun onLongPress(id: Long): Boolean { events += "select:$id"; return false }
            override fun onDragOver(id: Long) = Unit
            override fun onDragEnd() = Unit
            override fun onPinch(zoomIn: Boolean) = Unit
        }
        compose.setContent {
            if (grid) {
                val state = rememberLazyGridState()
                val scope = rememberCoroutineScope()
                LazyVerticalGrid(GridCells.Fixed(1), state = state, modifier = Modifier.size(220.dp)
                    .testTag("target").mediaGridGestures(state, cb, scope, 50f, 500f)) {
                    item(key = 37L) { Box(Modifier.fillMaxWidth().height(220.dp)) }
                }
            } else Box(Modifier.size(220.dp).testTag("target").heldReviewTile(37L, cb) { events += "select:$it" })
        }
        val node = compose.onNodeWithTag("target")
        val bounds = node.fetchSemanticsNode().boundsInRoot
        // At the leftmost two pixels: the horizontal position must not select a mode.
        val anchor = Offset(2f, bounds.height * .63f)
        node.performTouchInput { down(Offset(bounds.width - 2f, bounds.height * .4f)) }
        compose.mainClock.advanceTimeBy(1500)
        node.performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("select:37"), events) }
        fun begin() {
            compose.runOnIdle { events.clear() }
            node.performTouchInput { down(anchor) }
            compose.mainClock.advanceTimeBy(1500)
            compose.runOnIdle { assertEquals(listOf("start:37"), events) }
        }
        fun done(choice: String, still: Boolean = false) {
            compose.runOnIdle { assertEquals(listOf("start:37", "finish:37:$choice:$still"), events) }
        }
        begin()
        node.performTouchInput { moveTo(anchor - Offset(0f, 64.dp.toPx())) }
        compose.runOnIdle { assertEquals(listOf("start:37"), events) } // never commit on MOVE
        node.performTouchInput { up() }
        done("TRASH")
        begin()
        node.performTouchInput { moveTo(anchor + Offset(0f, 64.dp.toPx())); up() }
        done("KEEP")
        begin()
        node.performTouchInput { moveTo(anchor - Offset(0f, 64.dp.toPx())); moveTo(anchor); up() }
        done("NEUTRAL")
        begin()
        node.performTouchInput { up() }
        done("NEUTRAL")
        begin()
        node.performTouchInput { moveTo(anchor - Offset(0f, 64.dp.toPx())); down(1, anchor + Offset(15f, 0f)); up(1); up(0) }
        done("NEUTRAL")
    }
}
