package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Слежение за объектом для мозаики с уходом и возвращением объекта. [VitTracker] ведёт рамку; объект «ушёл»:
 * - на склейке (резко сменились и картинка, и распределение яркости), если на новом плане он не подтвердился
 *   ни на прежнем месте, ни поиском по кадру;
 * - без склейки — если уверенность ниже [Params.keep] [Params.lostAfter] кадров подряд (до того мозаика стоит:
 *   лучше лишний кадр мозаики, чем открытый объект).
 * Размер рамки не может скакнуть больше [Params.maxStep] за кадр и занять больше [Params.maxArea] кадра —
 * рамка ограничивается, а не теряется. Пока объекта нет, раз в [Params.redetectEvery] кадров и на каждой склейке
 * он ищется: на прежнем месте, затем по всему кадру (корреляция яркости с шаблоном → проверка VitTrack).
 * Возврат подтверждается отрезком (уверенность и цвет за [Params.validateFrames] кадров по исходному и свежему
 * виду объекта), ложный — отменяется задним числом.
 * Между склейками согласованные локальные точки [PointFlow] удерживают выбранную часть объекта, даже когда
 * нейросетевая рамка уверенно уходит на туловище или фон. Размер отображаемой маски задаёт пользователь.
 */
class ObjectFollow(private val tracker: VitTracker, private val params: Params = Params()) {
    /** Кадр: ARGB w×h и момент. */
    class Frame(val timeMs: Long, val pixels: IntArray, val w: Int, val h: Int)

    /** Итог по кадру: рамка объекта в пикселях кадра или null — объекта в кадре нет. */
    class Step(val timeMs: Long, val box: VitTracker.Box?, val score: Float)

    data class Params(
        /** Уверенность VitTrack, ниже которой кадр «слабый». */
        val keep: Float = 0.20f,
        /** Сколько слабых кадров подряд (без склейки) — объект ушёл; Int.MAX_VALUE — только по склейкам. */
        val lostAfter: Int = 8,
        /** Уверенность, нужная, чтобы признать объект вернувшимся (и чтобы продолжить после склейки). */
        val reacquire: Float = 0.35f,
        /** Склейка: средняя разница яркости уменьшенных кадров больше этой доли… */
        val cut: Float = 0.12f,
        /** …и разница гистограмм яркости (0..1) больше этой. */
        val cutHist: Float = 0.25f,
        /** Наибольшее изменение стороны рамки за кадр (во сколько раз). */
        val maxStep: Float = 1.25f,
        /** Наибольшая доля кадра под рамкой. */
        val maxArea: Float = 0.5f,
        /** Как часто искать ушедший объект (в кадрах слежения). */
        val redetectEvery: Int = 3,
        /** Сколько лучших мест поиска по шаблону проверять трекером. */
        val candidates: Int = 4,
        /**
         * Возврат объекта — ещё и по сходству цвета с исходным видом (коэффициент Бхаттачарии гистограмм 0..1):
         * VitTrack один даёт чужим объектам уверенность до 0,4.
         */
        val minColor: Float = 0.6f,
        /**
         * Проверка возврата отрезком: после находки объект ведётся [validateFrames] кадров; если средняя уверенность
         * ниже [acceptScore] или медиана сходства цвета ниже [acceptColor] — это был чужой объект: находка
         * отменяется задним числом (кадры без мозаики), это место на этом плане больше не принимается.
         * По одному кадру чужие объекты на DAVIS неотличимы: уверенность у них до 0,5, у вернувшегося — от 0,34.
         */
        val validateFrames: Int = 10,
        val acceptScore: Float = 0.40f,
        val acceptColor: Float = 0.88f,
    )

    private var box: VitTracker.Box = VitTracker.Box(0, 0, 1, 1)
    private var present = true
    private var weak = 0
    private var velocityX = 0f
    private var velocityY = 0f
    private var lostFor = 0
    private var prevThumb: Gray? = null
    private val templates = ArrayList<Gray>(2)
    private var colorRef = FloatArray(0)
    private var initialArea = 1f
    private val motion = PointFlow()
    private val steps = ArrayList<Step>()
    private var provStart = -1
    private var provBox: VitTracker.Box? = null
    private val provScores = ArrayList<Float>()
    private val provColors = ArrayList<Float>()
    private val rejected = ArrayList<VitTracker.Box>()

    /**
     * Свежий вид объекта: второй шаблон VitTrack и цвет из недавнего уверенного кадра (не чаще раза в
     * [RECENT_EVERY] кадров). Вернувшийся объект обычно похож на себя перед уходом больше, чем на первый кадр.
     */
    private val recent = tracker.fork()
    private var recentColor = FloatArray(0)
    private var sinceRecent = 0

    /** Для проверки: лучшая уверенность последнего поиска ушедшего объекта (−1 — поиска на этом кадре не было). */
    var lastSearchScore = -1f
        private set

    /** Для проверки: сходство цвета лучшей находки последнего поиска. */
    var lastSearchColor = -1f
        private set

    /** Для проверки: на последнем кадре найдена склейка. */
    var lastCut = false
        private set

    /** Начало: объект в рамке [start] на кадре [frame]. */
    fun init(frame: Frame, start: VitTracker.Box) {
        tracker.init(frame.pixels, frame.w, frame.h, start)
        box = start
        present = true
        weak = 0
        velocityX = 0f
        velocityY = 0f
        lostFor = 0
        prevThumb = thumb(frame)
        initialArea = (start.w * start.h).toFloat()
        motion.init(frame.pixels, frame.w, frame.h, start)
        templates.clear()
        templates += Gray.cut(frame, start)
        colorRef = colorHist(frame, start)
        steps.clear()
        provStart = -1
        rejected.clear()
        recent.init(frame.pixels, frame.w, frame.h, start)
        recentColor = colorRef
        sinceRecent = 0
    }

    /**
     * Следующий кадр (по порядку слежения — вперёд или назад по времени). Итог по кадру может уточниться позже
     * (отмена ложного возврата) — окончательные итоги даёт [result].
     */
    fun next(frame: Frame): Step {
        val t = thumb(frame)
        val cut = prevThumb?.let { isCut(it, t) } ?: false
        prevThumb = t
        lastCut = cut
        lastSearchScore = -1f
        lastSearchColor = -1f
        if (cut) {
            // Новый план: проверка отрезком решается на прежнем плане, отвергнутые места относились к нему.
            if (provStart >= 0) decide()
            rejected.clear()
        }
        val step = step(frame, cut)
        steps += step
        if (provStart >= 0) {
            provScores += step.score
            if (step.box != null && (steps.size - provStart) % 2 == 1) provColors += colorOf(frame, step.box)
            if (step.box == null || steps.size - provStart >= params.validateFrames) decide()
        }
        return steps.last()
    }

    /** Окончательные итоги по всем кадрам после [init]. */
    fun result(): List<Step> {
        if (provStart >= 0) decide()
        return steps
    }

    /** Решение по отрезку после находки: подтвердить или отменить задним числом. */
    private fun decide() {
        val start = provStart
        provStart = -1
        val meanScore = if (provScores.isEmpty()) 0f else provScores.sum() / provScores.size
        val color = provColors.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        if (meanScore >= params.acceptScore && color >= params.acceptColor) return
        provBox?.let { rejected += it }
        for (k in start until steps.size) steps[k] = Step(steps[k].timeMs, null, steps[k].score)
        present = false
        lostFor = 0
    }

    private fun startProvisional(found: VitTracker.Box) {
        if (params.acceptScore <= 0f && params.acceptColor <= 0f) return
        provStart = steps.size
        provBox = found
        provScores.clear()
        provColors.clear()
    }

    /** Поиск вокруг [around] обоими шаблонами (исходным и свежим): лучшая рамка и уверенность. */
    private fun probe(frame: Frame, around: VitTracker.Box, both: Boolean): Pair<VitTracker.Box, Float> {
        val a = tracker.probe(frame.pixels, frame.w, frame.h, around)
        if (!both) return a
        val b = recent.probe(frame.pixels, frame.w, frame.h, around)
        return if (b.second > a.second) b else a
    }

    /** Сходство цвета рамки [b] с исходным или свежим видом объекта. */
    private fun colorOf(frame: Frame, b: VitTracker.Box): Float {
        val h = colorHist(frame, b)
        return max(similarity(colorRef, h), similarity(recentColor, h))
    }

    private fun step(frame: Frame, cut: Boolean): Step {
        sinceRecent++
        if (present) {
            val measured = if (cut) null else motion.next(frame.pixels, frame.w, frame.h)
            // A stopped set of features can belong to a lamp/background after the object has passed it.
            val moving = kotlin.math.hypot(velocityX, velocityY)
            val flow = measured?.takeUnless { weak > 0 && moving > 2f &&
                kotlin.math.hypot(it.cx-box.cx,it.cy-box.cy) < moving*.2f }
            val predicted = VitTracker.clip(box.copy(x=(box.x+velocityX).roundToInt(),
                y=(box.y+velocityY).roundToInt()),frame.w,frame.h,4)
            val around = flow ?: box
            val first = tracker.probe(frame.pixels, frame.w, frame.h, around)
            // Свежий шаблон — когда исходный не уверен (объект повернулся, изменился) и после склейки.
            val (found, score) = if (first.second >= params.reacquire && !cut) first else {
                val second = recent.probe(frame.pixels, frame.w, frame.h, around)
                if (second.second > first.second) second else first
            }
            if (cut) {
                // После склейки объект должен подтвердиться и уверенностью, и цветом — иначе это другой план.
                if (score >= params.reacquire && plausibleSize(found, frame) && colorOf(frame, found) >= params.minColor) {
                    velocityX = 0f; velocityY = 0f
                    startProvisional(found)
                    return accept(frame, found, score).also { velocityX = 0f; velocityY = 0f }
                }
                present = false
                lostFor = 0
                return redetect(frame) ?: Step(frame.timeMs, null, score)
            }
            if (flow != null) {
                // Flow can latch onto a stationary occluder. A compatible neural observation must be allowed
                // to correct it; conversely a neural jump to the whole body/background must not replace local motion.
                val compatible = score >= params.reacquire && plausibleSize(found,frame) &&
                    found.w in (flow.w*.65f).roundToInt()..(flow.w*1.5f).roundToInt() &&
                    found.h in (flow.h*.65f).roundToInt()..(flow.h*1.5f).roundToInt() &&
                    abs(found.cx-flow.cx) < flow.w*.5f && abs(found.cy-flow.cy) < flow.h*.5f &&
                    colorOf(frame,found) >= params.minColor
                val weight = if (compatible) .35f else 0f
                val anchored = flow.copy(x=(flow.x+(found.cx-flow.cx)*weight).roundToInt(),
                    y=(flow.y+(found.cy-flow.cy)*weight).roundToInt())
                return accept(frame, anchored, max(score, params.keep), refresh = compatible)
            }
            if (score >= params.keep && plausibleSize(found, frame) && colorOf(frame, found) >= params.minColor) {
                weak = 0
                return accept(frame, found, score)
            }
            weak++
            if (weak < params.lostAfter) {
                // Short occlusions continue along the recent trajectory; holding a stale box exposes the moving target.
                box = predicted
                tracker.moveTo(box)
                motion.anchor(frame.pixels,frame.w,frame.h,box)
                return Step(frame.timeMs, box, score)
            }
            present = false
            lostFor = 0
            return Step(frame.timeMs, null, score)
        }
        lostFor++
        if (!cut && lostFor % params.redetectEvery != 0) return Step(frame.timeMs, null, 0f)
        return redetect(frame) ?: Step(frame.timeMs, null, 0f)
    }

    /** Рамка трекера, ограниченная по скачку размера и доле кадра; слежение продолжается с неё. */
    private fun accept(frame: Frame, found: VitTracker.Box, score: Float, refresh: Boolean = true): Step {
        val m = params.maxStep
        var w = found.w.toFloat().coerceIn(box.w / m, box.w * m)
        var h = found.h.toFloat().coerceIn(box.h / m, box.h * m)
        val limit = params.maxArea * frame.w * frame.h
        if (w * h > limit) {
            val k = sqrt(limit / (w * h))
            w *= k
            h *= k
        }
        val b = VitTracker.clip(VitTracker.Box((found.cx - w / 2).roundToInt(), (found.cy - h / 2).roundToInt(),
            max(4, w.roundToInt()), max(4, h.roundToInt())), frame.w, frame.h, 4)
        velocityX = velocityX*.35f + (b.cx-box.cx)*.65f
        velocityY = velocityY*.35f + (b.cy-box.cy)*.65f
        box = b
        tracker.moveTo(b)
        motion.anchor(frame.pixels, frame.w, frame.h, b)
        present = true
        weak = 0
        lostFor = 0
        if (refresh && score >= 0.6f && templates.size < 2) templates += Gray.cut(frame, b)
        if (refresh && score >= 0.5f && provStart < 0 && sinceRecent >= RECENT_EVERY) {
            recent.init(frame.pixels, frame.w, frame.h, b)
            recentColor = colorHist(frame, b)
            sinceRecent = 0
        }
        return Step(frame.timeMs, b, score)
    }

    /** Поиск ушедшего объекта: прежнее место (три масштаба), затем похожие места по всему кадру. */
    private fun redetect(frame: Frame): Step? {
        var bestBox: VitTracker.Box? = null
        var bestScore = 0f
        val near = floatArrayOf(1f, 0.75f, 1.33f).map { s ->
            VitTracker.clip(VitTracker.Box((box.cx - box.w * s / 2).roundToInt(), (box.cy - box.h * s / 2).roundToInt(),
                max(4, (box.w * s).roundToInt()), max(4, (box.h * s).roundToInt())), frame.w, frame.h, 4)
        }
        var bestColor = 0f
        for (c in near + propose(frame)) {
            val (found, score) = probe(frame, c, both = true)
            if (score < params.reacquire * 0.5f || !plausibleSize(found, frame)) continue
            if (rejected.any { iou(it, found) > 0.3f }) continue
            val color = colorOf(frame, found)
            if (score >= params.reacquire && color < params.minColor) continue
            if (score > bestScore) {
                bestScore = score
                bestBox = found
                bestColor = color
            }
        }
        lastSearchScore = bestScore
        lastSearchColor = bestColor
        val b = bestBox ?: return null
        if (bestScore < params.reacquire) return null
        box = b
        velocityX = 0f; velocityY = 0f
        startProvisional(b)
        return accept(frame, b, bestScore)
    }

    private fun iou(a: VitTracker.Box, b: VitTracker.Box): Float {
        val ix = max(0, min(a.x + a.w, b.x + b.w) - max(a.x, b.x))
        val iy = max(0, min(a.y + a.h, b.y + b.h) - max(a.y, b.y))
        val inter = (ix * iy).toFloat()
        return inter / max(1f, (a.w * a.h + b.w * b.h).toFloat() - inter)
    }

    private fun plausibleSize(b: VitTracker.Box, f: Frame): Boolean =
        b.w * b.h <= params.maxArea * f.w * f.h && b.w * b.h <= initialArea * 9f && b.w * b.h >= initialArea / 9f

    /** Склейка: резко сменились и картинка, и распределение яркости (движение камеры гистограмму почти не меняет). */
    private fun isCut(a: Gray, b: Gray): Boolean {
        if (a.v.size != b.v.size) return true
        var d = 0f
        for (i in a.v.indices) d += abs(a.v[i] - b.v[i])
        if (d / a.v.size <= params.cut) return false
        val ha = FloatArray(16)
        val hb = FloatArray(16)
        for (v in a.v) ha[min(15, (v * 16).toInt())]++
        for (v in b.v) hb[min(15, (v * 16).toInt())]++
        var hd = 0f
        for (i in 0 until 16) hd += abs(ha[i] - hb[i])
        return hd / (2f * a.v.size) > params.cutHist
    }

    /**
     * Места кадра, похожие на объект: нормированная корреляция яркости с шаблонами (исходный вид и вид при
     * уверенном слежении) в трёх масштабах на уменьшенном кадре. Лучшие [Params.candidates] мест — рамки
     * в пикселях кадра.
     */
    private fun propose(frame: Frame): List<VitTracker.Box> {
        val scored = ArrayList<Triple<Float, Int, VitTracker.Box>>()
        for (tpl in templates) {
            for (s in floatArrayOf(0.7f, 1f, 1.4f)) {
                val bw = box.w * s
                val bh = box.h * s
                // Уменьшение так, чтобы шаблон был ≈ 16×16 по площади (быстро) и не мельче 6 px по стороне.
                val k = min(1f, min(240f / max(frame.w, frame.h), max(sqrt(256f / (bw * bh)), 6f / min(bw, bh))))
                val img = Gray.of(frame, k)
                val tw = max(3, (bw * k).roundToInt())
                val th = max(3, (bh * k).roundToInt())
                if (tw >= img.w || th >= img.h) continue
                val t = tpl.resized(tw, th)
                for ((score, x, y) in Gray.match(img, t, params.candidates)) {
                    val cx = (x + tw / 2f) / k
                    val cy = (y + th / 2f) / k
                    scored += Triple(score, scored.size, VitTracker.Box((cx - bw / 2).roundToInt(), (cy - bh / 2).roundToInt(),
                        max(4, bw.roundToInt()), max(4, bh.roundToInt())))
                }
            }
        }
        return scored.sortedByDescending { it.first }.take(params.candidates).map { VitTracker.clip(it.third, frame.w, frame.h, 10) }
    }

    /** Гистограмма цвета рамки: 4×4×4 корзины RGB, доли. */
    private fun colorHist(f: Frame, b: VitTracker.Box): FloatArray {
        val h = FloatArray(64)
        val x0 = b.x.coerceIn(0, f.w - 1)
        val y0 = b.y.coerceIn(0, f.h - 1)
        val x1 = (b.x + b.w).coerceIn(x0 + 1, f.w)
        val y1 = (b.y + b.h).coerceIn(y0 + 1, f.h)
        val step = max(1, ((x1 - x0) * (y1 - y0) / 4000))
        var n = 0
        var i = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            if (i++ % step != 0) continue
            val p = f.pixels[y * f.w + x]
            h[(((p shr 16) and 255) shr 6) * 16 + (((p shr 8) and 255) shr 6) * 4 + ((p and 255) shr 6)]++
            n++
        }
        for (k in h.indices) h[k] /= max(1, n)
        return h
    }

    /** Коэффициент Бхаттачарии двух гистограмм (1 — одинаковы). */
    private fun similarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var s = 0f
        for (i in a.indices) s += sqrt(a[i] * b[i])
        return s
    }

    private companion object {
        const val RECENT_EVERY = 8
    }

    /** Яркость кадра 32×N для поиска склеек. */
    private fun thumb(f: Frame): Gray = Gray.of(f, 32f / max(f.w, f.h))

    /** Яркость 0..1, w×h. */
    internal class Gray(val v: FloatArray, val w: Int, val h: Int) {
        fun resized(nw: Int, nh: Int): Gray {
            val out = FloatArray(nw * nh)
            for (y in 0 until nh) for (x in 0 until nw) {
                val sx = ((x + 0.5f) * w / nw - 0.5f).coerceIn(0f, w - 1f)
                val sy = ((y + 0.5f) * h / nh - 0.5f).coerceIn(0f, h - 1f)
                val x0 = sx.toInt()
                val y0 = sy.toInt()
                val x1 = min(w - 1, x0 + 1)
                val y1 = min(h - 1, y0 + 1)
                val fx = sx - x0
                val fy = sy - y0
                out[y * nw + x] = (v[y0 * w + x0] * (1 - fx) + v[y0 * w + x1] * fx) * (1 - fy) +
                    (v[y1 * w + x0] * (1 - fx) + v[y1 * w + x1] * fx) * fy
            }
            return Gray(out, nw, nh)
        }

        companion object {
            private fun lum(p: Int) = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f

            /** Кадр, уменьшенный в [k] раз усреднением по блокам. */
            fun of(f: Frame, k: Float): Gray {
                val w = max(1, (f.w * k).roundToInt())
                val h = max(1, (f.h * k).roundToInt())
                val sum = FloatArray(w * h)
                val cnt = IntArray(w * h)
                for (y in 0 until f.h) {
                    val ty = min(h - 1, y * h / f.h)
                    for (x in 0 until f.w) {
                        val i = ty * w + min(w - 1, x * w / f.w)
                        sum[i] += lum(f.pixels[y * f.w + x])
                        cnt[i]++
                    }
                }
                return Gray(FloatArray(w * h) { sum[it] / max(1, cnt[it]) }, w, h)
            }

            /** Вырезка рамки [b] из кадра (полное разрешение). */
            fun cut(f: Frame, b: VitTracker.Box): Gray {
                val x0 = b.x.coerceIn(0, f.w - 1)
                val y0 = b.y.coerceIn(0, f.h - 1)
                val w = max(1, min(b.w, f.w - x0))
                val h = max(1, min(b.h, f.h - y0))
                return Gray(FloatArray(w * h) { lum(f.pixels[(y0 + it / w) * f.w + x0 + it % w]) }, w, h)
            }

            /**
             * Нормированная корреляция шаблона [t] со всеми положениями в [img]; лучшие [k] мест (без соседних
             * в пределах половины шаблона): (оценка, x, y).
             */
            fun match(img: Gray, t: Gray, k: Int): List<Triple<Float, Int, Int>> {
                val n = t.w * t.h
                var tm = 0f
                for (v in t.v) tm += v
                tm /= n
                val tc = FloatArray(n) { t.v[it] - tm }
                var tn = 0f
                for (v in tc) tn += v * v
                if (tn < 1e-6f) return emptyList()
                // Суммы и квадраты по окнам — через интегральные изображения.
                val iw = img.w + 1
                val s1 = DoubleArray(iw * (img.h + 1))
                val s2 = DoubleArray(iw * (img.h + 1))
                for (y in 0 until img.h) {
                    var r1 = 0.0
                    var r2 = 0.0
                    for (x in 0 until img.w) {
                        val v = img.v[y * img.w + x].toDouble()
                        r1 += v
                        r2 += v * v
                        s1[(y + 1) * iw + x + 1] = s1[y * iw + x + 1] + r1
                        s2[(y + 1) * iw + x + 1] = s2[y * iw + x + 1] + r2
                    }
                }
                val ow = img.w - t.w + 1
                val oh = img.h - t.h + 1
                val score = FloatArray(ow * oh)
                for (y in 0 until oh) for (x in 0 until ow) {
                    val a = y * iw + x
                    val b = y * iw + x + t.w
                    val c = (y + t.h) * iw + x
                    val d = (y + t.h) * iw + x + t.w
                    val sum = s1[d] - s1[b] - s1[c] + s1[a]
                    val sq = s2[d] - s2[b] - s2[c] + s2[a]
                    val varI = sq - sum * sum / n
                    if (varI < 1e-6) continue
                    var cross = 0f
                    for (ty in 0 until t.h) {
                        val row = (y + ty) * img.w + x
                        val trow = ty * t.w
                        for (tx in 0 until t.w) cross += img.v[row + tx] * tc[trow + tx]
                    }
                    score[y * ow + x] = (cross / sqrt(varI * tn)).toFloat()
                }
                val out = ArrayList<Triple<Float, Int, Int>>(k)
                val taken = BooleanArray(score.size)
                repeat(k) {
                    var bi = -1
                    var bv = 0f
                    for (i in score.indices) if (!taken[i] && score[i] > bv) {
                        bv = score[i]
                        bi = i
                    }
                    if (bi < 0) return out
                    val bx = bi % ow
                    val by = bi / ow
                    out += Triple(bv, bx, by)
                    for (yy in max(0, by - t.h / 2)..min(oh - 1, by + t.h / 2)) for (xx in max(0, bx - t.w / 2)..min(ow - 1, bx + t.w / 2)) {
                        taken[yy * ow + xx] = true
                    }
                }
                return out
            }
        }
    }
}
