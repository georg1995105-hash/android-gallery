package io.personal.gallery.core.edit

import kotlin.math.max

/** Масштаб просмотра относительно вписанного изображения. Не является правкой фотографии. */
data class PhotoViewport(val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f) {
    fun toView(p: NPoint, width: Float, height: Float) = NPoint(
        width / 2 + (p.x - width / 2) * zoom + panX,
        height / 2 + (p.y - height / 2) * zoom + panY,
    )

    fun toBase(p: NPoint, width: Float, height: Float) = NPoint(
        width / 2 + (p.x - width / 2 - panX) / zoom,
        height / 2 + (p.y - height / 2 - panY) / zoom,
    )

    /** Сохраняет точку под центром пальцев; ограничивает сдвиг краями видимого изображения. */
    fun transform(
        centroid: NPoint, pan: NPoint, zoomChange: Float,
        width: Float, height: Float, imageWidth: Float, imageHeight: Float,
    ): PhotoViewport {
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 8f)
        if (nextZoom == 1f) return PhotoViewport()
        val ratio = nextZoom / zoom
        val x = centroid.x - width / 2 + pan.x - (centroid.x - width / 2 - panX) * ratio
        val y = centroid.y - height / 2 + pan.y - (centroid.y - height / 2 - panY) * ratio
        val maxX = max(0f, (imageWidth * nextZoom - width) / 2)
        val maxY = max(0f, (imageHeight * nextZoom - height) / 2)
        return PhotoViewport(nextZoom, x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
    }
}
