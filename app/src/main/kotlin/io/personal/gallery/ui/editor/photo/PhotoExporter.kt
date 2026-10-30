package io.personal.gallery.ui.editor.photo

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.CanvasMath
import io.personal.gallery.core.edit.EditGeometry
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.data.Permissions
import io.personal.gallery.data.media.MediaStoreSource
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.currentCoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** План экспорта: итоговый размер и нужно ли уменьшение из-за памяти устройства. */
data class ExportPlan(
    val fullWidth: Int,
    val fullHeight: Int,
    val memoryScale: Float,
    val neededMb: Long,
    val budgetMb: Long,
) {
    val width: Int get() = max(1, (fullWidth * memoryScale).roundToInt())
    val height: Int get() = max(1, (fullHeight * memoryScale).roundToInt())
    val reduced: Boolean get() = memoryScale < 1f
}

enum class PhotoExportFormat { JPEG, PNG }

class ExportException(message: String) : Exception(message)

/**
 * Экспорт копии фото в полном разрешении:
 * декодирование только нужной области исходника → правки → геометрия → кодирование во временный файл →
 * проверка → публикация в MediaStore через IS_PENDING. Исходный файл не изменяется ни при каком исходе.
 */
object PhotoExporter {
    fun plan(context: Context, source: EditorSource, state: PhotoEditState): ExportPlan {
        val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop, state.outputScale)
        val region = sourceRegion(source.srcWidth, source.srcHeight, geometry)
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // Leave memory for the process, encoder and UI; free system RAM alone is not the app budget.
        val runtime = Runtime.getRuntime()
        val heapHeadroom = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        val budget = min(info.availMem / 2, (heapHeadroom - 32L * 1024 * 1024).coerceAtLeast(16L * 1024 * 1024))
        val extra = PhotoRenderer.inpaintTempBytes(state.annotations, source.srcWidth, source.srcHeight)
        val identity = geometry.transform == io.personal.gallery.core.edit.Affine.IDENTITY
        // F16/wide-range sources can require eight bytes per pixel. Identity edits reuse the decode.
        val bytesPerPixel = if (source.preview.config == Bitmap.Config.RGBA_F16) 8 else 4
        val output = if (state.canvas.isIdentity) {
            if (identity) 0L else geometry.outWidth.toLong() * geometry.outHeight
        } else {
            val (fw, fh) = CanvasMath.frameSize(geometry.outWidth, geometry.outHeight, state.canvas.aspect)
            fw.toLong() * fh
        }
        val needed = (region.width().toLong() * region.height() + output) * bytesPerPixel + extra
        val scale = if (needed <= budget) 1f else kotlin.math.sqrt(budget.toDouble() / needed).toFloat().coerceIn(0.05f, 1f)
        val (fullW, fullH) = if (state.canvas.isIdentity) geometry.outWidth to geometry.outHeight
        else CanvasMath.frameSize(geometry.outWidth, geometry.outHeight, state.canvas.aspect)
        return ExportPlan(fullW, fullH, scale, needed / (1024 * 1024), budget / (1024 * 1024))
    }

    /** Область исходника (в его пикселях), которая попадает в результат. */
    private fun sourceRegion(srcW: Int, srcH: Int, geometry: EditGeometry): Rect {
        val inv = geometry.transform.inverse()
        val corners = listOf(
            0f to 0f,
            geometry.outWidth.toFloat() to 0f,
            0f to geometry.outHeight.toFloat(),
            geometry.outWidth.toFloat() to geometry.outHeight.toFloat(),
        ).map { (x, y) -> inv.map(x, y) }
        val left = floor(corners.minOf { it.first }).toInt() - 2
        val top = floor(corners.minOf { it.second }).toInt() - 2
        val right = ceil(corners.maxOf { it.first }).toInt() + 2
        val bottom = ceil(corners.maxOf { it.second }).toInt() + 2
        return Rect(left.coerceIn(0, srcW - 1), top.coerceIn(0, srcH - 1), right.coerceIn(1, srcW), bottom.coerceIn(1, srcH))
    }

    /** Возвращает id новой копии в MediaStore. */
    suspend fun export(
        context: Context,
        item: MediaItem,
        source: EditorSource,
        state: PhotoEditState,
        memoryScale: Float,
        patches: Map<String, Bitmap> = emptyMap(),
        format: PhotoExportFormat = if (source.mimeType == "image/png") PhotoExportFormat.PNG else PhotoExportFormat.JPEG,
    ): Long {
        val png = format == PhotoExportFormat.PNG
        val rendered = render(context, item, source, state, memoryScale, patches, png)
        return encodeAndPublish(context, item, rendered, png)
    }

    /**
     * Готовый кадр со всеми правками в масштабе [memoryScale] от исходника (1 — полное разрешение).
     * Используется экспортом и «Улучшить» (которое получает фото уже с правками).
     */
    suspend fun render(
        context: Context,
        item: MediaItem,
        source: EditorSource,
        state: PhotoEditState,
        memoryScale: Float,
        patches: Map<String, Bitmap> = emptyMap(),
        png: Boolean = false,
    ): Bitmap {
        val resolver = context.contentResolver
        val uri = MediaStoreSource.uriOf(item)
        val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop, state.outputScale)
        val region = sourceRegion(source.srcWidth, source.srcHeight, geometry)
        val ds = memoryScale.coerceIn(0.05f, 1f)

        // 0. Размытый фон холста — из того же уменьшенного кадра, что на экране: предпросмотр совпадает с файлом.
        val blur = if (state.canvas.isIdentity) null else synchronized(source) { PhotoRenderer.canvasBlur(source, state, patches) }

        // 1. Декодируем только нужную область исходника (в полном разрешении, если позволяет память).
        val targetW = max(1, (source.srcWidth * ds).roundToInt())
        val targetH = max(1, (source.srcHeight * ds).roundToInt())
        val cropRect = Rect(
            floor(region.left * ds).toInt(),
            floor(region.top * ds).toInt(),
            ceil(region.right * ds).toInt().coerceAtMost(targetW),
            ceil(region.bottom * ds).toInt().coerceAtMost(targetH),
        )
        val decoded = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
                if (source.hdrTransfer) decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                if (ds < 1f) decoder.setTargetSize(targetW, targetH)
                decoder.crop = cropRect
            }
        } catch (e: OutOfMemoryError) {
            throw ExportException("Не хватило памяти для декодирования исходника")
        }

        // 2. Правки на пикселях области (в том же буфере), затем геометрия.
        val regionLeft = cropRect.left / ds
        val regionTop = cropRect.top / ds
        var output: Bitmap? = null
        val rendered = try {
            currentCoroutineContext().ensureActive()
            val comp = PhotoRenderer.composite(
                decoded, state.annotations, source.srcWidth, source.srcHeight,
                regionLeft = regionLeft, regionTop = regionTop, scale = ds, inPlace = true, patches = patches,
            )
            // JPEG has no alpha; flatten in the owned decode without another full-size allocation.
            if (!png && comp.hasAlpha()) {
                android.graphics.Canvas(comp).drawColor(android.graphics.Color.BLACK, android.graphics.PorterDuff.Mode.DST_OVER)
                comp.setHasAlpha(false)
            }
            PhotoRenderer.composeFrame(comp, geometry, regionLeft, regionTop, ds, state.canvas, state.texts, blur, withAlpha = png)
                .also { output = it }
        } catch (e: OutOfMemoryError) {
            throw ExportException("Не хватило памяти для сборки результата")
        } finally {
            if (output !== decoded) decoded.recycle()
            blur?.recycle()
        }
        return rendered
    }

    private suspend fun encodeAndPublish(context: Context, item: MediaItem, rendered: Bitmap, png: Boolean): Long {
        val uri = MediaStoreSource.uriOf(item)
        // 3. Кодирование во временный файл с проверкой свободного места.
        val tempDir = File(context.cacheDir, "export").apply { mkdirs() }
        val temp = File(tempDir, "edit_${System.currentTimeMillis()}.${if (png) "png" else "jpg"}")
        try {
            currentCoroutineContext().ensureActive()
            val estimate = rendered.width.toLong() * rendered.height * (if (png) 4 else 1)
            ensureSpace(tempDir, estimate)
            FileOutputStream(temp).use { out ->
                val ok = rendered.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 100, out)
                if (!ok) throw ExportException("Кодировщик изображения вернул ошибку")
            }
            val outW = rendered.width
            val outH = rendered.height
            rendered.recycle()
            currentCoroutineContext().ensureActive()

            copyExif(context, uri, temp, outW, outH, item.sortTimeMs)

            // Проверка результата до публикации.
            val check = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.absolutePath, check)
            if (check.outWidth != outW || check.outHeight != outH) throw ExportException("Проверка сохранённого файла не прошла")

            // 4. Публикация копии рядом с оригиналом (или в Pictures/Галерея).
            ensureSpace(Environment.getExternalStorageDirectory(), temp.length())
            return publish(context, item, temp, png)
        } finally {
            if (!rendered.isRecycled) rendered.recycle()
            temp.delete()
        }
    }

    private fun ensureSpace(dir: File, bytes: Long) {
        val free = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (free < bytes + 50L * 1024 * 1024) throw ExportException("Недостаточно свободного места на устройстве")
    }

    private fun targetFolder(item: MediaItem): String {
        val path = item.relativePath.orEmpty()
        return if (path.startsWith("DCIM/") || path.startsWith("Pictures/")) path else "Pictures/Галерея/"
    }

    private fun copyName(item: MediaItem, png: Boolean, suffix: String): String {
        val base = item.displayName.substringBeforeLast('.', item.displayName).ifBlank { "IMG" }
        val stamp = System.currentTimeMillis() % 1_000_000
        return "${base}_${suffix}_$stamp.${if (png) "png" else "jpg"}"
    }

    /** Готовый [bitmap] (например, «Улучшить») — копией рядом с оригиналом, с его EXIF; оригинал не меняется. */
    suspend fun saveCopy(context: Context, item: MediaItem, bitmap: Bitmap, png: Boolean, suffix: String): Long {
        val tempDir = File(context.cacheDir, "export").apply { mkdirs() }
        val temp = File(tempDir, "${suffix}_${System.currentTimeMillis()}.${if (png) "png" else "jpg"}")
        try {
            ensureSpace(tempDir, bitmap.width.toLong() * bitmap.height * (if (png) 4 else 1))
            FileOutputStream(temp).use { out ->
                if (!bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 97, out)) {
                    throw ExportException("Кодировщик изображения вернул ошибку")
                }
            }
            currentCoroutineContext().ensureActive()
            copyExif(context, MediaStoreSource.uriOf(item), temp, bitmap.width, bitmap.height, item.sortTimeMs)
            val check = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.absolutePath, check)
            if (check.outWidth != bitmap.width || check.outHeight != bitmap.height) throw ExportException("Проверка сохранённого файла не прошла")
            ensureSpace(Environment.getExternalStorageDirectory(), temp.length())
            return publish(context, item, temp, png, suffix)
        } finally {
            temp.delete()
        }
    }

    private suspend fun publish(context: Context, item: MediaItem, file: File, png: Boolean, suffix: String = "edit"): Long {
        val operation = currentCoroutineContext()
        operation.ensureActive()
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, copyName(item, png, suffix))
            put(MediaStore.MediaColumns.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, targetFolder(item))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            // Копия встаёт в ленте рядом с оригиналом.
            put(MediaStore.MediaColumns.DATE_TAKEN, item.sortTimeMs)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val target: Uri = resolver.insert(collection, values) ?: throw ExportException("Android не создал файл для копии")
        try {
            resolver.openOutputStream(target, "w")?.use { out ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        operation.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                }
            }
                ?: throw ExportException("Нет доступа к записи копии")
            operation.ensureActive()
            if (resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1) {
                throw ExportException("Android не опубликовал копию")
            }
            return android.content.ContentUris.parseId(target)
        } catch (e: Exception) {
            // Незавершённая копия не должна остаться видимой.
            runCatching { resolver.delete(target, null, null) }
            throw e
        }
    }

    private val exifTags = listOf(
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
    )

    /** Перенос EXIF: дата, камера, параметры съёмки, координаты (если доступны). Ориентация — «нормальная». */
    private fun copyExif(context: Context, uri: Uri, target: File, width: Int, height: Int, sortTimeMs: Long) {
        val resolver = context.contentResolver
        val input = (if (Permissions.hasLocationAccess(context)) runCatching { resolver.openInputStream(MediaStore.setRequireOriginal(uri)) }.getOrNull() else null)
            ?: runCatching { resolver.openInputStream(uri) }.getOrNull()
        val src = input?.use { runCatching { ExifInterface(it) }.getOrNull() }
        try {
            val dst = ExifInterface(target.absolutePath)
            exifTags.forEach { tag -> src?.getAttribute(tag)?.let { dst.setAttribute(tag, it) } }
            // При снятии IS_PENDING Android пересчитывает DATE_TAKEN по содержимому файла.
            // Одного значения при insert недостаточно: снимки без EXIF теряли дату (становилась 0).
            // Записываем выбранную исходную дату в саму копию, включая PNG.
            if (dst.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
                val utc = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                dst.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, utc.format(Date(sortTimeMs)))
                dst.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                dst.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, Math.floorMod(sortTimeMs, 1000).toString().padStart(3, '0'))
            }
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dst.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
            dst.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())
            dst.saveAttributes()
        } catch (e: Exception) {
            throw ExportException("Не удалось записать дату и метаданные копии: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
