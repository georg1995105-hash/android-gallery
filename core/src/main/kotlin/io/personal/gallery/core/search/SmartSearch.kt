package io.personal.gallery.core.search

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Нормализация русского и английского текста для поиска: нижний регистр, «ё» как «е», слова из букв и цифр. */
object SearchText {
    fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text.lowercase()) {
            val c = if (ch == 'ё') 'е' else ch
            if (c.isLetterOrDigit()) sb.append(c) else if (sb.isNotEmpty()) { out += unmix(sb.toString()); sb.clear() }
        }
        if (sb.isNotEmpty()) out += unmix(sb.toString())
        return out
    }

    private const val CYRILLIC_LOOKALIKES = "аеорсухк"
    private const val LATIN_TWINS = "aeopcyxk"

    /** Слово из латиницы с кириллическими двойниками букв (OCR прочитал «kаvkаz») — в латиницу. */
    private fun unmix(word: String): String {
        if (word.none { it in 'a'..'z' } || word.none { it in 'а'..'я' }) return word
        return String(CharArray(word.length) { i -> CYRILLIC_LOOKALIKES.indexOf(word[i]).let { k -> if (k >= 0) LATIN_TWINS[k] else word[i] } })
    }

    private val endings = listOf(
        "иями", "ями", "ами", "ого", "его", "ому", "ему", "ыми", "ими", "ость", "ах", "ях", "ам", "ям", "ом", "ем",
        "ой", "ей", "ий", "ый", "ая", "яя", "ое", "ее", "ые", "ие", "ую", "юю", "ов", "ев", "ок", "ек",
        "а", "я", "о", "е", "ы", "и", "у", "ю", "ь", "s",
    )

    /** Грубая основа слова: снимается одно окончание, основа не короче трёх букв. Цифры не меняются. */
    fun stem(word: String): String {
        if (word.any { it.isDigit() }) return word
        for (e in endings) if (word.length - e.length >= 3 && word.endsWith(e)) return word.dropLast(e.length)
        return word
    }

    /** Слово запроса [query] совпадает со словом текста [word]: одинаковые основы или одна продолжает другую (от 4 букв). */
    fun matches(query: String, word: String): Boolean {
        if (query == word) return true
        val a = stem(query)
        val b = stem(word)
        if (a == b) return true
        val shorter = min(a.length, b.length)
        return shorter >= 4 && (b.startsWith(a) || a.startsWith(b))
    }
}

/**
 * Словарь понятий для поиска по содержимому: строка — английская подсказка модели и русские слова через запятую
 * (tools/smart/concepts.tsv). Векторы понятий посчитаны заранее тем же кодировщиком, что и снимки.
 */
class ConceptVocabulary(val labels: List<String>, val synonyms: List<List<List<String>>>) {
    val size get() = labels.size

    /** Понятия, названные запросом [query] (все слова хотя бы одного синонима есть в запросе). */
    fun find(query: String): List<Int> {
        val words = SearchText.tokens(query)
        if (words.isEmpty()) return emptyList()
        return synonyms.indices.filter { c ->
            synonyms[c].any { syn -> syn.isNotEmpty() && syn.all { s -> words.any { w -> SearchText.matches(w, s) } } }
        }
    }

    /** Подсказки для пустого запроса: первые синонимы понятий, по порядку словаря. */
    fun suggestion(c: Int): String = synonyms[c].firstOrNull()?.joinToString(" ") ?: labels[c]

    companion object {
        fun parse(text: String): ConceptVocabulary {
            val labels = ArrayList<String>()
            val syn = ArrayList<List<List<String>>>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size < 2) continue
                labels += parts[0].trim()
                syn += parts[1].split(',').map { SearchText.tokens(it) }.filter { it.isNotEmpty() }
            }
            return ConceptVocabulary(labels, syn)
        }
    }
}

/** Вероятности понятий для снимка: softmax по словарю от косинусов вектора снимка с векторами понятий. */
object ConceptScores {
    /** [bank] — C×D построчно, нормированные; [embedding] — D, нормированный. Возвращает лучшие [k] (индекс, вероятность). */
    fun top(embedding: FloatArray, bank: FloatArray, dim: Int, logitScale: Float, k: Int): List<Pair<Int, Float>> {
        val count = bank.size / dim
        val logits = FloatArray(count)
        var maxLogit = -Float.MAX_VALUE
        for (c in 0 until count) {
            var s = 0f
            val o = c * dim
            for (d in 0 until dim) s += bank[o + d] * embedding[d]
            logits[c] = s * logitScale
            maxLogit = max(maxLogit, logits[c])
        }
        var sum = 0.0
        for (c in 0 until count) sum += exp((logits[c] - maxLogit).toDouble())
        return (0 until count).sortedByDescending { logits[it] }.take(k)
            .map { it to (exp((logits[it] - maxLogit).toDouble()) / sum).toFloat() }
    }

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat().coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }
}

/** Строки текста на карте вероятностей детектора (PP-OCR DB): связные области, рамка с запасом. */
object TextBoxes {
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float, val score: Float) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /**
     * [prob] — h×w в 0..1. Возвращает рамки в координатах карты, расширенные на area·[unclip]/периметр (как в DB),
     * строки сверху вниз и слева направо.
     */
    fun find(prob: FloatArray, w: Int, h: Int, threshold: Float = 0.3f, boxThreshold: Float = 0.6f, unclip: Float = 1.6f,
             minArea: Int = 8): List<Box> {
        val label = IntArray(w * h)
        val queue = IntArray(w * h)
        val boxes = ArrayList<Box>()
        var next = 0
        for (seed in 0 until w * h) {
            if (prob[seed] <= threshold || label[seed] != 0) continue
            next++
            var head = 0
            var tail = 0
            queue[tail++] = seed
            label[seed] = next
            var x0 = w; var y0 = h; var x1 = 0; var y1 = 0
            var sum = 0.0
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                val y = i / w
                sum += prob[i]
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                if (x > 0 && prob[i - 1] > threshold && label[i - 1] == 0) { label[i - 1] = next; queue[tail++] = i - 1 }
                if (x + 1 < w && prob[i + 1] > threshold && label[i + 1] == 0) { label[i + 1] = next; queue[tail++] = i + 1 }
                if (y > 0 && prob[i - w] > threshold && label[i - w] == 0) { label[i - w] = next; queue[tail++] = i - w }
                if (y + 1 < h && prob[i + w] > threshold && label[i + w] == 0) { label[i + w] = next; queue[tail++] = i + w }
            }
            val area = tail
            if (area < minArea) continue
            val score = (sum / area).toFloat()
            if (score < boxThreshold) continue
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            if (min(bw, bh) < 2) continue
            val d = area * unclip / (2f * (bw + bh))
            boxes += Box(x0 - d, y0 - d, x1 + 1 + d, y1 + 1 + d, score)
        }
        return boxes.sortedWith(compareBy<Box>({ (it.top / 16).toInt() }, { it.left }))
    }
}

/** Жадное CTC-декодирование выхода распознавателя [T×C]: класс 0 — пусто, класс k — символ dict[k-1]. */
object Ctc {
    fun decode(out: FloatArray, steps: Int, classes: Int, dict: List<String>, minConfidence: Float = 0.5f): Pair<String, Float> {
        val sb = StringBuilder()
        var prev = -1
        var conf = 0.0
        var n = 0
        for (t in 0 until steps) {
            var best = 0
            var bestV = out[t * classes]
            for (c in 1 until classes) { val v = out[t * classes + c]; if (v > bestV) { bestV = v; best = c } }
            if (best != 0 && best != prev) {
                sb.append(if (best - 1 < dict.size) dict[best - 1] else " ")
                conf += bestV; n++
            }
            prev = best
        }
        val mean = if (n == 0) 0f else (conf / n).toFloat()
        return (if (mean >= minConfidence) sb.toString().trim() else "") to mean
    }
}

/** Запись индекса для одного файла: ключ изменения, вектор снимка (int8), лучшие понятия и распознанный текст. */
class SearchEntry(
    val id: Long,
    val dateModified: Long,
    val size: Long,
    val embedding: ByteArray,
    val scale: Float,
    val concepts: IntArray,
    val probs: FloatArray,
    val text: String,
    val revision: String = "",
) {
    fun vector(): FloatArray = FloatArray(embedding.size) { embedding[it] * scale }

    companion object {
        fun quantize(v: FloatArray): Pair<ByteArray, Float> {
            var m = 1e-6f
            for (x in v) m = max(m, abs(x))
            val scale = m / 127f
            return ByteArray(v.size) { (v[it] / scale).roundToInt().coerceIn(-127, 127).toByte() } to scale
        }
    }
}

/** Двоичный формат индекса: заголовок (версия, ключ словаря), затем записи. Неизвестная версия — пустой индекс. */
object SearchIndexFormat {
    const val VERSION = 2

    fun write(out: DataOutputStream, vocabularyKey: String, entries: Collection<SearchEntry>) {
        out.writeInt(VERSION)
        out.writeUTF(vocabularyKey)
        out.writeInt(entries.size)
        for (e in entries) {
            out.writeLong(e.id); out.writeLong(e.dateModified); out.writeLong(e.size)
            out.writeUTF(e.revision)
            out.writeShort(e.embedding.size); out.write(e.embedding); out.writeFloat(e.scale)
            out.writeByte(e.concepts.size)
            for (k in e.concepts.indices) { out.writeShort(e.concepts[k]); out.writeFloat(e.probs[k]) }
            val bytes = e.text.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size); out.write(bytes)
        }
    }

    /** Возвращает ключ словаря и записи, или null для другой версии / повреждённого файла. */
    fun read(input: DataInputStream): Pair<String, List<SearchEntry>>? = runCatching {
        if (input.readInt() != VERSION) return null
        val key = input.readUTF()
        val n = input.readInt()
        require(n in 0..2_000_000)
        val list = ArrayList<SearchEntry>(n)
        repeat(n) {
            val id = input.readLong(); val dm = input.readLong(); val size = input.readLong()
            val revision = input.readUTF()
            val emb = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
            val scale = input.readFloat()
            val k = input.readUnsignedByte()
            val concepts = IntArray(k); val probs = FloatArray(k)
            for (j in 0 until k) { concepts[j] = input.readUnsignedShort(); probs[j] = input.readFloat() }
            val len = input.readInt()
            require(len in 0..1_000_000)
            val text = ByteArray(len).also { input.readFully(it) }.toString(Charsets.UTF_8)
            list += SearchEntry(id, dm, size, emb, scale, concepts, probs, text, revision)
        }
        key to list
    }.getOrNull()
}

/** Поиск по индексу: понятия словаря (по правилу «среди k лучших и не ниже порога») и слова распознанного текста. */
object SmartQuery {
    data class Hit(val id: Long, val score: Float, val byText: Boolean)

    /**
     * Сначала строгое правило ([topK], [minProb]); если по содержимому и тексту ничего не нашлось — мягкое
     * (среди трёх лучших понятий, порог зависит от модели): лучше показать похожие снимки, чем пустой экран.
     */
    fun search(
        query: String, entries: Collection<SearchEntry>, vocabulary: ConceptVocabulary, topK: Int, minProb: Float,
        relaxedMinProb: Float = 0.08f,
    ): List<Hit> {
        val strict = search(query, entries, vocabulary, topK, minProb, relaxed = false)
        return strict.ifEmpty { search(query, entries, vocabulary, max(topK, 3), min(minProb, relaxedMinProb), relaxed = true) }
    }

    private fun search(query: String, entries: Collection<SearchEntry>, vocabulary: ConceptVocabulary, topK: Int, minProb: Float,
                       relaxed: Boolean): List<Hit> {
        val words = SearchText.tokens(query)
        if (words.isEmpty()) return emptyList()
        val wanted = vocabulary.find(query).toSet()
        if (relaxed && wanted.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (e in entries) {
            var concept = 0f
            for (j in 0 until min(topK, e.concepts.size)) {
                if (e.concepts[j] in wanted && e.probs[j] >= minProb) concept = max(concept, e.probs[j])
            }
            var text = 0f
            if (e.text.isNotEmpty()) {
                val tokens = SearchText.tokens(e.text)
                val found = words.count { w -> tokens.any { t -> SearchText.matches(w, t) } }
                if (found == words.size) text = 1f
            }
            if (concept > 0f || text > 0f) hits += Hit(e.id, max(concept, text), text >= concept)
        }
        return hits.sortedByDescending { it.score }
    }
}

/** Окна для модели «Улучшить»: фиксированное окно [tile] с перекрытием [overlap] с каждой стороны. */
object EnhanceTiles {
    data class Tile(val x: Int, val y: Int, val coreLeft: Int, val coreTop: Int, val coreRight: Int, val coreBottom: Int)

    /**
     * Окна по изображению [w]×[h] (каждое — tile×tile, внутри изображения, если оно не меньше окна). Ядра окон
     * покрывают изображение без пропусков и наложений; на краях изображения ядро доходит до края.
     */
    fun plan(w: Int, h: Int, tile: Int, overlap: Int): List<Tile> {
        val step = tile - 2 * overlap
        fun starts(n: Int): List<Pair<Int, IntRange>> {
            if (n <= tile) return listOf(0 to (0 until n))
            val count = ceil((n - 2 * overlap).toDouble() / step).toInt()
            return (0 until count).map { k ->
                val coreStart = if (k == 0) 0 else overlap + k * step
                val coreEnd = if (k == count - 1) n else overlap + (k + 1) * step
                val origin = (coreStart - overlap).coerceIn(0, n - tile)
                origin to (coreStart until coreEnd)
            }
        }
        val xs = starts(w)
        val ys = starts(h)
        return ys.flatMap { (y, cy) -> xs.map { (x, cx) -> Tile(x, y, cx.first, cy.first, cx.last + 1, cy.last + 1) } }
    }
}
