package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Подсказка модели выделения: точка в пикселях изображения; [label] 1 — объект, 2/3 — углы рамки, -1 — пустая. */
data class PromptPoint(val x: Float, val y: Float, val label: Int)

/**
 * Автоопределение объекта для умного ластика: подсказка модели из мазка и разбор её маски в контуры —
 * закрашенные мазки маски ([MaskStroke.fill]), с которыми дальше работает обычный конвейер удаления.
 * Тот же порядок шагов, что в tools/segment/segment_eval.py.
 */
object ObjectMask {
    /** Маска шире этой доли кадра — модель выделила фон, а не объект: результат не используется. */
    const val MAX_FRACTION = 0.5f

    /** Длинная сторона кадра, на которой работает модель. */
    const val MODEL_SIDE = 1024

    /** Наибольшее число точек вдоль мазка в подсказке. */
    private const val STROKE_POINTS = 6

    /** Касание: мазок без заметного движения. */
    fun isTap(stroke: MaskStroke, imageW: Int, imageH: Int): Boolean {
        val maxSide = max(imageW, imageH).toFloat()
        val xs = stroke.points.map { it.x * imageW }
        val ys = stroke.points.map { it.y * imageH }
        return max(xs.max() - xs.min(), ys.max() - ys.min()) < max(stroke.width * maxSide / 2, maxSide * 0.01f)
    }

    /** Сколько раз рамка поиска расширяется, пока объект в неё упирается. */
    const val MAX_WIDEN = 3

    /** Рамка мазка с его шириной в пикселях изображения: left, top, right, bottom. */
    fun box(stroke: MaskStroke, imageW: Int, imageH: Int): FloatArray {
        val r = stroke.width * max(imageW, imageH) / 2
        return floatArrayOf(
            stroke.points.minOf { it.x } * imageW - r, stroke.points.minOf { it.y } * imageH - r,
            stroke.points.maxOf { it.x } * imageW + r, stroke.points.maxOf { it.y } * imageH + r,
        )
    }

    /**
     * Рамка [box] вдвое больше по выбранным осям, с тем же центром и в пределах кадра. Только по оси, где объект
     * упёрся в рамку: тонкий мазок через значок растит рамку поперёк мазка, мазок по части надписи — вдоль
     * строки, не захватывая плашку под ней.
     */
    fun widen(box: FloatArray, horizontal: Boolean, vertical: Boolean, imageW: Int, imageH: Int): FloatArray {
        val (l, t, r, b) = box
        val hw = if (horizontal) r - l else (r - l) / 2
        val hh = if (vertical) b - t else (b - t) / 2
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        return floatArrayOf(
            max(0f, cx - hw), max(0f, cy - hh), min(imageW.toFloat(), cx + hw), min(imageH.toFloat(), cy + hh),
        )
    }

    /** Касание — одна точка; мазок — рамка поиска [box] (по умолчанию рамка мазка) и точки вдоль мазка. */
    fun prompt(
        stroke: MaskStroke,
        imageW: Int,
        imageH: Int,
        box: FloatArray = box(stroke, imageW, imageH),
    ): List<PromptPoint> {
        val pts = stroke.points.map { it.x * imageW to it.y * imageH }
        if (isTap(stroke, imageW, imageH)) {
            val (x, y) = pts[pts.size / 2]
            return listOf(PromptPoint(x, y, 1), PromptPoint(0f, 0f, -1))
        }
        val (x0, y0, x1, y1) = box
        val corners = listOf(PromptPoint(x0, y0, 2), PromptPoint(x1, y1, 3))
        val n = min(STROKE_POINTS, pts.size)
        val along = (0 until n).map { i ->
            val (x, y) = pts[if (n == 1) 0 else (i * (pts.size - 1).toFloat() / (n - 1)).roundToInt()]
            PromptPoint(x, y, 1)
        }
        return corners + along
    }

    /**
     * Оси, по которым объект упирается в рамку поиска [box]: (левая/правая стороны, верх/низ). Упор — объект
     * занимает больше 10 % пары сторон. Стороны на краю кадра не считаются: там объект обрезан снимком.
     */
    fun clippedAxes(mask: BooleanArray, w: Int, h: Int, box: FloatArray): Pair<Boolean, Boolean> {
        val (l, t, r, b) = box
        val x0 = l.toInt().coerceIn(0, w - 1)
        val x1 = r.toInt().coerceIn(0, w - 1)
        val y0 = t.toInt().coerceIn(0, h - 1)
        val y1 = b.toInt().coerceIn(0, h - 1)
        fun touches(sides: List<Pair<Boolean, (Int) -> Int>>, cells: IntRange): Boolean {
            var on = 0
            var total = 0
            for ((inside, at) in sides) {
                if (!inside) continue
                for (c in cells) { total++; if (mask[at(c)]) on++ }
            }
            return total > 0 && on > total * 0.1f
        }
        val horizontal = touches(listOf((x0 > 0) to { y: Int -> y * w + x0 }, (x1 < w - 1) to { y: Int -> y * w + x1 }), y0..y1)
        val vertical = touches(listOf((y0 > 0) to { x: Int -> y0 * w + x }, (y1 < h - 1) to { x: Int -> y1 * w + x }), x0..x1)
        return horizontal to vertical
    }

    /** Объект упирается в рамку поиска [box] хотя бы по одной оси ([clippedAxes]) — значит, он больше рамки. */
    fun clipped(mask: BooleanArray, w: Int, h: Int, box: FloatArray): Boolean =
        clippedAxes(mask, w, h, box).let { it.first || it.second }

    /**
     * Шире выделено продолжение прежнего объекта: новая маска [wider] сохраняет не меньше 80 % прежней [prev].
     * Иначе модель перешла на другой объект рядом — тогда остаётся прежнее выделение.
     */
    fun continues(prev: BooleanArray, wider: BooleanArray): Boolean {
        var kept = 0
        var total = 0
        for (i in prev.indices) if (prev[i]) { total++; if (wider[i]) kept++ }
        return total > 0 && kept >= total * 0.8f
    }

    /** Мазок на сетке w×h (true — закрашено); [stroke] в долях изображения, ширина — доля длинной стороны. */
    fun rasterize(stroke: MaskStroke, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        val r = max(1f, stroke.width * max(w, h) / 2)
        val pts = stroke.points.map { it.x * w to it.y * h }
        fun disc(cx: Float, cy: Float) {
            val xa = (cx - r).toInt().coerceIn(0, w - 1)
            val xb = ceil(cx + r).toInt().coerceIn(0, w - 1)
            val ya = (cy - r).toInt().coerceIn(0, h - 1)
            val yb = ceil(cy + r).toInt().coerceIn(0, h - 1)
            for (y in ya..yb) for (x in xa..xb) {
                if (hypot(x + 0.5f - cx, y + 0.5f - cy) <= r) out[y * w + x] = true
            }
        }
        disc(pts[0].first, pts[0].second)
        for (i in 1 until pts.size) {
            val (ax, ay) = pts[i - 1]
            val (bx, by) = pts[i]
            val steps = max(1, ceil(hypot(bx - ax, by - ay) / (r / 2)).toInt())
            for (s in 1..steps) disc(ax + (bx - ax) * s / steps, ay + (by - ay) * s / steps)
        }
        return out
    }

    /** Метки связных областей (8-связность): 0 — фон, 1..n — области. */
    fun label(mask: BooleanArray, w: Int, h: Int): Pair<IntArray, Int> {
        val labels = IntArray(w * h)
        var n = 0
        val stack = IntArray(w * h)
        for (start in mask.indices) {
            if (!mask[start] || labels[start] != 0) continue
            n++
            var top = 0
            stack[top++] = start
            labels[start] = n
            while (top > 0) {
                val i = stack[--top]
                val x = i % w
                val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (mask[j] && labels[j] == 0) {
                        labels[j] = n
                        stack[top++] = j
                    }
                }
            }
        }
        return labels to n
    }

    /**
     * Маска модели → только области, которых касается мазок [seed] (с запасом в 3 пикселя), с заполненными дырами.
     * Пустой результат — модель ничего не нашла под мазком или выделила почти весь кадр (фон).
     */
    fun select(mask: BooleanArray, seed: BooleanArray, w: Int, h: Int): BooleanArray {
        val area = mask.count { it }
        if (area == 0 || area > w * h * MAX_FRACTION) return BooleanArray(w * h)
        val (labels, _) = label(mask, w, h)
        val keep = HashSet<Int>()
        for (i in seed.indices) {
            if (!seed[i]) continue
            val x = i % w
            val y = i / w
            for (dy in -3..3) for (dx in -3..3) {
                val nx = x + dx
                val ny = y + dy
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                val l = labels[ny * w + nx]
                if (l != 0) keep += l
            }
        }
        val out = BooleanArray(w * h) { labels[it] != 0 && labels[it] in keep }
        return fillHoles(out, w, h)
    }

    /** Заполняет дыры: фон, недостижимый от края кадра (4-связность), становится объектом. */
    fun fillHoles(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val outside = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var top = 0
        fun push(i: Int) {
            if (!mask[i] && !outside[i]) {
                outside[i] = true
                stack[top++] = i
            }
        }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (top > 0) {
            val i = stack[--top]
            val x = i % w
            val y = i / w
            if (x > 0) push(i - 1)
            if (x < w - 1) push(i + 1)
            if (y > 0) push(i - w)
            if (y < h - 1) push(i + w)
        }
        return BooleanArray(w * h) { !outside[it] }
    }

    /**
     * Кайма объекта: маска растёт до [maxPx] пикселей (шагами по 4 соседям) только в пиксели, заметно отличные
     * от фона вокруг (сглаженный край, ореол, тень), связно с объектом. Фон — медиана цвета кольца сразу за
     * пределом роста. Соседний объект, отделённый от этого полосой фона, не захватывается — в отличие от
     * равномерного расширения, которое съедало соседние строки текста. [pixels] — ARGB кадра w×h.
     * Как grow_halo в tools/segment/segment_eval.py.
     */
    fun growHalo(mask: BooleanArray, pixels: IntArray, w: Int, h: Int, maxPx: Int, tolerance: Int = 28): BooleanArray {
        if (maxPx < 1) return mask
        val area = Area.of(mask, w, h, maxPx + 7) ?: return mask
        val bg = area.ringMedian(pixels, maxPx + 2, maxPx + 6) ?: return mask
        return area.grow(maxPx) { i ->
            val p = pixels[i]
            abs(((p shr 16) and 255) - bg[0]) > tolerance || abs(((p shr 8) and 255) - bg[1]) > tolerance ||
                abs((p and 255) - bg[2]) > tolerance
        }
    }

    /**
     * Тень объекта: маска растёт до [maxPx] шагов в примыкающие пиксели темнее фона вокруг (яркость ниже
     * [darker] от фона, но не чернее [deepest]) того же оттенка (доли каналов отличаются не больше [hue]) —
     * тень на полу или стене уходит вместе с объектом. Отдельное тёмное пятно рядом не захватывается: рост
     * идёт только связно от объекта. Если «тень» вышла больше полутора площадей объекта — это не тень, маска
     * не меняется. Как grow_shadow в tools/segment/segment_eval.py.
     */
    fun growShadow(
        mask: BooleanArray,
        pixels: IntArray,
        w: Int,
        h: Int,
        maxPx: Int,
        darker: Float = 0.88f,
        deepest: Float = 0.3f,
        hue: Float = 0.06f,
    ): BooleanArray {
        if (maxPx < 1) return mask
        val area = Area.of(mask, w, h, maxPx + 9) ?: return mask
        val bg = area.ringMedian(pixels, maxPx + 3, maxPx + 8) ?: return mask
        val lb = (bg[0] + bg[1] + bg[2]).toFloat()
        if (lb < 30f) return mask
        val shares = FloatArray(3) { bg[it] / lb }
        val grown = area.grow(maxPx) { i ->
            val p = pixels[i]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            val lum = (r + g + b).toFloat()
            lum < darker * lb && lum > deepest * lb && lum > 0f &&
                abs(r / lum - shares[0]) < hue && abs(g / lum - shares[1]) < hue && abs(b / lum - shares[2]) < hue
        }
        val before = mask.count { it }
        val added = grown.count { it } - before
        return if (added > before * 1.5f) mask else grown
    }

    /** Рамка маски с запасом [pad], расстояния от маски (шаги по 4 соседям) в ней; общая часть роста маски. */
    private class Area(
        val mask: BooleanArray,
        val w: Int,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
        val dist: IntArray,
    ) {
        /** Медиана каждого канала по кольцу inner < d ≤ outer; null — кольцо пустое. */
        fun ringMedian(pixels: IntArray, inner: Int, outer: Int): IntArray? {
            val hist = Array(3) { IntArray(256) }
            var count = 0
            for (y in y0..y1) for (x in x0..x1) {
                val i = y * w + x
                val d = dist[i]
                if (d <= inner || d > outer) continue
                val p = pixels[i]
                hist[0][(p shr 16) and 255]++
                hist[1][(p shr 8) and 255]++
                hist[2][p and 255]++
                count++
            }
            if (count == 0) return null
            return IntArray(3) { c ->
                var acc = 0
                var v = 0
                while (v < 255 && acc + hist[c][v] <= count / 2) { acc += hist[c][v]; v++ }
                v
            }
        }

        /** Рост от маски по 4 соседям не дальше [steps] шагов, только в пиксели, где [allowed]. */
        fun grow(steps: Int, allowed: (Int) -> Boolean): BooleanArray {
            val grown = mask.copyOf()
            val step = IntArray(grown.size)
            val queue = IntArray((x1 - x0 + 1) * (y1 - y0 + 1))
            var head = 0
            var tail = 0
            for (y in y0..y1) for (x in x0..x1) if (mask[y * w + x]) queue[tail++] = y * w + x
            fun visit(from: Int, j: Int) {
                if (grown[j] || !allowed(j)) return
                grown[j] = true
                step[j] = step[from] + 1
                queue[tail++] = j
            }
            while (head < tail) {
                val i = queue[head++]
                if (step[i] >= steps) continue
                val x = i % w
                val y = i / w
                if (x > x0) visit(i, i - 1)
                if (x < x1) visit(i, i + 1)
                if (y > y0) visit(i, i - w)
                if (y < y1) visit(i, i + w)
            }
            return grown
        }

        companion object {
            fun of(mask: BooleanArray, w: Int, h: Int, pad: Int): Area? {
                var mx0 = w
                var my0 = h
                var mx1 = -1
                var my1 = -1
                for (i in mask.indices) if (mask[i]) {
                    val x = i % w
                    val y = i / w
                    if (x < mx0) mx0 = x
                    if (x > mx1) mx1 = x
                    if (y < my0) my0 = y
                    if (y > my1) my1 = y
                }
                if (mx1 < 0) return null
                val x0 = max(0, mx0 - pad)
                val y0 = max(0, my0 - pad)
                val x1 = min(w - 1, mx1 + pad)
                val y1 = min(h - 1, my1 + pad)
                val dist = IntArray(w * h) { Int.MAX_VALUE }
                val queue = IntArray((x1 - x0 + 1) * (y1 - y0 + 1))
                var head = 0
                var tail = 0
                for (y in y0..y1) for (x in x0..x1) {
                    val i = y * w + x
                    if (mask[i]) { dist[i] = 0; queue[tail++] = i }
                }
                while (head < tail) {
                    val i = queue[head++]
                    val d = dist[i] + 1
                    if (d > pad) continue
                    val x = i % w
                    val y = i / w
                    if (x > x0 && dist[i - 1] > d) { dist[i - 1] = d; queue[tail++] = i - 1 }
                    if (x < x1 && dist[i + 1] > d) { dist[i + 1] = d; queue[tail++] = i + 1 }
                    if (y > y0 && dist[i - w] > d) { dist[i - w] = d; queue[tail++] = i - w }
                    if (y < y1 && dist[i + w] > d) { dist[i + w] = d; queue[tail++] = i + w }
                }
                return Area(mask, w, x0, y0, x1, y1, dist)
            }
        }
    }

    /** Длинная сторона рамки маски в пикселях сетки (0 — пустая маска). */
    fun side(mask: BooleanArray, w: Int, h: Int): Int {
        var x0 = w
        var y0 = h
        var x1 = -1
        var y1 = -1
        for (i in mask.indices) if (mask[i]) {
            val x = i % w
            val y = i / w
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        return if (x1 < 0) 0 else max(x1 - x0, y1 - y0) + 1
    }

    /**
     * Вариант касания из масок модели (площади [areas] после [select], оценки [scores] — при равной площади
     * берётся увереннее). Модель даёт для точки часть объекта, объект и объект с подложкой: берётся средний
     * по площади из непустых, из двух — меньший. Самый уверенный вариант подходит хуже: по QR на этикетке
     * он выделял всю этикетку, по надписи — одну букву (tools/segment/segment_eval.py). -1 — все пустые.
     */
    fun chooseTap(areas: IntArray, scores: FloatArray): Int {
        val options = areas.indices.filter { areas[it] > 0 }
            .sortedWith(compareBy<Int> { areas[it] }.thenByDescending { scores[it] })
        return when (options.size) {
            0 -> -1
            1, 2 -> options[0]
            else -> options[options.size / 2]
        }
    }

    /**
     * Повторное касание уже выделенного объекта площадью [current]: наименьший вариант заметно крупнее
     * (больше чем на 15 %). -1 — крупнее нет.
     */
    fun nextLarger(areas: IntArray, current: Int): Int {
        var pick = -1
        for (i in areas.indices) if (areas[i] > current * 1.15f && (pick < 0 || areas[i] < areas[pick])) pick = i
        return pick
    }

    /** Точка [p] внутри замкнутого контура [outline] (доли кадра; чётно-нечётное правило). */
    fun contains(outline: List<NPoint>, p: NPoint): Boolean {
        var inside = false
        var j = outline.size - 1
        for (i in outline.indices) {
            val a = outline[i]
            val b = outline[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** Закрашенные контуры [outlines] (доли кадра) на сетке w×h: пиксель внутри, если внутри его центр. */
    fun fill(outlines: List<List<NPoint>>, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        var crossings = FloatArray(16)
        for (outline in outlines) {
            if (outline.size < 3) continue
            for (y in 0 until h) {
                val py = (y + 0.5f) / h
                var n = 0
                var j = outline.size - 1
                for (i in outline.indices) {
                    val a = outline[i]
                    val b = outline[j]
                    if ((a.y > py) != (b.y > py)) {
                        if (n == crossings.size) crossings = crossings.copyOf(n * 2)
                        crossings[n++] = ((b.x - a.x) * (py - a.y) / (b.y - a.y) + a.x) * w
                    }
                    j = i
                }
                java.util.Arrays.sort(crossings, 0, n)
                var k = 0
                while (k + 1 < n) {
                    val from = ceil(crossings[k] - 0.5f).toInt().coerceAtLeast(0)
                    val to = (ceil(crossings[k + 1] - 0.5f).toInt() - 1).coerceAtMost(w - 1)
                    for (x in from..to) out[y * w + x] = true
                    k += 2
                }
            }
        }
        return out
    }

    /**
     * Внешние контуры областей маски (обход соседей Мура, по центрам пикселей) в долях кадра,
     * упрощённые с допуском [tolerancePx] пикселей сетки. Области меньше [minPixels] пропускаются.
     */
    fun outlines(mask: BooleanArray, w: Int, h: Int, tolerancePx: Float = 1f, minPixels: Int = 4): List<List<NPoint>> {
        val (labels, n) = label(mask, w, h)
        val sizes = IntArray(n + 1)
        for (l in labels) sizes[l]++
        val seen = BooleanArray(n + 1)
        val result = ArrayList<List<NPoint>>()
        for (start in labels.indices) {
            val l = labels[start]
            if (l == 0 || seen[l]) continue
            seen[l] = true
            if (sizes[l] < minPixels) continue
            val contour = trace(labels, l, start, w, h)
            val simplified = simplify(contour.map { (x, y) -> (x + 0.5f) to (y + 0.5f) }, tolerancePx)
            result += simplified.map { (x, y) -> NPoint(x / w, y / h) }
        }
        return result
    }

    // По часовой стрелке, начиная с запада (y вниз).
    private val DX = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
    private val DY = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)

    /** Обход внешней границы области [l]; [start] — её первый пиксель в порядке строк (запад от него — фон). */
    private fun trace(labels: IntArray, l: Int, start: Int, w: Int, h: Int): List<Pair<Int, Int>> {
        fun inside(x: Int, y: Int) = x in 0 until w && y in 0 until h && labels[y * w + x] == l
        val sx = start % w
        val sy = start / w
        val out = ArrayList<Pair<Int, Int>>()
        out += sx to sy
        var x = sx
        var y = sy
        var back = 0 // направление на фоновый соседний пиксель, откуда пришли
        var second: Pair<Int, Int>? = null
        val limit = 4 * w * h + 8
        for (step in 0 until limit) {
            var found = -1
            for (k in 1..8) {
                val d = (back + k) % 8
                if (inside(x + DX[d], y + DY[d])) { found = d; break }
            }
            if (found < 0) break // одиночный пиксель
            val prev = (found + 7) % 8
            val bx = x + DX[prev]
            val by = y + DY[prev]
            x += DX[found]
            y += DY[found]
            back = (0 until 8).first { x + DX[it] == bx && y + DY[it] == by }
            if (second == null) second = x to y
            else if (out.size > 1 && out.last() == (sx to sy) && (x to y) == second) {
                out.removeAt(out.size - 1)
                break
            }
            out += x to y
        }
        return out
    }

    /** Упрощение ломаной (Дуглас — Пекер) для замкнутого контура. */
    fun simplify(points: List<Pair<Float, Float>>, tolerance: Float): List<Pair<Float, Float>> {
        if (points.size < 4) return points
        val keep = BooleanArray(points.size)
        // Замкнутый контур делится на две части: от первой точки до самой дальней от неё и обратно.
        val far = points.indices.maxBy { hypot(points[it].first - points[0].first, points[it].second - points[0].second) }
        keep[0] = true
        keep[far] = true
        fun dp(a: Int, b: Int) {
            if (b <= a + 1) return
            val (ax, ay) = points[a]
            val (bx, by) = points[b % points.size]
            val len = hypot(bx - ax, by - ay)
            var best = -1
            var dist = tolerance
            for (i in a + 1 until b) {
                val (px, py) = points[i]
                val d = if (len < 1e-6f) hypot(px - ax, py - ay)
                else abs((bx - ax) * (ay - py) - (ax - px) * (by - ay)) / len
                if (d > dist) { dist = d; best = i }
            }
            if (best >= 0) {
                keep[best] = true
                dp(a, best)
                dp(best, b)
            }
        }
        dp(0, far)
        dp(far, points.size)
        return points.filterIndexed { i, _ -> keep[i] }
    }
}
