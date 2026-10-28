package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Подготовка входа LaMa: вокруг дыры на ровной поверхности компактные мелкие детали (буквы, значки, пятна)
 * заменяются фоном рядом, чтобы модель не продолжала их в дыру. Только мелкие — размером с букву. Без этого на этикетке с текстом LaMa даже
 * с идеальной маской дорисовывала в месте QR-кода «строку» из обрывков букв (фото владельца; ошибка 10,1
 * против 4,3 с очисткой в tools/segment/segment_eval.py). Длинные тонкие линии — край этикетки, провод —
 * остаются: их модель должна достроить. На текстуре (трава, дерево) ничего не меняется. Меняется только вход
 * модели: вне дыры результат берётся из исходника. Как declutter в segment_eval.py.
 */
object InpaintClean {
    /** Ширина очищаемой полосы вокруг дыры, пиксели сетки модели. */
    const val ZONE = 48

    /** Отличие от фона рядом (максимум по каналам), выше которого пиксель — деталь, а не поверхность. */
    private const val DETAIL = 40

    /** Средний разброс поверхности (без деталей), ниже которого она ровная. */
    private const val FLAT = 14

    /** Окно оценки фона (медиана), пиксели; берётся каждый третий пиксель окна. */
    private const val WINDOW = 31
    private const val STEP = 3

    /** Окно оценки разброса поверхности. */
    private const val SPREAD = 15

    /**
     * Наибольшая очищаемая деталь (пиксели сетки 512): размер буквы или значка. Крупное рядом с дырой — рука,
     * лицо, предмет — модель должна видеть: без руки на чёрной футболке LaMa протянула футболку на стол.
     */
    private const val MAX_DETAIL_SIDE = 40
    private const val MAX_DETAIL_AREA = 400

    /**
     * [pixels] — ARGB сетки size×size, [hole] — дыра. Возвращает новый массив с очищенной окрестностью
     * (или тот же, если чистить нечего).
     */
    fun declutter(pixels: IntArray, hole: BooleanArray, size: Int, zone: Int = ZONE): IntArray {
        val n = size * size
        val dist = distance(hole, size, zone + 1)
        val inZone = BooleanArray(n) { !hole[it] && dist[it] <= zone }
        if (inZone.none { it }) return pixels

        // Фон для оценки: дыра заполнена медианой полосы, чтобы окна у края дыры не «видели» объект.
        val fill = median(pixels, inZone)
        val base = IntArray(n) { if (hole[it]) fill else pixels[it] }

        // Медиана окна (по каждому третьему пикселю) там, где она нужна, — в полосе.
        val background = IntArray(n)
        val dev = IntArray(n)
        val sample = Array(3) { IntArray((WINDOW / STEP + 1) * (WINDOW / STEP + 1)) }
        val hist = IntArray(256)
        val r = WINDOW / 2
        for (i in 0 until n) {
            if (!inZone[i]) continue
            val x = i % size
            val y = i / size
            var count = 0
            var sy = y - r
            while (sy <= y + r) {
                if (sy in 0 until size) {
                    var sx = x - r
                    while (sx <= x + r) {
                        if (sx in 0 until size) {
                            val p = base[sy * size + sx]
                            sample[0][count] = (p shr 16) and 255
                            sample[1][count] = (p shr 8) and 255
                            sample[2][count] = p and 255
                            count++
                        }
                        sx += STEP
                    }
                }
                sy += STEP
            }
            val mr = middle(sample[0], count, hist)
            val mg = middle(sample[1], count, hist)
            val mb = middle(sample[2], count, hist)
            background[i] = (pixels[i] and -0x1000000) or (mr shl 16) or (mg shl 8) or mb
            val p = pixels[i]
            dev[i] = max(abs(((p shr 16) and 255) - mr), max(abs(((p shr 8) and 255) - mg), abs((p and 255) - mb)))
        }

        // Разброс поверхности: средний dev по не-деталям полосы в окне 15×15 (суммы по прямоугольникам).
        val detail = BooleanArray(n) { inZone[it] && dev[it] > DETAIL }
        val sumDev = LongArray((size + 1) * (size + 1))
        val sumCnt = IntArray((size + 1) * (size + 1))
        for (y in 0 until size) {
            var rowDev = 0L
            var rowCnt = 0
            for (x in 0 until size) {
                val i = y * size + x
                if (inZone[i] && !detail[i]) { rowDev += dev[i]; rowCnt++ }
                val k = (y + 1) * (size + 1) + x + 1
                sumDev[k] = sumDev[k - size - 1] + rowDev
                sumCnt[k] = sumCnt[k - size - 1] + rowCnt
            }
        }
        val s = SPREAD / 2
        val candidate = BooleanArray(n)
        for (i in 0 until n) {
            if (!detail[i]) continue
            val x = i % size
            val y = i / size
            val x0 = max(0, x - s)
            val y0 = max(0, y - s)
            val x1 = min(size, x + s + 1)
            val y1 = min(size, y + s + 1)
            val a = y0 * (size + 1)
            val b = y1 * (size + 1)
            val cnt = sumCnt[b + x1] - sumCnt[b + x0] - sumCnt[a + x1] + sumCnt[a + x0]
            val sum = sumDev[b + x1] - sumDev[b + x0] - sumDev[a + x1] + sumDev[a + x0]
            // Нет поверхности вокруг (одни детали) — это текстура, не трогать.
            candidate[i] = cnt > 0 && sum < FLAT.toLong() * cnt
        }

        // Детали — связные области (8 соседей). Длинная тонкая линия остаётся, остальное — к очистке.
        val clean = BooleanArray(n)
        val label = IntArray(n)
        val stack = IntArray(n)
        val members = IntArray(n)
        val seen = IntArray(n)
        val flood = IntArray(n)
        var current = 0
        for (start in 0 until n) {
            if (!candidate[start] || label[start] != 0) continue
            current++
            var top = 0
            var size0 = 0
            stack[top++] = start
            label[start] = current
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var syy = 0.0
            var sxy = 0.0
            var minX = size
            var minY = size
            var maxX = -1
            var maxY = -1
            while (top > 0) {
                val i = stack[--top]
                members[size0++] = i
                val x = i % size
                val y = i / size
                sx += x; sy += y; sxx += x.toDouble() * x; syy += y.toDouble() * y; sxy += x.toDouble() * y
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    val j = ny * size + nx
                    if (candidate[j] && label[j] == 0) { label[j] = current; stack[top++] = j }
                }
            }
            if (size0 >= 3 && isLine(size0, sx, sy, sxx, syy, sxy)) continue
            if (size0 > MAX_DETAIL_AREA || max(maxX - minX, maxY - minY) + 1 > MAX_DETAIL_SIDE) continue
            if (partOfLarger(pixels, size, members, size0, current, seen, flood)) continue
            for (k in 0 until size0) clean[members[k]] = true
        }
        if (clean.none { it }) return pixels

        // Захватить сглаженный край деталей (2 px) и заменить фоном.
        val out = pixels.copyOf()
        for (i in 0 until n) {
            if (!clean[i]) continue
            val x = i % size
            val y = i / size
            for (dy in -2..2) for (dx in -2..2) {
                if (dx * dx + dy * dy > 4) continue
                val nx = x + dx
                val ny = y + dy
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                val j = ny * size + nx
                if (inZone[j]) out[j] = background[j]
            }
        }
        return out
    }

    /**
     * Деталь — только часть крупного предмета того же цвета: заливка по похожему цвету (не дальше 30 по каналам
     * от среднего детали) от её пикселей выходит за размер буквы. Так уголок руки, который оценка фона приняла
     * за деталь, остаётся, а буква на этикетке (вокруг другой цвет) — нет.
     */
    private fun partOfLarger(pixels: IntArray, size: Int, members: IntArray, count: Int, stamp: Int, seen: IntArray, queue: IntArray): Boolean {
        var r = 0L
        var g = 0L
        var b = 0L
        for (k in 0 until count) {
            val p = pixels[members[k]]
            r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255
        }
        val mr = (r / count).toInt()
        val mg = (g / count).toInt()
        val mb = (b / count).toInt()
        var head = 0
        var tail = 0
        for (k in 0 until count) { seen[members[k]] = stamp; queue[tail++] = members[k] }
        var minX = size
        var minY = size
        var maxX = -1
        var maxY = -1
        while (head < tail) {
            val i = queue[head++]
            val x = i % size
            val y = i / size
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
            if (tail > MAX_DETAIL_AREA * 2 || max(maxX - minX, maxY - minY) + 1 > MAX_DETAIL_SIDE) return true
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                val j = ny * size + nx
                if (seen[j] == stamp) continue
                val p = pixels[j]
                if (abs(((p shr 16) and 255) - mr) > 30 || abs(((p shr 8) and 255) - mg) > 30 || abs((p and 255) - mb) > 30) continue
                seen[j] = stamp
                queue[tail++] = j
            }
        }
        return false
    }

    /** Длинная тонкая линия: длина (4σ вдоль) не меньше 60 px, толщина не больше 0,2 длины (по моментам). */
    private fun isLine(count: Int, sx: Double, sy: Double, sxx: Double, syy: Double, sxy: Double): Boolean {
        val mx = sx / count
        val my = sy / count
        val cxx = sxx / count - mx * mx
        val cyy = syy / count - my * my
        val cxy = sxy / count - mx * my
        val tr = cxx + cyy
        val d = sqrt(max(0.0, (cxx - cyy) * (cxx - cyy) / 4 + cxy * cxy))
        val major = max(0.0, tr / 2 + d)
        val minor = max(0.0, tr / 2 - d)
        val length = 4 * sqrt(major)
        return length >= 60 && sqrt(minor) <= 0.2 * sqrt(major)
    }

    /** Расстояние до дыры (шаги по 4 соседям) не дальше [limit]; дальше — limit + 1. */
    private fun distance(hole: BooleanArray, size: Int, limit: Int): IntArray {
        val n = size * size
        val dist = IntArray(n) { if (hole[it]) 0 else limit + 1 }
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        for (i in 0 until n) if (hole[i]) queue[tail++] = i
        while (head < tail) {
            val i = queue[head++]
            val d = dist[i] + 1
            if (d > limit) continue
            val x = i % size
            val y = i / size
            if (x > 0 && dist[i - 1] > d) { dist[i - 1] = d; queue[tail++] = i - 1 }
            if (x < size - 1 && dist[i + 1] > d) { dist[i + 1] = d; queue[tail++] = i + 1 }
            if (y > 0 && dist[i - size] > d) { dist[i - size] = d; queue[tail++] = i - size }
            if (y < size - 1 && dist[i + size] > d) { dist[i + size] = d; queue[tail++] = i + size }
        }
        return dist
    }

    /** Медиана цвета (по каналам) пикселей [where]. */
    private fun median(pixels: IntArray, where: BooleanArray): Int {
        val hist = Array(3) { IntArray(256) }
        var count = 0
        for (i in pixels.indices) {
            if (!where[i]) continue
            val p = pixels[i]
            hist[0][(p shr 16) and 255]++
            hist[1][(p shr 8) and 255]++
            hist[2][p and 255]++
            count++
        }
        val c = IntArray(3) { ch ->
            var acc = 0
            var v = 0
            while (v < 255 && acc + hist[ch][v] <= count / 2) { acc += hist[ch][v]; v++ }
            v
        }
        return -0x1000000 or (c[0] shl 16) or (c[1] shl 8) or c[2]
    }

    /** Медиана первых [count] значений (0..255); [hist] — рабочий массив из нулей, возвращается обнулённым. */
    private fun middle(values: IntArray, count: Int, hist: IntArray): Int {
        for (k in 0 until count) hist[values[k]]++
        var acc = 0
        var result = 255
        for (v in 0 until 256) {
            acc += hist[v]
            if (acc * 2 > count) { result = v; break }
        }
        for (k in 0 until count) hist[values[k]] = 0
        return result
    }
}
