package io.personal.gallery.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Coordinates in the already EXIF-oriented decoded image, never raw sensor coordinates. */
data class FaceBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    data class Crop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }
    fun crop(width: Int, height: Int): Crop? {
        if (width <= 0 || height <= 0 ||
            listOf(left, top, right, bottom).any { !it.isFinite() || it !in 0f..1f } ||
            right <= left || bottom <= top) return null
        val side = min(min(width, height).toFloat(), max((right-left)*width, (bottom-top)*height)*1.55f)
            .roundToInt().coerceAtLeast(1)
        val x = (((left+right)*width-side)/2f).roundToInt().coerceIn(0, width-side)
        val y = (((top+bottom)*height-side)/2f).roundToInt().coerceIn(0, height-side)
        return Crop(x,y,x+side,y+side)
    }
}
