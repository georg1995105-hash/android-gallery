package io.personal.gallery.core

import org.junit.Assert.*
import org.junit.Test

class FolderSizeTest {
    private fun file(id: Long, bucket: Long, bytes: Long, video: Boolean = false) = MediaItem(
        id, "external_primary", video, null, "file$id", 1000 - id, DateSource.TAKEN, 0, 0,
        1, 1, 0, bytes, bucket, "Folder$bucket", "Pictures/Folder$bucket/")

    @Test fun physicalAndVirtualTotalsAreIndependentAndUseLongBytes() {
        val items = listOf(file(1, 1, 3_000_000_000), file(2, 1, 20, true), file(3, 2, 4096), file(4, 2, -1))
        val folders = Folders.build(items)
        assertEquals(2, folders.size)
        assertEquals(3_000_000_020L, folders.first().sizeBytes)
        assertEquals(2, folders.first().count)
        assertEquals(4096L, folders.last().sizeBytes)
        assertEquals(3_000_004_096L, Folders.totals(items, false).sizeBytes)
        assertEquals(20L, Folders.totals(items, true).sizeBytes)
        assertEquals(3, Folders.totals(items, false).count)
        assertEquals(items.first(), Folders.totals(items, false).cover)
    }

    @Test fun refreshAndPartialAccessOnlyCountCurrentItems() {
        val a = file(1, 1, 100)
        val b = file(2, 1, 200, true)
        assertEquals(300L, Folders.build(listOf(a, b)).single().sizeBytes)
        assertEquals(200L, Folders.build(listOf(b)).single().sizeBytes)
        assertEquals(0, Folders.totals(listOf(b), false).count)
        assertNull(Folders.totals(emptyList(), true).cover)
        assertTrue(Folders.build(emptyList()).isEmpty())
        assertEquals("21 файл · 84,6 МБ", "${RuFormats.plural(21, "файл", "файла", "файлов")} · ${RuFormats.size((84.6 * 1024 * 1024).toLong())}")
    }
}
