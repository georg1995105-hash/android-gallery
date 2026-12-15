package io.personal.gallery.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class SmartSearchTest {
    private val vocabulary = ConceptVocabulary.parse(
        "# comment\ncat\tкот,кошка,котёнок\ncar\tмашина,автомобиль\nsea\tморе\nscreenshot\tскриншот,снимок экрана\n"
    )

    @Test fun russianWordFormsFindTheirConcept() {
        assertEquals(listOf(0), vocabulary.find("кошки"))
        assertEquals(listOf(0), vocabulary.find("Котёнок"))
        assertEquals(listOf(0), vocabulary.find("котенка"))
        assertEquals(listOf(1), vocabulary.find("машины на дороге"))
        assertEquals(listOf(2), vocabulary.find("на море"))
        assertEquals(listOf(3), vocabulary.find("снимки экрана"))
        assertEquals(emptyList<Int>(), vocabulary.find("снимки"))
        // Short words do not swallow longer unrelated ones.
        assertEquals(emptyList<Int>(), vocabulary.find("котлеты"))
    }

    @Test fun textMatchingUsesStemsAndDigits() {
        assertTrue(SearchText.matches("паспорта", "паспорт"))
        assertTrue(SearchText.matches("нимесулид", "нимесулида"))
        assertTrue(SearchText.matches("1452", "1452"))
        assertFalse(SearchText.matches("1452", "1453"))
        assertEquals(listOf("счет", "1452", "wi", "fi"), SearchText.tokens("Счёт №1452, Wi-Fi"))
        // OCR read Latin «a» as Cyrillic «а» inside a Latin word.
        assertEquals(listOf("пароль", "kavkaz2026"), SearchText.tokens("пароль: kаvkаz2026"))
    }

    @Test fun ctcCollapsesRepeatsAndBlanks() {
        val dict = listOf("к", "о", "т")
        // t: к к _ о _ т т
        val seq = intArrayOf(1, 1, 0, 2, 0, 3, 3)
        val out = FloatArray(seq.size * 4) { i -> if (seq[i / 4] == i % 4) 0.9f else 0.03f }
        assertEquals("кот", Ctc.decode(out, seq.size, 4, dict).first)
        // Low confidence lines are dropped.
        val weak = FloatArray(seq.size * 4) { i -> if (seq[i / 4] == i % 4) 0.3f else 0.2f }
        assertEquals("", Ctc.decode(weak, seq.size, 4, dict).first)
    }

    @Test fun textBoxesFindSeparateLinesWithMargin() {
        val w = 100; val h = 60
        val prob = FloatArray(w * h)
        for (y in 10..17) for (x in 10..80) prob[y * w + x] = 0.9f
        for (y in 35..42) for (x in 20..60) prob[y * w + x] = 0.8f
        for (y in 50..51) for (x in 90..91) prob[y * w + x] = 0.9f // speck
        for (y in 25..27) for (x in 5..40) prob[y * w + x] = 0.4f // weak
        val boxes = TextBoxes.find(prob, w, h)
        assertEquals(2, boxes.size)
        assertTrue(boxes[0].top < 10f && boxes[0].bottom > 18f && boxes[0].left < 10f && boxes[0].right > 81f)
        assertTrue(boxes[1].top > 25f && boxes[1].top < 35f)
    }

    @Test fun conceptRuleAndTextSearch() {
        fun entry(id: Long, concepts: IntArray, probs: FloatArray, text: String = "") =
            SearchEntry(id, 1, 1, ByteArray(4), 1f, concepts, probs, text)
        val entries = listOf(
            entry(1, intArrayOf(0, 1), floatArrayOf(0.8f, 0.1f)),
            entry(2, intArrayOf(1, 0), floatArrayOf(0.6f, 0.3f)),
            entry(3, intArrayOf(2, 0), floatArrayOf(0.9f, 0.02f), text = "Паспорт гражданина"),
        )
        assertEquals(listOf(1L, 2L), SmartQuery.search("кошка", entries, vocabulary, topK = 2, minProb = 0.05f).map { it.id })
        assertEquals(listOf(1L), SmartQuery.search("кошка", entries, vocabulary, topK = 1, minProb = 0.05f).map { it.id })
        // Nothing passes the strict rule: the relaxed one finds a weak but present concept.
        val weak = listOf(entry(9, intArrayOf(2, 1, 0), floatArrayOf(0.15f, 0.12f, 0.1f)))
        assertEquals(listOf(9L), SmartQuery.search("кошка", weak, vocabulary, topK = 2, minProb = 0.2f).map { it.id })
        assertEquals(emptyList<Long>(), SmartQuery.search("скриншот", weak, vocabulary, topK = 2, minProb = 0.2f).map { it.id })
        val text = SmartQuery.search("паспорта", entries, vocabulary, topK = 2, minProb = 0.05f)
        assertEquals(listOf(3L), text.map { it.id })
        assertTrue(text.single().byText)
    }

    @Test fun modelMayLowerRelaxedThresholdWithoutChangingStrictSearch() {
        fun cat(id: Long, score: Float) = SearchEntry(id, 1, 1, ByteArray(4), 1f, intArrayOf(0), floatArrayOf(score), "")
        val weak = cat(1L, 0.052f)
        val noise = cat(2L, 0.04f)
        val strong = cat(3L, 0.4f)
        assertTrue(SmartQuery.search("кошка", listOf(weak, noise), vocabulary, 2, 0.2f).isEmpty())
        assertEquals(listOf(1L), SmartQuery.search("кошка", listOf(weak, noise), vocabulary, 2, 0.2f, 0.05f).map { it.id })
        assertEquals(listOf(3L), SmartQuery.search("кошка", listOf(weak, noise, strong), vocabulary, 2, 0.2f, 0.05f).map { it.id })
    }

    @Test fun indexRoundTripAndVersionGuard() {
        val (q, scale) = SearchEntry.quantize(floatArrayOf(0.5f, -0.25f, 0f, 0.1f))
        val e = SearchEntry(7, 123, 456, q, scale, intArrayOf(3, 1), floatArrayOf(0.7f, 0.2f), "Счёт 1452")
        val bytes = ByteArrayOutputStream().also { SearchIndexFormat.write(DataOutputStream(it), "v1", listOf(e)) }.toByteArray()
        val (key, list) = SearchIndexFormat.read(DataInputStream(ByteArrayInputStream(bytes)))!!
        assertEquals("v1", key)
        val r = list.single()
        assertEquals(7L, r.id); assertEquals("Счёт 1452", r.text); assertEquals(3, r.concepts[0])
        assertEquals(0.5f, r.vector()[0], 0.005f)
        bytes[3] = 99
        assertEquals(null, SearchIndexFormat.read(DataInputStream(ByteArrayInputStream(bytes))))
    }

    @Test fun enhanceTilesCoverEveryPixelOnce() {
        for ((w, h) in listOf(600 to 400, 256 to 256, 100 to 70, 270 to 1000, 2048 to 1536)) {
            val tiles = EnhanceTiles.plan(w, h, 256, 16)
            val cover = IntArray(w * h)
            for (t in tiles) {
                assertTrue(t.x >= 0 && t.y >= 0 && (w < 256 || t.x + 256 <= w) && (h < 256 || t.y + 256 <= h))
                assertTrue(t.coreLeft >= t.x && t.coreRight <= t.x + 256 && t.coreTop >= t.y && t.coreBottom <= t.y + 256)
                for (y in t.coreTop until t.coreBottom) for (x in t.coreLeft until t.coreRight) cover[y * w + x]++
            }
            assertTrue("$w x $h", cover.all { it == 1 })
        }
    }

    @Test fun conceptScoresPickTheClosest() {
        val bank = floatArrayOf(1f, 0f, 0f, 1f)
        val top = ConceptScores.top(ConceptScores.normalize(floatArrayOf(0.9f, 0.1f)), bank, 2, 100f, 2)
        assertEquals(0, top[0].first)
        assertTrue(top[0].second > 0.99f)
    }
}
