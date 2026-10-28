package io.personal.gallery.core.edit

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Слежение за объектом на видео для мозаики: VitTrack (OpenCV zoo, Apache-2.0, ONNX 0,7 МБ) — тот же расчёт,
 * что modules/video/src/tracking/tracker_vit.cpp в OpenCV и tools/track/vit.py. Здесь всё, кроме самой модели
 * ([model]: шаблон 128×128 и область поиска 256×256 → карты уверенности, размера и смещения 16×16).
 *
 * Кадр — ARGB [IntArray] w×h. Каналы подаются в порядке B, G, R, как их подаёт OpenCV (на этом порядке
 * VitTrack проверен на DAVIS 2017: tools/track/track_eval.py).
 */
class VitTracker(private val model: (template: FloatArray, search: FloatArray) -> Output) {
    /** Выходы модели: [conf] 16×16, [size] 2×16×16 (ширина, высота), [offset] 2×16×16 (x, y) — доли области поиска. */
    class Output(val conf: FloatArray, val size: FloatArray, val offset: FloatArray)

    /** Рамка в пикселях кадра. */
    data class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
        val cx get() = x + w / 2f
        val cy get() = y + h / 2f
    }

    private var template: FloatArray? = null

    /** Текущая рамка (после [init] — исходная). */
    var rect: Box = Box(0, 0, 1, 1)
        private set

    /** Уверенность последнего [update] (максимум карты после окна Ханна). */
    var score = 0f
        private set

    /** Ещё один трекер с той же моделью (свой шаблон и рамка). */
    fun fork() = VitTracker(model)

    fun init(pixels: IntArray, w: Int, h: Int, box: Box) {
        template = blob(pixels, w, h, crop(box, 2), TEMPLATE)
        rect = box
        score = 1f
    }

    /** Переносит область поиска на рамку [box] (например, уточнённую другой моделью); шаблон прежний. */
    fun moveTo(box: Box) {
        rect = box
    }

    /** Рамка объекта на новом кадре или null — уверенность ниже [THRESHOLD] (рамка не меняется). */
    fun update(pixels: IntArray, w: Int, h: Int): Box? {
        val (box, s) = probe(pixels, w, h, rect)
        score = s
        if (s < THRESHOLD) return null
        rect = box
        return rect
    }

    /**
     * Поиск объекта (по шаблону из [init]) в области вокруг [around], не меняя состояния: рамка и уверенность.
     * Для повторного поиска объекта, вернувшегося в кадр.
     */
    fun probe(pixels: IntArray, w: Int, h: Int, around: Box): Pair<Box, Float> {
        val t = checkNotNull(template) { "Сначала init" }
        val c = crop(around, 4)
        val out = model(t, blob(pixels, w, h, c, SEARCH))
        var best = 0
        var bestVal = Float.NEGATIVE_INFINITY
        for (i in 0 until GRID * GRID) {
            val v = out.conf[i] * HANN[i]
            if (v > bestVal) {
                bestVal = v
                best = i
            }
        }
        val gx = best % GRID
        val gy = best / GRID
        val plane = GRID * GRID
        val cx = (gx + out.offset[best]) / GRID
        val cy = (gy + out.offset[plane + best]) / GRID
        val bw = out.size[best]
        val bh = out.size[plane + best]
        val nx = floor((cx - bw / 2) * c.size + c.x).toInt()
        val ny = floor((cy - bh / 2) * c.size + c.y).toInt()
        val nw = floor(bw * c.size).toInt()
        val nh = floor(bh * c.size).toInt()
        return clip(Box(nx, ny, nw, nh), w, h, 10) to bestVal
    }

    /** Квадрат кадра вокруг рамки: левый верхний угол и сторона (как crop_image в OpenCV). */
    data class Crop(val x: Int, val y: Int, val size: Int)

    companion object {
        const val TEMPLATE = 128
        const val SEARCH = 256
        const val GRID = 16
        const val THRESHOLD = 0.20f

        private val MEAN = floatArrayOf(0.485f * 255, 0.456f * 255, 0.406f * 255)
        private val STD = floatArrayOf(0.229f * 255, 0.224f * 255, 0.225f * 255)

        /** Окно Ханна 16×16 (hann2d(centered) в OpenCV). */
        val HANN: FloatArray = run {
            val one = FloatArray(GRID) { i -> 0.5f * (1f - cos((2 * PI / (GRID + 1)).toFloat() * (i + 1))) }
            FloatArray(GRID * GRID) { one[it / GRID] * one[it % GRID] }
        }

        /** Сторона ceil(sqrt(w·h)·factor), квадрат по центру рамки (целочисленное деление как в C++). */
        fun crop(box: Box, factor: Int): Crop {
            val size = ceil(sqrt(box.w.toDouble() * box.h) * factor).toInt()
            return Crop(box.x + (box.w - size) / 2, box.y + (box.h - size) / 2, size)
        }

        /** clipRect в OpenCV: рамка внутри кадра, не меньше [margin] по каждой оси. */
        fun clip(r: Box, w: Int, h: Int, margin: Int): Box {
            val mx = min(margin, w)
            val my = min(margin, h)
            val x1 = min(max(0, r.x), w - mx)
            val y1 = min(max(0, r.y), h - my)
            val x2 = min(max(mx, r.x + r.w), w)
            val y2 = min(max(my, r.y + r.h), h)
            return Box(x1, y1, max(mx, x2 - x1), max(my, y2 - y1))
        }

        /**
         * Вход модели [1,3,side,side]: квадрат [c] кадра (за краем — чёрный; последний столбец и строка кадра,
         * как в OpenCV, при выходе за край не берутся), уменьшенный билинейно как cv2.resize (INTER_LINEAR,
         * округление до целого), каналы B, G, R, (x − mean) / std.
         */
        fun blob(pixels: IntArray, w: Int, h: Int, c: Crop, side: Int): FloatArray {
            // Границы взятой части кадра (crop_image): справа и снизу при выходе за край отступ на 1 больше.
            val x2 = c.x + c.size
            val y2 = c.y + c.size
            val left = max(0, -c.x)
            val top = max(0, -c.y)
            val right = max(x2 - w + 1, 0)
            val bottom = max(y2 - h + 1, 0)
            val plane = side * side
            val out = FloatArray(plane * 3)
            val scale = c.size.toDouble() / side
            val sx0 = IntArray(side)
            val sx1 = IntArray(side)
            val fx = FloatArray(side)
            for (d in 0 until side) {
                var f = ((d + 0.5) * scale - 0.5)
                var i = floor(f).toInt()
                f -= i
                if (i < 0) {
                    i = 0
                    f = 0.0
                }
                if (i >= c.size - 1) {
                    i = c.size - 1
                    f = 0.0
                }
                sx0[d] = i
                sx1[d] = min(i + 1, c.size - 1)
                fx[d] = f.toFloat()
            }
            fun px(cx: Int, cy: Int): Int {
                if (cx < left || cy < top || cx >= c.size - right || cy >= c.size - bottom) return 0xFF000000.toInt()
                return pixels[(c.y + cy) * w + (c.x + cx)]
            }
            for (dy in 0 until side) {
                val y0 = sx0[dy]
                val y1 = sx1[dy]
                val wy = fx[dy]
                for (dx in 0 until side) {
                    val a = px(sx0[dx], y0)
                    val b = px(sx1[dx], y0)
                    val cc = px(sx0[dx], y1)
                    val d = px(sx1[dx], y1)
                    val wx = fx[dx]
                    val i = dy * side + dx
                    for (ch in 0 until 3) {
                        // B, G, R — сдвиги 0, 8, 16 в ARGB.
                        val shift = ch * 8
                        val top0 = ((a shr shift) and 255) * (1 - wx) + ((b shr shift) and 255) * wx
                        val bot0 = ((cc shr shift) and 255) * (1 - wx) + ((d shr shift) and 255) * wx
                        val v = (top0 * (1 - wy) + bot0 * wy).roundToInt()
                        out[ch * plane + i] = (v - MEAN[ch]) / STD[ch]
                    }
                }
            }
            return out
        }
    }
}
