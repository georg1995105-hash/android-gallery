package io.personal.gallery.core.selection

import io.personal.gallery.core.MediaOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DragSelectionTest {
    // Порядок в сетке: id = 100..199 (100 элементов)
    private val order = MediaOrder(LongArray(100) { 100L + it })

    @Test
    fun longPressSelectsAnchor() {
        val drag = DragSelection.start(emptySet(), 110, selectionModeActive = false)
        assertEquals(setOf(110L), drag.selectionFor(110, order))
    }

    @Test
    fun dragDownSelectsContinuousRange() {
        val drag = DragSelection.start(emptySet(), 110, selectionModeActive = false)
        assertEquals((110L..125L).toSet(), drag.selectionFor(125, order))
    }

    @Test
    fun dragUpFromAnchorSelectsRangeAbove() {
        val drag = DragSelection.start(emptySet(), 150, selectionModeActive = false)
        assertEquals((140L..150L).toSet(), drag.selectionFor(140, order))
    }

    @Test
    fun movingBackUnselectsOnlyWhatThisGestureAdded() {
        val before = setOf(101L, 102L)
        val drag = DragSelection.start(before, 110, selectionModeActive = true)
        drag.selectionFor(130, order)
        assertEquals(before + (110L..115L), drag.selectionFor(115, order))
    }

    @Test
    fun jitterIsIdempotent() {
        val drag = DragSelection.start(emptySet(), 110, selectionModeActive = false)
        val a = drag.selectionFor(120, order)
        drag.selectionFor(121, order)
        drag.selectionFor(119, order)
        assertEquals(a, drag.selectionFor(120, order))
    }

    @Test
    fun dragStartedOnSelectedItemDeselectsRange() {
        val before = (100L..130L).toSet()
        val drag = DragSelection.start(before, 110, selectionModeActive = true)
        assertEquals(DragSelection.Mode.DESELECT, drag.mode)
        assertEquals(before - (110L..120L).toSet(), drag.selectionFor(120, order))
    }

    @Test
    fun secondDragOnUnselectedItemExtendsSelection() {
        val before = (100L..105L).toSet()
        val drag = DragSelection.start(before, 150, selectionModeActive = true)
        assertEquals(DragSelection.Mode.SELECT, drag.mode)
        assertEquals(before + (150L..160L), drag.selectionFor(160, order))
    }

    @Test
    fun selectionSurvivesReorderBecauseKeysAreIds() {
        val drag = DragSelection.start(emptySet(), 110, selectionModeActive = false)
        val first = drag.selectionFor(112, order)
        // Новый элемент появился в начале списка: позиции сдвинулись, id — нет.
        val shifted = MediaOrder(LongArray(101) { if (it == 0) 999L else 99L + it })
        assertEquals(first, drag.selectionFor(112, shifted))
        assertTrue(999L !in drag.selectionFor(112, shifted))
    }

    @Test
    fun missingAnchorKeepsBaseline() {
        val drag = DragSelection.start(setOf(101L), 500, selectionModeActive = true)
        assertEquals(setOf(101L), drag.selectionFor(110, order))
    }

    @Test
    fun thousandsOfItemsStayConsistent() {
        val big = MediaOrder(LongArray(10_000) { it.toLong() })
        val drag = DragSelection.start(emptySet(), 10, selectionModeActive = false)
        assertEquals(5_001, drag.selectionFor(5_010, big).size)
        assertEquals(1, drag.selectionFor(10, big).size)
    }

    @Test
    fun retainDropsVanishedItems() {
        val result = SelectionLogic.retainExisting(setOf(1L, 2L, 3L)) { it != 2L }
        assertEquals(setOf(1L, 3L), result)
    }

    @Test
    fun toggleAddsAndRemoves() {
        assertEquals(setOf(5L), SelectionLogic.toggle(emptySet(), 5))
        assertEquals(emptySet<Long>(), SelectionLogic.toggle(setOf(5L), 5))
    }
}
