package io.personal.gallery.core

import org.junit.Assert.*
import org.junit.Test

class SmartFolderOrderTest {
    private val now = 40L * 86_400_000
    private val day = 86_400_000L
    private fun order(rows: List<Pair<Long, Long>>, visits: List<FolderVisit>) =
        SmartFolderOrder.sort(rows, visits, now, { it.first }, { it.second }).map { it.first }

    @Test fun noHistoryPreservesExistingOrder() {
        assertEquals(listOf(8L, 3L), order(listOf(8L to now, 3L to now), emptyList()))
        assertTrue(order(emptyList(), emptyList()).isEmpty())
    }

    @Test fun repeatedRecentlyOpenedFoldersWinWithinBandNotAcrossIt() {
        val rows = listOf(1L to now, 2L to now - day, 3L to now - 9 * day)
        val visits = listOf(FolderVisit(2, now), FolderVisit(2, now - day), FolderVisit(3, now - 2 * day))
        assertEquals(listOf(2L, 1L, 3L), order(rows, visits))
        val ties = listOf(9L to now, 6L to now)
        assertEquals(listOf(6L, 9L), order(ties, listOf(FolderVisit(9, now), FolderVisit(6, now))))
    }

    @Test fun historyIsBoundedRoundTripsAndIgnoresInvalidValues() {
        val visits = (1L..60L).fold(listOf(FolderVisit(99L, now - 16 * day))) { acc, id ->
            SmartFolderOrder.record(acc, id, now)
        }
        assertEquals(SmartFolderOrder.LIMIT, visits.size)
        assertEquals(29L, visits.first().id)
        assertEquals(visits, SmartFolderOrder.read(SmartFolderOrder.write(visits)))
        assertTrue(SmartFolderOrder.read("wrong;123:not-a-date;:1").isEmpty())
        assertEquals(listOf(2L, 1L), order(listOf(2L to now, 1L to now), listOf(FolderVisit(1, now - 15 * day))))
    }
}
