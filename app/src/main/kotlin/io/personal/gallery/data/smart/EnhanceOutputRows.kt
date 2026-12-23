package io.personal.gallery.data.smart

import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** Convert only model pixels contributing to the final image. Shared workspace is bounded to a few rows. */
internal object EnhanceOutputRows {
    const val ROWS = 32
    fun pack(rgb: FloatBuffer, side: Int, x: Int, y: Int, width: Int, rows: Int, dst: IntArray) {
        val plane = side * side
        var k = 0
        for (row in 0 until rows) {
            var j = (y + row) * side + x
            val end = j + width
            while (j < end) {
                val r = (rgb.get(j) * 255f).roundToInt().coerceIn(0, 255)
                val g = (rgb.get(plane + j) * 255f).roundToInt().coerceIn(0, 255)
                val b = (rgb.get(2*plane + j) * 255f).roundToInt().coerceIn(0, 255)
                dst[k++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                j++
            }
        }
    }
}
