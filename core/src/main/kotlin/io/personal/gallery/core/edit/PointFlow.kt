package io.personal.gallery.core.edit

import kotlin.math.*

/** Local motion inside the selected object. Pyramidal Lucas–Kanade with forward/backward validation.
 * A neural score alone is not evidence that a tracker still follows the same wrist/face/object. */
class PointFlow {
    private data class Point(val x: Float, val y: Float)
    private class Gray(val values: FloatArray, val w: Int, val h: Int) {
        fun at(x: Float, y: Float): Float {
            val ix = floor(x).toInt().coerceIn(0, w - 2)
            val iy = floor(y).toInt().coerceIn(0, h - 2)
            val fx = (x - ix).coerceIn(0f, 1f)
            val fy = (y - iy).coerceIn(0f, 1f)
            val i = iy * w + ix
            return (values[i] * (1 - fx) + values[i + 1] * fx) * (1 - fy) +
                (values[i + w] * (1 - fx) + values[i + w + 1] * fx) * fy
        }
        fun inside(x: Float, y: Float) = x >= 4 && y >= 4 && x < w - 5 && y < h - 5
    }
    private var previous: List<Gray> = emptyList()
    private var pixels: IntArray? = null
    private var points = emptyList<Point>()
    private var box = VitTracker.Box(0, 0, 1, 1)
    private var originX = 0f
    private var originY = 0f
    var support: Int = 0
        private set

    fun init(argb: IntArray, w: Int, h: Int, target: VitTracker.Box) {
        previous = pyramid(argb, w, h)
        pixels = argb
        box = target
        originX = target.x.toFloat()
        originY = target.y.toFloat()
        points = corners(previous.first(), target)
        support = points.size
    }

    /** Keep the motion anchor aligned with the accepted target, without replacing surviving features. */
    fun anchor(argb: IntArray, w: Int, h: Int, target: VitTracker.Box) {
        if (pixels !== argb || previous.isEmpty()) { init(argb, w, h, target); return }
        if (target != box) {
            originX = target.x.toFloat()
            originY = target.y.toFloat()
        }
        box = target
        if (points.size < 12) points = corners(previous.first(), target)
    }

    fun next(argb: IntArray, w: Int, h: Int): VitTracker.Box? {
        if (previous.isEmpty() || previous[0].w != w || previous[0].h != h) return null
        val next = pyramid(argb, w, h)
        val pairs = points.mapNotNull { p ->
            val q = track(previous, next, p) ?: return@mapNotNull null
            val back = track(next, previous, q) ?: return@mapNotNull null
            if (hypot(back.x - p.x, back.y - p.y) > 1.25f) return@mapNotNull null
            p to q
        }
        val attempted = points.size
        previous = next
        pixels = argb
        points = emptyList()
        support = 0
        if (pairs.size < 5 || pairs.size < attempted * .35f) return null
        val dx = median(pairs.map { it.second.x - it.first.x })
        val dy = median(pairs.map { it.second.y - it.first.y })
        val errors = pairs.map { hypot(it.second.x - it.first.x - dx, it.second.y - it.first.y - dy) }
        val cutoff = max(1.5f, median(errors) * 3)
        val consistent = pairs.filterIndexed { i, _ -> errors[i] <= cutoff }
        if (consistent.size < 5 || consistent.size < pairs.size * .6f) return null
        val mx = median(consistent.map { it.second.x - it.first.x })
        val my = median(consistent.map { it.second.y - it.first.y })
        points = consistent.map { it.second }
        support = points.size
        originX += mx
        originY += my
        box = VitTracker.clip(box.copy(x = originX.roundToInt(), y = originY.roundToInt()), w, h, 4)
        return box
    }

    private fun track(a: List<Gray>, b: List<Gray>, point: Point): Point? {
        var displacement = Point(0f, 0f)
        var started = false
        for (level in min(a.size, b.size) - 1 downTo 0) {
            val scale = (1 shl level).toFloat()
            val p = Point(point.x / scale, point.y / scale)
            if (!a[level].inside(p.x, p.y)) continue
            var q = Point(p.x + displacement.x / scale, p.y + displacement.y / scale)
            started = true
            var xx = 0f; var xy = 0f; var yy = 0f
            val gx = FloatArray(25); val gy = FloatArray(25); val sample = FloatArray(25)
            var i = 0
            for (dy in -2..2) for (dx in -2..2) {
                val x = p.x + dx; val y = p.y + dy
                gx[i] = (a[level].at(x + 1, y) - a[level].at(x - 1, y)) / 2
                gy[i] = (a[level].at(x, y + 1) - a[level].at(x, y - 1)) / 2
                sample[i] = a[level].at(x, y)
                xx += gx[i] * gx[i]; xy += gx[i] * gy[i]; yy += gy[i] * gy[i]
                i++
            }
            val determinant = xx * yy - xy * xy
            if (determinant < 1f) { if (level == 0) return null else continue }
            for (iteration in 0 until 15) {
                if (!b[level].inside(q.x, q.y)) return null
                var bx = 0f; var by = 0f; var error = 0f
                i = 0
                for (dy in -2..2) for (dx in -2..2) {
                    val residual = sample[i] - b[level].at(q.x + dx, q.y + dy)
                    bx += gx[i] * residual; by += gy[i] * residual
                    error += abs(residual)
                    i++
                }
                val ux = (yy * bx - xy * by) / determinant
                val uy = (xx * by - xy * bx) / determinant
                if (!ux.isFinite() || !uy.isFinite() || abs(ux) > 6 || abs(uy) > 6) return null
                q = Point(q.x + ux, q.y + uy)
                if (ux * ux + uy * uy < .0025f) {
                    if (level == 0 && error / 25 > 20) return null
                    break
                }
            }
            displacement = Point((q.x - p.x) * scale, (q.y - p.y) * scale)
        }
        val q = Point(point.x + displacement.x, point.y + displacement.y)
        return q.takeIf { started && b[0].inside(it.x, it.y) }
    }

    private fun corners(gray: Gray, box: VitTracker.Box): List<Point> {
        val candidates = ArrayList<Pair<Float, Point>>()
        // Loose user selections include background at their rim; it must not anchor a moving wrist to the wall.
        val insetX = max(2, (box.w * .12f).roundToInt())
        val insetY = max(2, (box.h * .12f).roundToInt())
        val x0 = max(4, box.x + insetX); val y0 = max(4, box.y + insetY)
        val x1 = min(gray.w - 5, box.x + box.w - insetX); val y1 = min(gray.h - 5, box.y + box.h - insetY)
        for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) {
            var xx = 0f; var xy = 0f; var yy = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val i = (y + dy) * gray.w + x + dx
                val gx = (gray.values[i + 1] - gray.values[i - 1]) / 2
                val gy = (gray.values[i + gray.w] - gray.values[i - gray.w]) / 2
                xx += gx * gx; xy += gx * gy; yy += gy * gy
            }
            val eigen = (xx + yy - sqrt((xx - yy).pow(2) + 4 * xy * xy)) / 2
            if (eigen > 80) candidates += eigen to Point(x.toFloat(), y.toFloat())
        }
        val chosen = ArrayList<Point>()
        for ((_, point) in candidates.sortedByDescending { it.first }) {
            if (chosen.none { hypot(it.x - point.x, it.y - point.y) < 4 }) chosen += point
            if (chosen.size == 40) break
        }
        return chosen
    }

    private fun pyramid(argb: IntArray, w: Int, h: Int): List<Gray> {
        val levels = arrayListOf(Gray(FloatArray(argb.size) { i ->
            val p = argb[i]
            .299f * ((p shr 16) and 255) + .587f * ((p shr 8) and 255) + .114f * (p and 255)
        }, w, h))
        while (levels.size < 4 && min(levels.last().w, levels.last().h) >= 40) {
            val previous = levels.last(); val nw = previous.w / 2; val nh = previous.h / 2
            levels += Gray(FloatArray(nw * nh) { i ->
                val x = (i % nw) * 2; val y = (i / nw) * 2; val p = y * previous.w + x
                (previous.values[p] + previous.values[p + 1] + previous.values[p + previous.w] + previous.values[p + previous.w + 1]) / 4
            }, nw, nh)
        }
        return levels
    }

    private fun median(values: List<Float>): Float = values.sorted()[values.size / 2]
}
