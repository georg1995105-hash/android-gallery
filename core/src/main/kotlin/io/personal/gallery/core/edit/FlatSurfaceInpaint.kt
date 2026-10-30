package io.personal.gallery.core.edit

import kotlin.math.*

/** Reconstruct a demonstrably smooth surface instead of letting LaMa invent faint letters on UI cards.
 * Fit each connected hole independently from its unmasked surrounding ring. Text, edges and texture
 * must fail the consensus/residual checks; those holes keep the model result. Never modifies outside the hole. */
object FlatSurfaceInpaint {
    fun restore(source: IntArray, hole: BooleanArray, size: Int, output: IntArray): Int {
        require(source.size == size * size && hole.size == source.size && output.size == source.size)
        val labels = IntArray(source.size)
        val visited = IntArray(source.size)
        val queue = IntArray(source.size)
        val distances = IntArray(source.size)
        var label = 0
        var restored = 0
        for (seed in source.indices) {
            if (!hole[seed] || labels[seed] != 0) continue
            label++
            var head = 0; var tail = 1
            queue[0] = seed; labels[seed] = label
            fun neighbours(i: Int, visit: (Int) -> Unit) {
                val x = i % size; val y = i / size
                if (x > 0) visit(i - 1)
                if (x + 1 < size) visit(i + 1)
                if (y > 0) visit(i - size)
                if (y + 1 < size) visit(i + size)
            }
            while (head < tail) {
                val i = queue[head++]
                neighbours(i) { j -> if (hole[j] && labels[j] == 0) { labels[j] = label; queue[tail++] = j } }
            }
            val component = queue.copyOf(tail)
            var minX = size; var minY = size; var maxX = 0; var maxY = 0
            for (i in component) {
                minX = min(minX, i % size); maxX = max(maxX, i % size)
                minY = min(minY, i / size); maxY = max(maxY, i / size)
                visited[i] = label; distances[i] = 0
            }
            head = 0
            val ring = ArrayList<Int>()
            while (head < tail) {
                val i = queue[head++]
                val d = distances[i]
                if (d in 1..12 && !hole[i]) ring += i
                if (d >= 12) continue
                neighbours(i) { j ->
                    if (visited[j] != label && !hole[j]) {
                        visited[j] = label; distances[j] = d + 1; queue[tail++] = j
                    }
                }
            }
            // A fixed 12 px ring crosses the border of a narrow input/chip even when the complete
            // selected area is inside it. Try a closer ring when the wider context is a second surface.
            // Every candidate must still agree around the hole; a real edge through it fails the fit.
            val reasons = ArrayList<String>()
            val fit = listOf(3..12, 2..6, 1..3).firstNotNullOfOrNull { band ->
                lastReject = "ring too small"
                fitSurface(source, ring.filter { distances[it] in band }, size, minX, minY, maxX, maxY)
                    .also { if (it == null) reasons += "$band: $lastReject" }
            }
            if (fit == null) { lastReject = reasons.joinToString("; "); continue }
            val cx = (minX + maxX) / 2.0; val cy = (minY + maxY) / 2.0
            val scale = max(maxX - minX + 1, maxY - minY + 1).toDouble()
            fun prediction(i: Int, ch: Int): Double {
                val f = fit[ch]
                return f[0] + f[1] * (i % size - cx) / scale + f[2] * (i / size - cy) / scale
            }
            for (i in component) {
                val rgb = IntArray(3) { prediction(i, it).roundToInt().coerceIn(0, 255) }
                output[i] = 0xff000000.toInt() or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
            }
            restored += component.size
        }
        return restored
    }

    private fun fitSurface(
        source: IntArray, ring: List<Int>, size: Int, minX: Int, minY: Int, maxX: Int, maxY: Int,
    ): Array<DoubleArray>? {
        if (ring.size < 64) return null
        fun channel(i: Int, ch: Int) = (source[i] ushr (16 - ch * 8)) and 255
        val median = IntArray(3) { ch -> ring.map { channel(it, ch) }.sorted()[ring.size / 2] }
        val inliers = ring.filter { i -> (0..2).all { abs(channel(i, it) - median[it]) <= 12 } }
        // Dense text around the hole (a list on a plain card): letters are many small separate details. They must
        // not veto the card, otherwise LaMa invents letter-like scribbles from them. A second surface (a contiguous
        // band of the ring) still does.
        val scattered = inliers.size < ring.size && scatteredDetails(ring, inliers, size)
        if (inliers.size < ring.size * .6 || (inliers.size < ring.size * .82 && !scattered)) {
            lastReject = "inliers ${inliers.size}/${ring.size}"; return null
        }
        // With only small details around (letters, a leader line), their JPEG halos are part of the details too:
        // the card is judged by the pixels at least 2 px away from any detail.
        val text = scattered
        val support = if (!text) ring else {
            val outliers = HashSet<Int>(ring.size * 2).apply { addAll(ring); removeAll(inliers.toSet()) }
            inliers.filter { i ->
                val x = i % size; val y = i / size
                var clean = true
                loop@ for (dy in -2..2) for (dx in -2..2) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    if (ny * size + nx in outliers) { clean = false; break@loop }
                }
                clean
            }
        }
        if (support.size < 64 || support.size < ring.size * .3) { lastReject = "support ${support.size}/${ring.size}"; return null }
        val cx = (minX + maxX) / 2.0; val cy = (minY + maxY) / 2.0
        val scale = max(maxX - minX + 1, maxY - minY + 1).toDouble()
        fun basis(i: Int) = doubleArrayOf(1.0, (i % size - cx) / scale, (i / size - cy) / scale)
        val fit = Array(3) { ch ->
            val matrix = Array(3) { DoubleArray(4) }
            for (i in support) {
                val v = basis(i)
                for (a in 0..2) {
                    for (b in 0..2) matrix[a][b] += v[a] * v[b]
                    matrix[a][3] += v[a] * channel(i, ch)
                }
            }
            solve(matrix)
        }
        if (fit.any { it == null }) return null
        fun prediction(i: Int, ch: Int): Double {
            val v = basis(i); val f = fit[ch]!!
            return f[0] + f[1] * v[1] + f[2] * v[2]
        }
        // JPEG ringing around a saturated progress bar can vary by 5–6 levels on a flat card.
        val consensus = support.filter { i -> (0..2).all { abs(channel(i, it) - prediction(i, it)) <= 6 } }
        if (consensus.size < support.size * (if (text) .95 else .82)) { lastReject = "consensus ${consensus.size}/${support.size} text $text"; return null }
        // A second surface or texture must not pass simply because its average colour is similar.
        val squared = consensus.sumOf { i -> (0..2).sumOf { (channel(i, it) - prediction(i, it)).pow(2) } }
        if (sqrt(squared / (consensus.size * 3)) > 2.5) { lastReject = "residual"; return null }
        val sides = IntArray(4)
        val good = IntArray(4)
        for (i in support) {
            val side = if (abs((i % size - cx) / (maxX - minX + 1)) > abs((i / size - cy) / (maxY - minY + 1))) {
                if (i % size < cx) 0 else 1
            } else if (i / size < cy) 2 else 3
            sides[side]++
            if ((0..2).all { abs(channel(i, it) - prediction(i, it)) <= 6 }) good[side]++
        }
        // A hole cut by the window border (a list row crossing a high-resolution window) has no ring on that side;
        // the remaining sides must still agree. Fewer than two sides is never enough.
        val open = listOf(minX > 0, maxX < size - 1, minY > 0, maxY < size - 1).count { it }
        if (open < 2 || sides.count { it >= 8 } < min(3, open) || (0..3).any { sides[it] >= 8 && good[it] < sides[it] * .65 }) {
            lastReject = "sides ${sides.toList()} good ${good.toList()}"; return null
        }
        return Array(3) { fit[it]!! }
    }

    /**
     * Ring pixels outside [inliers] are only details (letters, thin rules, their JPEG halos): any piece longer than
     * a tenth of the ring must be made of thin strokes. A neighbouring surface forms one long and solid piece —
     * most of its pixels are surrounded by the piece itself; letters of a list row touching through their halos
     * or a long hairline stay thin, with card pixels next to almost every stroke pixel.
     */
    private fun scatteredDetails(ring: List<Int>, inliers: List<Int>, size: Int): Boolean {
        val inRing = HashSet<Int>(ring.size * 2).apply { addAll(ring) }
        val outliers = HashSet<Int>(ring.size * 2).apply { addAll(ring); removeAll(inliers.toSet()) }
        if (outliers.isEmpty()) return true
        val limit = maxOf(24, ring.size / 10)
        val seen = HashSet<Int>(outliers.size * 2)
        val stack = ArrayDeque<Int>()
        val piece = ArrayList<Int>()
        for (start in outliers) {
            if (!seen.add(start)) continue
            piece.clear()
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                piece += i
                val x = i % size
                val y = i / size
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    val j = ny * size + nx
                    if (j in outliers && seen.add(j)) stack.addLast(j)
                }
            }
            if (piece.size <= limit) continue
            // Interior: every ring neighbour is part of the piece (neighbours outside the ring do not count).
            var interior = 0
            for (i in piece) {
                val x = i % size
                val y = i / size
                var solid = true
                loop@ for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= size || ny >= size) continue
                    val j = ny * size + nx
                    if (j in inRing && j !in outliers) { solid = false; break@loop }
                }
                if (solid) interior++
            }
            if (interior >= piece.size * .5) { lastReject = "solid piece ${piece.size}"; return false }
        }
        return true
    }

    /** Why the last ring was rejected (diagnostics for the quality tests). */
    @Volatile var lastReject: String? = null
        private set

    private fun solve(a: Array<DoubleArray>): DoubleArray? {
        for (k in 0..2) {
            val pivot = (k..2).maxBy { abs(a[it][k]) }
            if (abs(a[pivot][k]) < 1e-8) return null
            val row = a[k]; a[k] = a[pivot]; a[pivot] = row
            val divisor = a[k][k]
            for (j in k..3) a[k][j] /= divisor
            for (i in 0..2) if (i != k) {
                val factor = a[i][k]
                for (j in k..3) a[i][j] -= factor * a[k][j]
            }
        }
        return DoubleArray(3) { a[it][3] }
    }
}
