package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.random.Random

/**
 * Owner's report 30.10.2026: a caption with a dark outline over a textured photo left the outline behind
 * («центры букв исчезали, а обводка оставалась»). The brush covers the letters' middle, not their whole outline.
 */
@RunWith(AndroidJUnit4::class)
class EraserOutlineTest {
    private val folder = "Pictures/EraserOutlineTest/"
    @After fun cleanup() = deleteFolder(folder)

    private fun texture(w: Int, h: Int): Bitmap {
        val random = Random(11)
        val px = IntArray(w * h) {
            val x = it % w
            val y = it / w
            val v = 150 + (40 * x / w) - (20 * y / h) + random.nextInt(-9, 10)
            Color.rgb(v + 12, v + 6, v - 6)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
    }

    @Test fun outlinedCaptionOnTextureLeavesNoOutline() {
        val w = 900
        val h = 600
        val clean = texture(w, h)
        val text = clean.copy(Bitmap.Config.ARGB_8888, true)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 56f; typeface = Typeface.DEFAULT_BOLD }
        val caption = "особо не напрягайся"
        val left = (w - paint.measureText(caption)) / 2
        val baseline = 330f
        Canvas(text).apply {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 8f; paint.color = Color.rgb(60, 30, 30)
            drawText(caption, left, baseline, paint)
            paint.style = Paint.Style.FILL; paint.color = Color.rgb(225, 70, 75)
            drawText(caption, left, baseline, paint)
        }
        val bytes = ByteArrayOutputStream().also { text.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        val (item, uri) = publishFixture(bytes, "outline_${System.nanoTime()}.jpg", "image/jpeg", folder, w, h)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        // Text pixels: where the caption differs clearly from the clean texture (fill and outline).
        val outline = BooleanArray(w * h)
        var letters = 0
        for (y in 0 until h) for (x in 0 until w) {
            val a = text.getPixel(x, y)
            val b = clean.getPixel(x, y)
            if (abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b)) > 90) {
                letters++
                if (Color.red(a) < 120) outline[y * w + x] = true
            }
        }
        // An ordinary brush through the middle of the line: about two thirds of the letter height.
        val stroke = MaskStroke(listOf(NPoint((left + 10) / w, (baseline - 20) / h), NPoint((w - left - 10) / w, (baseline - 20) / h)),
            38f / w, false)
        LamaInpainter(testContext).use { model ->
            val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), listOf(stroke), model)
            val patches = mapOf(result.annotation.patchKey to result.patch)
            val now = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888, true), listOf(result.annotation), w, h,
                scale = 1f, patches = patches)
            // The same model result with the previous compositing (selection only, region-sized blur).
            val previous = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888, true),
                listOf(result.annotation.copy(margin = emptyList(), spread = 0f)), w, h, scale = 1f, patches = patches)
            fun residue(out: Bitmap): Int {
                var dark = 0
                for (i in outline.indices) if (outline[i]) {
                    val c = out.getPixel(i % w, i / w)
                    val ref = clean.getPixel(i % w, i / w)
                    if (Color.green(ref) - Color.green(c) > 45) dark++
                }
                return dark
            }
            val total = outline.count { it }
            val nowDark = residue(now)
            val oldDark = residue(previous)
            Log.i("EraserOutlineTest", "letters $letters px, outline $total px: dark residue now $nowDark, previous compositing $oldDark; " +
                "region ${result.annotation.region}, model ${result.modelMs} ms, total ${result.totalMs} ms")
            val sheet = Bitmap.createBitmap(w, h * 3, Bitmap.Config.ARGB_8888)
            Canvas(sheet).apply { drawBitmap(decoded, 0f, 0f, null); drawBitmap(previous, 0f, h.toFloat(), null); drawBitmap(now, 0f, 2f * h, null) }
            saveQualityEvidence("outline_caption.png", sheet)
            logShot("outline_caption", sheet, maxWidth = 600)
            assertTrue("Outline remained: $nowDark of $total outline pixels stay dark", nowDark <= total / 50)
            assertTrue("New compositing is not better than the previous one: $nowDark vs $oldDark", nowDark < oldDark)
            result.patch.recycle(); now.recycle(); previous.recycle(); sheet.recycle()
        }
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        clean.recycle(); text.recycle(); decoded.recycle(); source.preview.recycle()
    }

    /**
     * Owner's report 30.10.2026 (second): a caption across a trouser leg left a light smear in the leg —
     * the model hole grew by 8–14 % of the caption length into the flat dark fabric.
     */
    @Test fun captionAcrossDarkFabricKeepsTheFabric() {
        val w = 900
        val h = 600
        val clean = texture(w, h)
        Canvas(clean).drawRect(400f, 0f, 540f, h.toFloat(), Paint().apply { color = Color.rgb(32, 34, 48) })
        val text = clean.copy(Bitmap.Config.ARGB_8888, true)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 56f; typeface = Typeface.DEFAULT_BOLD }
        val caption = "особо не напрягайся"
        val left = (w - paint.measureText(caption)) / 2
        val baseline = 330f
        Canvas(text).apply {
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 8f; paint.color = Color.rgb(60, 30, 30)
            drawText(caption, left, baseline, paint)
            paint.style = Paint.Style.FILL; paint.color = Color.rgb(225, 70, 75)
            drawText(caption, left, baseline, paint)
        }
        val bytes = ByteArrayOutputStream().also { text.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        val (item, uri) = publishFixture(bytes, "fabric_${System.nanoTime()}.jpg", "image/jpeg", folder, w, h)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val stroke = MaskStroke(listOf(NPoint((left - 6) / w, (baseline - 20) / h), NPoint((w - left + 6) / w, (baseline - 20) / h)),
            56f / w, false)
        LamaInpainter(testContext).use { model ->
            val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), listOf(stroke), model)
            val out = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888, true), listOf(result.annotation.copy(grainAmount = 0f)),
                w, h, scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch))
            fun meanGreen(x0: Int, x1: Int, y0: Int, y1: Int, b: Bitmap): Double {
                var s = 0.0; var n = 0
                for (y in y0 until y1) for (x in x0 until x1) { s += Color.green(b.getPixel(x, y)); n++ }
                return s / n
            }
            // Inside the fabric where the caption was, and the texture right beside the fabric edge.
            val fabric = meanGreen(415, 525, 290, 335, out) - meanGreen(415, 525, 290, 335, clean)
            val floor = meanGreen(330, 390, 290, 335, out) - meanGreen(330, 390, 290, 335, clean)
            Log.i("EraserOutlineTest", "fabric: mean error inside ${"%.1f".format(fabric)}, beside ${"%.1f".format(floor)}; " +
                "model ${result.modelMs} ms, total ${result.totalMs} ms, region ${result.annotation.region}")
            val sheet = Bitmap.createBitmap(w, h * 2, Bitmap.Config.ARGB_8888)
            Canvas(sheet).apply { drawBitmap(decoded, 0f, 0f, null); drawBitmap(out, 0f, h.toFloat(), null) }
            saveQualityEvidence("caption_fabric.png", sheet)
            logShot("caption_fabric", sheet, maxWidth = 600)
            assertTrue("The fabric under the caption turned into a light smear: $fabric", abs(fabric) <= 20)
            assertTrue("The texture beside the fabric changed tone: $floor", abs(floor) <= 20)
            result.patch.recycle(); out.recycle(); sheet.recycle()
        }
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        clean.recycle(); text.recycle(); decoded.recycle(); source.preview.recycle()
    }
}
