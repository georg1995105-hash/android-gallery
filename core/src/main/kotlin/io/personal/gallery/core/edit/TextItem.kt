package io.personal.gallery.core.edit

import kotlin.math.abs

/** Заливка под надписью. Одна кнопка переключает по кругу: без заливки → чёрная → белая. */
enum class TextFill {
    NONE, BLACK, WHITE;

    fun next(): TextFill = entries[(ordinal + 1) % entries.size]
}

enum class TextAlignment {
    LEFT, CENTER, RIGHT;

    fun next(): TextAlignment = entries[(ordinal + 1) % entries.size]
}

/** Шрифты надписей: системные начертания Android, одинаковые на экране и в файле. */
enum class TextFont(val label: String) {
    BOLD("Жирный"), REGULAR("Обычный"), CONDENSED("Узкий"), SERIF("Классика"), MONO("Моно"), HAND("Рукопись"),
}

/**
 * Надпись поверх итогового кадра (после обрезки и холста). Общая модель фото- и видеоредактора.
 * [x], [y] — центр как доля ширины и высоты кадра; [size] — высота шрифта как доля меньшей стороны кадра.
 * [startMs], [endMs] — интервал показа (только для видео, время исходного файла).
 */
data class TextItem(
    val text: String,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val size: Float = DEFAULT_SIZE,
    val rotationDeg: Float = 0f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val fill: TextFill = TextFill.NONE,
    val align: TextAlignment = TextAlignment.CENTER,
    val font: TextFont = TextFont.BOLD,
    val startMs: Long = 0L,
    val endMs: Long = Long.MAX_VALUE,
) {
    fun visibleAt(timeMs: Long): Boolean = timeMs in startMs until endMs

    companion object {
        const val DEFAULT_SIZE = 0.07f
        const val MIN_SIZE = 0.012f
        const val MAX_SIZE = 0.6f
    }
}

/** Жесты надписи: перемещение, масштаб и поворот двумя пальцами, притяжение к центру и прямым углам. */
object TextMath {
    /**
     * Применяет приращения жеста к исходному положению [start]. [dx], [dy] — сдвиг в долях кадра;
     * [zoom] — множитель размера; [rotation] — накопленный поворот, градусы.
     */
    fun transform(start: TextItem, dx: Float, dy: Float, zoom: Float, rotation: Float): TextItem = start.copy(
        x = (start.x + dx).coerceIn(-0.2f, 1.2f),
        y = (start.y + dy).coerceIn(-0.2f, 1.2f),
        size = (start.size * zoom).coerceIn(TextItem.MIN_SIZE, TextItem.MAX_SIZE),
        rotationDeg = normalizeDeg(start.rotationDeg + rotation),
    )

    /** Угол в диапазоне (−180; 180]. */
    fun normalizeDeg(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** Притяжение центра к середине кадра: [thresholdX], [thresholdY] — допуск в долях кадра. */
    fun snapCenter(item: TextItem, thresholdX: Float, thresholdY: Float): Snapped {
        val sx = abs(item.x - 0.5f) <= thresholdX
        val sy = abs(item.y - 0.5f) <= thresholdY
        return Snapped(item.copy(x = if (sx) 0.5f else item.x, y = if (sy) 0.5f else item.y), sx, sy)
    }

    /** Притяжение поворота к 0°, ±90°, 180° в пределах [threshold] градусов; иначе угол не меняется. */
    fun snapRotation(deg: Float, threshold: Float = 4f): Float {
        val d = normalizeDeg(deg)
        for (a in floatArrayOf(-180f, -90f, 0f, 90f, 180f)) if (abs(d - a) <= threshold) return normalizeDeg(a)
        return d
    }

    data class Snapped(val item: TextItem, val centerX: Boolean, val centerY: Boolean)
}
