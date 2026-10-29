package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.ObjectSegmenter
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.max

/**
 * Как на фото владельца: светящийся логотип (щит с каймой и тёплым свечением) на тёмной стене над надписью
 * (tools/eraser/make_glow_scene.py). Касание середины щита → выделение → удаление тем же кодом, что в приложении.
 * Должен выделиться весь щит (с каймой), а на стене не должно остаться «призрака» — бурого пятна свечения
 * (до 28.10.2026 ошибка в месте щита была 38–126 из 255, на компьютере с новым запасом — 2,7); надпись цела.
 */
@RunWith(AndroidJUnit4::class)
class EraserGlowTest {
    private val folder = "Pictures/EraserGlowTest/"
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun cleanup() = deleteFolder(folder)

    @Test
    fun glowingLogoLeavesNoGhost() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val bytes = assets.open("eraser/glow.png").use { it.readBytes() }
        val clean = assets.open("eraser/glow_clean.png").use { BitmapFactory.decodeStream(it) }
        val (item, uri) = publishFixture(bytes, "glow_${System.nanoTime()}.png", "image/png", folder, 600, 400)
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        LamaInpainter(context).use { inpainter ->
            ObjectSegmenter(context).use { segmenter ->
                for ((name, x, y) in listOf(Triple("center", 300, 140), Triple("facet", 250, 110))) {
                    val dot = MaskStroke(listOf(NPoint(x / 600f, y / 400f)), 0.03f, erase = false)
                    val found = segmenter.detect("glow", { source.preview }, dot)
                    assertTrue("Касание не нашло щит", found.isNotEmpty())
                    // The owner chooses the visible removal area. Include the glow explicitly rather than
                    // relying on the old hidden growth during Apply to erase unselected pixels.
                    val glow = MaskStroke(listOf(NPoint(170/600f,12/400f), NPoint(430/600f,12/400f),
                        NPoint(430/600f,268/400f), NPoint(170/600f,268/400f)), 1/600f, false, fill = true, exact = true)
                    val strokes = listOf(dot) + found + glow
                    val result = ObjectRemover.remove(context, uri, source, emptyList(), emptyMap(), strokes, inpainter)
                    org.junit.Assert.assertEquals(strokes, result.annotation.strokes)
                    val full = original.copy(Bitmap.Config.ARGB_8888, true)
                    val out = PhotoRenderer.composite(full.copy(Bitmap.Config.ARGB_8888, true), listOf<Annotation>(result.annotation),
                        600, 400, scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch))
                    // Ошибка против чистой стены там, где щит со свечением меняли кадр; порча надписи.
                    var sum = 0.0
                    var n = 0
                    var textErr = 0.0
                    var textN = 0
                    for (py in 0 until 400) for (px in 0 until 600) {
                        val a = original.getPixel(px, py)
                        val c = clean.getPixel(px, py)
                        val o = out.getPixel(px, py)
                        fun d(p: Int, q: Int) = max(abs(((p shr 16) and 255) - ((q shr 16) and 255)),
                            max(abs(((p shr 8) and 255) - ((q shr 8) and 255)), abs((p and 255) - (q and 255))))
                        if (d(a, c) > 6) { sum += d(o, c); n++ }
                        if (((c shr 16) and 255) > 150 && py > 260) { textErr += d(o, c); textN++ }
                    }
                    val ghost = sum / n
                    val text = textErr / textN
                    val sheet = Bitmap.createBitmap(1200, 400, Bitmap.Config.ARGB_8888)
                    Canvas(sheet).apply { drawBitmap(full, 0f, 0f, null); drawBitmap(out, 600f, 0f, null) }
                    saveQualityEvidence("glow_$name.png", sheet)
                    Log.i(TAG, "$name: ghost error $ghost (pixels $n), text error $text, strokes ${result.annotation.strokes.size}, " +
                        "model ${result.modelMs} ms")
                    assertTrue("$name: на месте щита осталось пятно: ошибка $ghost", ghost < 10)
                    assertTrue("$name: задета надпись: ошибка $text", text < 6)
                    listOf(full, out, sheet).forEach { it.recycle() }
                }
            }
        }
    }

    private companion object {
        const val TAG = "EraserGlowTest"
    }
}
