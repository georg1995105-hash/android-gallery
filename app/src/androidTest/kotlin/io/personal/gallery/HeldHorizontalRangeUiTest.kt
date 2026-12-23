package io.personal.gallery

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.personal.gallery.core.*
import io.personal.gallery.selection.SelectionState
import io.personal.gallery.ui.gallery.MediaGrid
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The real grid, SelectionState and pointer handover. Symbolic, nonexistent media IDs; no device data. */
class HeldHorizontalRangeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun topHalfHoldStartsSelectionWithoutPreviewThenDragSelectsTwoItems() {
        val a = Long.MAX_VALUE - 100
        val b = a + 1
        fun row(id: Long) = MediaItem(id, "external_primary", false, "image/png", "QA-$id", 1L,
            DateSource.MODIFIED, 1L, 0L, 32, 32, 0, 100, 1L, "QA", "Pictures/QA/")
        val model = GridModel(listOf(MediaEntry(row(a)), MediaEntry(row(b))), MediaOrder(longArrayOf(a, b)))
        val selection = SelectionState()
        val trashed = mutableListOf<Long>()
        val opened = mutableListOf<Long>()
        compose.setContent {
            MediaGrid(model, 2, rememberLazyGridState(), selection, { opened += it.id }, {},
                onReviewTrash = { trashed += it.id })
        }
        val grid = compose.onNodeWithTag("media_grid")
        val bounds = grid.fetchSemanticsNode().boundsInRoot
        val start = compose.onNodeWithTag("media_$a").fetchSemanticsNode().boundsInRoot.let {
            Offset(it.center.x, it.top + it.height * .25f) - bounds.topLeft
        }
        val finish = compose.onNodeWithTag("media_$b").fetchSemanticsNode().boundsInRoot.let {
            Offset(it.center.x, it.top + it.height * .25f) - bounds.topLeft
        }
        assertEquals(start.y, finish.y, 1f)
        grid.performTouchInput { down(start) }
        compose.mainClock.advanceTimeBy(1500)
        compose.onNodeWithTag("hold_review").assertDoesNotExist()
        compose.runOnIdle { assertEquals(setOf(a), selection.selected) }
        grid.performTouchInput {
            for (step in 1..8) moveTo(start + (finish - start) * (step / 8f))
            up()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("hold_review").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(setOf(a, b), selection.selected)
            assertFalse(selection.dragging)
            assertTrue(selection.active)
            assertTrue(trashed.isEmpty()); assertTrue(opened.isEmpty())
        }
    }
}
