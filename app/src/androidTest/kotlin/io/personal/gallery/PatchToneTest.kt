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
            val info = "background ${bg.toList()}, patch ${patchTone.toList()} (${result.patch.width}x${result.patch.height}, " +
                "region $r, feather ${a.feather}, spread ${a.spread}, margin ${a.margin.size}, model ${result.modelMs} ms), " +
                "composite ${fullTone.toList()}, without texture ${flatTone.toList()}, zoomed ${detailTone?.toList()}"
            Log.i("PatchToneTest", info)
            for (tone in listOfNotNull(patchTone, fullTone, flatTone, detailTone)) {
                for (c in 0..2) assertTrue("Fill tone ${tone.toList()} differs: $info", abs(tone[c] - bg[c]) <= 4)
            }
            detail?.bitmap?.recycle(); full.recycle(); flat.recycle(); result.patch.recycle()
        }
        decoded.recycle(); source.preview.recycle()
    }

    /** The model itself on this device: a 512 window of fine noise with a band hole keeps its tone. */
    @Test fun modelKeepsToneOnNoise() {
        val random = Random(9)
        val px = IntArray(512 * 512) { val v = 200 + random.nextInt(-6, 7); Color.rgb(v, v, v - 10) }
        val image = Bitmap.createBitmap(px, 512, 512, Bitmap.Config.ARGB_8888)
        val bytes = java.nio.ByteBuffer.allocate(512 * 512)
        for (y in 196 until 316) for (x in 100 until 412) bytes.put(y * 512 + x, 255.toByte())
        val mask = Bitmap.createBitmap(512, 512, Bitmap.Config.ALPHA_8).also { it.copyPixelsFromBuffer(bytes) }
        LamaInpainter(testContext).use { model ->
            val out = model.inpaint(image, mask)
            val fill = mean(out, Rect(110, 206, 402, 306))
            val info = "model on noise: fill ${fill.toList()}, surface ${model.lastSurfaceComplete}, ${model.lastRunMs} ms"
            Log.i("PatchToneTest", info)
            assertTrue(info, abs(fill[0] - 200) <= 4 && abs(fill[2] - 190) <= 4)
            out.recycle()
        }
        image.recycle(); mask.recycle()
    }

    /** The exact first window of the tiled path, straight through the model: separates the model from the tiling code. */
    @Test fun tiledWindowThroughModel() {
        val w = 3000
        val h = 2000
        val random = Random(9)
        val px = IntArray(w * h) { val v = 200 + random.nextInt(-6, 7); Color.rgb(v, v, v - 10) }
        val image = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        Canvas(image).drawRect(w / 2f - 60, h / 2f - 30, w / 2f + 60, h / 2f + 30, Paint().apply { color = Color.rgb(25, 25, 30) })
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        image.recycle()
        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val x0 = (0.37733334f * w).toInt(); val y0 = (0.372f * h).toInt()
        val window = Bitmap.createBitmap(decoded, x0 + 30, y0, 512, 512)
        val mask = java.nio.ByteBuffer.allocate(512 * 512)
        val r = 45f + 14.04f
        val ax = 0.45f * w - x0 - 30; val bx = 0.55f * w - x0 - 30; val cy = 0.5f * h - y0
        for (y in 0 until 512) for (x in 0 until 512) {
            val tx = x.coerceIn(ax.toInt(), bx.toInt()).toFloat()
            if ((x - tx) * (x - tx) + (y - cy) * (y - cy) <= r * r) mask.put(y * 512 + x, 255.toByte())
        }
        val alpha = Bitmap.createBitmap(512, 512, Bitmap.Config.ALPHA_8).also { it.copyPixelsFromBuffer(mask) }
        val pixels = IntArray(512 * 512).also { window.getPixels(it, 0, 512, 0, 0, 512, 512) }
        val copied = Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
        LamaInpainter(testContext).use { model ->
            val direct = model.inpaint(window, alpha)
            val viaArray = model.inpaint(copied, alpha)
            val area = Rect((1450 - x0 - 30), 975 - y0, (1550 - x0 - 30), 1025 - y0)
            val info = "tiled window: direct ${mean(direct, area).toList()}, via int array ${mean(viaArray, area).toList()}, " +
                "input object ${mean(window, area).toList()}, config ${window.config} ${window.colorSpace?.name}"
            Log.i("PatchToneTest", info)
            assertTrue(info, abs(mean(direct, area)[0] - 200) <= 4)
            direct.recycle(); viaArray.recycle()
        }
        window.recycle(); copied.recycle(); alpha.recycle(); decoded.recycle()
    }
}
