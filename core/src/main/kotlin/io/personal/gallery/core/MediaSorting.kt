package io.personal.gallery.core

/** Порядок сетки: по дате (с заголовками месяцев) или по размеру файла. */
enum class SizeOrder { DATE, LARGEST, SMALLEST }

object MediaSorting {
    /** [items] уже по дате; по размеру — стабильно, при равном размере сохраняется порядок по дате. */
    fun apply(items: List<MediaItem>, order: SizeOrder): List<MediaItem> = when (order) {
        SizeOrder.DATE -> items
        SizeOrder.LARGEST -> items.sortedByDescending { it.sizeBytes }
        SizeOrder.SMALLEST -> items.sortedBy { it.sizeBytes }
    }

    fun totalBytes(items: Collection<MediaItem>): Long = items.sumOf { it.sizeBytes.coerceAtLeast(0) }
}
