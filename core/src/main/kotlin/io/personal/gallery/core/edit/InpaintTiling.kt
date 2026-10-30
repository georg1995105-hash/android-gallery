package io.personal.gallery.core.edit

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Удаление тонкой длинной маски (строка надписи, провод) в высоком разрешении. Вход LaMa — 512×512: обычная
 * область (маска с контекстом в три её размера) для строки через всё фото сжимается в 4–6 раз, и заливка
 * выходит мутной. Здесь фрагмент вокруг маски берётся в масштабе [Plan.scale] (до 1 — исходные пиксели),
 * а LaMa проходит по нему окнами 512 с ядром [CORE]: каждое окно заполняет только своё ядро и видит уже
 * заполненные соседние ядра как контекст. Ещё не обработанные части дыры остаются дырой и в других окнах,
 * поэтому модель не продолжает в ядро буквы соседнего участка.
 */
object InpaintTiling {
    const val WINDOW = 512

    /** Сторона ядра окна; по краям — по [CONTEXT] клеток контекста. */
    const val CORE = 256
    const val CONTEXT = (WINDOW - CORE) / 2

    /** Наибольшая полутолщина дыры в клетках окна: вокруг остаётся не меньше половины окна контекста. */
    const val MAX_HALF_THICKNESS = 100f

    /** Наибольшая сторона рабочего фрагмента и число окон (≈1–3 с на окно на телефоне). */
    const val MAX_CANVAS = 2048
    const val MAX_WINDOWS = 12

    /** Окна используются, только если разрешение выше обычного хотя бы во столько раз. */
    const val MIN_GAIN = 1.5f

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    data class Window(val core: Box, val window: Box)

    data class Plan(val scale: Float, val windows: Int)

    /**
     * Масштаб рабочего фрагмента (исходник → клетки окна) или null, если обычной области достаточно.
     * [bboxW]×[bboxH] — рамка дыры, [halfThickness] — её наибольшая полутолщина (всё в пикселях исходника),
     * [singleScale] — масштаб обычной области (512 / её сторона). [countWindows] считает окна для масштаба.
     */
    fun plan(bboxW: Float, bboxH: Float, halfThickness: Float, singleScale: Float, countWindows: (Float) -> Int): Plan? {
        if (bboxW <= 0f || bboxH <= 0f || halfThickness <= 0f) return null
        var k = min(1f, MAX_HALF_THICKNESS / halfThickness)
        k = min(k, (MAX_CANVAS - 2 * CONTEXT) / max(bboxW, bboxH))
        repeat(8) {
            if (k < singleScale * MIN_GAIN) return null
            val n = countWindows(k)
            if (n <= MAX_WINDOWS) return if (n > 0) Plan(k, n) else null
            k *= sqrt(MAX_WINDOWS.toFloat() / n) * 0.97f
        }
        return null
    }

    /** Рамка клеток [hole] (w×h) или null, если дыра пуста. */
    fun bounds(hole: BooleanArray, w: Int, h: Int): Box? {
        var x0 = w
        var y0 = h
        var x1 = -1
        var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (hole[y * w + x]) {
            x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        }
        return if (x1 < 0) null else Box(x0, y0, x1 + 1, y1 + 1)
    }

    /** Наибольшее расстояние (шаги по 4 соседям) от клетки дыры до клетки вне её. */
    fun halfThickness(hole: BooleanArray, w: Int, h: Int): Int {
        val n = w * h
        val dist = IntArray(n) { if (hole[it]) Int.MAX_VALUE else 0 }
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        for (i in 0 until n) {
            if (!hole[i]) continue
            val x = i % w
            val y = i / w
            // Край изображения тоже граница: за ним контекста нет, но и дыры нет.
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                !hole[i - 1] || !hole[i + 1] || !hole[i - w] || !hole[i + w]) {
                dist[i] = 1
                queue[tail++] = i
            }
        }
        var best = 0
        while (head < tail) {
            val i = queue[head++]
            val d = dist[i]
            best = max(best, d)
            val x = i % w
            val y = i / w
            if (x > 0 && dist[i - 1] > d + 1) { dist[i - 1] = d + 1; queue[tail++] = i - 1 }
            if (x < w - 1 && dist[i + 1] > d + 1) { dist[i + 1] = d + 1; queue[tail++] = i + 1 }
            if (y > 0 && dist[i - w] > d + 1) { dist[i - w] = d + 1; queue[tail++] = i - w }
            if (y < h - 1 && dist[i + w] > d + 1) { dist[i + w] = d + 1; queue[tail++] = i + w }
        }
        return best
    }

    /**
     * Окна по фрагменту [w]×[h] с дырой [hole]: ядра [CORE] покрывают рамку дыры, пропускаются ядра без дыры.
     * Окно — ядро с контекстом, сдвинутое внутрь фрагмента; если фрагмент меньше [WINDOW], окно — весь размер.
     */
    fun windows(hole: BooleanArray, w: Int, h: Int): List<Window> {
        val b = bounds(hole, w, h) ?: return emptyList()
        val out = ArrayList<Window>()
        var ty = b.top
        while (ty < b.bottom) {
            var tx = b.left
            while (tx < b.right) {
                val core = Box(tx, ty, min(tx + CORE, b.right), min(ty + CORE, b.bottom))
                if (any(hole, w, core)) {
                    val ww = min(WINDOW, w)
                    val wh = min(WINDOW, h)
                    val cx = (core.left + core.right) / 2
                    val cy = (core.top + core.bottom) / 2
                    val wx = (cx - ww / 2).coerceIn(0, w - ww)
                    val wy = (cy - wh / 2).coerceIn(0, h - wh)
                    out += Window(core, Box(wx, wy, wx + ww, wy + wh))
                }
                tx += CORE
            }
            ty += CORE
        }
        return out
    }

    /** Число окон для дыры с рамкой [bboxW]×[bboxH] пикселей исходника при масштабе [scale] (оценка сверху). */
    fun windowCount(bboxW: Float, bboxH: Float, scale: Float): Int =
        (ceil(bboxW * scale / CORE).toInt().coerceAtLeast(1)) * (ceil(bboxH * scale / CORE).toInt().coerceAtLeast(1))

    private fun any(hole: BooleanArray, w: Int, box: Box): Boolean {
        for (y in box.top until box.bottom) for (x in box.left until box.right) if (hole[y * w + x]) return true
        return false
    }
}
