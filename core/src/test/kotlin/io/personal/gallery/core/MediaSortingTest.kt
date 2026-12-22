package io.personal.gallery.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaSortingTest {
    private fun item(id: Long, size: Long, time: Long) = MediaItem(id, "external", false, "image/jpeg", "$id.jpg", time,
        DateSource.TAKEN, time / 1000, 0, 10, 10, 0, size, 1, "b", "DCIM/")

    @Test fun smartFilesKeepNewWeeksFirstAndPrioritizeFavoritesWithinLocalWeek() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        fun time(text: String) = java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        val rows = listOf(
            item(4, 1, time("2026-03-30T00:01")), // Monday after the DST switch
            item(3, 1, time("2026-03-29T23:59")), item(2, 1, time("2026-03-24T12:00")),
            item(1, 1, time("2026-03-22T21:00")),
        )
        assertEquals(listOf(4L, 2L, 3L, 1L), MediaSorting.apply(rows, SizeOrder.SMART, setOf(1, 2), zone).map { it.id })
        assertEquals(rows, MediaSorting.apply(rows, SizeOrder.SMART, emptySet(), zone))
        assertEquals(rows, MediaSorting.apply(rows, SizeOrder.DATE, setOf(1, 2), zone))
    }

    @Test
    fun sortsBySizeBothWaysAndKeepsDateOrderForTies() {
        val byDate = listOf(item(1, 5, 300), item(2, 9, 200), item(3, 5, 100), item(4, 1, 50))
        assertEquals(listOf(2L, 1L, 3L, 4L), MediaSorting.apply(byDate, SizeOrder.LARGEST).map { it.id })
        assertEquals(listOf(4L, 1L, 3L, 2L), MediaSorting.apply(byDate, SizeOrder.SMALLEST).map { it.id })
        assertEquals(byDate, MediaSorting.apply(byDate, SizeOrder.DATE))
        assertEquals(20L, MediaSorting.totalBytes(byDate))
    }
}
