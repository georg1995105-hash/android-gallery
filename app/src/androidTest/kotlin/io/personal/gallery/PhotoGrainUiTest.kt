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
import androidx.compose.ui.test.performScrollTo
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

    @Test fun eraserPanelHasNoSeparateTextureSlider() {
        // The fill texture is automatic; whole-photo grain lives in the separate «Зерно» tool.
        val (item, _) = fixture()
        compose.setContent { EditorHost { PhotoEditorScreen(item) {} } }
        waitRendered(PhotoEditState())
        compose.onNodeWithTag("tool_Убрать").performClick()
        assertTrue(compose.onAllNodesWithTag("remove_grain").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("tool_Зерно").performScrollTo().performClick()
        compose.onNodeWithTag("film_grain").assertExists()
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
