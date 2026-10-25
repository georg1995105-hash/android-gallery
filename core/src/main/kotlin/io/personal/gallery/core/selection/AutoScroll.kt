package io.personal.gallery.core.selection

/**
 * Скорость автопрокрутки при протягивании выделения у края сетки.
 * Скорость в пикселях в секунду (не за кадр), поэтому одинакова на 60/90/120 Гц.
 */
object AutoScroll {
    /**
     * @param y позиция пальца относительно верха сетки
     * @param viewportHeight высота видимой области сетки
     * @param edge ширина чувствительной зоны у каждого края
     * @param maxSpeed максимальная скорость (px/с), достигается на краю и за его пределами
     * @return < 0 — прокрутка вверх, > 0 — вниз, 0 — нет прокрутки
     */
    fun velocity(y: Float, viewportHeight: Float, edge: Float, maxSpeed: Float): Float {
        if (viewportHeight <= 0f || edge <= 0f) return 0f
        val zone = minOf(edge, viewportHeight / 3f)
        val fromTop = y
        val fromBottom = viewportHeight - y
        return when {
            fromTop < zone -> -maxSpeed * ramp(1f - fromTop / zone)
            fromBottom < zone -> maxSpeed * ramp(1f - fromBottom / zone)
            else -> 0f
        }
    }

    // Квадратичный рост: плавный старт у границы зоны, быстрее у самого края.
    private fun ramp(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return 0.15f + 0.85f * c * c
    }
}
