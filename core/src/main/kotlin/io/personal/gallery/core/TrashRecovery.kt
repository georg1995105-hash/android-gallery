package io.personal.gallery.core

/**
 * One user-initiated trash operation may request one extra Android write prompt only after
 * positive native trash consent when the same original MediaStore rows remain untrashed.
 * T includes physical volume, item id and generation, not merely a display name.
 */
class TrashRecovery<T>(before: Collection<T>) {
    private val originals = before.toHashSet()
    private var offered = false
    private var pending = emptyList<T>()

    fun request(stillNormal: Collection<T>): List<T> {
        if (offered) return emptyList()
        offered = true
        pending = stillNormal.distinct().filter { it in originals }
        return pending
    }

    /** Recheck after the separate system permission dialog. A change meanwhile invalidates the target. */
    fun consume(approved: Boolean, stillNormal: Collection<T>): List<T> {
        val prior = pending
        pending = emptyList()
        if (!approved || prior.isEmpty()) return emptyList()
        val now = stillNormal.toHashSet()
        return prior.filter { it in now }
    }
}
