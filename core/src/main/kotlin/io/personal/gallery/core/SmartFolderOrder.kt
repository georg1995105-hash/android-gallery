package io.personal.gallery.core

/** Private to this installation. A visit contains no filename, folder name, URI or media data. */
data class FolderVisit(val id: Long, val atMs: Long)

object SmartFolderOrder {
    const val LIMIT = 32
    private const val DAY = 86_400_000L
    private const val RETENTION = 14 * DAY

    fun record(visits: List<FolderVisit>, id: Long, now: Long): List<FolderVisit> =
        (visits.filter { it.atMs in (now - RETENTION)..now } + FolderVisit(id, now)).takeLast(LIMIT)

    fun write(visits: List<FolderVisit>): String =
        visits.takeLast(LIMIT).joinToString(";") { "${it.id}:${it.atMs}" }

    fun read(raw: String): List<FolderVisit> =
        raw.take(2048).split(';').mapNotNull { pair ->
            val id = pair.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
            val whenMs = pair.substringAfter(':', "").toLongOrNull() ?: return@mapNotNull null
            FolderVisit(id, whenMs)
        }.takeLast(LIMIT)

    /** Preserve date order on first use; thereafter recency bands prevent old visits burying new media. */
    fun <T> sort(rows: List<T>, visits: List<FolderVisit>, now: Long, id: (T) -> Long, latest: (T) -> Long): List<T> {
        val recent = visits.filter { it.atMs in (now - RETENTION)..now }.groupBy { it.id }
        if (recent.isEmpty()) return rows
        fun band(time: Long): Int = when {
            time >= now - DAY -> 0
            time >= now - 7 * DAY -> 1
            else -> 2
        }
        return rows.sortedWith(compareBy<T> { row ->
            band(maxOf(latest(row), recent[id(row)]?.maxOfOrNull { it.atMs } ?: Long.MIN_VALUE))
        }.thenByDescending { recent[id(it)]?.size ?: 0 }
            .thenByDescending { latest(it) }.thenBy { id(it) })
    }
}
