package io.personal.gallery.core

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class CatalogIdSafetyTest {
    private fun item(id: Long, volume: String) = MediaItem(id, volume, false, "image/jpeg",
        "$id.jpg", 100, DateSource.TAKEN, 0, 0, 10, 10, 0, 315, 1, "Camera", "DCIM/Camera/")
    @Test fun twoUrisWithSameIdRemainVisibleButOnlyUniqueNeighborCanBeActedOn() {
        val primary = item(42, "external_primary")
        val sd = item(42, "abcd-1234")
        val unique = item(43, "external_primary")
        val snapshot = CatalogIdSafety.build(listOf(primary, sd, unique), emptyList())
        val model = GridModel.build(snapshot.live, ZoneOffset.UTC, 2026, false)
        assertEquals(3, model.entries.size)
        assertEquals(3, model.entries.map { it.key }.distinct().size)
        assertEquals(-1, model.entryIndexOf(42))
        assertEquals(1, model.order.size)
        assertEquals(43L, model.order.idAt(0))
        assertEquals(listOf(unique), snapshot.live.actionableSelection(setOf(42, 43)))
        assertTrue(snapshot.live.filter { it.volume == sd.volume }.actionableSelection(setOf(42)).isEmpty())
    }
    @Test fun ambiguityAcrossTrashIsBlockedButExactDuplicateIsNeverTwoActions() {
        val primary = item(42, "external_primary"); val sd = item(42, "abcd-1234")
        val both = CatalogIdSafety.build(listOf(primary), listOf(sd))
        assertTrue(both.live.single().ambiguousId && both.trashed.single().ambiguousId)
        val same = CatalogIdSafety.build(listOf(primary, primary.copy()), listOf(primary))
        assertTrue(same.ambiguous.isEmpty())
        assertEquals(listOf(primary), same.live.actionableSelection(setOf(42)))
        assertEquals(listOf(primary), same.trashed)
    }
}
