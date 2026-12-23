package io.personal.gallery.core

import java.time.Instant
import java.time.ZoneId

sealed interface GridEntry {
    /** Ключ для LazyGrid: String для заголовков, Long для медиа. */
    val key: Any
}

data class HeaderEntry(val monthKey: Int, val label: String) : GridEntry {
    override val key: Any get() = "m$monthKey"
}

data class MediaEntry(val item: MediaItem) : GridEntry {
    override val key: Any get() = if (item.ambiguousId) "volume:${item.volume}:${item.isVideo}:${item.id}" else item.id
}

/** Порядок медиа в сетке без заголовков. Нужен для выделения диапазоном. */
class MediaOrder(private val ids: LongArray) {
    private val positions: HashMap<Long, Int> = HashMap<Long, Int>(ids.size * 2).also { map ->
        ids.forEachIndexed { index, id -> map[id] = index }
    }

    val size: Int get() = ids.size

    fun indexOf(id: Long): Int = positions[id] ?: -1

    operator fun contains(id: Long): Boolean = positions.containsKey(id)

    fun idAt(index: Int): Long = ids[index]

    /** Идентификаторы с позиции [from] по [to] включительно, в любом порядке аргументов. */
    fun range(from: Int, to: Int): List<Long> {
        val start = minOf(from, to)
        val end = maxOf(from, to)
        return (start..end).map { ids[it] }
    }
}

class GridModel(val entries: List<GridEntry>, val order: MediaOrder) {
    private val entryIndex: HashMap<Long, Int> by lazy {
        HashMap<Long, Int>(entries.size * 2).also { map ->
            entries.forEachIndexed { index, entry -> if (entry is MediaEntry && !entry.item.ambiguousId) map[entry.item.id] = index }
        }
    }

    /** Позиция элемента среди записей сетки (с учётом заголовков) или -1. */
    fun entryIndexOf(id: Long): Int = entryIndex[id] ?: -1

    val isEmpty: Boolean get() = entries.isEmpty()

    companion object {
        val EMPTY = GridModel(emptyList(), MediaOrder(LongArray(0)))

        /**
         * [items] должны быть уже отсортированы (см. [MediaDates.newestFirst]).
         * Пустые месяцы не создаются: заголовок появляется только перед первым элементом месяца.
         */
        fun build(items: List<MediaItem>, zone: ZoneId, currentYear: Int, withHeaders: Boolean = true): GridModel {
            val entries = ArrayList<GridEntry>(items.size + if (withHeaders) 64 else 0)
            var lastMonth = Int.MIN_VALUE
            for (item in items) {
                if (withHeaders) {
                    val date = Instant.ofEpochMilli(item.sortTimeMs).atZone(zone)
                    val monthKey = date.year * 100 + date.monthValue
                    if (monthKey != lastMonth) {
                        entries += HeaderEntry(monthKey, RuFormats.monthHeader(date.year, date.monthValue, currentYear))
                        lastMonth = monthKey
                    }
                }
                entries += MediaEntry(item)
            }
            val selectable = if (items.any { it.ambiguousId }) items.filterNot { it.ambiguousId } else items
            return GridModel(entries, MediaOrder(LongArray(selectable.size) { selectable[it].id }))
        }
    }
}
