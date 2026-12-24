package io.personal.gallery.data.smart

internal data class OcrLocatedLine(val text: String, val cuts: List<Float>)

/** PP-OCRv5 CTC outputs a horizontal sequence for a resized line crop. Map the
 * non-blank runs back to the crop without inventing uniformly sized characters.
 * Midpoints between adjacent emission centers approximate character boundaries. */
internal object OcrCharCoordinates {
    fun cuts(out: FloatArray, steps: Int, classes: Int, dict: List<String>, text: String): List<Float> {
        if (text.isEmpty() || steps <= 0 || classes <= 1) return emptyList()
        val decoded = StringBuilder()
        val centers = ArrayList<Float>()
        var runStart = 0
        var prev = 0
        fun emit(end: Int) {
            if (prev == 0) return
            val token = dict.getOrNull(prev - 1) ?: " "
            if (token.isEmpty()) return
            decoded.append(token)
            val width = (end - runStart).toFloat() / token.length
            repeat(token.length) { i -> centers.add((runStart + (i + .5f) * width) / steps) }
        }
        for (t in 0 until steps) {
            var best = 0
            for (c in 1 until classes) if (out[t * classes + c] > out[t * classes + best]) best = c
            if (best != prev) {
                emit(t)
                prev = best
                runStart = t
            }
        }
        emit(steps)
        val raw = decoded.toString()
        val leftTrim = raw.indexOfFirst { !it.isWhitespace() }
        val visible = if (leftTrim < 0) emptyList() else centers.drop(leftTrim).take(text.length)
        if (raw.trim() != text || visible.size != text.length) return emptyList()
        val typical = visible.zipWithNext { a,b -> b-a }.filter { it > 0 }.sorted().let {
            if (it.isEmpty()) .8f else it[it.size / 2]
        }
        return List(text.length+1) { i ->
            when (i) {
                0 -> (visible.first()-typical/2).coerceIn(0f,1f)
                text.length -> (visible.last()+typical/2).coerceIn(0f,1f)
                else -> (visible[i-1]+visible[i])/2
            }
        }
    }
}
