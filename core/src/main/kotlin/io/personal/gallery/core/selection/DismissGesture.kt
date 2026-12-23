package io.personal.gallery.core.selection

import kotlin.math.abs

/**
 * Закрытие полноэкранного просмотра фото и видео вертикальным свайпом.
 * Жест начинается только при явно вертикальном движении (горизонтальное оставлено листанию),
 * закрытие — при достаточно длинном или быстром движении, иначе фото возвращается на место.
 */
object DismissGesture {
    /** true — вертикальный жест закрытия, false — горизонтальный (листание), null — ещё не ясно. */
    fun classify(dx: Float, dy: Float, slop: Float): Boolean? = when {
        abs(dy) > slop && abs(dy) > abs(dx) * 1.5f -> true
        abs(dx) > slop -> false
        else -> null
    }

    /**
     * @param offset смещение фото, px (знак — направление)
     * @param velocity скорость пальца по вертикали, px/с
     * @param height высота экрана, px
     * @param flingVelocity порог «быстрого» жеста, px/с
     */
    fun shouldDismiss(offset: Float, velocity: Float, height: Float, flingVelocity: Float, released: Boolean = true): Boolean {
        if (!released || height <= 0f) return false
        val farEnough = abs(offset) > height * 0.2f
        // Быстрый бросок в ту же сторону, куда уже сдвинуто фото (а не возврат назад).
        val fastEnough = abs(velocity) > flingVelocity && (offset == 0f || velocity * offset > 0f) && abs(offset) > height * 0.03f
        return farEnough || fastEnough
    }

    /** Насколько фон уже «растворился»: 0 — на месте, 1 — почти закрыто. */
    fun progress(offset: Float, height: Float): Float =
        if (height <= 0f) 0f else (abs(offset) / (height * 0.5f)).coerceIn(0f, 1f)
}
