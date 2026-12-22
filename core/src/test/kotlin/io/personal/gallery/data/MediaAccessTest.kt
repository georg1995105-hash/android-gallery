package io.personal.gallery.data

import org.junit.Assert.*
import org.junit.Test

class MediaAccessTest {
    private fun state(api: Int, images: Boolean = false, videos: Boolean = false, selected: Boolean = false, legacy: Boolean = false) =
        MediaAccess.fromGrants(api, legacy, images, videos, selected)

    @Test fun oneMediaTypeNeverAuthorizesFullLibraryReconciliation() {
        for (api in listOf(33, 34, 36)) {
            assertEquals(MediaAccess.PHOTOS, state(api, images = true))
            assertEquals(MediaAccess.VIDEOS, state(api, videos = true))
            assertEquals(MediaAccess.FULL, state(api, images = true, videos = true))
            assertEquals(MediaAccess.NONE, state(api))
        }
    }

    @Test fun selectedAndMixedGrantsAreTruthfulAndReselectable() {
        assertEquals(MediaAccess.PARTIAL, state(34, selected = true))
        assertEquals(MediaAccess.PHOTOS_AND_SELECTED, state(34, images = true, selected = true))
        assertEquals(MediaAccess.VIDEOS_AND_SELECTED, state(34, videos = true, selected = true))
        for (access in listOf(MediaAccess.PARTIAL, MediaAccess.PHOTOS_AND_SELECTED, MediaAccess.VIDEOS_AND_SELECTED)) {
            assertTrue(access.canReselect)
            assertNotNull(access.limitedMessage)
            assertNotEquals(MediaAccess.FULL, access)
        }
        assertEquals(MediaAccess.FULL, state(34, images = true, videos = true, selected = true))
        assertEquals(MediaAccess.NONE, state(33, selected = true))
    }

    @Test fun legacyGrantOnlyAppliesOnLegacyAndroid() {
        assertEquals(MediaAccess.FULL, state(32, legacy = true))
        assertEquals(MediaAccess.NONE, state(32, images = true, videos = true))
        assertEquals(MediaAccess.NONE, state(33, legacy = true))
        assertNull(MediaAccess.NONE.limitedMessage)
        assertNull(MediaAccess.FULL.limitedMessage)
    }
}
