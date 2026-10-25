package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RegionReader
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Умный ластик на синтетическом фото (личные файлы не используются): файл JPEG с EXIF-поворотом на 90°,
 * плавный фон и тёмный «объект». Проверяется полный путь редактора: чтение фрагмента → LaMa → наложение.
 */
@RunWith(AndroidJUnit4::class)
class InpaintTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableListOf<File>()

    // Изображение после поворота: 1200×1600.
    private val w = 1200
    private val h = 1600
    private val objectRect = Rect(500, 700, 700, 900)

    private fun background(x: Int, y: Int): Int = Color.rgb(60 + 120 * x / w, 90 + 100 * y / h, 160)
    private fun oriented(x: Int, y: Int): Int = if (objectRect.contains(x, y)) Color.rgb(30, 30, 30) else background(x, y)

    /** JPEG, где пиксели хранятся «лёжа», а EXIF Orientation = 6 (повернуть на 90° по часовой). */
    private fun rotatedJpeg(): Uri {
        val rawW = h
        val rawH = w
        val raw = IntArray(rawW * rawH)
        for (y in 0 until rawH) for (x in 0 until rawW) {
            // Сырое → после поворота: x' = rawH − 1 − y, y' = x.
            raw[y * rawW + x] = oriented(rawH - 1 - y, x)
        }
        val bmp = Bitmap.createBitmap(raw, rawW, rawH, Bitmap.Config.ARGB_8888)
        val file = File(context.cacheDir, "inpaint_test_${System.nanoTime()}.jpg").also { files += it }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return Uri.fromFile(file)
    }

    private fun fullDecode(uri: Uri): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.isMutableRequired = true
    }

    private fun channelDiff(a: Int, b: Int): Int =
        maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))

    @After
    fun cleanup() {
        files.forEach { it.delete() }
    }

    @Test
    fun regionReaderHonoursExifRotation() {
        val uri = rotatedJpeg()
        val full = fullDecode(uri)
        assertEquals(w, full.width)
        assertEquals(h, full.height)
        val rect = Rect(100, 300, 900, 1100)
        val part = RegionReader.read(context, uri, rect, w, h, minSide = 10_000)
        assertEquals(rect.width(), part.width)
        assertEquals(rect.height(), part.height)
        var sum = 0L
        var n = 0
        for (y in 0 until part.height step 7) for (x in 0 until part.width step 7) {
            sum += channelDiff(part.getPixel(x, y), full.getPixel(rect.left + x, rect.top + y))
            n++
        }
        assertTrue("Средняя разница ${sum / n}", sum / n <= 4)
        // С уменьшением: большая сторона не меньше 512.
        val small = RegionReader.read(context, uri, rect, w, h, minSide = 300)
        assertEquals(400, small.width)
    }

    @Test
    fun removesObjectAndLeavesRestUntouched() {
        assertNull(LamaInpainter.unsupportedReason(context))
        val uri = rotatedJpeg()
        val source = PhotoRenderer.loadPreview(context, uri, "image/jpeg")
        assertEquals(w, source.srcWidth)
        assertEquals(h, source.srcHeight)

        // Горизонтальные мазки по объекту, как пальцем; ширина 3% большей стороны (48 px).
        val strokes = (710..890 step 40).map { y ->
            MaskStroke(listOf(NPoint(500f / w, y.toFloat() / h), NPoint(700f / w, y.toFloat() / h)), 0.03f, erase = false)
        }
        val result = LamaInpainter(context).use { inpainter ->
            ObjectRemover.remove(context, uri, source, emptyList(), emptyMap(), strokes, inpainter)
        }
        Log.i("InpaintTest", "LaMa: model ${result.modelMs} ms, total ${result.totalMs} ms, region ${result.annotation.region}")

        val full = fullDecode(uri)
        val out = PhotoRenderer.composite(
            full, listOf(result.annotation), w, h, scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch),
        )

        // 1. На месте объекта — фон, а не тёмное пятно.
        var diff = 0L
        var lum = 0L
        var n = 0
        for (y in objectRect.top + 10 until objectRect.bottom - 10 step 5) for (x in objectRect.left + 10 until objectRect.right - 10 step 5) {
            val c = out.getPixel(x, y)
            diff += channelDiff(c, background(x, y))
            lum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            n++
        }
        Log.i("InpaintTest", "object area: mean diff ${diff / n}, mean lum ${lum / n}")
        assertTrue("Объект не удалён: яркость ${lum / n}", lum / n > 90)
        assertTrue("Фон восстановлен плохо: разница ${diff / n}", diff / n < 25)

        // 2. Вне области модели пиксели не изменились совсем.
        val r = result.annotation.region
        val region = Rect((r.left * w).toInt(), (r.top * h).toInt(), (r.right * w).toInt(), (r.bottom * h).toInt())
        for (y in 0 until h step 13) for (x in 0 until w step 13) {
            if (region.contains(x, y)) continue
            assertEquals("Пиксель вне области изменён: $x,$y", full.getPixel(x, y), out.getPixel(x, y))
        }
        // 3. Внутри области, но вдали от маски — без «прямоугольника» и шва: изменения не больше 2 уровней.
        for (y in region.top + 2 until region.bottom - 2 step 9) for (x in region.left + 2 until region.right - 2 step 9) {
            if (x in 400..800 && y in 600..1000) continue
            val d = channelDiff(full.getPixel(x, y), out.getPixel(x, y))
            assertTrue("Изменение вдали от маски ($x,$y): $d", d <= 2)
        }
    }
}
