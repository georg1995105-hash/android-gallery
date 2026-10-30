package io.personal.gallery.ui.editor.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import io.personal.gallery.core.edit.EditGeometry
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.data.inpaint.RegionReader
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** A bounded, original-derived visible region. It never becomes an export source. */
class PhotoDetailPreview(val region: Rect, val bitmap: Bitmap) {
    companion object {
        /**
         * Видимая часть фото при увеличении [viewport] — прямоугольник в пикселях исходника (с полями [margin] доли
         * размера), или null, если увеличения почти нет и весь кадр и так виден.
         */
        fun visibleRect(source: EditorSource, state: PhotoEditState, viewport: PhotoViewport, viewW: Float, viewH: Float,
            minZoom: Float = 1.5f, margin: Float = 0f): Rect? {
            if (viewW <= 0 || viewH <= 0 || viewport.zoom < minZoom) return null
            val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
            val fit = minOf(viewW / geometry.outWidth, viewH / geometry.outHeight)
            val ox = (viewW - geometry.outWidth * fit) / 2
            val oy = (viewH - geometry.outHeight * fit) / 2
            val inv = geometry.transform.inverse()
            val points = listOf(NPoint(0f, 0f), NPoint(viewW, 0f), NPoint(0f, viewH), NPoint(viewW, viewH)).map {
                val b = viewport.toBase(it, viewW, viewH)
                inv.map(((b.x - ox) / fit).coerceIn(0f, geometry.outWidth.toFloat()),
                    ((b.y - oy) / fit).coerceIn(0f, geometry.outHeight.toFloat()))
            }
            val x0 = points.minOf { it.first }
            val x1 = points.maxOf { it.first }
            val y0 = points.minOf { it.second }
            val y1 = points.maxOf { it.second }
            val mx = (x1 - x0) * margin
            val my = (y1 - y0) * margin
            return Rect(
                (floor(x0 - mx).toInt() - 2).coerceIn(0, source.srcWidth - 1),
                (floor(y0 - my).toInt() - 2).coerceIn(0, source.srcHeight - 1),
                (ceil(x1 + mx).toInt() + 2).coerceIn(1, source.srcWidth),
                (ceil(y1 + my).toInt() + 2).coerceIn(1, source.srcHeight),
            )
        }

        fun read(context: Context, uri: Uri, source: EditorSource, state: PhotoEditState,
            viewport: PhotoViewport, viewW: Float, viewH: Float, patches: Map<String, Bitmap>): PhotoDetailPreview? {
            if (viewW <= 0 || viewH <= 0) return null
            val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
            val fit = minOf(viewW / geometry.outWidth, viewH / geometry.outHeight)
            // No work when the 2048 px overview already supplies the display pixels.
            if (fit * viewport.zoom <= source.previewScale * 1.05f) return null
            val ox = (viewW - geometry.outWidth * fit) / 2
            val oy = (viewH - geometry.outHeight * fit) / 2
            val inv = geometry.transform.inverse()
            val points = listOf(NPoint(0f, 0f), NPoint(viewW, 0f), NPoint(0f, viewH), NPoint(viewW, viewH)).map {
                val b = viewport.toBase(it, viewW, viewH)
                inv.map(((b.x - ox) / fit).coerceIn(0f, geometry.outWidth.toFloat()),
                    ((b.y - oy) / fit).coerceIn(0f, geometry.outHeight.toFloat()))
            }
            val rect = Rect(
                (floor(points.minOf { it.first }).toInt() - 2).coerceIn(0, source.srcWidth - 1),
                (floor(points.minOf { it.second }).toInt() - 2).coerceIn(0, source.srcHeight - 1),
                (ceil(points.maxOf { it.first }).toInt() + 2).coerceIn(1, source.srcWidth),
                (ceil(points.maxOf { it.second }).toInt() + 2).coerceIn(1, source.srcHeight),
            )
            val desired = ceil(max(rect.width(), rect.height()) * minOf(1f, fit * viewport.zoom)).toInt().coerceIn(1, 2048)
            val fragment = RegionReader.read(context, uri, rect, source.srcWidth, source.srcHeight, desired,
                source.preview.colorSpace, maxSide = 2048)
            try {
                PhotoRenderer.composite(fragment, state.annotations, source.srcWidth, source.srcHeight,
                    regionLeft = rect.left.toFloat(), regionTop = rect.top.toFloat(),
                    scale = fragment.width.toFloat() / rect.width(), inPlace = true, patches = patches)
                return PhotoDetailPreview(rect, fragment)
            } catch (e: Throwable) {
                fragment.recycle()
                throw e
            }
        }
    }

    /** Map once from decoded fragment to display; clip to the actual crop frame. */
    fun draw(canvas: Canvas, source: EditorSource, state: PhotoEditState, viewport: PhotoViewport,
        viewW: Float, viewH: Float) {
        val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
        val fit = minOf(viewW / geometry.outWidth, viewH / geometry.outHeight)
        val ox = (viewW - geometry.outWidth * fit) / 2
        val oy = (viewH - geometry.outHeight * fit) / 2
        val screen = Matrix().apply {
            setTranslate(-viewW / 2, -viewH / 2)
            postScale(viewport.zoom, viewport.zoom)
            postTranslate(viewW / 2 + viewport.panX, viewH / 2 + viewport.panY)
        }
        canvas.save()
        canvas.concat(screen)
        canvas.translate(ox, oy)
        canvas.scale(fit, fit)
        canvas.clipRect(0f, 0f, geometry.outWidth.toFloat(), geometry.outHeight.toFloat())
        canvas.concat(Matrix().apply { setValues(geometry.transform.toMatrixValues()) })
        canvas.drawBitmap(bitmap, null, RectF(region), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
    }
}
