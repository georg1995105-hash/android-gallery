package io.personal.gallery.core.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Формат холста. [ratio] — ширина/высота; null — пропорции самого изображения. */
enum class CanvasAspect(val label: String, val ratio: Float?) {
    ORIGINAL("Оригинал", null),
    SQUARE("1:1", 1f),
    R4_5("4:5", 4f / 5f),
    R9_16("9:16", 9f / 16f),
    R16_9("16:9", 16f / 9f),
    R3_4("3:4", 3f / 4f),
    R4_3("4:3", 4f / 3f),
    R2_3("2:3", 2f / 3f),
    R3_2("3:2", 3f / 2f),
}

/**
 * Холст: изображение внутри кадра выбранного формата. [scale] — множитель относительно «вписанного» размера
 * (1 — изображение целиком видно); [offsetX], [offsetY] — сдвиг центра изображения в долях кадра.
 * Свободные области заполняет размытая копия того же изображения; [blur] — сила размытия 0..1 ([BoxBlur.size]).
 */
data class CanvasState(
    val aspect: CanvasAspect = CanvasAspect.ORIGINAL,
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val blur: Float = DEFAULT_BLUR,
) {
    /** Изображение вписано в собственный кадр; сила размытия не важна — фон не виден. */
    val isIdentity: Boolean get() = aspect == CanvasAspect.ORIGINAL && scale == 1f && offsetX == 0f && offsetY == 0f

    companion object {
        const val DEFAULT_BLUR = 0.5f
    }
}

/** Положение изображения в кадре, пиксели кадра. */
data class Placement(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height

    /** Изображение закрывает кадр целиком: размытый фон не виден. */
    fun covers(frameW: Float, frameH: Float, tolerance: Float = 0.5f): Boolean =
        left <= tolerance && top <= tolerance && right >= frameW - tolerance && bottom >= frameH - tolerance
}

object CanvasMath {
    const val MIN_SCALE = 0.2f
    const val MAX_SCALE = 8f

    /**
     * Размер кадра для изображения [imageW]×[imageH]: при масштабе 1 изображение вписано без уменьшения,
     * длинная сторона кадра не больше длинной стороны изображения. [even] — чётные размеры для видеокодера.
     */
    fun frameSize(imageW: Int, imageH: Int, aspect: CanvasAspect, even: Boolean = false): Pair<Int, Int> {
        val ratio = aspect.ratio ?: (imageW.toFloat() / imageH)
        var w: Float
        var h: Float
        if (imageW.toFloat() / imageH > ratio) {
            w = imageW.toFloat(); h = w / ratio
        } else {
            h = imageH.toFloat(); w = h * ratio
        }
        val cap = max(imageW, imageH).toFloat()
        val k = min(1f, cap / max(w, h))
        w *= k; h *= k
        var iw = w.roundToInt().coerceAtLeast(2)
        var ih = h.roundToInt().coerceAtLeast(2)
        if (aspect.ratio == null) { iw = imageW; ih = imageH }
        if (even) { iw -= iw % 2; ih -= ih % 2 }
        return iw.coerceAtLeast(2) to ih.coerceAtLeast(2)
    }

    /** Масштаб «вписать» (state.scale = 1). */
    fun fitScale(imageW: Float, imageH: Float, frameW: Float, frameH: Float): Float = min(frameW / imageW, frameH / imageH)

    /** state.scale, при котором изображение закрывает кадр без полей. */
    fun coverScale(imageW: Float, imageH: Float, frameW: Float, frameH: Float): Float =
        max(frameW / imageW, frameH / imageH) / fitScale(imageW, imageH, frameW, frameH)

    fun placement(imageW: Float, imageH: Float, frameW: Float, frameH: Float, state: CanvasState): Placement {
        val k = fitScale(imageW, imageH, frameW, frameH) * state.scale
        val w = imageW * k
        val h = imageH * k
        val cx = frameW * (0.5f + state.offsetX)
        val cy = frameH * (0.5f + state.offsetY)
        return Placement(cx - w / 2, cy - h / 2, w, h)
    }

    /**
     * Жест двумя пальцами: точка под пальцами остаётся под пальцами. [centroidX], [centroidY], [panX], [panY] —
     * доли кадра. Изображение не уходит из кадра целиком; масштаб ограничен [MIN_SCALE]..[MAX_SCALE].
     */
    fun gesture(
        state: CanvasState,
        imageW: Float, imageH: Float, frameW: Float, frameH: Float,
        centroidX: Float, centroidY: Float, panX: Float, panY: Float, zoom: Float,
    ): CanvasState {
        val scale = (state.scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        val ratio = scale / state.scale
        val cx = centroidX - 0.5f
        val cy = centroidY - 0.5f
        val ox = cx + panX - (cx - state.offsetX) * ratio
        val oy = cy + panY - (cy - state.offsetY) * ratio
        return clamp(state.copy(scale = scale, offsetX = ox, offsetY = oy), imageW, imageH, frameW, frameH)
    }

    /** Хотя бы четверть изображения по каждой оси остаётся в кадре. */
    fun clamp(state: CanvasState, imageW: Float, imageH: Float, frameW: Float, frameH: Float): CanvasState {
        val p = placement(imageW, imageH, frameW, frameH, state.copy(offsetX = 0f, offsetY = 0f))
        val mx = 0.5f + p.width / frameW * 0.25f
        val my = 0.5f + p.height / frameH * 0.25f
        return state.copy(offsetX = state.offsetX.coerceIn(-mx, mx), offsetY = state.offsetY.coerceIn(-my, my))
    }

    /**
     * Притяжение: центр по каждой оси, масштаб «вписать» и «заполнить», края изображения к краям кадра.
     * [threshold] — допуск в долях кадра. Возвращает новое состояние и признак, что действует хотя бы одна привязка
     * (для виброотклика при её появлении).
     */
    fun snap(state: CanvasState, imageW: Float, imageH: Float, frameW: Float, frameH: Float, threshold: Float): Pair<CanvasState, Boolean> {
        var s = state
        var snapped = false
        val cover = coverScale(imageW, imageH, frameW, frameH)
        for (target in floatArrayOf(1f, cover)) {
            if (abs(s.scale - target) / target <= threshold * 2) {
                snapped = true
                s = s.copy(scale = target)
                break
            }
        }
        if (abs(s.offsetX) <= threshold) { snapped = true; s = s.copy(offsetX = 0f) }
        if (abs(s.offsetY) <= threshold) { snapped = true; s = s.copy(offsetY = 0f) }
        return s to snapped
    }
}
