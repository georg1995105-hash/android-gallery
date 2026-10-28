package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Витрина ластика на эмуляторе: настоящий код приложения (автовыделение касанием → удаление LaMa → наложение)
 * на фото с людьми, посудой, конструкциями. Картинки «выделено | результат» — в GalleryQualityEvidence для
 * глазной проверки. Тест ничего не утверждает о качестве — только что путь проходит без ошибок.
 */
@RunWith(AndroidJUnit4::class)
class EraserShowcaseTest {
    private val folder = "Pictures/EraserShowcase/"
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun cleanup() = deleteFolder(folder)

    private val cases = listOf(
        "coffee" to listOf("cup" to tap(290, 150, 600, 400), "spoon" to tap(365, 285, 600, 400), "saucer" to tap(130, 300, 600, 400),
            "spoon_stroke" to stroke(600, 400, 330 to 300, 365 to 285, 400 to 268)),
        "astronaut" to listOf("shuttle" to tap(400, 180, 512, 512), "helmet" to tap(390, 430, 512, 512), "person" to tap(110, 330, 512, 512),
            "face" to tap(225, 120, 512, 512), "flag" to tap(40, 200, 512, 512)),
        "rocket" to listOf("mast" to tap(190, 280, 640, 427), "tower" to tap(600, 200, 640, 427), "rocket" to tap(322, 260, 640, 427),
            "mast_stroke" to stroke(640, 427, 188 to 200, 190 to 280, 192 to 360)),
        "chelsea" to listOf("eye" to tap(170, 115, 451, 300), "nose" to tap(262, 243, 451, 300)),
    )

    private fun tap(x: Int, y: Int, w: Int, h: Int) = MaskStroke(listOf(NPoint(x.toFloat() / w, y.toFloat() / h)), 0.03f, erase = false)

    private fun stroke(w: Int, h: Int, vararg points: Pair<Int, Int>) =
        MaskStroke(points.map { (x, y) -> NPoint(x.toFloat() / w, y.toFloat() / h) }, 0.03f, erase = false)

    @Test
    fun showcase() {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        LamaInpainter(context).use { inpainter ->
            ObjectSegmenter(context).use { segmenter ->
                for ((photo, taps) in cases) {
                    val bytes = testAssets.open("showcase/$photo.png").use { it.readBytes() }
                    val size = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    val (item, uri) = publishFixture(bytes, "showcase_$photo.png", "image/png", folder, size.width, size.height)
                    size.recycle()
                    val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
                    for ((name, dot) in taps) {
                        val started = System.nanoTime()
                        val found = segmenter.detect(photo, { source.preview }, dot)
                        val detectMs = (System.nanoTime() - started) / 1_000_000
                        val strokes = listOf(dot) + found
                        val result = ObjectRemover.remove(context, uri, source, emptyList(), emptyMap(), strokes, inpainter)
                        val full = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                            .copy(Bitmap.Config.ARGB_8888, true)
                        val out = PhotoRenderer.composite(full.copy(Bitmap.Config.ARGB_8888, true), listOf<Annotation>(result.annotation),
                            full.width, full.height, scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch))
                        val shown = overlay(full, strokes)
                        val sheet = Bitmap.createBitmap(full.width * 2, full.height, Bitmap.Config.ARGB_8888)
                        Canvas(sheet).apply {
                            drawBitmap(shown, 0f, 0f, null)
                            drawBitmap(out, full.width.toFloat(), 0f, null)
                        }
                        saveQualityEvidence("showcase_${photo}_$name.png", sheet)
                        Log.i(TAG, "$photo/$name: outlines ${found.size}, detect $detectMs ms (encoder ${segmenter.lastEncoderMs} ms), model ${result.modelMs} ms, total ${result.totalMs} ms")
                        listOf(full, out, shown, sheet).forEach { it.recycle() }
                    }
                }
            }
        }
    }

    /** Фото с маской удаления красным (как в редакторе). */
    private fun overlay(full: Bitmap, strokes: List<MaskStroke>): Bitmap {
        val b = full.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b)
        val maxSide = maxOf(full.width, full.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 255, 59, 48) }
        for (s in strokes) {
            val p = Path()
            s.points.forEachIndexed { i, pt -> if (i == 0) p.moveTo(pt.x * full.width, pt.y * full.height) else p.lineTo(pt.x * full.width, pt.y * full.height) }
            if (s.fill) {
                p.close()
                paint.style = Paint.Style.FILL
                c.drawPath(p, paint)
            } else if (s.points.size == 1) {
                paint.style = Paint.Style.FILL
                c.drawCircle(s.points[0].x * full.width, s.points[0].y * full.height, s.width * maxSide / 2, paint)
            } else {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = s.width * maxSide
                paint.strokeCap = Paint.Cap.ROUND
                c.drawPath(p, paint)
            }
        }
        return b
    }

    private companion object {
        const val TAG = "EraserShowcase"
    }
}
