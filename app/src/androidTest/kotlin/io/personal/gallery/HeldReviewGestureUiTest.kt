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
            override fun onLongPress(id: Long) = false
            override fun onDragOver(id: Long) = Unit
            override fun onDragEnd() = Unit
            override fun onPinch(zoomIn: Boolean) = Unit
        }
        compose.setContent {
            if (grid) {
                val state = rememberLazyGridState()
                val scope = rememberCoroutineScope()
                LazyVerticalGrid(GridCells.Fixed(1), state = state, modifier = Modifier.fillMaxSize()
                    .testTag("target").mediaGridGestures(state, cb, scope, 50f, 500f)) {
                    item(key = 37L) { Box(Modifier.fillMaxWidth().height(1600.dp)) }
                }
            } else Box(Modifier.fillMaxSize().testTag("target").heldReviewTile(37L, cb))
        }
        val node = compose.onNodeWithTag("target")
        fun begin() {
            compose.runOnIdle { events.clear() }
            node.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(1500)
            compose.runOnIdle { assertEquals(listOf("start:37"), events) }
        }
        fun done(choice: String, still: Boolean = false) {
            compose.runOnIdle { assertEquals(listOf("start:37", "finish:37:$choice:$still"), events) }
        }
        begin()
        node.performTouchInput { moveTo(center - Offset(0f, 96.dp.toPx())); up() }
        done("TRASH")
        begin()
        node.performTouchInput { moveTo(center + Offset(0f, 96.dp.toPx())); up() }
        done("KEEP")
        begin()
        node.performTouchInput { moveTo(center - Offset(0f, 96.dp.toPx())); moveTo(center); up() }
        done("NEUTRAL")
        begin()
        node.performTouchInput { up() }
        done("NEUTRAL", true)
        begin()
        node.performTouchInput { moveTo(center - Offset(0f, 96.dp.toPx())); down(1, center + Offset(15f, 0f)); up(1); up(0) }
        done("NEUTRAL")
    }
}
