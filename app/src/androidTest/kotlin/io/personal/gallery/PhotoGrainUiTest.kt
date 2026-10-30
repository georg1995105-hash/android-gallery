package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoExportFormat
import io.personal.gallery.ui.editor.photo.PhotoExporter
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt
import kotlin.random.Random

/** The actual control, history and lossless output must all use the chosen texture amount. */
@RunWith(AndroidJUnit4::class)
class PhotoGrainUiTest {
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

    private fun fixture(): Pair<io.personal.gallery.core.MediaItem, Uri> {
        deleteFolder(FOLDER)
        val random = Random(37)
        val pixels = IntArray(SIZE * SIZE) {
            val v = 96 + random.nextInt(-6, 7)
            Color.rgb(v, v, v)
        }
        val image = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        image.setPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        Canvas(image).drawRect(252f, 252f, 260f, 260f, Paint().apply { color = Color.BLACK })
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        return publishFixture(bytes, "grain_${System.nanoTime()}.png", "image/png", FOLDER, SIZE, SIZE)
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun waitRendered(expected: PhotoEditState) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                val shown = it.config[PhotoRenderedStateKey]
                shown.annotations == expected.annotations && shown.crop == expected.crop
            }
        }
    }

    @Test fun grainSliderChangesCompletedRemovalInOneUndoStepAndSavesCopy() {
        val (item, uri) = fixture()
        val originalBytes = testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        var savedId: Long? = null
        compose.setContent { EditorHost { PhotoEditorScreen(item) { savedId = it } } }
        waitRendered(PhotoEditState())
        compose.onNodeWithTag("tool_Убрать").performClick()
        compose.manualMask()
        compose.onNodeWithTag("remove_width").performSemanticsAction(SemanticsActions.SetProgress) { it(.12f) }
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(center) }
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(120_000) { state().annotations.filterIsInstance<Annotation.Inpaint>().size == 1 }
        val automatic = state()
        waitRendered(automatic)
        assertEquals(1f, (automatic.annotations.single() as Annotation.Inpaint).grainAmount, 0f)
        val sliderBounds = compose.onNodeWithTag("remove_grain").fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        assertTrue("Grain slider is narrower than 80dp: ${sliderBounds.width / density}", sliderBounds.width >= 80f * density)

        // Several move events must form one history step, without invoking the model again.
        compose.onNodeWithTag("remove_grain").performTouchInput {
            down(center)
            moveTo(Offset(width * .8f, height / 2f), delayMillis = 60)
            moveTo(Offset(width * .3f, height / 2f), delayMillis = 60)
            moveTo(Offset(0f, height / 2f), delayMillis = 60)
            up()
        }
        val off = state()
        assertEquals(0f, (off.annotations.single() as Annotation.Inpaint).grainAmount, .01f)
        assertEquals("Texture control replaced the model result", (automatic.annotations.single() as Annotation.Inpaint).patchKey,
            (off.annotations.single() as Annotation.Inpaint).patchKey)
        waitRendered(off)
        val offBounds = compose.onNodeWithTag("remove_grain").fetchSemanticsNode().boundsInRoot
        assertEquals("Switching to ‘off’ moves the slider", sliderBounds.left, offBounds.left, 1f)
        assertEquals("Switching to ‘off’ changes the slider width", sliderBounds.width, offBounds.width, 1f)
        val offPixels = compose.onNodeWithTag("editor_preview").captureToImage().toPixelMap()
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals("Dragging the slider created multiple Undo steps", automatic, state())
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(off, state())

        compose.onNodeWithTag("remove_grain").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        val strong = state()
        assertEquals(2f, (strong.annotations.single() as Annotation.Inpaint).grainAmount, .01f)
        waitRendered(strong)
        val strongBounds = compose.onNodeWithTag("remove_grain").fetchSemanticsNode().boundsInRoot
        assertEquals("Showing a percentage moves the slider", sliderBounds.left, strongBounds.left, 1f)
        assertEquals("Showing a percentage changes the slider width", sliderBounds.width, strongBounds.width, 1f)
        val strongPixels = compose.onNodeWithTag("editor_preview").captureToImage().toPixelMap()
        var different = 0
        for (y in 0 until offPixels.height) for (x in 0 until offPixels.width) {
            if (offPixels[x, y].toArgb() != strongPixels[x, y].toArgb()) different++
        }
        assertTrue("The slider changes metadata but not visible texture: $different pixels", different > 20)
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(off, state())
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(strong, state())
        waitRendered(strong)

        // Undo changes the displayed amount to 0 while the last control interaction was 2.
        // A new removal must inherit that visible value, rather than the stale tool setting.
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(off, state())
        waitRendered(off)
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            val side = minOf(width, height).toFloat()
            click(center + Offset(side * .22f, 0f))
        }
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(120_000) { state().annotations.filterIsInstance<Annotation.Inpaint>().size == 2 }
        val inherited = state().annotations.filterIsInstance<Annotation.Inpaint>()
        assertEquals("New removal inherited a hidden amount after Undo", 0f, inherited.last().grainAmount, 0f)
        assertEquals("New removal changed the prior patch", off.annotations.single(), inherited.first())
        waitRendered(state())
        // Return to the original mask/result before the independent save checks below.
        compose.onNodeWithTag("editor_undo").performClick()
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(off, state())
        compose.onNodeWithTag("remove_grain").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        assertEquals(strong, state())
        waitRendered(strong)

        compose.onNodeWithTag("editor_save").performClick()
        compose.onNodeWithTag("export_confirm").performClick()
        compose.waitUntil(30_000) { savedId != null }
        val saved = read(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, savedId!!))
        val original = read(uri)
        var outside = 0
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            // The visible brush is centred at 256 with radius 30.72; leave an independent 3px margin.
            if (x !in 222..290 || y !in 222..290) {
                assertEquals("Saved copy changed an unselected pixel $x,$y", original.getPixel(x, y), saved.getPixel(x, y))
                outside++
            }
        }
        assertTrue(outside > SIZE * SIZE * .98)
        assertArrayEquals(originalBytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        original.recycle(); saved.recycle()
    }

    @Test fun grainAmountsProduceMatchingPngExportsAndPreserveEveryPixelOutsideMask() {
        val (item, uri) = fixture()
        val original = read(uri)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        val patch = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(96, 96, 96)) }
        val mask = MaskStroke(listOf(NPoint(.4f, .4f), NPoint(.6f, .4f), NPoint(.6f, .6f), NPoint(.4f, .6f)),
            0f, false, fill = true, exact = true)
        val automatic = Annotation.Inpaint(NRect.FULL, listOf(mask), "grain-export", feather = false)
        val patches = mapOf(automatic.patchKey to patch)
        val sds = mutableListOf<Double>()
        try {
            for (amount in listOf(0f, 1f, 2f)) {
                val edit = PhotoEditState(annotations = listOf(automatic.copy(grainAmount = amount)))
                val expected = PhotoRenderer.composite(original, edit.annotations, SIZE, SIZE, scale = 1f, patches = patches)
                val id = runBlocking { PhotoExporter.export(testContext, item, source, edit, 1f, patches, PhotoExportFormat.PNG) }
                val output = read(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id))
                try {
                    assertTrue("PNG does not match texture amount $amount", output.sameAs(expected))
                    var count = 0
                    var sum = 0.0
                    var squares = 0.0
                    for (y in 0 until SIZE) for (x in 0 until SIZE) {
                        // Pixel centres inside [.4,.6]² are exactly columns/rows 205..306.
                        if (x !in 205..306 || y !in 205..306) {
                            assertEquals("Texture $amount changed unselected $x,$y", original.getPixel(x, y), output.getPixel(x, y))
                        }
                        if (x in 210..300 && y in 210..300) {
                            val delta = Color.red(output.getPixel(x, y)) - 96.0
                            sum += delta; squares += delta * delta; count++
                        }
                    }
                    assertTrue("Texture amount $amount darkens the surface", kotlin.math.abs(sum / count) < .25)
                    sds += sqrt(squares / count)
                } finally { expected.recycle(); output.recycle() }
            }
            assertEquals("Off must leave a completely smooth patch", 0.0, sds[0], 0.0)
            assertTrue("Automatic texture was not added: $sds", sds[1] > 1)
            assertTrue("Maximum must raise texture without another model run: $sds", sds[2] / sds[1] in 1.8..2.2)
        } finally { original.recycle(); source.preview.recycle(); patch.recycle() }
    }

    private fun read(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(testContext.contentResolver, uri)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    private companion object {
        const val SIZE = 512
        const val FOLDER = "Pictures/PhotoGrainUiTest/"
    }
}
