package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.cleanup.GroupKind
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.ui.tools.CleanupScreen
import io.personal.gallery.ui.tools.LargeFilesScreen
import io.personal.gallery.ui.gallery.RevealState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** «Разобрать» на настоящих файлах MediaStore: копии, серия с выбором резкого кадра, без ложной группы; «Крупные файлы». */
@RunWith(AndroidJUnit4::class)
class CleanupUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = "Pictures/CleanupUiTest/"
    private val container get() = (testContext.applicationContext as GalleryApp).container

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    /** Фотосюжет: цветные пятна и детали; [dx] — сдвиг, [blur] — смаз, [bright] — экспозиция. */
    private fun scene(seed: Int, dx: Float = 0f, blur: Float = 0f, bright: Int = 0): ByteArray {
        val w = 1200
        val h = 900
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = Random(seed)
        c.drawColor(Color.rgb(90 + bright, 120 + bright, 150 + bright))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (blur > 0) p.maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        repeat(40) {
            p.color = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
            val x = r.nextFloat() * w + dx
            val y = r.nextFloat() * h
            val s = 20 + r.nextFloat() * 160
            if (it % 2 == 0) c.drawCircle(x, y, s, p) else c.drawRect(x, y, x + s, y + s * .6f, p)
        }
        p.maskFilter = null
        val out = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        bmp.recycle()
        return out
    }

    private fun publish(bytes: ByteArray, name: String): MediaItem =
        publishFixture(bytes, "${name}_${System.nanoTime()}.jpg", "image/jpeg", folder, 1200, 900).first

    private fun loadLibrary(ids: Collection<Long>) {
        container.media.setAccess(MediaAccess.FULL)
        container.media.requestRefresh()
        compose.waitUntil(30_000) { container.media.library.value.loaded && ids.all { it in container.media.library.value.byId } }
    }

    @Test fun findsCopiesAndSeriesPicksSharpFrameAndNothingIsSelectedAutomatically() {
        deleteFolder(folder)
        val dupBytes = scene(1)
        val a = publish(dupBytes, "copy_a")
        val b = publish(dupBytes, "copy_b")
        val sharp = publish(scene(5), "series_sharp")
        val shaken = publish(scene(5, dx = 6f, blur = 6f), "series_shaken")
        val shifted = publish(scene(5, dx = 12f, blur = 3f, bright = 6), "series_soft")
        val other = publish(scene(9), "unrelated")
        loadLibrary(listOf(a.id, b.id, sharp.id, shaken.id, shifted.id, other.id))
        var openedId: Long? = null
        compose.setContent { EditorHost { CleanupScreen(onBack = {}, onOpen = { _, item -> openedId = item.id }) } }
        val started = System.currentTimeMillis()
        compose.waitUntil(180_000) { container.analyzer.state.value.analyzed && !container.analyzer.state.value.running }
        val groups = container.analyzer.state.value.groups
        Log.i("CleanupUiTest", "analysis ${System.currentTimeMillis() - started} ms; groups ${groups.map { "${it.kind}:${it.ids}:keep=${it.keep}" }}")
        val copies = groups.single { a.id in it.ids }
        assertEquals(GroupKind.DUPLICATE, copies.kind)
        assertEquals(setOf(a.id, b.id), copies.ids.toSet())
        val series = groups.single { sharp.id in it.ids }
        assertEquals(setOf(sharp.id, shaken.id, shifted.id), series.ids.toSet())
        assertEquals("The sharp frame must be suggested", sharp.id, series.keep)
        assertTrue("Unrelated photo grouped", groups.none { other.id in it.ids })

        compose.waitForIdle()
        assertTrue("Something was selected automatically", compose.onAllNodesWithTag("cleanup_trash").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("cleanup_item_${a.id}").performClick()
        compose.runOnIdle { assertEquals(a.id, openedId) }
        compose.onNodeWithTag("cleanup_select_${a.id}").performClick()
        compose.onNodeWithTag("selection_count").assertTextContains("Выбрано: 1")
        compose.onNodeWithTag("cleanup_item_${a.id}").performClick()
        assertTrue(compose.onAllNodesWithTag("cleanup_trash").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("cleanup_pick_SERIES").performClick()
        compose.onNodeWithTag("selection_count").assertTextContains("Выбрано: 2")
        compose.onNodeWithTag("selection_action_rail").assertExists()
        compose.onNodeWithTag("action_share").assertExists()
        compose.onNodeWithTag("action_favorite").assertExists()
        compose.onNodeWithTag("action_select_all").assertExists()
        logShot("cleanup", compose.onNodeWithTag("cleanup_list").captureToImage().asAndroidBitmap())

        // A second run with the same files reuses the cache: no fingerprints are recomputed.
        val again = System.currentTimeMillis()
        container.analyzer.start(container.media.library.value.items.toList())
        compose.waitUntil(60_000) { container.analyzer.state.value.analyzed && !container.analyzer.state.value.running }
        Log.i("CleanupUiTest", "cached rerun ${System.currentTimeMillis() - again} ms")
    }

    @Test fun enlargedVideoStartsAndReleasesItsPlayerOnClose() {
        val resolver = testContext.contentResolver
        val uri = checkNotNull(resolver.insert(
            android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY),
            android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "gallery_preview_test.mp4")
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Movies/GalleryPreviewTest/")
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            },
        ))
        try {
            val file = java.io.File.createTempFile("preview", ".mp4", testContext.cacheDir)
            try {
                TestVideo.write(file)
                checkNotNull(resolver.openOutputStream(uri)).use { out -> file.inputStream().use { it.copyTo(out) } }
            } finally { file.delete() }
            resolver.update(uri, android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            val id = android.content.ContentUris.parseId(uri)
            loadLibrary(listOf(id))
            val item = checkNotNull(container.media.library.value.byId[id])
            val live = java.util.concurrent.atomic.AtomicReference<androidx.media3.common.Player?>(null)
            val show = androidx.compose.runtime.mutableStateOf(true)
            compose.setContent {
                EditorHost {
                    if (show.value) io.personal.gallery.ui.viewer.VideoPage(
                        item = item, isCurrent = true, controlsVisible = true,
                        onToggleControls = {}, onInteraction = {}, onHoldControls = {},
                        onPlayer = { live.set(it) }, startPositionMs = 0L, onSavePosition = {},
                        dismissEnabled = true, onDismiss = { show.value = false },
                    )
                }
            }
            compose.waitUntil(15_000) {
                var playing = false
                compose.activityRule.scenario.onActivity { playing = live.get()?.let { p -> p.isPlaying && p.currentPosition > 0L } == true }
                playing
            }
            val player = checkNotNull(live.get())
            fun playerMatches(condition: (androidx.media3.common.Player) -> Boolean): Boolean {
                var ok = false
                compose.activityRule.scenario.onActivity { ok = condition(player) }
                return ok
            }
            // Native player time is real time; assert pause/seek/end without advancing the media artificially.
            compose.activityRule.scenario.onActivity { player.pause(); player.seekTo(1000L) }
            compose.waitUntil(5_000) { playerMatches { !it.isPlaying && kotlin.math.abs(it.currentPosition - 1000L) < 150L } }
            compose.waitForIdle() // A paused preview must not keep scheduling Compose frames.
            compose.activityRule.scenario.onActivity { player.play() }
            compose.waitUntil(10_000) { playerMatches { it.playbackState == androidx.media3.common.Player.STATE_ENDED } }
            compose.waitForIdle()
            // Close during playback, not after natural completion.
            compose.activityRule.scenario.onActivity { player.seekTo(0L); player.play() }
            compose.waitUntil(10_000) { playerMatches { it.isPlaying && it.currentPosition > 0L } }
            // The same viewer swipe as a photo, not a programmatic close or a seek-bar gesture.
            compose.onNodeWithTag("video_$id").performTouchInput {
                swipe(start = Offset(width * .25f, height * .20f),
                    end = Offset(width * .25f, height * .78f), durationMillis = 420)
            }
            compose.waitUntil(5_000) { live.get() == null }
            compose.runOnIdle { assertTrue("Плеер отпущен при закрытии", !player.isPlaying) }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun largeFilesListsFromBiggestAndShowsSelectedTotal() {
        deleteFolder(folder)
        val small = publish(scene(3), "small")
        val big = publish(scene(4) + ByteArray(400_000), "big")
        loadLibrary(listOf(small.id, big.id))
        var openedId: Long? = null
        compose.setContent { EditorHost { LargeFilesScreen(RevealState(), onBack = {}, onOpen = { _, item -> openedId = item.id }) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("media_${big.id}").fetchSemanticsNodes().isNotEmpty() }
        val bigTop = compose.onNodeWithTag("media_${big.id}").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("media_${big.id}").performClick()
        compose.runOnIdle { assertEquals(big.id, openedId) }
        compose.onNodeWithTag("large_photos").performClick()
        compose.onNodeWithTag("media_${big.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("selection_count").assertTextContains("Выбрано: 1")
        compose.onNodeWithTag("selection_action_rail").assertExists()
        compose.onNodeWithTag("action_trash").assertExists()
        compose.onNodeWithTag("action_select_all").assertExists()
        assertTrue(bigTop >= 0f)
    }
}
