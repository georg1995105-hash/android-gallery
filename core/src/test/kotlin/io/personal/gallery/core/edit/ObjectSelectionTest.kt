package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test

class ObjectSelectionTest {
    private fun tap(x: Float = 0.5f) = MaskStroke(listOf(NPoint(x, 0.5f)), 0.03f, false)
    private fun outline(x: Float = 0.5f) = MaskStroke(listOf(NPoint(x, 0.4f), NPoint(x + .1f, .5f), NPoint(x, .6f)), .006f, false, fill = true)

    @Test fun lateSelectionKeepsManualErasureOnTopAndNewerPromptsIntact() {
        val a = tap()
        val erase = a.copy(erase = true)
        val b = tap(.8f)
        val found = outline()
        val current = listOf(a, erase, b)
        assertEquals(listOf(a, found, erase, b), ObjectMask.withSelection(current, a, listOf(found)))
        assertSame(current, ObjectMask.withSelection(current, tap(.2f), listOf(found)))
    }

    @Test fun repeatedIdenticalTapsAreDistinctRequestsAndCycleOnlyEarlierContours() {
        val first = tap()
        val second = tap()
        val old = outline()
        val next = outline(.4f)
        val erase = first.copy(erase = true)
        val current = listOf(first, old, erase, second)
        assertEquals(listOf(first, next, erase), ObjectMask.withSelection(current, second, listOf(next), listOf(old)))
        // No other model option: keep the earlier selection and discard only the repeated tap.
        assertEquals(listOf(first, old, erase), ObjectMask.withSelection(current, second, emptyList(), listOf(old)))
    }

    @Test fun undoBeforeCompletionCannotResurrectEvenAnEqualPrompt() {
        val undone = tap()
        val newer = tap()
        val current = listOf(newer)
        assertSame(current, ObjectMask.withSelection(current, undone, listOf(outline())))
        assertEquals(listOf(newer, outline()), ObjectMask.withSelection(current, newer, listOf(outline())))
    }
}
