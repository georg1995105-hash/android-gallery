package io.personal.gallery.core

/** Порядок сетки: по дате (с заголовками месяцев) или по размеру файла. */
enum class SizeOrder { DATE, LARGEST, SMALLEST, SMART }

object MediaSorting {
    /** [items] уже по дате; по размеру — стабильно, при равном размере сохраняется порядок по дате. */
    fun apply(items: List<MediaItem>, order: SizeOrder, favorites: Set<Long> = emptySet(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<MediaItem> = when (order) {
        SizeOrder.DATE -> items
        SizeOrder.SMART -> smartWeeks(items, favorites, zone)
        SizeOrder.LARGEST -> items.sortedByDescending { it.sizeBytes }
        SizeOrder.SMALLEST -> items.sortedBy { it.sizeBytes }
    }

    /** The input is the library's existing newest-first snapshot. Across weeks newest wins;
     * within a local calendar week favourites come first. Preserve chronology inside both groups. */
    private fun smartWeeks(items: List<MediaItem>, favorites: Set<Long>, zone: java.time.ZoneId): List<MediaItem> {
        if (items.size < 2 || favorites.isEmpty()) return items
        return buildList(items.size) {
            var start = 0
            while (start < items.size) {
                val local = java.time.Instant.ofEpochMilli(items[start].sortTimeMs).atZone(zone).toLocalDate()
                val monday = local.minusDays(local.dayOfWeek.value - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
                var end = start + 1
                while (end < items.size && items[end].sortTimeMs >= monday) end++
                for (i in start until end) if (items[i].id in favorites) add(items[i])
                for (i in start until end) if (items[i].id !in favorites) add(items[i])
                start = end
            }
        }
    }

    fun totalBytes(items: Collection<MediaItem>): Long = items.sumOf { it.sizeBytes.coerceAtLeast(0) }
}
