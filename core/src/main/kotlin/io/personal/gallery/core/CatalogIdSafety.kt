package io.personal.gallery.core

/** A UI id is only unambiguous when every visible row with this id has the same provider URI.
 * The two snapshots may overlap when a file moves to trash while MediaStore is being read.
 * Identical URI rows are harmless; different rows stay visible but cannot use id-based commands. */
class CatalogIdSafety private constructor(
    val live: List<MediaItem>, val trashed: List<MediaItem>, val ambiguous: Set<Long>,
) {
    companion object {
        fun build(live: List<MediaItem>, trashed: List<MediaItem>): CatalogIdSafety {
            val first = HashMap<Long, MediaItem>(live.size + trashed.size)
            val repeated = HashSet<Long>()
            val ambiguous = HashSet<Long>()
            fun scan(rows: List<MediaItem>) {
                for (row in rows) {
                    val previous = first.putIfAbsent(row.id, row) ?: continue
                    repeated += row.id
                    if (previous.volume != row.volume || previous.isVideo != row.isVideo) ambiguous += row.id
                }
            }
            scan(live); scan(trashed)
            if (repeated.isEmpty()) return CatalogIdSafety(live, trashed, emptySet())
            fun normalize(rows: List<MediaItem>): List<MediaItem> {
                val seen = HashSet<Triple<String, Boolean, Long>>()
                return rows.mapNotNull { item ->
                    when {
                        item.id !in repeated -> item
                        !seen.add(Triple(item.volume, item.isVideo, item.id)) -> null
                        item.id in ambiguous -> item.copy(ambiguousId = true)
                        else -> item
                    }
                }
            }
            return CatalogIdSafety(normalize(live), normalize(trashed), ambiguous)
        }
    }
}

fun List<MediaItem>.actionableSelection(selected: Set<Long>): List<MediaItem> =
    filter { !it.ambiguousId && it.id in selected }
