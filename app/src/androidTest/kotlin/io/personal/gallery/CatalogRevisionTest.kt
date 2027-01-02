package io.personal.gallery

import android.Manifest
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.GridModel
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.cleanup.GroupKind
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.data.cleanup.MediaAnalyzer
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.selection.CatalogSelection
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MediaOps
import io.personal.gallery.data.smart.SearchIndexer
import io.personal.gallery.ui.tools.CleanupScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real AVD media rows. No user files or external permissions dialog are needed for these app-owned files. */
@RunWith(AndroidJUnit4::class)
class CatalogRevisionTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val folder = "Pictures/GalleryRevision${System.nanoTime()}/"

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    @Test fun restoredOutsideTheAppCannotBeDeletedByAnOlderTrashConfirmation() {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open("photos/chelsea.jpg").use { it.readBytes() }
        val (a, first) = publishFixture(bytes, "first.jpg", "image/jpeg", folder, 451, 300)
        val (b, second) = publishFixture(bytes, "second.jpg", "image/jpeg", folder, 451, 300)
        val resolver = testContext.contentResolver
        fun trash(uri: android.net.Uri, value: Int) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, value) }
            val args = android.os.Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            assertEquals(1, resolver.update(uri, values, args))
        }
        try {
            trash(first, 1)
            trash(second, 1)
            val versions = mapOf(a.volume to checkNotNull(MediaStore.getVersion(testContext, a.volume)))
            val chosen = MediaStoreSource.query(resolver, trashed = true, versions = versions)
                .filter { it.id in setOf(a.id, b.id) && it.volume == a.volume }
            assertEquals(2, chosen.size)
            assertTrue(MediaStoreSource.stillTrashed(testContext, chosen))
            val sibling = chosen.single { it.id == b.id }
            assertFalse(MediaStoreSource.stillTrashed(testContext, listOf(sibling.copy(volumeVersion = "reset"))))
            assertFalse(MediaStoreSource.stillTrashed(testContext, listOf(
                sibling.copy(generationModified = sibling.generationModified + 1))))
            trash(first, 0)
            assertFalse(MediaStoreSource.stillTrashed(testContext, chosen))
            lateinit var ops: MediaOps
            compose.setContent { EditorHost {
                val current = LocalMediaOps.current
                androidx.compose.runtime.SideEffect { ops = current }
            } }
            val result = java.util.concurrent.atomic.AtomicReference<Boolean?>()
            compose.runOnIdle { ops.deleteForever(chosen) { result.set(it) } }
            compose.waitUntil(10_000) { result.get() != null }
            assertEquals(false, result.get())
            assertTrue(MediaStoreSource.stillTrashed(testContext, listOf(sibling)))
            assertArrayEquals(bytes, checkNotNull(resolver.openInputStream(first)).use { it.readBytes() })
            trash(second, 0)
            assertArrayEquals(bytes, checkNotNull(resolver.openInputStream(second)).use { it.readBytes() })
        } finally {
            // Only these two app-owned fixtures can be affected, even after an assertion failure.
            for (uri in listOf(first, second)) runCatching { trash(uri, 0) }
        }
    }

    private fun verifySelectionIdentity(left: MediaItem, right: MediaItem) {
        fun grid(vararg rows: MediaItem) =
            GridModel.build(rows.toList(), java.time.ZoneId.systemDefault(), 2027, withHeaders = false)
        val original = grid(left, right)
        val owner = CatalogSelection()
        val selection = owner.selectionFor(original)
        selection.selectAll(listOf(left.id, right.id))
        owner.bind(original, selection)
        val saved = owner.snapshot()
        assertEquals(setOf(left.id, right.id), CatalogSelection(saved).selectionFor(grid(right, left)).selected)
        for (replacement in listOf(right.copy(volume = "other"), right.copy(volumeVersion = "reset"),
            right.copy(isVideo = true), right.copy(generationModified = right.generationModified + 1),
            right.copy(ambiguousId = true))) {
            val next = grid(left, replacement)
            assertEquals(setOf(left.id), owner.selectionFor(next).selected)
            assertEquals(setOf(left.id), CatalogSelection(saved).selectionFor(next).selected)
        }
    }

    @Test fun replacingAnEqualLengthCopyDropsTheOldSuggestionAndReindexesOnlyThatRow() {
        fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets
            .open("photos/$name.jpg").use { it.readBytes() }
        val cat = asset("chelsea")
        val coffee = asset("coffee")
        val bytes = maxOf(cat.size, coffee.size)
        val original = cat.copyOf(bytes)
        val replacement = coffee.copyOf(bytes)
        val (a, first) = publishFixture(original, "a.jpg", "image/jpeg", folder, 451, 300)
        val (b, second) = publishFixture(original, "b.jpg", "image/jpeg", folder, 451, 300)
        val container = (testContext.applicationContext as GalleryApp).container
        val media = container.media
        media.setAccess(MediaAccess.FULL)
        media.requestRefresh()
        compose.waitUntil(20_000) { listOf(a.id, b.id).all { it in media.library.value.byId } }
        val left = media.library.value.byId.getValue(a.id)
        val right = media.library.value.byId.getValue(b.id)
        verifySelectionIdentity(left, right)
        val initial = listOf(left, right)
        val analyzer = container.analyzer
        val search = container.searchIndex
        assertTrue("CI search assets must be present", search.state.value.available)
        analyzer.start(initial)
        search.start(initial)
        compose.setContent { EditorHost { CleanupScreen(onBack = {}, onOpen = { _, _ -> }) } }
        compose.waitUntil(90_000) {
            analyzer.state.value.members.keys == setOf(left.id, right.id) &&
                !search.state.value.running && initial.all { search.isIndexed(it.id) }
        }
        assertEquals(GroupKind.DUPLICATE, analyzer.state.value.groups.single().kind)
        compose.onNodeWithTag("cleanup_pick_DUPLICATE").performClick()
        compose.onNodeWithTag("cleanup_trash").assertExists()
        saveQualityEvidence("copies-before.png", compose.onRoot().captureToImage().asAndroidBitmap())

        val resolver = testContext.contentResolver
        fun pending(value: Int) {
            assertEquals(1, resolver.update(second, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, value)
            }, null, null))
        }
        pending(1)
        try {
            checkNotNull(resolver.openOutputStream(second, "wt")).use { it.write(replacement) }
        } finally { pending(0) }
        media.requestRefresh()
        compose.waitUntil(20_000) {
            media.library.value.byId[right.id]?.let { it.generationModified != right.generationModified } == true
        }
        val updated = media.library.value.byId.getValue(right.id)
        assertEquals(right.sizeBytes, updated.sizeBytes)
        // The new catalog arrives before analysis. Stale bulk actions must already be gone.
        compose.waitForIdle()
        compose.onNodeWithTag("cleanup_pick_DUPLICATE").assertDoesNotExist()
        compose.onNodeWithTag("cleanup_trash").assertDoesNotExist()
        saveQualityEvidence("copies-changed.png", compose.onRoot().captureToImage().asAndroidBitmap())

        // Exercise the harder same-second case deterministically, retaining the actual new generation.
        val changed = right.copy(generationModified = updated.generationModified)
        val current = listOf(left, changed)
        assertNotEquals(ThumbRequest(right, 128), ThumbRequest(changed, 128))
        assertNotEquals(right.cacheRevision, right.copy(volume = "other").cacheRevision)
        assertNotEquals(right.cacheRevision, right.copy(volumeVersion = "reset").cacheRevision)

        // New workers must validate the on-disk caches before even the first query.
        val reopenedSearch = SearchIndexer(testContext)
        val reopenedAnalyzer = MediaAnalyzer(testContext)
        val visible = runBlocking { reopenedSearch.search("кошка", current).map { it.id } }
        assertEquals(listOf(left.id), visible)
        reopenedSearch.start(current)
        reopenedAnalyzer.start(current)
        compose.waitUntil(90_000) {
            reopenedAnalyzer.state.value.analyzed && !reopenedSearch.state.value.running &&
                reopenedSearch.debugEntry(right.id)?.revision == changed.cacheRevision
        }
        assertEquals(1, reopenedSearch.state.value.total)
        assertTrue(reopenedAnalyzer.state.value.groups.none { it.kind == GroupKind.DUPLICATE })
        assertArrayEquals(original, checkNotNull(resolver.openInputStream(first)).use { it.readBytes() })
        assertArrayEquals(replacement, checkNotNull(resolver.openInputStream(second)).use { it.readBytes() })
    }
}
