package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Мозаика, следующая за объектом: рамки трекера ([VitTracker]) по кадрам → контрольные точки области
 * ([MosaicRegion.keys]). Координаты — доли кадра, как у [MosaicKey].
 */
object MosaicTracking {
    /** Рамка трекера в момент [timeMs]; null — объект на этом кадре не найден. */
    data class Sample(val timeMs: Long, val box: NRect?)

    /**
     * Контрольные точки по рамкам [samples] одного направления (по порядку слежения, от момента [pose].timeMs).
     * Центр области следует за центром рамки, сохраняя исходное смещение от неё; размер — по наибольшему
     * относительному росту стороны рамки (объект не вылезает из мозаики, когда меняет пропорции). Первая
     * найденная рамка — опорная: в этот момент область стоит, как её поставили. Где объект не найден, область
     * держит последнее положение. [unionMs] — мозаика кадра закрывает рамки соседних кадров в пределах ±unionMs
     * (не отстаёт при быстром движении).
     */
    fun follow(pose: MosaicKey, samples: List<Sample>, unionMs: Long = 0): List<MosaicKey> {
        val ref = samples.firstNotNullOfOrNull { it.box } ?: return emptyList()
        val refW = max(1e-4f, ref.right - ref.left)
        val refH = max(1e-4f, ref.bottom - ref.top)
        val refCx = (ref.left + ref.right) / 2
        val refCy = (ref.top + ref.bottom) / 2
        val held = ArrayList<NRect>(samples.size)
        var last = ref
        for (s in samples) {
            s.box?.let { last = it }
            held += last
        }
        val out = ArrayList<MosaicKey>(samples.size)
        var from = 0
        var to = 0
        for (i in samples.indices) {
            val t = samples[i].timeMs
            while (abs(samples[from].timeMs - t) > unionMs) from++
            if (to < i) to = i
            while (to + 1 < samples.size && abs(samples[to + 1].timeMs - t) <= unionMs) to++
            var l = held[i].left
            var tp = held[i].top
            var r = held[i].right
            var b = held[i].bottom
            for (j in from..to) {
                l = min(l, held[j].left)
                tp = min(tp, held[j].top)
                r = max(r, held[j].right)
                b = max(b, held[j].bottom)
            }
            val k = max((r - l) / refW, (b - tp) / refH)
            val cx = (l + r) / 2 + (pose.cx - refCx) * k
            val cy = (tp + b) / 2 + (pose.cy - refCy) * k
            out += MosaicKey(t, cx, cy, pose.scale * k)
        }
        return out
    }

    /**
     * Меньше точек при том же движении: точка убирается, если линейная интерполяция соседних даёт положение
     * не дальше [posTol] (доля кадра) и размер не дальше [scaleTol] (доля размера). Крайние точки остаются.
     */
    fun simplify(keys: List<MosaicKey>, posTol: Float = 0.002f, scaleTol: Float = 0.01f): List<MosaicKey> {
        if (keys.size <= 2) return keys
        val keep = BooleanArray(keys.size)
        keep[0] = true
        keep[keys.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to keys.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            var worst = -1
            var worstErr = 1f
            for (i in a + 1 until b) {
                val p = MosaicMath.interpolate(listOf(keys[a], keys[b]), keys[i].timeMs)
                val err = max(max(abs(p.cx - keys[i].cx), abs(p.cy - keys[i].cy)) / posTol,
                    abs(p.scale - keys[i].scale) / (max(1e-4f, keys[i].scale) * scaleTol))
                if (err > worstErr) {
                    worstErr = err
                    worst = i
                }
            }
            if (worst >= 0) {
                keep[worst] = true
                stack.addLast(a to worst)
                stack.addLast(worst to b)
            }
        }
        return keys.filterIndexed { i, _ -> keep[i] }
    }

    /** Промежутки (мс), где объект не найден подряд дольше [minMs]. */
    fun lostRanges(samples: List<Sample>, minMs: Long = 300): List<LongRange> {
        val sorted = samples.sortedBy { it.timeMs }
        val out = mutableListOf<LongRange>()
        var start = -1L
        var end = -1L
        for (s in sorted) {
            if (s.box == null) {
                if (start < 0) start = s.timeMs
                end = s.timeMs
            } else if (start >= 0) {
                if (end - start >= minMs) out += start..end
                start = -1
            }
        }
        if (start >= 0 && end - start >= minMs) out += start..end
        return out
    }

    /**
     * Область с движением по следу: точки внутри [fromMs]..[toMs] заменяются [tracked], снаружи остаются.
     */
    fun apply(region: MosaicRegion, tracked: List<MosaicKey>, fromMs: Long, toMs: Long): MosaicRegion {
        if (tracked.isEmpty()) return region
        val outside = region.keys.filter { it.timeMs < fromMs || it.timeMs > toMs }
        return region.copy(keys = (outside + tracked).sortedBy { it.timeMs }.distinctBy { it.timeMs })
    }
}
