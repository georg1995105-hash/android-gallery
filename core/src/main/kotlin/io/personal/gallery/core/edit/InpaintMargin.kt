package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Запас дыры вокруг удаляемого объекта (сетка модели size×size, перед LaMa). Объект на фото — не только контур:
 * мягкий край, кайма, свечение, тень. Если дыра обнимает контур, LaMa продолжает этот ореол внутрь и рисует
 * «призрак» объекта (бурое пятно на месте светящегося щита на фото владельца). Поэтому дыра растёт:
 * 1) по кайме — до [HALO] стороны объекта в пиксели, заметно отличные от фона вокруг (связно с объектом);
 * 2) по ровной поверхности — до [FLAT_REACH] стороны: там широкий запас ничего не портит, а на текстуре и у соседних
 *    деталей (буквы, край предмета) рост останавливается.
 * 0) по профилю каймы — равномерно на ширину светлой или тёмной полосы, которая обходит весь контур ([growEdge]):
 *    сглаженный край и тень белых значков и цифр поверх видео (фото владельца 30.10.2026: на месте «93» и «112»
 *    оставались контуры цифр — их край шире запаса дыры, а отличие от фона меньше [HALO_TOLERANCE]);
 * Как masks.py (halo, smooth) в tools/eraser; проверка — tools/eraser/rord_bench.py на настоящих парах фото.
 */
object InpaintMargin {
    /** Наибольший рост по кайме — доля стороны объекта. */
    const val HALO = 0.08f

    /** Отличие от фона (максимум по каналам), выше которого пиксель — кайма объекта. */
    const val HALO_TOLERANCE = 28

    /** Наибольший рост по ровной поверхности — доля стороны объекта. */
    const val FLAT_REACH = 0.14f

    /** Разброс яркости в окне 5×5 (после размытия σ = 1), ниже которого поверхность ровная. */
    const val FLAT = 3.0f

    /** Кольца профиля каймы (клетки от дыры); фон — медиана колец второй половины. */
    const val EDGE_RINGS = 24

    /** Кайма — отличие средней яркости первого кольца от фона больше этого (из 255). */
    const val EDGE_CONTRAST = 8f

    /** Наибольший рост по профилю каймы, клетки: край и тень значка, а не соседние детали сцены. */
    const val EDGE_MAX = 5

    /**
     * Размер объекта, от которого считается запас: сторона рамки, но не больше четырёх полутолщин. У строки
     * надписи сторона — её длина: 8–14 % длины (55–100 px) уходили в ровную ткань или пол рядом, и модель вместо
     * буквы на брюках дорисовывала пятно на месте куска ноги (фото владельца 30.10.2026). Для компактного
     * объекта (щит со свечением) ничего не меняется.
     */
    fun extent(hole: BooleanArray, size: Int): Int =
        minOf(ObjectMask.side(hole, size, size), 4 * InpaintTiling.halfThickness(hole, size, size))

    /**
     * [pixels] — ARGB сетки size×size, [hole] — дыра (уже с обычным запасом), [blocked] — куда расти нельзя (то, что
     * пользователь стёр из маски). Возвращает дыру с ростом.
     */
    fun grow(
        pixels: IntArray,
        hole: BooleanArray,
        size: Int,
        blocked: BooleanArray? = null,
        halo: Float = HALO,
        flatReach: Float = FLAT_REACH,
        flat: Float = FLAT,
        edge: Boolean = true,
    ): BooleanArray {
        val side = extent(hole, size)
        if (side == 0) return hole
        var out = if (edge) growEdge(pixels, hole, size, blocked) else hole
        if (halo > 0f) out = growHalo(pixels, out, size, side * halo, blocked)
        if (flatReach > 0f) {
            // Край самого объекта не должен считаться текстурой: дыра (с полосой 2 px) заполняется цветом фона рядом.
            val dist = distance(out, size)
            val fill = ringMedian(pixels, dist, 2f, 8f) ?: return out
            val filled = IntArray(pixels.size) { if (dist[it] <= 2f) fill else pixels[it] }
            val sd = localStd(filled, size)
            out = growWhere(out, size, side * flatReach, dist) { sd[it] < flat && blocked?.get(it) != true }
        }
        return out
    }

    /** Медиана цвета (по каналам) пикселей с расстоянием до дыры в (inner, outer]; null — таких нет. */
    private fun ringMedian(pixels: IntArray, dist: FloatArray, inner: Float, outer: Float): Int? {
        val hist = Array(3) { IntArray(256) }
        var count = 0
        for (i in pixels.indices) {
            val d = dist[i]
            if (d <= inner || d > outer) continue
            val p = pixels[i]
            hist[0][(p shr 16) and 255]++
            hist[1][(p shr 8) and 255]++
            hist[2][p and 255]++
            count++
        }
        if (count == 0) return null
        val c = IntArray(3) { ch ->
            var acc = 0
            var v = 0
            while (v < 255 && acc + hist[ch][v] <= count / 2) { acc += hist[ch][v]; v++ }
            v
        }
        return (0xFF shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
    }

    /**
     * Рост по профилю каймы того же знака, что объект: средняя яркость колец на расстоянии 1, 2, … клеток от дыры. По всему контуру текстура
     * фона усредняется, а сглаженный край, свечение или тень объекта остаются систематическим сдвигом, который
     * убывает от контура. Дыра растёт равномерно на ширину полосы, где сдвиг больше 15 % исходного (и 4 из 255), если
     * он убывает и гаснет не дальше [EDGE_MAX] клеток. Без каймы — без изменений; детали сцены рядом (край чашки, шлем) не убывают
     * от контура и рост останавливают.
     */
    fun growEdge(pixels: IntArray, hole: BooleanArray, size: Int, blocked: BooleanArray? = null): BooleanArray {
        val dist = distance(hole, size)
        val sum = DoubleArray(EDGE_RINGS + 1)
        val count = IntArray(EDGE_RINGS + 1)
        for (i in pixels.indices) {
            val d = dist[i]
            if (d <= 0f || d > EDGE_RINGS || blocked?.get(i) == true) continue
            val k = ceil(d).toInt().coerceIn(1, EDGE_RINGS)
            val p = pixels[i]
            sum[k] += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            count[k]++
        }
        if ((1..EDGE_RINGS).any { count[it] == 0 }) return hole
        val profile = FloatArray(EDGE_RINGS + 1) { if (it == 0) 0f else (sum[it] / count[it]).toFloat() }
        val far = profile.slice(EDGE_RINGS / 2 + 1..EDGE_RINGS).sorted().let { it[it.size / 2] }
        val first = profile[1] - far
        if (abs(first) < EDGE_CONTRAST) return hole
        // Только кайма цвета самого объекта (светлый край белого значка): по тени рост заливкой ухудшал результат
        // (больше площадь модели — больше ошибка; tools/eraser, синтетические значки с тенью на фото).
        var inside = 0.0
        var inCount = 0
        for (i in pixels.indices) if (hole[i]) {
            val p = pixels[i]
            inside += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            inCount++
        }
        if (inCount == 0 || (inside / inCount - far) * first <= 0) return hole
        val tolerance = max(4f, abs(first) * 0.15f)
        // Кайма — узкая: сдвиг убывает и гаснет до фона не дальше EDGE_MAX клеток. Если он тянется дальше или растёт
        // (дыра внутри цветной плашки, рядом деталь сцены) — это не кайма, дыра не растёт.
        var width = 0
        var settled = false
        while (width <= EDGE_MAX) {
            val e = (profile[width + 1] - far) * sign(first)
            if (e <= tolerance) { settled = true; break }
            val previous = if (width == 0) Float.MAX_VALUE else (profile[width] - far) * sign(first)
            if (e > previous + 1f) break
            width++
        }
        if (!settled || width == 0) return hole
        val reach = width + 0.5f
        return growWhere(hole, size, reach, dist) { blocked?.get(it) != true }
    }

    /** Рост по кайме: пиксели, отличные от медианы кольца за пределом роста больше [HALO_TOLERANCE]. */
    private fun growHalo(pixels: IntArray, hole: BooleanArray, size: Int, reach: Float, blocked: BooleanArray?): BooleanArray {
        if (reach < 1f) return hole
        val dist = distance(hole, size)
        val ring = ringMedian(pixels, dist, reach + 2, reach + 6) ?: return hole
        val bg = intArrayOf((ring shr 16) and 255, (ring shr 8) and 255, ring and 255)
        return growWhere(hole, size, reach, dist) { i ->
            val p = pixels[i]
            if (blocked?.get(i) == true) return@growWhere false
            abs(((p shr 16) and 255) - bg[0]) > HALO_TOLERANCE || abs(((p shr 8) and 255) - bg[1]) > HALO_TOLERANCE ||
                abs((p and 255) - bg[2]) > HALO_TOLERANCE
        }
    }

    /**
     * Пиксели [allowed] не дальше [reach] (евклидово расстояние) от дыры, связные с ней (4 соседа) через такие же
     * пиксели, добавляются к дыре.
     */
    private fun growWhere(hole: BooleanArray, size: Int, reach: Float, dist: FloatArray = distance(hole, size), allowed: (Int) -> Boolean): BooleanArray {
        if (reach < 1f) return hole
        val out = hole.copyOf()
        val queue = IntArray(hole.size)
        var head = 0
        var tail = 0
        for (i in hole.indices) if (hole[i]) queue[tail++] = i
        while (head < tail) {
            val i = queue[head++]
            val x = i % size
            val y = i / size
            for (k in 0 until 4) {
                val nx = x + (if (k == 0) -1 else if (k == 1) 1 else 0)
                val ny = y + (if (k == 2) -1 else if (k == 3) 1 else 0)
                if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                val j = ny * size + nx
                if (out[j] || dist[j] > reach || !allowed(j)) continue
                out[j] = true
                queue[tail++] = j
            }
        }
        return out
    }

    /** Евклидово расстояние до ближайшего пикселя дыры (точное: нижняя огибающая парабол, Felzenszwalb — Huttenlocher). */
    fun distance(hole: BooleanArray, size: Int): FloatArray {
        val inf = 1e20
        val f = DoubleArray(size * size) { if (hole[it]) 0.0 else inf }
        val line = DoubleArray(size)
        val out = DoubleArray(size)
        val v = IntArray(size)
        val z = DoubleArray(size + 1)
        fun pass() {
            var k = 0
            v[0] = 0
            z[0] = -inf
            z[1] = inf
            for (q in 1 until size) {
                var s = ((line[q] + q.toDouble() * q) - (line[v[k]] + v[k].toDouble() * v[k])) / (2.0 * q - 2.0 * v[k])
                while (s <= z[k]) {
                    k--
                    s = ((line[q] + q.toDouble() * q) - (line[v[k]] + v[k].toDouble() * v[k])) / (2.0 * q - 2.0 * v[k])
                }
                k++
                v[k] = q
                z[k] = s
                z[k + 1] = inf
            }
            k = 0
            for (q in 0 until size) {
                while (z[k + 1] < q) k++
                val d = (q - v[k]).toDouble()
                out[q] = d * d + line[v[k]]
            }
        }
        for (x in 0 until size) {
            for (y in 0 until size) line[y] = f[y * size + x]
            pass()
            for (y in 0 until size) f[y * size + x] = out[y]
        }
        for (y in 0 until size) {
            for (x in 0 until size) line[x] = f[y * size + x]
            pass()
            for (x in 0 until size) f[y * size + x] = out[x]
        }
        return FloatArray(size * size) { sqrt(min(f[it], inf)).toFloat() }
    }

    /** Разброс яркости в окне 5×5 после размытия σ = 1 (зерно фото не считается текстурой). */
    fun localStd(pixels: IntArray, size: Int): FloatArray {
        val n = size * size
        val lum = FloatArray(n) { val p = pixels[it]; (((p shr 16) and 255) + ((p shr 8) and 255) + (p and 255)) / 3f }
        val kernel = FloatArray(9) { val d = it - 4; exp(-d * d / 2f) }.let { k -> val s = k.sum(); FloatArray(9) { k[it] / s } }
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (y in 0 until size) for (x in 0 until size) {
            var s = 0f
            for (t in 0 until 9) s += kernel[t] * lum[y * size + reflect(x + t - 4, size)]
            a[y * size + x] = s
        }
        for (y in 0 until size) for (x in 0 until size) {
            var s = 0f
            for (t in 0 until 9) s += kernel[t] * a[reflect(y + t - 4, size) * size + x]
            b[y * size + x] = s
        }
        // Суммы по окну 5×5 через интегральные изображения (края — по доступным пикселям).
        val s1 = DoubleArray((size + 1) * (size + 1))
        val s2 = DoubleArray((size + 1) * (size + 1))
        for (y in 0 until size) {
            var r1 = 0.0
            var r2 = 0.0
            for (x in 0 until size) {
                val v = b[y * size + x].toDouble()
                r1 += v
                r2 += v * v
                val k = (y + 1) * (size + 1) + x + 1
                s1[k] = s1[k - size - 1] + r1
                s2[k] = s2[k - size - 1] + r2
            }
        }
        val out = FloatArray(n)
        for (y in 0 until size) for (x in 0 until size) {
            val x0 = max(0, x - 2)
            val y0 = max(0, y - 2)
            val x1 = min(size, x + 3)
            val y1 = min(size, y + 3)
            val c = ((x1 - x0) * (y1 - y0)).toDouble()
            val top = y0 * (size + 1)
            val bot = y1 * (size + 1)
            val m1 = (s1[bot + x1] - s1[bot + x0] - s1[top + x1] + s1[top + x0]) / c
            val m2 = (s2[bot + x1] - s2[bot + x0] - s2[top + x1] + s2[top + x0]) / c
            out[y * size + x] = sqrt(max(0.0, m2 - m1 * m1)).toFloat()
        }
        return out
    }

    private fun reflect(i: Int, n: Int): Int = when {
        i < 0 -> min(n - 1, -i - 1)
        i >= n -> max(0, 2 * n - i - 1)
        else -> i
    }
}
