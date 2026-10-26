package io.personal.gallery.data.inpaint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Чтение фрагмента фото без декодирования всего снимка (важно для 200 МП):
 * BitmapRegionDecoder (JPEG, PNG, WebP, HEIF) с учётом EXIF-ориентации; для прочих форматов —
 * ImageDecoder с уменьшением и обрезкой.
 */
object RegionReader {
    /**
     * Фрагмент [rect] в пикселях исходника после поворота по EXIF ([srcW]×[srcH] — размеры после поворота).
     * Уменьшается кратно двум, пока большая сторона не меньше [minSide]. Результат изменяемый.
     */
    fun read(context: Context, uri: Uri, rect: Rect, srcW: Int, srcH: Int, minSide: Int, colorSpace: ColorSpace? = null, maxSide: Int = Int.MAX_VALUE): Bitmap {
        var sample = 1
        while (max(rect.width(), rect.height()) / (sample * 2) >= minSide) sample *= 2
        while ((max(rect.width(), rect.height()) + sample - 1) / sample > maxSide) sample *= 2
        val viaRegion = runCatching { readRegion(context, uri, rect, srcW, srcH, sample, colorSpace) }
        viaRegion.exceptionOrNull()?.let { if (it is OutOfMemoryError) throw InpaintException("Недостаточно памяти, чтобы прочитать фрагмент фото") }
        viaRegion.getOrNull()?.let { return it }
        return try {
            readWithImageDecoder(context, uri, rect, srcW, srcH, sample, colorSpace)
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти, чтобы прочитать фрагмент фото")
        }
    }

    private fun orientation(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

    /** Матрица «сырые пиксели файла → пиксели после поворота по EXIF». */
    internal fun orientationMatrix(orientation: Int, rawW: Int, rawH: Int): Matrix {
        val w = rawW.toFloat()
        val h = rawH.toFloat()
        // Значения: [a b c; d e f] для x' = a·x + b·y + c, y' = d·x + e·y + f.
        val v = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)
            ExifInterface.ORIENTATION_ROTATE_180 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)
            ExifInterface.ORIENTATION_TRANSPOSE -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_ROTATE_90 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_TRANSVERSE -> floatArrayOf(0f, -1f, h, -1f, 0f, w)
            ExifInterface.ORIENTATION_ROTATE_270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)
            else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        }
        return Matrix().apply { setValues(floatArrayOf(v[0], v[1], v[2], v[3], v[4], v[5], 0f, 0f, 1f)) }
    }

    private fun swapsAxes(orientation: Int) = orientation in setOf(
        ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270,
    )

    private fun readRegion(context: Context, uri: Uri, rect: Rect, srcW: Int, srcH: Int, sample: Int, colorSpace: ColorSpace?): Bitmap? {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        pfd.use {
            val decoder = if (Build.VERSION.SDK_INT >= 31) {
                BitmapRegionDecoder.newInstance(pfd)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
            } ?: return null
            try {
                val rawW = decoder.width
                val rawH = decoder.height
                var orientation = orientation(context, uri)
                val expected = if (swapsAxes(orientation)) srcH to srcW else srcW to srcH
                if (rawW to rawH != expected) {
                    // Декодер уже учёл поворот или размеры не сходятся — без поворота либо через ImageDecoder.
                    if (rawW == srcW && rawH == srcH) orientation = ExifInterface.ORIENTATION_NORMAL else return null
                }
                val toOriented = orientationMatrix(orientation, rawW, rawH)
                val toRaw = Matrix().also { toOriented.invert(it) }
                val rf = RectF(rect).also { toRaw.mapRect(it) }
                val rawRect = Rect(rf.left.roundToInt(), rf.top.roundToInt(), rf.right.roundToInt(), rf.bottom.roundToInt())
                if (!rawRect.intersect(0, 0, rawW, rawH)) return null
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inMutable = true
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    if (colorSpace != null) inPreferredColorSpace = colorSpace
                }
                val raw = decoder.decodeRegion(rawRect, options) ?: return null
                if (orientation == ExifInterface.ORIENTATION_NORMAL) return raw
                // Поворот/отражение только линейной частью: createBitmap сам сдвигает результат в начало координат.
                val linear = Matrix(toOriented).apply {
                    val m = FloatArray(9).also { getValues(it) }
                    m[2] = 0f
                    m[5] = 0f
                    setValues(m)
                }
                val oriented = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, linear, false)
                if (oriented !== raw) raw.recycle()
                return if (oriented.isMutable) oriented else oriented.copy(Bitmap.Config.ARGB_8888, true).also { oriented.recycle() }
            } finally {
                decoder.recycle()
            }
        }
    }

    private fun readWithImageDecoder(context: Context, uri: Uri, rect: Rect, srcW: Int, srcH: Int, sample: Int, colorSpace: ColorSpace?): Bitmap {
        val s = 1f / sample
        val targetW = max(1, (srcW * s).roundToInt())
        val targetH = max(1, (srcH * s).roundToInt())
        val crop = Rect(
            (rect.left * s).toInt(),
            (rect.top * s).toInt(),
            (rect.right * s).roundToInt().coerceIn((rect.left * s).toInt() + 1, targetW),
            (rect.bottom * s).roundToInt().coerceIn((rect.top * s).toInt() + 1, targetH),
        )
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            if (colorSpace != null) decoder.setTargetColorSpace(colorSpace)
            if (sample > 1) decoder.setTargetSize(targetW, targetH)
            decoder.crop = crop
        }
    }
}
