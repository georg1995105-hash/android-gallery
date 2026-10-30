package io.personal.gallery.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSortingTest {
    private fun item(id: Long, size: Long, time: Long) = MediaItem(id, "external", false, "image/jpeg", "$id.jpg", time,
        DateSource.TAKEN, time / 1000, 0, 10, 10, 0, size, 1, "b", "DCIM/")

    @Test
    fun sortsBySizeBothWaysAndKeepsDateOrderForTies() {
        val byDate = listOf(item(1, 5, 300), item(2, 9, 200), item(3, 5, 100), item(4, 1, 50))
        assertEquals(listOf(2L, 1L, 3L, 4L), MediaSorting.apply(byDate, SizeOrder.LARGEST).map { it.id })
        assertEquals(listOf(4L, 1L, 3L, 2L), MediaSorting.apply(byDate, SizeOrder.SMALLEST).map { it.id })
        assertEquals(byDate, MediaSorting.apply(byDate, SizeOrder.DATE))
        assertEquals(20L, MediaSorting.totalBytes(byDate))
    }
}
