package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/** The separate «Зерно» tool grains the whole photo: one Undo step per gesture, the same pattern in the saved copy. */
@RunWith(AndroidJUnit4::class)
class FilmGrainUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        deleteFolder(FOLDER)
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun waitRendered(expected: PhotoEditState) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                it.config[PhotoRenderedStateKey].annotations == expected.annotations
            }
        }
    }

    private fun sd(bitmap: Bitmap, base: Int): Double {
        var sum = 0.0
        var squares = 0.0
        var n = 0
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            val d = Color.green(bitmap.getPixel(x, y)) - base.toDouble()
            sum += d; squares += d * d; n++
        }
        val mean = sum / n
        return sqrt(squares / n - mean * mean)
    }

    @Test fun grainToolGrainsWholePhotoInOneUndoStepAndSavesSamePattern() {
        deleteFolder(FOLDER)
        val image = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(128, 128, 128)) }
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val (item, uri) = publishFixture(bytes, "film_grain_${System.nanoTime()}.png", "image/png", FOLDER, SIZE, SIZE)
        var savedId: Long? = null
        compose.setContent { EditorHost { PhotoEditorScreen(item) { savedId = it } } }
        waitRendered(PhotoEditState())

        compose.onNodeWithTag("tool_Зерно").performScrollTo().performClick()
        compose.onNodeWithTag("film_grain").performTouchInput {
            down(Offset(0f, height / 2f))
            moveTo(Offset(width * .4f, height / 2f), delayMillis = 60)
            moveTo(Offset(width * .9f, height / 2f), delayMillis = 60)
            moveTo(Offset(width.toFloat(), height / 2f), delayMillis = 60)
            up()
        }
        val grained = state()
        val grain = grained.annotations.filterIsInstance<Annotation.FilmGrain>()
        assertEquals("One grain setting expected: ${grained.annotations}", 1, grain.size)
        assertTrue("Slider did not reach a strong amount: ${grain.single().amount}", grain.single().amount > .9f)
        waitRendered(grained)
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals("Dragging the grain slider created multiple Undo steps", PhotoEditState(), state())
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(grained, state())
        waitRendered(grained)

        compose.onNodeWithTag("editor_save").performClick()
        compose.onNodeWithTag("export_confirm").performClick()
        compose.waitUntil(30_000) { savedId != null }
        val saved = read(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, savedId!!))
        val original = read(uri)
        val expected = PhotoRenderer.composite(original, grained.annotations, SIZE, SIZE, scale = 1f)
        try {
            assertTrue("Saved copy differs from the rendered grain pattern", saved.sameAs(expected))
            val spread = sd(saved, 128)
            assertTrue("Whole-photo grain is not visible in the saved copy: sd $spread", spread > 8)
            // Every quadrant is grained, not only an erased area.
            for ((qx, qy) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)) {
                val quarter = Bitmap.createBitmap(saved, qx * SIZE / 2, qy * SIZE / 2, SIZE / 2, SIZE / 2)
                assertTrue("Quadrant $qx,$qy has no grain", sd(quarter, 128) > 8)
                quarter.recycle()
            }
            logShot("film_grain_saved", saved)
        } finally { saved.recycle(); original.recycle(); expected.recycle() }
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    private fun read(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(testContext.contentResolver, uri)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    private companion object {
        const val SIZE = 512
        const val FOLDER = "Pictures/FilmGrainUiTest/"
    }
}
