package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Точка в нормализованных координатах исходного (уже повёрнутого по EXIF) изображения: 0..1. */
data class NPoint(val x: Float, val y: Float)

/** Прямоугольник в нормализованных координатах: 0..1. */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun normalized(): NRect = NRect(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))

    companion object {
        val FULL = NRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Геометрия: поворот на 90° по часовой [quarterTurns] раз, выравнивание горизонта [straightenDeg]
 * (с автоматическим увеличением, чтобы не было пустых углов) и кадр [crop] в повёрнутой рамке.
 */
data class CropState(
    val crop: NRect = NRect.FULL,
    val quarterTurns: Int = 0,
    val straightenDeg: Float = 0f,
    val aspect: AspectPreset = AspectPreset.FREE,
) {
    val isIdentity: Boolean get() = crop == NRect.FULL && quarterTurns % 4 == 0 && straightenDeg == 0f
}

enum class StrokeKind { FREE, LINE, ARROW, OVAL, RECT }
enum class RedactMode { BLUR, PIXELATE, FILL }

sealed interface Annotation {
    /** Штрих: [width] — доля от большей стороны исходного изображения. */
    data class Stroke(val kind: StrokeKind, val points: List<NPoint>, val color: Int, val width: Float) : Annotation

    /**
     * Замазывание прямоугольной области. [strength] 0..1 — сила размытия или крупность мозаики
     * (0,5 — прежнее значение по умолчанию); для заливки не используется.
     */
    data class Redaction(val rect: NRect, val mode: RedactMode, val color: Int, val strength: Float = 0.5f) : Annotation

    /** Замазывание кистью: [width] — доля большей стороны исходника. */
    data class RedactStroke(
        val points: List<NPoint>,
        val width: Float,
        val mode: RedactMode,
        val color: Int,
        val strength: Float = 0.5f,
    ) : Annotation

    /**
     * Удаление объекта (умный ластик). [region] — область исходника, которую видела модель;
     * [strokes] — маска пользователя; [patchKey] — ключ результата модели (хранится в приложении).
     * Применяется первым, до замазывания, набросков и текста.
     */
    data class Inpaint(val region: NRect, val strokes: List<MaskStroke>, val patchKey: String,
        /** A confirmed smooth surface needs full coverage up to the visible edge, without old text bleeding back. */
        val feather: Boolean = true,
        /** Added texture: 0 disables it, 1 matches the surrounding photo, 2 doubles that amount. */
        val grainAmount: Float = 1f,
        /**
         * Запас вокруг объекта, который модель тоже заполнила ([InpaintMargin]: обводка букв, кайма, тень) —
         * точные контуры. Заменяется вместе с маской, иначе обводка остаётся на месте стёртой надписи.
         */
        val margin: List<MaskStroke> = emptyList(),
        /**
         * Расширение мазков для наложения, пиксели исходника. > 0: выделенное заменяется полностью, а переход
         * к исходнику идёт в полосе снаружи маски (внутри дыры модели). 0 — прежнее наложение только по мазкам.
         */
        val spread: Float = 0f,
        /**
         * Чужие детали рядом с выделением: точные границы, включая отверстия. Все контуры рисуются вместе
         * по чётно-нечётному правилу и вычитаются из маски модели и наложения; детали остаются нетронутыми.
         */
        val guard: List<MaskStroke> = emptyList()) : Annotation

    /**
     * Плёночное зерно на всём фото ([FilmGrain]): [amount] 0..1 (1 — сильное). Накладывается после удаления
     * объектов и замазывания, до набросков и текста. В правке — не больше одного.
     */
    data class FilmGrain(val amount: Float) : Annotation

    /** «Коррекция» всего фото ([AdjustMath]); в правке — не больше одной. После удаления объектов и замены цвета. */
    data class Adjust(val values: Adjustments) : Annotation

    /**
     * Замена цвета области по маске [strokes] на [color] ([io.personal.gallery.core.edit.Recolor]): светлота и фактура
     * сохраняются. [meanL]/[meanC] — средние области на момент создания (превью и копия совпадают).
     */
    data class Recolor(val strokes: List<MaskStroke>, val color: Int, val meanL: Float, val meanC: Float) : Annotation
}

/**
 * Мазок маски умного ластика. [width] — доля большей стороны исходника; [erase] — стирание маски.
 * [fill] — замкнутый контур, закрашенный внутри (объект, найденный автоопределением); [width] — обводка контура.
 */
/**
 * Мазок маски ластика. [fill] — закрашенный контур (найденный объект). [exact] — без общего запаса
 * ([InpaintMath.dilationPx]): так хранится уже посчитанный запас вокруг объекта ([InpaintMargin]).
 */
data class MaskStroke(val points: List<NPoint>, val width: Float, val erase: Boolean, val fill: Boolean = false, val exact: Boolean = false)

object InpaintMath {
    /**
     * Область исходника для модели: прямоугольник маски с запасом контекста [context] (доля размера
     * с каждой стороны), по возможности квадратная, не меньше [minSidePx], в пределах изображения.
     * Возвращает нормализованный прямоугольник или null, если маска пуста.
     */
    fun region(strokes: List<MaskStroke>, srcW: Int, srcH: Int, context: Float = 1.0f, minSidePx: Int = 256): NRect? {
        val drawn = strokes.filter { !it.erase && it.points.isNotEmpty() }
        if (drawn.isEmpty()) return null
        val maxSide = maxOf(srcW, srcH).toFloat()
        var x0 = Float.MAX_VALUE
        var y0 = Float.MAX_VALUE
        var x1 = -Float.MAX_VALUE
        var y1 = -Float.MAX_VALUE
        for (s in drawn) {
            val r = s.width * maxSide / 2
            for (p in s.points) {
                x0 = minOf(x0, p.x * srcW - r)
                y0 = minOf(y0, p.y * srcH - r)
                x1 = maxOf(x1, p.x * srcW + r)
                y1 = maxOf(y1, p.y * srcH + r)
            }
        }
        val side = (maxOf(x1 - x0, y1 - y0) * (1 + 2 * context)).coerceAtLeast(minSidePx.toFloat())
        val w = minOf(side, srcW.toFloat())
        val h = minOf(side, srcH.toFloat())
        val cx = (x0 + x1) / 2
        val cy = (y0 + y1) / 2
        val left = (cx - w / 2).coerceIn(0f, srcW - w)
        val top = (cy - h / 2).coerceIn(0f, srcH - h)
        return NRect(left / srcW, top / srcH, (left + w) / srcW, (top + h) / srcH)
    }

    /** Ширина размытия края смешивания в пикселях области: мягкий переход без видимого шва. */
    fun featherPx(regionSidePx: Float): Float = maxOf(2f, regionSidePx * 0.006f)

    /**
     * Общий запас маски для модели: 1,2 % стороны области (≈ 3,6 % размера маски). Равномерные 3 % съедали
     * строку под QR-кодом на фото владельца.
     */
    fun dilationPx(regionSidePx: Float): Float = maxOf(3f, regionSidePx * 0.012f)

    /**
     * Расширение маски при наложении: три четверти запаса модели — полоса перехода целиком внутри её дыры,
     * так что сглаженный край и обводка объекта (буквы) заменяются, а не возвращаются из исходника.
     */
    fun spreadPx(regionSidePx: Float): Float = dilationPx(regionSidePx) * 0.75f

    /**
     * Мягкость края при расширенном наложении: не шире половины полосы [spreadPx]. Радиус от размера всей
     * области (≈20 px у строки текста) почти обнулял замену тонких букв — оставались их контуры.
     */
    fun blendPx(regionSidePx: Float, spread: Float): Float = minOf(featherPx(regionSidePx), maxOf(0.5f, spread / 2))
}

/**
 * Полное состояние правки. Неизменяемое: история отмены — список состояний.
 * Порядок применения: удаление объектов → замазывание → штрихи → геометрия (обрезка) → холст → текст →
 * изменение размера. Итог сводится в один слой (flatten): скрытых восстанавливаемых слоёв нет.
 */
data class PhotoEditState(
    val crop: CropState = CropState(),
    val annotations: List<Annotation> = emptyList(),
    /** Масштаб результата (≤ 1). 1 — полное разрешение кадра. */
    val outputScale: Float = 1f,
    /** Черновик маски: часть Undo/Redo, но не пикселей экспортируемой фотографии. */
    val maskStrokes: List<MaskStroke> = emptyList(),
    /** Холст: формат кадра, положение и масштаб фото, размытый фон. */
    val canvas: CanvasState = CanvasState(),
    /** Надписи в координатах итогового кадра (после обрезки и холста). */
    val texts: List<TextItem> = emptyList(),
) {
    val isUnchanged: Boolean
        get() = crop.isIdentity && annotations.isEmpty() && outputScale == 1f && canvas.isIdentity && texts.isEmpty()

    /** Выход без вопроса потеряет работу: правки или нарисованную, но ещё не применённую маску ластика. */
    val hasUnsavedWork: Boolean get() = !isUnchanged || maskStrokes.isNotEmpty()
}

/** Аффинное преобразование: x' = a·x + b·y + c; y' = d·x + e·y + f. */
data class Affine(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun map(x: Float, y: Float): Pair<Float, Float> = (a * x + b * y + c) to (d * x + e * y + f)

    /** Сначала this, затем [next]. */
    fun then(next: Affine): Affine = Affine(
        a = next.a * a + next.b * d,
        b = next.a * b + next.b * e,
        c = next.a * c + next.b * f + next.c,
        d = next.d * a + next.e * d,
        e = next.d * b + next.e * e,
        f = next.d * c + next.e * f + next.f,
    )

    fun inverse(): Affine {
        val det = a * e - b * d
        require(abs(det) > 1e-12f) { "Вырожденное преобразование" }
        val ia = e / det
        val ib = -b / det
        val id = -d / det
        val ie = a / det
        return Affine(ia, ib, -(ia * c + ib * f), id, ie, -(id * c + ie * f))
    }

    /** Значения для android.graphics.Matrix.setValues (3×3, построчно). */
    fun toMatrixValues(): FloatArray = floatArrayOf(a, b, c, d, e, f, 0f, 0f, 1f)

    companion object {
        val IDENTITY = Affine(1f, 0f, 0f, 0f, 1f, 0f)
        fun translate(x: Float, y: Float) = Affine(1f, 0f, x, 0f, 1f, y)
        fun scale(s: Float) = Affine(s, 0f, 0f, 0f, s, 0f)
        fun rotateDeg(deg: Float): Affine {
            val r = Math.toRadians(deg.toDouble())
            val c = cos(r).toFloat()
            val s = sin(r).toFloat()
            return Affine(c, -s, 0f, s, c, 0f)
        }
    }
}

/** Размеры и преобразование «пиксели источника → пиксели результата». */
data class EditGeometry(val outWidth: Int, val outHeight: Int, val transform: Affine) {
    companion object {
        /** Размер рамки после поворотов на 90°. */
        fun rotatedSize(w: Int, h: Int, quarterTurns: Int): Pair<Int, Int> =
            if (Math.floorMod(quarterTurns, 2) == 1) h to w else w to h

        /** Увеличение, при котором повёрнутое на [deg] изображение w×h полностью закрывает рамку w×h. */
        fun straightenScale(w: Float, h: Float, deg: Float): Float {
            val r = Math.toRadians(abs(deg).toDouble())
            val c = cos(r).toFloat()
            val s = sin(r).toFloat()
            return max((w * c + h * s) / w, (w * s + h * c) / h)
        }

        /** Преобразование в повёрнутую и выровненную рамку (до кадрирования). */
        fun frameTransform(srcW: Int, srcH: Int, crop: CropState): Affine {
            val q = Math.floorMod(crop.quarterTurns, 4)
            val w = srcW.toFloat()
            val h = srcH.toFloat()
            val rot90 = when (q) {
                1 -> Affine(0f, -1f, h, 1f, 0f, 0f)      // (x,y) → (h − y, x)
                2 -> Affine(-1f, 0f, w, 0f, -1f, h)      // (x,y) → (w − x, h − y)
                3 -> Affine(0f, 1f, 0f, -1f, 0f, w)      // (x,y) → (y, w − x)
                else -> Affine.IDENTITY
            }
            if (crop.straightenDeg == 0f) return rot90
            val (fw, fh) = rotatedSize(srcW, srcH, q)
            val cx = fw / 2f
            val cy = fh / 2f
            val s = straightenScale(fw.toFloat(), fh.toFloat(), crop.straightenDeg)
            return rot90
                .then(Affine.translate(-cx, -cy))
                .then(Affine.rotateDeg(crop.straightenDeg))
                .then(Affine.scale(s))
                .then(Affine.translate(cx, cy))
        }

        /** Полная геометрия результата для источника srcW×srcH. */
        fun of(srcW: Int, srcH: Int, crop: CropState, outputScale: Float = 1f): EditGeometry {
            val (fw, fh) = rotatedSize(srcW, srcH, crop.quarterTurns)
            val r = crop.crop.normalized()
            val k = outputScale.coerceIn(0.01f, 1f)
            val outW = (r.width * fw * k).roundToInt().coerceAtLeast(1)
            val outH = (r.height * fh * k).roundToInt().coerceAtLeast(1)
            val t = frameTransform(srcW, srcH, crop)
                .then(Affine.translate(-r.left * fw, -r.top * fh))
                .then(Affine.scale(k))
            return EditGeometry(outW, outH, t)
        }
    }
}

/** Пропорции кадра. null — свободная. */
enum class AspectPreset(val label: String, val ratio: Float?) {
    FREE("Свободно", null),
    ORIGINAL("Исходные", -1f),
    SQUARE("1:1", 1f),
    R4_3("4:3", 4f / 3f),
    R16_9("16:9", 16f / 9f),
    R9_16("9:16", 9f / 16f),
}

object CropMath {
    /**
     * Наибольший центрированный кадр нужных пропорций [ratio] (ширина/высота в пикселях)
     * внутри рамки frameW×frameH, в нормализованных координатах рамки.
     */
    fun fitAspect(frameW: Int, frameH: Int, ratio: Float): NRect {
        val frameRatio = frameW.toFloat() / frameH
        return if (ratio > frameRatio) {
            val h = frameRatio / ratio
            NRect(0f, (1 - h) / 2, 1f, (1 + h) / 2)
        } else {
            val w = ratio / frameRatio
            NRect((1 - w) / 2, 0f, (1 + w) / 2, 1f)
        }
    }

    /** Ограничение кадра рамкой и минимальным размером. */
    fun clamp(rect: NRect, minSize: Float = 0.05f): NRect {
        val r = rect.normalized()
        val w = r.width.coerceIn(minSize, 1f)
        val h = r.height.coerceIn(minSize, 1f)
        val left = r.left.coerceIn(0f, 1f - w)
        val top = r.top.coerceIn(0f, 1f - h)
        return NRect(left, top, left + w, top + h)
    }
}

/** История правок с отменой и повтором: общий механизм фото- и видеоредактора. */
open class UndoStack<T>(initial: T) {
    private val states = mutableListOf(initial)
    private var index = 0

    val current: T get() = states[index]
    val canUndo: Boolean get() = index > 0
    val canRedo: Boolean get() = index < states.lastIndex

    fun push(state: T) {
        if (state == current) return
        while (states.lastIndex > index) states.removeAt(states.lastIndex)
        states += state
        index = states.lastIndex
        if (states.size > MAX) {
            states.removeAt(0)
            index--
        }
    }

    fun undo(): T {
        if (canUndo) index--
        return current
    }

    fun redo(): T {
        if (canRedo) index++
        return current
    }

    private companion object {
        const val MAX = 100
    }
}

/** История фоторедактора. */
class EditHistory(initial: PhotoEditState = PhotoEditState()) : UndoStack<PhotoEditState>(initial)

/** Оценка памяти экспорта: ARGB_8888 = 4 байта на пиксель. */
object ExportMemory {
    fun bytes(width: Int, height: Int): Long = width.toLong() * height * 4

    /**
     * Наибольший масштаб (≤ 1), при котором декодированный источник [srcW]×[srcH] и результат
     * [outW]×[outH] одновременно помещаются в [budgetBytes]. [extraBytes] — временные буферы при масштабе 1
     * (например, слои умного ластика); они уменьшаются вместе с масштабом.
     */
    fun maxScale(srcW: Int, srcH: Int, outW: Int, outH: Int, budgetBytes: Long, extraBytes: Long = 0): Float {
        val need = bytes(srcW, srcH) + bytes(outW, outH) + extraBytes
        if (need <= budgetBytes) return 1f
        return kotlin.math.sqrt(budgetBytes.toDouble() / need).toFloat().coerceIn(0.05f, 1f)
    }
}

/** Поворот надписи: целые градусы; в пределах 4° от 0, ±90 и ±180 значение притягивается к ним. */
object RotationSnap {
    private val anchors = floatArrayOf(-180f, -90f, 0f, 90f, 180f)

    fun snap(deg: Float): Float {
        val whole = Math.round(deg).toFloat()
        val nearest = anchors.minBy { kotlin.math.abs(it - whole) }
        return if (kotlin.math.abs(nearest - whole) <= 4f) nearest else whole
    }
}
