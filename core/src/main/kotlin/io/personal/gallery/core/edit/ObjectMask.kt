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
    /**
     * Insert an asynchronous selection beside its prompt, before any newer manual corrections.
     * Identity distinguishes repeated taps at exactly the same coordinates. An undone prompt cannot
     * resurrect its selection; cycling replaces only the contours belonging to the earlier selection.
     */
    fun withSelection(
        strokes: List<MaskStroke>,
        prompt: MaskStroke,
        found: List<MaskStroke>,
        replaced: List<MaskStroke>? = null,
    ): List<MaskStroke> {
        val index = strokes.indexOfFirst { it === prompt }
        if (index < 0 || (replaced == null && found.isEmpty())) return strokes
        if (replaced == null) return strokes.take(index + 1) + found + strokes.drop(index + 1)
        if (found.isEmpty()) return strokes.filterIndexed { i, _ -> i != index }
        // Cycling also keeps corrections on top: replace the contours where they originally stood.
        fun oldSelection(i: Int) = i < index && replaced.any { it === strokes[i] }
        val insertAt = (0 until index).firstOrNull(::oldSelection) ?: index
        return buildList {
            for (i in strokes.indices) {
                if (i == insertAt) addAll(found)
                if (i != index && !oldSelection(i)) add(strokes[i])
            }
        }
    }

    /** Маска шире этой доли кадра — модель выделила фон, а не объект: результат не используется. */
    const val MAX_FRACTION = 0.5f

    /** The 50% background limit is measured against the whole photo, also when SAM sees a zoomed fragment. */
    fun maxFraction(region: NRect): Float = (MAX_FRACTION / (region.width * region.height)).coerceAtMost(1f)

    /** A fragment needs the full photo's context if no object fits or its contour reaches the crop edge. */
    fun needsFullFrame(local: List<MaskStroke>): Boolean = local.isEmpty() || local.any { stroke ->
        stroke.points.any { it.x <= .01f || it.x >= .99f || it.y <= .01f || it.y >= .99f }
    }

    /** Длинная сторона кадра, на которой работает модель. */
    const val MODEL_SIDE = 1024

    /** Наибольшее число точек вдоль мазка в подсказке. */
    private const val STROKE_POINTS = 6

    /** Касание: мазок без заметного движения. */
    /**
     * Мазок в долях исходника [srcW]×[srcH] → в доли фрагмента [region] (тоже доли исходника): так выделение
     * при увеличении ищется на видимой части в высоком разрешении. Ширина пересчитывается по большей стороне.
     */
    fun toRegion(stroke: MaskStroke, region: NRect, srcW: Int, srcH: Int): MaskStroke {
        val k = max(srcW, srcH) / max(region.width * srcW, region.height * srcH)
        return stroke.copy(points = stroke.points.map { NPoint((it.x - region.left) / region.width, (it.y - region.top) / region.height) },
            width = stroke.width * k)
    }

    /** Обратно к [toRegion]: контур найденного на фрагменте объекта — в доли исходника. */
    fun fromRegion(stroke: MaskStroke, region: NRect, srcW: Int, srcH: Int): MaskStroke {
        val k = max(region.width * srcW, region.height * srcH) / max(srcW, srcH)
        return stroke.copy(points = stroke.points.map { NPoint(region.left + it.x * region.width, region.top + it.y * region.height) },
            width = stroke.width * k)
    }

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
    fun select(mask: BooleanArray, seed: BooleanArray, w: Int, h: Int, maxFraction: Float = MAX_FRACTION): BooleanArray {
        val area = mask.count { it }
        if (area == 0 || area > w * h * maxFraction) return BooleanArray(w * h)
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
     * Вариант касания из масок модели (площади [areas] после [select], оценки [scores], устойчивость [stability] —
     * доля пикселей с логитом > 1 среди логита > −1): самый крупный из устойчивых (не ниже [TAP_STABLE]) — целый
     * предмет, а не его часть (касание середины щита на фото владельца брало только грань: у целого щита оценка модели
     * ниже, но маска устойчива; мусор «полкадра» неустойчив). Нет устойчивых — самый крупный из почти так же уверенных,
     * как лучший (оценка не ниже лучшей − [TAP_SCORE_SLACK]). На 840 касаниях по фото COCO (tools/eraser/select_bench.py,
     * SAM 2.1 small): точно 48,7 % против 45,0 %, только часть предмета — 24,6 % против 32,1 %, выделение вылезает
     * за предмет — 11,1 % против 7,6 % (повторное касание меняет размер). -1 — все пустые.
     */
    fun chooseTap(areas: IntArray, scores: FloatArray, stability: FloatArray? = null): Int {
        val options = areas.indices.filter { areas[it] > 0 }
        if (options.isEmpty()) return -1
        if (stability != null) {
            val stable = options.filter { stability[it] >= TAP_STABLE }
            if (stable.isNotEmpty()) return stable.maxWith(compareBy<Int> { areas[it] }.thenBy { scores[it] })
        }
        val best = options.maxOf { scores[it] }
        return options.filter { scores[it] >= best - TAP_SCORE_SLACK }
            .maxWith(compareBy<Int> { areas[it] }.thenBy { scores[it] })
    }

    /** Устойчивость маски варианта касания, с которой он считается целым предметом ([chooseTap]). */
    const val TAP_STABLE = 0.85f

    /** Допуск по оценке модели для более крупного варианта касания ([chooseTap]). */
    const val TAP_SCORE_SLACK = 0.05f

    /**
     * Повторное касание уже выделенного объекта площадью [current]: наименьший вариант заметно крупнее
     * (больше чем на 15 %); если крупнее нет — по кругу самый крупный из заметно меньших (снова только чашка,
     * а не чашка с блюдцем; не крошечная часть). -1 — других вариантов нет.
     */
    fun nextOption(areas: IntArray, current: Int): Int {
        var pick = -1
        for (i in areas.indices) if (areas[i] > current * 1.15f && (pick < 0 || areas[i] < areas[pick])) pick = i
        if (pick >= 0) return pick
        for (i in areas.indices) if (areas[i] > 0 && areas[i] * 1.15f < current && (pick < 0 || areas[i] > areas[pick])) pick = i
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

    /** Keep the established protection of small counters in letters, but reopen enclosed background
     * regions that contain the user's selection. A surrounding frame must not protect its contents. */
    fun preserveSelectedHoles(protection: BooleanArray, foreign: BooleanArray, selection: BooleanArray, w: Int, h: Int): BooleanArray {
        val n = w * h
        require(protection.size == n && foreign.size == n && selection.size == n)
        val result = protection.copyOf()
        val seen = BooleanArray(n)
        val queue = IntArray(n)
        for (seed in 0 until n) {
            if (!selection[seed] || foreign[seed] || seen[seed]) continue
            var head = 0; var tail = 1
            queue[0] = seed; seen[seed] = true
            var border = false
            while (head < tail) {
                val i = queue[head++]
                val x = i % w; val y = i / w
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) border = true
                fun visit(j: Int) {
                    if (!seen[j] && !foreign[j]) { seen[j] = true; queue[tail++] = j }
                }
                if (x > 0) visit(i - 1)
                if (x + 1 < w) visit(i + 1)
                if (y > 0) visit(i - w)
                if (y + 1 < h) visit(i + w)
            }
            if (!border) for (k in 0 until tail) result[queue[k]] = false
        }
        // Automatic protection never takes precedence over an explicit selection.
        for (i in 0 until n) if (selection[i]) result[i] = false
        return result
    }

    /** Exact cell-edge contours, including holes. Draw all paths together with EVEN_ODD fill.
     * Unlike [outlines], this preserves empty regions enclosed by a protected detail. */
    fun boundaries(mask: BooleanArray, w: Int, h: Int): List<List<NPoint>> {
        require(mask.size == w * h)
        val stride = w + 1
        val edges = IntArray(stride * (h + 1))
        for (y in 0 until h) for (x in 0 until w) {
            if (!mask[y * w + x]) continue
            val v = y * stride + x
            if (y == 0 || !mask[(y - 1) * w + x]) edges[v] = edges[v] or 1 // right
            if (x + 1 == w || !mask[y * w + x + 1]) edges[v + 1] = edges[v + 1] or 2 // down
            if (y + 1 == h || !mask[(y + 1) * w + x]) edges[v + stride + 1] = edges[v + stride + 1] or 4 // left
            if (x == 0 || !mask[y * w + x - 1]) edges[v + stride] = edges[v + stride] or 8 // up
        }
        val delta = intArrayOf(1, stride, -1, -stride)
        val result = ArrayList<List<NPoint>>()
        for (start in edges.indices) while (edges[start] != 0) {
            val vertices = ArrayList<Int>()
            var v = start
            var direction = Integer.numberOfTrailingZeros(edges[v])
            do {
                vertices += v
                edges[v] = edges[v] and (1 shl direction).inv()
                v += delta[direction]
                if (v == start) break
                // At a diagonal contact keep each cell's boundary on its right.
                val right = (direction + 1) % 4
                direction = when {
                    edges[v] and (1 shl right) != 0 -> right
                    edges[v] and (1 shl direction) != 0 -> direction
                    else -> (direction + 3) % 4
                }
            } while (true)
            // Keep corners only, without moving an edge by even a fraction of a pixel.
            val corners = vertices.indices.filter { i ->
                val prev = vertices[(i + vertices.size - 1) % vertices.size]
                val next = vertices[(i + 1) % vertices.size]
                vertices[i] - prev != next - vertices[i]
            }
            result += corners.map { i -> NPoint((vertices[i] % stride).toFloat() / w, (vertices[i] / stride).toFloat() / h) }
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
