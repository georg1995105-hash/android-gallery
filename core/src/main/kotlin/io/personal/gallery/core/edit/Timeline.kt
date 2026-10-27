package io.personal.gallery.core.edit

import kotlin.math.max
import kotlin.math.min

/**
 * Шкала времени видеоредактора: неподвижный указатель в центре, лента сдвигается под ним.
 * [pxPerMs] — масштаб; позиция [positionMs] находится под центром полосы шириной [widthPx].
 */
object TimelineMath {
    /** Масштаб «вся длительность на ширину полосы» — самый мелкий. */
    fun minPxPerMs(widthPx: Float, durationMs: Long): Float = widthPx / max(1L, durationMs).toFloat()

    /** Самый крупный: кадр 1/60 с — около [framePx] пикселей. */
    fun maxPxPerMs(framePx: Float): Float = framePx / 16.7f

    fun clampZoom(pxPerMs: Float, widthPx: Float, durationMs: Long, framePx: Float): Float =
        pxPerMs.coerceIn(minPxPerMs(widthPx, durationMs), max(minPxPerMs(widthPx, durationMs), maxPxPerMs(framePx)))

    fun timeToX(timeMs: Long, positionMs: Long, pxPerMs: Float, widthPx: Float): Float =
        widthPx / 2 + (timeMs - positionMs) * pxPerMs

    fun xToTime(x: Float, positionMs: Long, pxPerMs: Float, widthPx: Float, durationMs: Long): Long =
        (positionMs + (x - widthPx / 2) / pxPerMs).toLong().coerceIn(0L, durationMs)

    /** Следующий кадр строго после [positionUs] по реальным меткам времени [framesUs] (отсортированы). */
    fun nextFrameUs(framesUs: LongArray, positionUs: Long): Long? {
        if (framesUs.isEmpty()) return null
        var lo = 0
        var hi = framesUs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (framesUs[mid] <= positionUs) lo = mid + 1 else hi = mid
        }
        return framesUs.getOrNull(lo)
    }

    /** Предыдущий кадр строго до кадра, показанного в [positionUs]. */
    fun previousFrameUs(framesUs: LongArray, positionUs: Long): Long? {
        val current = currentFrameUs(framesUs, positionUs) ?: return null
        var lo = 0
        var hi = framesUs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (framesUs[mid] < current) lo = mid + 1 else hi = mid
        }
        return if (lo > 0) framesUs[lo - 1] else null
    }

    /** Кадр, который показывается в момент [positionUs]: последний с меткой не позже позиции. */
    fun currentFrameUs(framesUs: LongArray, positionUs: Long): Long? {
        if (framesUs.isEmpty()) return null
        var lo = 0
        var hi = framesUs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (framesUs[mid] <= positionUs) lo = mid + 1 else hi = mid
        }
        return if (lo > 0) framesUs[lo - 1] else framesUs[0]
    }

    /**
     * Позиция в миллисекундах для перехода к кадру [frameUs]: проигрыватель показывает первый кадр
     * с меткой не раньше позиции, поэтому округление — вниз.
     */
    fun seekMsForFrame(frameUs: Long): Long = frameUs / 1000

    /** Ограничение интервала [start, end] длительностью [durationMs] и минимальной длиной [minMs]. */
    fun clampRange(start: Long, end: Long, durationMs: Long, minMs: Long = 100): Pair<Long, Long> {
        val s = start.coerceIn(0L, max(0L, durationMs - minMs))
        val e = end.coerceIn(min(durationMs, s + minMs), durationMs)
        return s to e
    }

    /** Сдвиг интервала целиком на [deltaMs] с сохранением длины, в пределах [0, durationMs]. */
    fun moveRange(start: Long, end: Long, deltaMs: Long, durationMs: Long): Pair<Long, Long> {
        val len = end - start
        val s = (start + deltaMs).coerceIn(0L, max(0L, durationMs - len))
        return s to s + len
    }
}
