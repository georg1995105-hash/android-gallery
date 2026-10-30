package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoDetailPreview
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.random.Random

/** The filled area must keep the surrounding tone in the model patch, the full composite and the zoomed view. */
@RunWith(AndroidJUnit4::class)
class PatchToneTest {
    private val folder = "Pictures/PatchToneTest/"
    @After fun cleanup() = deleteFolder(folder)

    private fun mean(b: Bitmap, r: Rect): DoubleArray {
        val s = DoubleArray(3); var n = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val c = b.getPixel(x, y); s[0] += Color.red(c); s[1] += Color.green(c); s[2] += Color.blue(c); n++
        }
        return DoubleArray(3) { s[it] / n }
    }

    @Test fun filledAreaKeepsSurroundingTone() {
        val w = 3000
        val h = 2000
        val random = Random(9)
        val px = IntArray(w * h) { val v = 200 + random.nextInt(-6, 7); Color.rgb(v, v, v - 10) }
        val image = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        Canvas(image).drawRect(w / 2f - 60, h / 2f - 30, w / 2f + 60, h / 2f + 30, Paint().apply { color = Color.rgb(25, 25, 30) })
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        image.recycle()
        val (item, uri) = publishFixture(bytes, "tone_${System.nanoTime()}.jpg", "image/jpeg", folder, w, h)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val stroke = MaskStroke(listOf(NPoint(.45f, .5f), NPoint(.55f, .5f)), .03f, false)
        val inside = Rect(w / 2 - 50, h / 2 - 25, w / 2 + 50, h / 2 + 25)
        val beside = Rect(w / 2 - 50, h / 2 - 200, w / 2 + 50, h / 2 - 150)
        LamaInpainter(testContext).use { model ->
            val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), listOf(stroke), model)
            val a = result.annotation
            val r = a.region
            // Patch tone at the object's place (patch covers the region).
            val pr = Rect(((inside.left / w.toFloat() - r.left) / r.width * result.patch.width).toInt(),
                ((inside.top / h.toFloat() - r.top) / r.height * result.patch.height).toInt(),
                ((inside.right / w.toFloat() - r.left) / r.width * result.patch.width).toInt(),
                ((inside.bottom / h.toFloat() - r.top) / r.height * result.patch.height).toInt())
            val patchTone = mean(result.patch, pr)
            val patches = mapOf(a.patchKey to result.patch)
            val full = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888, true), listOf(a), w, h, scale = 1f, patches = patches)
            val flat = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888, true), listOf(a.copy(grainAmount = 0f)), w, h, scale = 1f, patches = patches)
            val bg = mean(decoded, beside)
            val fullTone = mean(full, inside)
            val flatTone = mean(flat, inside)
            val detail = PhotoDetailPreview.read(testContext, uri, source, PhotoEditState(annotations = listOf(a)),
                PhotoViewport(zoom = 4f), 1080f, 1800f, patches)
            val detailTone = detail?.let { d ->
                val k = d.bitmap.width.toFloat() / d.region.width()
                mean(d.bitmap, Rect(((inside.left - d.region.left) * k).toInt(), ((inside.top - d.region.top) * k).toInt(),
                    ((inside.right - d.region.left) * k).toInt(), ((inside.bottom - d.region.top) * k).toInt()))
            }
            Log.i("PatchToneTest", "background ${bg.toList()}, patch ${patchTone.toList()} (${result.patch.width}x${result.patch.height}, " +
                "region $r, feather ${a.feather}, spread ${a.spread}, margin ${a.margin.size}, model ${result.modelMs} ms), " +
                "composite ${fullTone.toList()}, without texture ${flatTone.toList()}, zoomed ${detailTone?.toList()}")
            for (tone in listOfNotNull(patchTone, fullTone, flatTone, detailTone)) {
                for (c in 0..2) assertTrue("Fill tone ${tone.toList()} differs from background ${bg.toList()}", abs(tone[c] - bg[c]) <= 4)
            }
            detail?.bitmap?.recycle(); full.recycle(); flat.recycle(); result.patch.recycle()
        }
        decoded.recycle(); source.preview.recycle()
    }
}
