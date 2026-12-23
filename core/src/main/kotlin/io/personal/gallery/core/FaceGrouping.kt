package io.personal.gallery.core

import kotlin.math.sqrt

/** Anonymous, in-memory groups. No names or external identity lookup; different detections
 * in a single photo cannot seed a positive match for each other. */
object FaceGrouping {
    data class Tag(val item: Int, val descriptor: FloatArray)
    private data class Group(val first: FloatArray, val sum: FloatArray, val photos: LinkedHashSet<Int>, var norm: Float = 1f)
    fun normalize(input: FloatArray): FloatArray? {
        if (input.isEmpty() || input.any { !it.isFinite() }) return null
        val length = sqrt(input.sumOf { it.toDouble() * it }.toFloat())
        return if (!length.isFinite() || length < 1e-6f) null else FloatArray(input.size) { input[it] / length }
    }
    private fun dot(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return -1f
        var n = 0f
        for (i in a.indices) n += a[i] * b[i]
        return n
    }
    /** Conservative against false merges: compare both seed and centroid, decline near ties.
     * Input order is deterministic; item is an index in the caller's current authorized snapshot. */
    fun groups(tags: Sequence<Tag>): List<List<Int>> {
        val groups = mutableListOf<Group>()
        for ((item, vector) in tags) {
            val v = normalize(vector) ?: continue
            var best = -1f; var runner = -1f; var winner: Group? = null
            for (g in groups) {
                if (item in g.photos || g.first.size != v.size) continue
                val seed = dot(g.first, v)
                if (seed < 0.41f) continue
                val similarity = minOf(seed, dot(g.sum, v) / g.norm)
                if (similarity > best) { runner = best; best = similarity; winner = g }
                else if (similarity > runner) runner = similarity
            }
            if (winner == null || best < 0.48f || best - runner < 0.045f) {
                groups.add(Group(v, v.copyOf(), linkedSetOf(item)))
            } else {
                winner.photos.add(item)
                for (i in v.indices) winner.sum[i] += v[i]
                winner.norm = sqrt(dot(winner.sum, winner.sum)).coerceAtLeast(1e-6f)
            }
        }
        // A singleton does not establish a repeated face.
        return groups.map { it.photos.toList() }.filter { it.size >= 2 }.sortedByDescending { it.size }
    }
}
