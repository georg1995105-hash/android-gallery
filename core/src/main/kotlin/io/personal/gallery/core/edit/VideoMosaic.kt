package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class MosaicShape { RECT, BRUSH }

/**
 * Положение области в момент [timeMs]: центр в долях кадра и множитель размера. [visible] = false — с этого
 * момента до следующей точки область не показывается (объект ушёл из кадра).
 */
data class MosaicKey(val timeMs: Long, val cx: Float, val cy: Float, val scale: Float = 1f, val visible: Boolean = true)

/**
 * Область мозаики на видео (настоящая пикселизация). Координаты — доли исходного кадра (после поворота,
 * до холста), поэтому мозаика остаётся на объекте при любом формате холста.
 * RECT: [width]×[height] — размер в долях кадра при scale = 1.
 * BRUSH: [strokes] — точки как смещения от центра (доли кадра) при scale = 1; ширина — доля длинной стороны кадра.
 * [keys] — контрольные точки положения; между ними — линейная интерполяция, до первой и после последней — удержание;
 * от точки с visible = false до следующей точки область скрыта.
 * [block] — размер блока мозаики как доля длинной стороны кадра.
 */
data class MosaicRegion(
    val id: Long,
    val shape: MosaicShape,
    val width: Float,
    val height: Float,
    val strokes: List<MaskStroke> = emptyList(),
    val keys: List<MosaicKey>,
    val startMs: Long,
    val endMs: Long,
    val block: Float = DEFAULT_BLOCK,
) {
    init {
        require(keys.isNotEmpty()) { "Нужна хотя бы одна контрольная точка" }
    }

    fun visibleAt(timeMs: Long): Boolean = timeMs in startMs until endMs

    companion object {
        const val DEFAULT_BLOCK = 0.03f
        const val MIN_BLOCK = 0.008f
        const val MAX_BLOCK = 0.08f
    }
}

object MosaicMath {
    /** Rotate a source-attached region clockwise, including every motion key and brush offset. */
    fun rotated(region: MosaicRegion, quarterTurns: Int): MosaicRegion {
        var result = region
        repeat(Math.floorMod(quarterTurns, 4)) {
            result = result.copy(
                width = result.height,
                height = result.width,
                keys = result.keys.map { key -> key.copy(cx = 1f - key.cy, cy = key.cx) },
                strokes = result.strokes.map { stroke -> stroke.copy(points = stroke.points.map { NPoint(-it.y, it.x) }) },
            )
        }
        return result
    }

    /** Положение области в момент [timeMs] или null, если она в это время не показывается. */
    fun pose(region: MosaicRegion, timeMs: Long): MosaicKey? {
        if (!region.visibleAt(timeMs)) return null
        return interpolate(region.keys, timeMs).takeIf { it.visible }
    }

    fun interpolate(keys: List<MosaicKey>, timeMs: Long): MosaicKey {
        val first = keys.first()
        if (timeMs <= first.timeMs || keys.size == 1) return first.copy(timeMs = timeMs)
        val last = keys.last()
        if (timeMs >= last.timeMs) return last.copy(timeMs = timeMs)
        val i = keys.indexOfFirst { it.timeMs > timeMs }
        val a = keys[i - 1]
        val b = keys[i]
        // Скрытая точка действует до следующей; перед скрытой точкой область стоит на месте и исчезает в её момент.
        if (!a.visible || !b.visible) return a.copy(timeMs = timeMs)
        val t = (timeMs - a.timeMs).toFloat() / (b.timeMs - a.timeMs)
        return MosaicKey(timeMs, a.cx + (b.cx - a.cx) * t, a.cy + (b.cy - a.cy) * t, a.scale + (b.scale - a.scale) * t)
    }

    /**
     * Контрольная точка в момент [key].timeMs: заменяет существующую в пределах [toleranceMs]
     * (например, одного кадра), иначе добавляется. Список остаётся упорядоченным по времени.
     */
    fun withKey(region: MosaicRegion, key: MosaicKey, toleranceMs: Long = 20): MosaicRegion {
        val rest = region.keys.filter { abs(it.timeMs - key.timeMs) > toleranceMs }
        return region.copy(keys = (rest + key).sortedBy { it.timeMs })
    }

    /** Удаляет контрольную точку около [timeMs]; последняя точка не удаляется. */
    fun withoutKey(region: MosaicRegion, timeMs: Long, toleranceMs: Long = 20): MosaicRegion {
        val rest = region.keys.filter { abs(it.timeMs - timeMs) > toleranceMs }
        return if (rest.isEmpty()) region else region.copy(keys = rest)
    }

    /**
     * Новое положение области в момент [pose].timeMs: правит контрольную точку в этот момент, если она есть;
     * у неподвижной области (одна точка) сдвигает её целиком; иначе добавляет новую точку движения.
     */
    fun place(region: MosaicRegion, pose: MosaicKey, toleranceMs: Long = 20): MosaicRegion = when {
        keyNear(region, pose.timeMs, toleranceMs) != null || region.keys.size > 1 -> withKey(region, pose, toleranceMs)
        else -> region.copy(keys = listOf(pose.copy(timeMs = region.keys.single().timeMs)))
    }

    /** Добавляет к кисти мазки [frameStrokes] (доли кадра), нарисованные при положении [pose]. */
    fun appendStrokes(region: MosaicRegion, frameStrokes: List<MaskStroke>, pose: MosaicKey): MosaicRegion {
        val s = if (pose.scale > 0f) pose.scale else 1f
        val local = frameStrokes.map { st ->
            st.copy(points = st.points.map { NPoint((it.x - pose.cx) / s, (it.y - pose.cy) / s) }, width = st.width / s)
        }
        return region.copy(strokes = region.strokes + local)
    }

    fun keyNear(region: MosaicRegion, timeMs: Long, toleranceMs: Long = 20): MosaicKey? =
        region.keys.firstOrNull { abs(it.timeMs - timeMs) <= toleranceMs }

    /** Прямоугольник области в долях кадра (для BRUSH — габарит мазков с их толщиной). */
    fun bounds(region: MosaicRegion, pose: MosaicKey, frameW: Float, frameH: Float): NRect {
        val halfW: Float
        val halfH: Float
        if (region.shape == MosaicShape.RECT) {
            halfW = region.width * pose.scale / 2
            halfH = region.height * pose.scale / 2
        } else {
            val (w, h) = brushExtent(region, frameW, frameH)
            halfW = w * pose.scale
            halfH = h * pose.scale
        }
        return NRect(pose.cx - halfW, pose.cy - halfH, pose.cx + halfW, pose.cy + halfH)
    }

    /** Полуширина и полувысота мазков относительно центра области (доли кадра) при scale = 1. */
    fun brushExtent(region: MosaicRegion, frameW: Float, frameH: Float): Pair<Float, Float> {
        val long = max(frameW, frameH)
        var hx = 0f
        var hy = 0f
        for (s in region.strokes) {
            val rx = s.width * long / 2 / frameW
            val ry = s.width * long / 2 / frameH
            for (p in s.points) {
                hx = max(hx, abs(p.x) + rx)
                hy = max(hy, abs(p.y) + ry)
            }
        }
        return hx to hy
    }

    /**
     * Новая область-кисть из мазков [frameStrokes] в долях кадра: центр — середина габарита,
     * точки переводятся в смещения от центра.
     */
    fun brushRegion(id: Long, frameStrokes: List<MaskStroke>, timeMs: Long, startMs: Long, endMs: Long, block: Float): MosaicRegion? {
        val pts = frameStrokes.flatMap { it.points }
        if (pts.isEmpty()) return null
        val cx = (pts.minOf { it.x } + pts.maxOf { it.x }) / 2
        val cy = (pts.minOf { it.y } + pts.maxOf { it.y }) / 2
        val local = frameStrokes.map { s -> s.copy(points = s.points.map { NPoint(it.x - cx, it.y - cy) }) }
        return MosaicRegion(id, MosaicShape.BRUSH, 0f, 0f, local, listOf(MosaicKey(timeMs, cx, cy)), startMs, endMs, block)
    }

    /** Новая прямоугольная область по двум углам (доли кадра); null — слишком маленькая. */
    fun rectRegion(id: Long, a: NPoint, b: NPoint, timeMs: Long, startMs: Long, endMs: Long, block: Float): MosaicRegion? {
        val w = abs(a.x - b.x)
        val h = abs(a.y - b.y)
        if (w < 0.01f || h < 0.01f) return null
        val cx = (min(a.x, b.x) + max(a.x, b.x)) / 2
        val cy = (min(a.y, b.y) + max(a.y, b.y)) / 2
        return MosaicRegion(id, MosaicShape.RECT, w, h, keys = listOf(MosaicKey(timeMs, cx, cy)), startMs = startMs, endMs = endMs, block = block)
    }

    /** Сетка блоков привязана к кадру, а не к области: предпросмотр и экспорт делят кадр одинаково. */
    fun blockPx(block: Float, frameW: Float, frameH: Float): Float = max(2f, block * max(frameW, frameH))
}
