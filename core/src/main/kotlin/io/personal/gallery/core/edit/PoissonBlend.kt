package io.personal.gallery.core.edit

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Согласование заливки с окружением (Пуассон, мембранная поправка). LaMa на крупной дыре уводит тон середины
 * заливки: на зернистом сером фоне до +12…−28 уровней (tools/segment, 30.10.2026), и при увеличении место удаления
 * видно светлым или тёмным пятном. Разность «исходник − заливка» на краю дыры гладко (гармонически)
 * продолжается внутрь и прибавляется к заливке: тон и край совпадают с окружением, мелкая фактура заливки
 * не меняется. Вне дыры ничего не меняется.
 */
object PoissonBlend {
    /** Кольцо вокруг дыры, по которому усредняется разность (шум исходника не переносится в поправку). */
    private const val RING = 3

    /** Сторона грубой сетки решения. */
    private const val COARSE = 96

    /** Наибольший разброс средних исходника по краю (по каналу), при котором окружение считается однородным. */
    private const val UNIFORM_SPREAD = 24.0

    /**
     * [original] и [patch] — ARGB [w]×[h]; [hole] — где [patch] заменяет исходник. Меняет [patch] внутри [hole].
     * Возвращает false, если вокруг дыры нет исходника (поправку не к чему привязать).
     */
    fun correct(original: IntArray, patch: IntArray, w: Int, h: Int, hole: BooleanArray): Boolean {
        val n = w * h
        require(original.size == n && patch.size == n && hole.size == n)
        if (hole.none { it }) return false
        // Расстояние до края дыры снаружи (outer) и изнутри (inner), 1..RING, шаги по 4 соседям: исходник берётся
        // сразу за краем, заливка — сразу перед ним (вне дыры заливка и так равна исходнику).
        fun ring(seedInside: Boolean): IntArray {
            val dist = IntArray(n) { if (hole[it] == seedInside) 0 else Int.MAX_VALUE }
            val queue = IntArray(n)
            var head = 0
            var tail = 0
            for (i in 0 until n) if (dist[i] == 0) queue[tail++] = i
            while (head < tail) {
                val i = queue[head++]
                val d = dist[i] + 1
                if (d > RING) continue
                val x = i % w
                val y = i / w
                if (x > 0 && dist[i - 1] > d) { dist[i - 1] = d; queue[tail++] = i - 1 }
                if (x < w - 1 && dist[i + 1] > d) { dist[i + 1] = d; queue[tail++] = i + 1 }
                if (y > 0 && dist[i - w] > d) { dist[i - w] = d; queue[tail++] = i - w }
                if (y < h - 1 && dist[i + w] > d) { dist[i + w] = d; queue[tail++] = i + w }
            }
            return dist
        }
        val outer = ring(true)
        val inner = ring(false)

        // Грубая сетка: в ячейке у края — разность средних (исходник снаружи − заливка внутри), граничное условие.
        val step = max(1, (max(w, h) + COARSE - 1) / COARSE)
        val gw = (w + step - 1) / step
        val gh = (h + step - 1) / step
        val g = gw * gh
        val outSum = Array(3) { DoubleArray(g) }
        val inSum = Array(3) { DoubleArray(g) }
        val outCount = IntArray(g)
        val inCount = IntArray(g)
        val inside = BooleanArray(g)
        for (i in 0 until n) {
            val c = (i / w / step) * gw + (i % w) / step
            if (hole[i]) inside[c] = true
            if (outer[i] in 1..RING) {
                val a = original[i]
                outSum[0][c] += (a shr 16) and 255; outSum[1][c] += (a shr 8) and 255; outSum[2][c] += a and 255
                outCount[c]++
            }
            if (inner[i] in 1..RING) {
                val b = patch[i]
                inSum[0][c] += (b shr 16) and 255; inSum[1][c] += (b shr 8) and 255; inSum[2][c] += b and 255
                inCount[c]++
            }
        }
        val count = IntArray(g) { if (outCount[it] > 0 && inCount[it] > 0 && inside[it]) 1 else 0 }
        // Однородное окружение (стена, пол, небо, ткань): средние исходника по краю различаются мало. Тогда низкие
        // частоты заливки берутся из окружения (мембрана по краю), а от модели остаётся мелкая фактура — так
        // убирается «горб» тона в середине. При сложном окружении (нога поперёк дыры) — только поправка края.
        val uniform = (0..2).all { ch ->
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (c in 0 until g) if (count[c] > 0) { val v = outSum[ch][c] / outCount[c]; lo = min(lo, v); hi = max(hi, v) }
            hi - lo <= UNIFORM_SPREAD
        }
        val sum = Array(3) { ch -> DoubleArray(g) {
            if (count[it] == 0) 0.0
            else if (uniform) outSum[ch][it] / outCount[it]
            else outSum[ch][it] / outCount[it] - inSum[ch][it] / inCount[it]
        } }
        // Низкие частоты самой заливки — средние по пикселям дыры в ячейке (для однородного режима).
        val lowSum = Array(3) { DoubleArray(g) }
        val lowCount = IntArray(g)
        if (uniform) for (i in 0 until n) {
            if (!hole[i]) continue
            val c = (i / w / step) * gw + (i % w) / step
            val b = patch[i]
            lowSum[0][c] += (b shr 16) and 255; lowSum[1][c] += (b shr 8) and 255; lowSum[2][c] += b and 255
            lowCount[c]++
        }
        if (count.sum() < 4) return false
        // Ячейка с кольцом — закреплённое значение; ячейка дыры без кольца — неизвестное; прочие — вне задачи.
        val fixed = BooleanArray(g) { count[it] > 0 }
        val unknown = BooleanArray(g) { inside[it] && !fixed[it] }
        val field = Array(3) { ch -> DoubleArray(g) { if (fixed[it]) sum[ch][it] / count[it] else 0.0 } }
        // Начальное приближение — среднее граничных значений, затем SOR.
        for (ch in 0..2) {
            var s = 0.0
            var k = 0
            for (c in 0 until g) if (fixed[c]) { s += field[ch][c]; k++ }
            val mean = if (k > 0) s / k else 0.0
            for (c in 0 until g) if (unknown[c]) field[ch][c] = mean
        }
        val omega = 1.9
        repeat(max(200, 3 * max(gw, gh))) {
            for (c in 0 until g) {
                if (!unknown[c]) continue
                val x = c % gw
                val y = c / gw
                for (ch in 0..2) {
                    val f = field[ch]
                    var s = 0.0
                    var k = 0
                    if (x > 0 && (fixed[c - 1] || unknown[c - 1])) { s += f[c - 1]; k++ }
                    if (x < gw - 1 && (fixed[c + 1] || unknown[c + 1])) { s += f[c + 1]; k++ }
                    if (y > 0 && (fixed[c - gw] || unknown[c - gw])) { s += f[c - gw]; k++ }
                    if (y < gh - 1 && (fixed[c + gw] || unknown[c + gw])) { s += f[c + gw]; k++ }
                    if (k > 0) f[c] += omega * (s / k - f[c])
                }
            }
        }
        // Билинейная поправка в пиксели дыры (по центрам ячеек, только по ячейкам задачи).
        val active = BooleanArray(g) { fixed[it] || unknown[it] }
        for (i in 0 until n) {
            if (!hole[i]) continue
            val fx = ((i % w) + 0.5) / step - 0.5
            val fy = ((i / w) + 0.5) / step - 0.5
            val x0 = fx.toInt().coerceIn(0, gw - 1)
            val y0 = fy.toInt().coerceIn(0, gh - 1)
            val x1 = min(x0 + 1, gw - 1)
            val y1 = min(y0 + 1, gh - 1)
            val tx = (fx - x0).coerceIn(0.0, 1.0)
            val ty = (fy - y0).coerceIn(0.0, 1.0)
            val p = patch[i]
            val rgb = IntArray(3)
            for (ch in 0..2) {
                val f = field[ch]
                var s = 0.0
                var wsum = 0.0
                fun add(c: Int, weight: Double) { if (active[c] && weight > 0) { s += f[c] * weight; wsum += weight } }
                add(y0 * gw + x0, (1 - tx) * (1 - ty))
                add(y0 * gw + x1, tx * (1 - ty))
                add(y1 * gw + x0, (1 - tx) * ty)
                add(y1 * gw + x1, tx * ty)
                val d = if (wsum > 0) s / wsum else 0.0
                val v = (p shr (16 - 8 * ch)) and 255
                rgb[ch] = if (!uniform) (v + d).roundToInt().coerceIn(0, 255) else {
                    // Заливка без своих низких частот (билинейно по средним ячеек) плюс мембрана окружения.
                    var ls = 0.0
                    var lw = 0.0
                    fun low(c: Int, weight: Double) { if (lowCount[c] > 0 && weight > 0) { ls += lowSum[ch][c] / lowCount[c] * weight; lw += weight } }
                    low(y0 * gw + x0, (1 - tx) * (1 - ty))
                    low(y0 * gw + x1, tx * (1 - ty))
                    low(y1 * gw + x0, (1 - tx) * ty)
                    low(y1 * gw + x1, tx * ty)
                    val base = if (lw > 0) ls / lw else v.toDouble()
                    (v - base + if (wsum > 0) d else base).roundToInt().coerceIn(0, 255)
                }
            }
            patch[i] = (p and -0x1000000) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
        }
        return true
    }
}
