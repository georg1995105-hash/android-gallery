package io.personal.gallery.core

/** A missing MediaStore ID. Neither names nor file sizes alone identify a photo. */
data class MissingFavorite(val id: Long, val volume: String?, val path: String?)

/** Only candidates already matched by name AND size may be supplied. Never guess by list order. */
fun matchReindexedFavorites(
    missing: List<MissingFavorite>,
    candidates: List<MediaItem>,
    taken: Set<Long>,
): Map<Long, MediaItem> {
    if (missing.isEmpty() || candidates.isEmpty()) return emptyMap()
    val exact = mutableMapOf<Long, MutableList<Pair<Long, MediaItem>>>()
    val moved = mutableMapOf<Long, MutableList<Pair<Long, MediaItem>>>()
    val byVolume = candidates.groupBy { it.volume }
    val byPath = candidates.groupBy { it.relativePath }
    val byLocation = candidates.groupBy { it.volume to it.relativePath }
    for (row in missing) {
        val sameVolume = if (row.volume == null) candidates else byVolume[row.volume].orEmpty()
        val samePath = row.path?.let { path ->
            if (row.volume == null) byPath[path] else byLocation[row.volume to path]
        }.orEmpty()
        val target = (if (samePath.isNotEmpty()) samePath else sameVolume).singleOrNull() ?: continue
        if (target.id in taken) continue
        val source = if (samePath.isNotEmpty()) exact else moved
        source.getOrPut(target.id) { mutableListOf() }.add(row.id to target)
    }
    val resolved = mutableMapOf<Long, MediaItem>()
    for (id in exact.keys + moved.keys) {
        // A known original location outranks a possible move, but two equally plausible rows do not.
        val match = (exact[id] ?: moved[id])?.singleOrNull() ?: continue
        resolved[match.first] = match.second
    }
    return resolved
}

/** The aggregate "external" alias and absent volume names cannot prove that a numeric ID was reused. */
fun favoriteIdOnDifferentVolume(stored: String?, observed: String?): Boolean =
    !stored.isNullOrBlank() && !observed.isNullOrBlank() &&
        stored != "external" && observed != "external" && stored != observed
