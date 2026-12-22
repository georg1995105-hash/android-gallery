package io.personal.gallery.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteReindexTest {
    private fun item(id: Long, vol: String, path: String) = MediaItem(id, vol, false, "image/jpeg",
        "IMG.jpg", 1000, DateSource.TAKEN, 1, 0, 10, 10, 0, 77, 1, "b", path)

    @Test fun reusedNumericIdCannotShowAStarOnAnotherKnownVolume() {
        val original = MissingFavorite(7L, "card", "A/")
        val foreign = item(7L, "internal", "A/")
        val now = listOf(foreign, item(21L, "card", "A/"))
        assertTrue(favoriteIdOnDifferentVolume(original.volume, foreign.volume))
        assertTrue(!favoriteIdOnDifferentVolume("card", "card"))
        assertTrue(!favoriteIdOnDifferentVolume("external", "card"))
        assertTrue(!favoriteIdOnDifferentVolume("card", null))
        assertEquals(mapOf(7L to now.last()), matchReindexedFavorites(listOf(original), now, setOf(7L)))
        assertTrue(matchReindexedFavorites(listOf(original), listOf(foreign), setOf(7L)).isEmpty())
    }

    @Test fun exactLocationWinsRegardlessOfIterationOrder() {
        val old = MissingFavorite(1L, "card", "A/")
        val items = listOf(item(10, "internal", "A/"), item(11, "card", "B/"), item(12, "card", "A/"))
        listOf(items, items.reversed()).forEach {
            assertEquals(mapOf(1L to items[2]), matchReindexedFavorites(listOf(old), it, setOf(1L)))
        }
    }

    @Test fun ambiguousOrUnavailableItemsAreNotRebound() {
        val old = MissingFavorite(1L, "card", "A/")
        val one = item(11, "card", "B/")
        fun none(items: List<MediaItem>, rows: List<MissingFavorite> = listOf(old), taken: Set<Long> = emptySet()) =
            assertTrue(matchReindexedFavorites(rows, items, taken).isEmpty())
        none(listOf(one, item(12, "card", "C/")))
        none(listOf(item(10, "internal", "A/")))
        none(listOf(item(11, "card", "A/"), item(12, "card", "A/")))
        none(listOf(one), listOf(old, old.copy(id = 2L, path = "C/")))
        none(listOf(one), taken = setOf(one.id))
    }

    @Test fun uniqueMoveStillWorksAndAnExactClaimHasPriority() {
        val old = MissingFavorite(1L, "card", "A/")
        val one = item(11, "card", "B/")
        assertEquals(mapOf(1L to one), matchReindexedFavorites(listOf(old), listOf(one), emptySet()))
        val exact = old.copy(id = 2L, path = "B/")
        listOf(listOf(old, exact), listOf(exact, old)).forEach {
            assertEquals(mapOf(2L to one), matchReindexedFavorites(it, listOf(one), emptySet()))
        }
    }
}
