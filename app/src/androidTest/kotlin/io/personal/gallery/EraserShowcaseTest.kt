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
        "coffee" to listOf("cup" to (290f / 600 to 150f / 400), "spoon" to (365f / 600 to 285f / 400), "saucer" to (130f / 600 to 300f / 400)),
        "astronaut" to listOf("shuttle" to (400f / 512 to 180f / 512), "helmet" to (390f / 512 to 430f / 512), "person" to (110f / 512 to 330f / 512)),
        "rocket" to listOf("mast" to (190f / 640 to 280f / 427), "tower" to (600f / 640 to 200f / 427)),
        "chelsea" to listOf("eye" to (170f / 451 to 115f / 300)),
    )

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
                    for ((name, point) in taps) {
                        val dot = MaskStroke(listOf(NPoint(point.first, point.second)), 0.03f, erase = false)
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
                        Log.i(TAG, "$photo/$name: outlines ${found.size}, detect $detectMs ms, model ${result.modelMs} ms, total ${result.totalMs} ms")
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
            } else {
                paint.style = Paint.Style.FILL
                c.drawCircle(s.points[0].x * full.width, s.points[0].y * full.height, s.width * maxSide / 2, paint)
            }
        }
        return b
    }

    private companion object {
        const val TAG = "EraserShowcase"
    }
}
