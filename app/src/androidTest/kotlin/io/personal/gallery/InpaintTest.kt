package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.EditHistory
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RegionReader
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import io.personal.gallery.ui.editor.photo.PhotoExporter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Умный ластик на синтетическом фото (личные файлы не используются): файл JPEG с EXIF-поворотом на 90°,
 * плавный фон и тёмный «объект». Проверяется полный путь редактора: чтение фрагмента → LaMa → наложение.
 */
@RunWith(AndroidJUnit4::class)
class InpaintTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableListOf<File>()
    private val media = mutableListOf<Uri>()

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
        bmp.recycle()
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
        media.forEach { context.contentResolver.delete(it, null, null) }
    }

    private fun fixture(png: Boolean = false, takenMs: Long = 1_750_000_000_000L): MediaItem {
        val jpeg = if (!png) rotatedJpeg() else {
            val file = File(context.cacheDir, "inpaint_test_${System.nanoTime()}.png").also { files += it }
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            Uri.fromFile(file)
        }
        val mime = if (png) "image/png" else "image/jpeg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "eraser_${System.nanoTime()}.${if (png) "png" else "jpg"}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/InpaintTest/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(context.contentResolver.insert(collection, values)).also { media += it }
        context.contentResolver.openOutputStream(uri)!!.use { out ->
            context.contentResolver.openInputStream(jpeg)!!.use { it.copyTo(out) }
        }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return MediaItem(ContentUris.parseId(uri), MediaStore.VOLUME_EXTERNAL_PRIMARY, false, mime,
            values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME), takenMs, DateSource.TAKEN,
            0, 0, if (png) w else h, if (png) h else w, if (png) 0 else 90, 0, 0, "InpaintTest", "Pictures/InpaintTest/")
    }

    private fun bytes(uri: Uri) = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    @Test
    fun pngCopyKeepsDateAfterMediaStoreScanAndOriginalBytes() {
        val item = fixture(png = true, takenMs = 1_750_000_000_123L)
        val collection = MediaStore.Images.Media.getContentUri(item.volume)
        val uri = ContentUris.withAppendedId(collection, item.id)
        val original = bytes(uri)
        val source = PhotoRenderer.loadPreview(context, uri, item.mimeType)
        val id = runBlocking { PhotoExporter.export(context, item, source, PhotoEditState(), 1f) }
        val copy = ContentUris.withAppendedId(collection, id).also { media += it }
        val decoded = fullDecode(copy)
        assertTrue(source.preview.sameAs(decoded))
        context.contentResolver.query(copy, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(item.sortTimeMs, it.getLong(0))
        }
        assertArrayEquals(original, bytes(uri))
        source.preview.recycle()
        decoded.recycle()
    }

    @Test
    fun cancellationBeforePreparationDoesNotLoadModelOrChangeSource() {
        val uri = rotatedJpeg()
        val original = bytes(uri)
        val source = PhotoRenderer.loadPreview(context, uri, "image/jpeg")
        LamaInpainter(context).use { inpainter ->
            try {
                ObjectRemover.remove(context, uri, source, emptyList(), emptyMap(),
                    listOf(MaskStroke(listOf(NPoint(.5f, .5f)), .03f, false)), inpainter) { true }
                throw AssertionError("Отменённая операция вернула результат")
            } catch (e: InpaintException) {
                assertEquals("Отменено", e.message)
            }
            assertEquals(0L, inpainter.lastRunMs)
            assertFalse(inpainter.isRunning)
        }
        assertArrayEquals(original, bytes(uri))
        source.preview.recycle()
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

    /**
     * Фото владельца: QR-код на этикетке вплотную к строкам текста. На месте QR должна остаться ровная этикетка,
     * а не «строка» из обрывков соседних букв (LaMa продолжала текст в дыру).
     */
    @Test
    fun holeNextToTextOnLabelFillsPlainSurface() {
        assertNull(LamaInpainter.unsupportedReason(context))
        val size = LamaInpainter.SIZE
        val label = Color.rgb(232, 233, 230)
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(image)
        c.drawColor(Color.rgb(40, 95, 60))
        c.drawRect(40f, 40f, 472f, 472f, Paint().apply { color = label })
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 25); textSize = 24f; isFakeBoldText = true }
        listOf("MAC ID:", "23S18CF5E511D67", "FRU P/N:04X6022", "EC#:640130").forEachIndexed { i, t -> c.drawText(t, 60f, 110f + i * 44, text) }
        c.drawText("8SSW10A11527L1CZ46705BN", 120f, 320f, text)
        // Дыра — место QR справа от строк: 300..440 × 70..280.
        val hole = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        Canvas(hole).drawRect(300f, 70f, 440f, 280f, Paint().apply { color = Color.WHITE })
        val out = LamaInpainter(context).use { it.inpaint(image, hole) }
        var dark = 0
        var total = 0
        var diff = 0L
        for (y in 74 until 276) for (x in 304 until 436) {
            val p = out.getPixel(x, y)
            val lum = (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
            if (lum < 150) dark++
            diff += channelDiff(p, label)
            total++
        }
        Log.i("InpaintTest", "label hole: dark ${dark * 100f / total}%, mean diff ${diff / total}")
        assertTrue("На месте QR дорисован текст: ${dark * 100f / total}% тёмных пикселей", dark < total * 0.01f)
        assertTrue("На месте QR не цвет этикетки: ${diff / total}", diff / total < 20)
    }

    @Test
    fun removesObjectAndLeavesRestUntouched() {
        assertNull(LamaInpainter.unsupportedReason(context))
        val item = fixture()
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(item.volume), item.id)
        val original = bytes(uri)
        val source = PhotoRenderer.loadPreview(context, uri, "image/jpeg")
        assertEquals(w, source.srcWidth)
        assertEquals(h, source.srcHeight)

        // Горизонтальные мазки по объекту, как пальцем; ширина 3% большей стороны (48 px).
        val strokes = (710..890 step 40).map { y ->
            MaskStroke(listOf(NPoint(500f / w, y.toFloat() / h), NPoint(700f / w, y.toFloat() / h)), 0.03f, erase = false)
        }
        val result = LamaInpainter(context).use { inpainter ->
            // Отмена настоящего нативного запуска, затем повтор на той же сессии.
            val worker = Executors.newSingleThreadExecutor()
            // Native cancellation must exercise a textured input; a flat surface now completes without inference.
            val nativeInput = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
            val nativePixels = IntArray(512*512) { i -> if ((i/512/16+i%512/16)%2 == 0) Color.DKGRAY else Color.LTGRAY }
            nativeInput.setPixels(nativePixels,0,512,0,0,512,512)
            val nativeMask = Bitmap.createBitmap(512,512,Bitmap.Config.ALPHA_8)
            Canvas(nativeMask).drawRect(190f,190f,322f,322f,Paint().apply { color = Color.WHITE })
            try {
                val pending = worker.submit<Bitmap> {
                    inpainter.inpaint(nativeInput, nativeMask)
                }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
                while (!inpainter.isRunning && !pending.isDone && System.nanoTime() < deadline) Thread.sleep(20)
                if (pending.isDone) pending.get(1, TimeUnit.SECONDS) // показать ошибку загрузки, если она произошла
                assertTrue("Модель не начала запуск", inpainter.isRunning)
                Thread.sleep(100)
                inpainter.cancel()
                try {
                    pending.get(60, TimeUnit.SECONDS)
                    throw AssertionError("Отмена не прервала модель")
                } catch (e: ExecutionException) {
                    assertTrue("${e.cause}", e.cause is InpaintException)
                    assertEquals("Отменено", e.cause?.message)
                }
                assertFalse(inpainter.isRunning)
                assertArrayEquals(original, bytes(uri))
            } finally {
                inpainter.cancel()
                worker.shutdownNow()
                assertTrue(worker.awaitTermination(60, TimeUnit.SECONDS))
                nativeInput.recycle()
                nativeMask.recycle()
            }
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

        // Undo/Redo используют готовую заплатку, не запускают модель и не меняют оригинал.
        val history = EditHistory()
        history.push(history.current.copy(annotations = listOf(result.annotation)))
        val patches = mapOf(result.annotation.patchKey to result.patch)
        history.undo()
        val undone = PhotoRenderer.composite(full, history.current.annotations, w, h, scale = 1f, patches = patches)
        assertTrue(full.sameAs(undone))
        history.redo()
        val redone = PhotoRenderer.composite(full, history.current.annotations, w, h, scale = 1f, patches = patches)
        assertTrue(out.sameAs(redone))

        val savedId = runBlocking { PhotoExporter.export(context, item, source, history.current, 1f, patches) }
        assertTrue(savedId != item.id)
        val savedUri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(item.volume), savedId).also { media += it }
        val saved = fullDecode(savedUri)
        assertEquals(w, saved.width)
        assertEquals(h, saved.height)
        assertTrue(channelDiff(saved.getPixel(600, 800), background(600, 800)) < 25)
        context.contentResolver.query(savedUri, arrayOf(MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_TAKEN), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
            assertEquals(item.relativePath, it.getString(1))
            assertEquals(item.sortTimeMs, it.getLong(2))
        }
        assertArrayEquals("Байты оригинала изменены", original, bytes(uri))
        listOf(source.preview, full, out, undone, redone, saved, result.patch).forEach { it.recycle() }
    }
}
