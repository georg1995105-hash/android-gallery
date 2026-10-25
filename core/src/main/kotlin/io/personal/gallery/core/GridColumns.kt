package io.personal.gallery.core

/** Профиль сетки: класс устройства по ширине окна и ориентация. */
enum class GridProfile(val min: Int, val max: Int, val default: Int) {
    PHONE_PORTRAIT(2, 5, 3),
    PHONE_LANDSCAPE(2, 5, 5),
    TABLET_PORTRAIT(3, 7, 4),
    TABLET_LANDSCAPE(3, 7, 6);

    fun clamp(columns: Int): Int = columns.coerceIn(min, max)

    /** Щипок: увеличение — меньше колонок, уменьшение — больше; одна ступень за жест. */
    fun step(current: Int, zoomIn: Boolean): Int = clamp(if (zoomIn) current - 1 else current + 1)

    companion object {
        /** Планшет определяется по наименьшей ширине окна (sw600dp), а не по модели. */
        fun of(smallestWidthDp: Int, landscape: Boolean): GridProfile {
            val tablet = smallestWidthDp >= 600
            return when {
                tablet && landscape -> TABLET_LANDSCAPE
                tablet -> TABLET_PORTRAIT
                landscape -> PHONE_LANDSCAPE
                else -> PHONE_PORTRAIT
            }
        }
    }
}

object ThumbnailSize {
    /** Размер запроса миниатюры: по ячейке, округлённо вверх до 64 px, в пределах 128..640. */
    fun bucket(cellPx: Int): Int {
        val rounded = ((cellPx + 63) / 64) * 64
        return rounded.coerceIn(128, 640)
    }
}
