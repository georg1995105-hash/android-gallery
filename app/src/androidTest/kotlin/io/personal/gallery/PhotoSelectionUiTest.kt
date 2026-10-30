package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.ui.editor.photo.PhotoDetectingKey
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Real editor gestures while SAM is busy: no dropped objects or overwritten manual corrections. */
@RunWith(AndroidJUnit4::class)
class PhotoSelectionUiTest {
    @get:Rule(order = 0) val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val folder = "Pictures/PhotoSelectionUiTest/"

    @Before fun open() {
        val image = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        Canvas(image).apply {
            drawColor(Color.LTGRAY)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = Color.BLACK
            drawCircle(180f, 200f, 45f, p)
            p.color = Color.rgb(160, 30, 40)
            drawCircle(420f, 200f, 45f, p)
        }
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val item = publishFixture(bytes, "selection_${System.nanoTime()}.png", "image/png", folder, 600, 400).first
        compose.setContent { EditorHost { PhotoEditorScreen(item) {} } }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Убрать").performScrollTo().performClick()
    }

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(folder)
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun waitDetection() = compose.waitUntil(90_000) {
        !compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoDetectingKey]
    }
    private fun point(x: Float): Offset {
        val canvas = compose.onNodeWithTag("editor_canvas").fetchSemanticsNode()
        val imageWidth = minOf(canvas.size.width.toFloat(), canvas.size.height * 1.5f)
        return Offset(canvas.size.width / 2f + imageWidth * (x - .5f), canvas.size.height / 2f)
    }

    @Test fun rapidTapsSelectBothObjectsAndLateContoursRespectManualErasure() {
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        val left = point(.3f)
        val right = point(.7f)
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            click(left)
            advanceEventTime(30)
            click(right)
        }
        compose.onNodeWithTag("toggle_Ластик").performClick()
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(left) }
        waitDetection()
        val strokes = state().maskStrokes
        val outlines = strokes.filter { it.fill }
        assertTrue("First tap was lost", outlines.any { it.points.any { p -> p.x < .4f } })
        assertTrue("Second tap was lost", outlines.any { it.points.any { p -> p.x > .6f } })
        val mask = PhotoRenderer.modelMask(strokes, NRect(0f, 0f, 1f, 1f), 600, 400, 512)
        try {
            val alpha = ByteBuffer.allocate(mask.rowBytes * mask.height).also { mask.copyPixelsToBuffer(it) }
            assertEquals("Late detection repainted the erased point", 0, alpha.get(256 * mask.rowBytes + 154).toInt() and 255)
            assertTrue("Other object was not selected", (alpha.get(256 * mask.rowBytes + 358).toInt() and 255) > 127)
        } finally { mask.recycle() }
    }

    @Test fun switchingAutoOffKeepsManualMaskAndRemovalStillWorks() {
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        val left = point(.3f)
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(left) }
        compose.onNodeWithTag("remove_manual").performClick()
        val switched = state()
        waitDetection()
        assertTrue(state().maskStrokes.any { !it.erase && !it.fill })
        assertEquals("Auto selection arrived after being disabled", switched.maskStrokes, state().maskStrokes)
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(120_000) { state().annotations.isNotEmpty() }
        assertTrue(state().maskStrokes.isEmpty())
    }

    @Test fun selectionCompletingDuringNextStrokeDoesNotCancelThatGesture() {
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        val left = point(.3f)
        val right = point(.7f)
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(left) }
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            down(right - Offset(10f, 0f))
            moveTo(right)
        }
        compose.waitUntil(90_000) { state().maskStrokes.any { it.fill } }
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            moveTo(right + Offset(10f, 0f))
            up()
        }
        waitDetection()
        val manual = state().maskStrokes.filter { !it.fill && !it.erase }
        assertEquals("Background selection cancelled the held stroke", 2, manual.size)
        assertTrue(manual.last().points.size >= 2)
    }

    @Test fun undoWhileDetectionIsPendingDoesNotRestoreSelection() {
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        val left = point(.3f)
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(left) }
        compose.onNodeWithTag("editor_undo").performClick()
        waitDetection()
        assertTrue("Undone selection came back", state().maskStrokes.isEmpty())
    }

    @Test fun manualSelectionIsExplicitAndDoesNotLaunchObjectDetection() {
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        compose.onNodeWithTag("remove_manual").performClick()
        compose.onNodeWithTag("remove_auto").assertIsNotSelected()
        compose.onNodeWithTag("remove_manual").assertIsSelected()
        val left = point(.3f)
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(left) }
        assertFalse(compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoDetectingKey])
        assertEquals(1,state().maskStrokes.size)
        assertFalse(state().maskStrokes.single().fill)
        val slider=compose.onNodeWithTag("remove_width")
        val minimum=with(compose.density) {80.dp.toPx()}
        assertTrue("Brush slider was squeezed by other controls",slider.fetchSemanticsNode().boundsInRoot.width>=minimum)
        val previousWidth=state().maskStrokes.single().width
        slider.performTouchInput {
            down(Offset(width*.15f,height/2f));moveTo(Offset(width*.9f,height/2f),delayMillis=150);up()
        }
        val right=point(.7f)
        compose.onNodeWithTag("editor_canvas").performTouchInput {click(right)}
        assertTrue("Changing the slider did not change the real brush",state().maskStrokes.last().width>previousWidth*2)
        logShot("photo_manual_controls",compose.onRoot().captureToImage().asAndroidBitmap(),640)
        compose.runOnUiThread {compose.activity.onBackPressedDispatcher.onBackPressed()}
        compose.onNodeWithText("Выйти без сохранения?").assertExists()
        compose.onNodeWithText("Остаться").performClick()
        assertEquals(2,state().maskStrokes.size)
    }
}
