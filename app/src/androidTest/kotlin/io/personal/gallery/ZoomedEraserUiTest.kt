package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoViewportKey
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Owner's report 30.10.2026: removing while zoomed in kept showing the object; after zooming out it was gone.
 * The zoomed (high-resolution) view must show the removal as soon as it is applied.
 */
@RunWith(AndroidJUnit4::class)
class ZoomedEraserUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = "Pictures/ZoomedEraserUiTest/"

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun viewport(): PhotoViewport = compose.onNodeWithTag("editor_viewport").fetchSemanticsNode().config[PhotoViewportKey]
    private fun waitRendered(expected: PhotoEditState) {
        compose.waitUntil(60_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                it.config[PhotoRenderedStateKey].annotations == expected.annotations
            }
        }
    }

    /** Mean green level in a square of [half] px around the centre of the viewport capture. */
    private fun centreLevel(half: Int): Double {
        val image = compose.onNodeWithTag("editor_viewport").captureToImage().toPixelMap()
        var sum = 0.0
        var n = 0
        for (y in image.height / 2 - half until image.height / 2 + half) for (x in image.width / 2 - half until image.width / 2 + half) {
            sum += Color.green(image[x, y].toArgb()); n++
        }
        return sum / n
    }

    @Test fun removalWhileZoomedIsVisibleInTheZoomedView() = checkRemoval(auto = false)

    @Test fun largeAutoSelectedObjectWhileZoomedIsActuallyRemoved() = checkRemoval(auto = true)

    private fun checkRemoval(auto: Boolean) {
        val w = 3000
        val h = 2000
        val random = Random(9)
        val px = IntArray(w * h) { val v = 200 + random.nextInt(-6, 7); Color.rgb(v, v, v - 10) }
        val image = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        val halfW = if (auto) 600f else 60f
        val halfH = if (auto) 500f else 30f
        Canvas(image).drawRect(w / 2f - halfW, h / 2f - halfH, w / 2f + halfW, h / 2f + halfH,
            Paint().apply { color = Color.rgb(25, 25, 30) })
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        image.recycle()
        val (item, _) = publishFixture(bytes, "zoomed_${System.nanoTime()}.jpg", "image/jpeg", folder, w, h)
        compose.setContent { EditorHost { PhotoEditorScreen(item) {} } }
        waitRendered(PhotoEditState())
        compose.onNodeWithTag("tool_Убрать").performScrollTo().performClick()
        if (!auto) compose.manualMask()
        val canvas = compose.onNodeWithTag("editor_canvas")
        canvas.performTouchInput {
            val d = minOf(width, height) / 10f
            down(0, center + Offset(-d, 0f))
            down(1, center + Offset(d, 0f))
            for (i in 1..12) {
                moveTo(0, center + Offset(-d * (1 + i / 4f), 0f), delayMillis = 20)
                moveTo(1, center + Offset(d * (1 + i / 4f), 0f), delayMillis = 20)
            }
            up(0)
            up(1)
        }
        assertTrue("Zoom did not apply: ${viewport()}", viewport().zoom > 2.5f)
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("editor_detail").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val before = centreLevel(12)
        assertTrue("Fixture object is not visible in the zoomed view: $before", before < 90)

        if (auto) {
            // Let the debounced visible-region request catch up with the final pinch position.
            compose.mainClock.advanceTimeBy(500)
            canvas.performTouchInput { click(center) }
            compose.waitUntil(180_000) { state().maskStrokes.any { it.fill } }
            val selected = state().maskStrokes.filter { it.fill }.flatMap { it.points }
            assertTrue("Selection must include the whole object beyond the zoomed fragment: " +
                "${selected.minOf { it.x }}..${selected.maxOf { it.x }}, ${selected.minOf { it.y }}..${selected.maxOf { it.y }}",
                selected.minOf { it.x } < .38f && selected.maxOf { it.x } > .62f)
        } else canvas.performTouchInput {
            val from = center + Offset(-width * .2f, 0f)
            val to = center + Offset(width * .2f, 0f)
            down(from)
            for (i in 1..12) moveTo(from + (to - from) * (i / 12f), delayMillis = 20)
            up()
        }
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(180_000) { state().annotations.filterIsInstance<Annotation.Inpaint>().size == 1 }
        val removed = state()
        waitRendered(removed)
        // The zoomed view must not keep the object: wait for the high-resolution layer of the new state.
        var after = before
        compose.waitUntil(30_000) {
            compose.waitForIdle()
            after = centreLevel(12)
            after > 150
        }
        Log.i("ZoomedEraserUiTest", "zoomed centre before $before, after $after, viewport ${viewport()}")
        logShot("zoomed_removal", compose.onNodeWithTag("editor_viewport").captureToImage().let {
            val map = it.toPixelMap()
            Bitmap.createBitmap(IntArray(map.width * map.height) { i -> map[i % map.width, i / map.width].toArgb() },
                map.width, map.height, Bitmap.Config.ARGB_8888)
        })
        // Undo restores the object in the high-resolution layer; redo removes it again.
        compose.onNodeWithTag("editor_undo").performClick()
        waitRendered(PhotoEditState())
        compose.waitUntil(30_000) { centreLevel(12) < 90 }
        compose.onNodeWithTag("editor_redo").performClick()
        waitRendered(removed)
        compose.waitUntil(30_000) { centreLevel(12) > 150 }
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Выйти без сохранения?").assertIsDisplayed()
    }
}
