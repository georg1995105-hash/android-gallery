package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoDetailPreview
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Owner's car in a mirror: a nearby protected detail surrounds the selected object. */
@RunWith(AndroidJUnit4::class)
class EraserGuardTest {
    private val folder = "Pictures/EraserGuardTest/"
    @After fun cleanup() = deleteFolder(folder)

    private fun contours(paths: List<List<NPoint>>) = paths.map { MaskStroke(it, 0f, erase = true, fill = true, exact = true) }

    @Test fun modelAndDisplayedMaskKeepTheHoleInsideProtectedFrame() {
        val size = 128
        val ring = BooleanArray(size * size) { i ->
            val x = i % size; val y = i / size
            x in 20..107 && y in 20..107 && !(x in 28..99 && y in 28..99)
        }
        val selection = MaskStroke(listOf(NPoint(.3f, .3f), NPoint(.7f, .3f), NPoint(.7f, .7f), NPoint(.3f, .7f)),
            .001f, false, fill = true)
        val old = PhotoRenderer.maskBitmap(listOf(selection) + contours(ObjectMask.outlines(ring, size, size)),
            NRect.FULL, size, size, size, size, 2f)
        val fixed = PhotoRenderer.maskBitmap(listOf(selection), NRect.FULL, size, size, size, size, 2f,
            contours(ObjectMask.boundaries(ring, size, size)))
        fun alpha(b: Bitmap, x: Int, y: Int): Int {
            val bytes = ByteBuffer.allocate(b.rowBytes * b.height).also { b.copyPixelsToBuffer(it) }
            return bytes.get(y * b.rowBytes + x).toInt() and 255
        }
        try {
            assertEquals("Old guard reproduces the cancelled selection", 0, alpha(old, 64, 64))
            assertEquals("Model must receive the selected object as a hole", 255, alpha(fixed, 64, 64))
            assertEquals("Frame stays protected", 0, alpha(fixed, 24, 64))
        } finally { old.recycle(); fixed.recycle() }
    }

    @Test fun surroundingDetailDoesNotCancelRemovalInOverviewDetailOrExportPixels() {
        val w = 1200; val h = 900
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint()
        Canvas(image).apply {
            drawColor(Color.rgb(200, 200, 190))
            paint.color = Color.rgb(35, 45, 55)
            drawRect(500f, 350f, 700f, 550f, paint)
            paint.color = Color.rgb(15, 25, 35)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f
            drawRect(420f, 270f, 780f, 630f, paint)
            // A branch reaches the dilation zone without touching the selected object.
            drawLine(420f, 450f, 493f, 450f, paint)
        }
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val (item, uri) = publishFixture(bytes, "guard_${System.nanoTime()}.png", "image/png", folder, w, h)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        val selection = MaskStroke(listOf(NPoint(500f/w, 350f/h), NPoint(700f/w, 350f/h), NPoint(700f/w, 550f/h), NPoint(500f/w, 550f/h)),
            1f / w, false, fill = true)
        LamaInpainter(testContext).use { model ->
            val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), listOf(selection), model)
            assertTrue("Fixture must exercise automatic protection", result.annotation.guard.isNotEmpty())
            val patches = mapOf(result.annotation.patchKey to result.patch)
            val state = PhotoEditState(annotations = listOf(result.annotation))
            val overview = PhotoRenderer.renderPreview(source, state, patches = patches)
            val full = PhotoRenderer.composite(image, state.annotations, w, h, scale = 1f, patches = patches)
            val detail = PhotoDetailPreview.read(testContext, uri, source, state, PhotoViewport(zoom = 4f), 600f, 600f, patches)
            try {
                assertTrue("Object still present in overview", Color.green(overview.getPixel(600, 450)) > 150)
                assertTrue("Object still present in full-resolution output", Color.green(full.getPixel(600, 450)) > 150)
                assertNotNull("Zoomed detail must be exercised", detail)
                assertTrue("Object still present in zoomed detail", Color.green(detail!!.bitmap.getPixel(detail.bitmap.width/2, detail.bitmap.height/2)) > 150)
                assertEquals("Protected frame must stay exact", image.getPixel(420, 450), full.getPixel(420, 450))
                assertArrayEquals("Original must stay byte-identical", bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                Log.i("EraserGuardTest", "protected contours ${result.annotation.guard.size}, centre ${Color.green(image.getPixel(600,450))} -> ${Color.green(full.getPixel(600,450))}")
                logShot("protected_frame_removed", full)
            } finally {
                overview.recycle(); full.recycle(); detail?.bitmap?.recycle(); result.patch.recycle()
            }
        }
        source.preview.recycle(); image.recycle()
    }

    @Test fun emptyMaskFailsBeforeModelInsteadOfReportingSuccess() {
        val image = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val mask = Bitmap.createBitmap(512, 512, Bitmap.Config.ALPHA_8)
        try {
            LamaInpainter(testContext).use { model ->
                try {
                    model.inpaint(image, mask).recycle()
                    fail("Empty selection must not produce a successful removal")
                } catch (expected: InpaintException) {
                    assertTrue(expected.message.orEmpty().contains("Выделение пустое"))
                    assertEquals(0L, model.lastRunMs)
                }
            }
        } finally { image.recycle(); mask.recycle() }
    }
}
