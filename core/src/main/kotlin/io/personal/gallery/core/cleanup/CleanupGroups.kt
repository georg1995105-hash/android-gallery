package io.personal.gallery.core.cleanup

import kotlin.math.abs
import kotlin.math.max

/** Сведения о файле для «Разобрать». [photo] — отпечаток фото, [video] — отпечатки трёх кадров видео. */
data class Candidate(
    val id: Long,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val timeMs: Long,
    val durationMs: Long = 0,
    val photo: Fingerprint? = null,
    val video: List<Fingerprint>? = null,
    /** SHA-256 содержимого (только для файлов, у которых есть другой файл того же размера). */
    val contentHash: String? = null,
)

enum class GroupKind(val title: String) {
    DUPLICATE("Дубликаты"),
    SERIES("Серии снимков"),
    SIMILAR("Похожие фото"),
    SIMILAR_VIDEO("Похожие видео"),
}

/** Группа: [ids] по порядку показа; [keep] — предлагаемый к сохранению (ничего не удаляется автоматически). */
data class CleanupGroup(val kind: GroupKind, val ids: List<Long>, val keep: Long)

object CleanupGroups {
    /** Серия — кадры подряд с промежутком не больше этого. */
    const val SERIES_GAP_MS = 8_000L
    /** Серия целиком укладывается в это время; дольше — просто похожие. */
    const val SERIES_SPAN_MS = 120_000L
    /** Корзина LSH больше этого не сравнивается попарно (однотипные скриншоты одного приложения). */
    private const val MAX_BUCKET = 400

    /** Кандидаты на сравнение содержимого: файлы одного типа и точно одного размера. */
    fun sameSize(cands: List<Candidate>): List<List<Candidate>> =
        cands.filter { it.sizeBytes > 0 }.groupBy { it.isVideo to it.sizeBytes }.values.filter { it.size > 1 }

    /** Точные дубликаты: одинаковые размер и SHA-256. Сохранить предлагается самый ранний. */
    fun duplicates(cands: List<Candidate>): List<CleanupGroup> =
        cands.filter { it.contentHash != null && it.sizeBytes > 0 }
            .groupBy { Triple(it.isVideo, it.sizeBytes, it.contentHash) }.values
            .filter { it.size > 1 }
            .map { g -> val sorted = g.sortedWith(compareBy({ it.timeMs }, { it.id })); CleanupGroup(GroupKind.DUPLICATE, sorted.map { it.id }, sorted.first().id) }

    /**
     * Похожие фото и серии. Точные копии из [duplicates] сравниваются одним представителем. [best] — выбор
     * лучшего кадра группы (по умолчанию самый крупный файл; приложение передаёт оценку резкости/лиц/экспозиции).
     */
    fun similarPhotos(cands: List<Candidate>, exclude: Set<Long> = emptySet(), best: (List<Long>) -> Long = { ids ->
        ids.maxBy { id -> cands.first { it.id == id }.sizeBytes }
    }): List<CleanupGroup> {
        val photos = cands.filter { !it.isVideo && it.photo != null && it.id !in exclude }.sortedBy { it.timeMs }
        val n = photos.size
        if (n < 2) return emptyList()
        val parent = IntArray(n) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[max(ra, rb)] = minOf(ra, rb) }
        // 1) Серии: соседние по времени кадры.
        for (i in 1 until n) {
            val a = photos[i - 1]
            val b = photos[i]
            if (b.timeMs - a.timeMs <= SERIES_GAP_MS &&
                Similarity.similar(a.photo!!, b.photo!!, Similarity.SERIES_HAMMING, Similarity.SERIES_CORRELATION)) union(i - 1, i)
        }
        // 2) Похожие в любое время: LSH по 8 полосам по 8 бит (при расстоянии ≤ 7 одна полоса совпадает точно).
        for (band in 0 until 8) {
            val buckets = HashMap<Int, MutableList<Int>>()
            for (i in 0 until n) buckets.getOrPut(((photos[i].photo!!.dHash ushr (band * 8)) and 0xFF).toInt()) { ArrayList() }.add(i)
            for (bucket in buckets.values) {
                if (bucket.size < 2 || bucket.size > MAX_BUCKET) continue
                for (x in 0 until bucket.size) for (y in x + 1 until bucket.size) {
                    val i = bucket[x]
                    val j = bucket[y]
                    if (find(i) == find(j)) continue
                    if (Similarity.similar(photos[i].photo!!, photos[j].photo!!)) union(i, j)
                }
            }
        }
        val groups = (0 until n).groupBy { find(it) }.values.filter { it.size > 1 }
        return groups.map { members ->
            val items = members.map { photos[it] }
            val span = items.maxOf { it.timeMs } - items.minOf { it.timeMs }
            val kind = if (span <= SERIES_SPAN_MS && items.size >= 3) GroupKind.SERIES else GroupKind.SIMILAR
            val ids = items.map { it.id }
            CleanupGroup(kind, ids, best(ids))
        }.sortedByDescending { g -> g.ids.size }
    }

    /** Похожие видео: длительность различается не больше чем на 2 % (и 1 с), все три кадра похожи. */
    fun similarVideos(cands: List<Candidate>, exclude: Set<Long> = emptySet()): List<CleanupGroup> {
        val videos = cands.filter { it.isVideo && it.video != null && it.video.size == 3 && it.id !in exclude && it.durationMs > 0 }
            .sortedBy { it.durationMs }
        val n = videos.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        for (i in 0 until n) {
            var j = i + 1
            while (j < n && videos[j].durationMs - videos[i].durationMs <= max(1000L, videos[i].durationMs / 50)) {
                val a = videos[i].video!!
                val b = videos[j].video!!
                if ((0 until 3).all { Similarity.similar(a[it], b[it]) }) {
                    val ra = find(i); val rb = find(j); if (ra != rb) parent[max(ra, rb)] = minOf(ra, rb)
                }
                j++
            }
        }
        return (0 until n).groupBy { find(it) }.values.filter { it.size > 1 }.map { m ->
            val items = m.map { videos[it] }
            CleanupGroup(GroupKind.SIMILAR_VIDEO, items.map { it.id }, items.maxBy { it.sizeBytes }.id)
        }
    }

    /** Сколько места освободится, если удалить всё, кроме [CleanupGroup.keep]. */
    fun reclaimable(group: CleanupGroup, sizeOf: (Long) -> Long): Long = group.ids.filter { it != group.keep }.sumOf { sizeOf(it).coerceAtLeast(0) }

    @Suppress("unused") private fun close(a: Long, b: Long, d: Long) = abs(a - b) <= d
}
