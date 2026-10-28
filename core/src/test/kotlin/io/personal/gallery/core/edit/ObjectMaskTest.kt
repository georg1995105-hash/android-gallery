package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

class ObjectMaskTest {
    private fun disc(w: Int, h: Int, cx: Float, cy: Float, r: Float, into: BooleanArray = BooleanArray(w * h)): BooleanArray {
        for (y in 0 until h) for (x in 0 until w) if (hypot(x + 0.5f - cx, y + 0.5f - cy) <= r) into[y * w + x] = true
        return into
    }

    /** Площадь многоугольника в пикселях сетки w×h (формула шнурования). */
    private fun area(poly: List<NPoint>, w: Int, h: Int): Float {
        var s = 0f
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            s += a.x * w * b.y * h - b.x * w * a.y * h
        }
        return abs(s) / 2
    }

    @Test
    fun tapGivesPointAndPaddingStrokeGivesBoxAndPoints() {
        val tap = ObjectMask.prompt(MaskStroke(listOf(NPoint(0.5f, 0.25f)), 0.03f, false), 1000, 800)
        assertEquals(listOf(PromptPoint(500f, 200f, 1), PromptPoint(0f, 0f, -1)), tap)
        val line = (0..20).map { NPoint(0.2f + it * 0.01f, 0.5f) }
        val p = ObjectMask.prompt(MaskStroke(line, 0.02f, false), 1000, 800)
        // Рамка охватывает мазок с его шириной, дальше — точки вдоль мазка.
        assertEquals(listOf(2, 3), p.take(2).map { it.label })
        assertEquals(190f, p[0].x, 0.01f)
        assertEquals(390f, p[0].y, 0.01f)
        assertEquals(410f, p[1].x, 0.01f)
        assertEquals(410f, p[1].y, 0.01f)
        assertEquals(6, p.drop(2).size)
        assertTrue(p.drop(2).all { it.label == 1 && abs(it.y - 400f) < 0.01f && it.x in 199.9f..400.1f })
        assertEquals(200f, p[2].x, 0.01f)
        assertEquals(400f, p.last().x, 0.01f)
    }

    @Test
    fun selectKeepsOnlyTouchedObjectsFillsHolesAndRejectsBackground() {
        val w = 100
        val h = 80
        val mask = disc(w, h, 25f, 40f, 15f)
        disc(w, h, 75f, 40f, 15f, mask)
        // Дыра в левом круге (как блик на объекте) — должна заполниться.
        for (y in 37..43) for (x in 22..28) mask[y * w + x] = false
        val seed = ObjectMask.rasterize(MaskStroke(listOf(NPoint(0.2f, 0.5f), NPoint(0.3f, 0.5f)), 0.02f, false), w, h)
        val sel = ObjectMask.select(mask, seed, w, h)
        assertTrue("Дыра не заполнена", sel[40 * w + 25])
        assertTrue("Нетронутый объект не должен выделяться", !sel[40 * w + 75])
        assertEquals(disc(w, h, 25f, 40f, 15f).count { it }, sel.count { it })
        val background = BooleanArray(w * h) { it % w < 70 }
        assertEquals(0, ObjectMask.select(background, seed, w, h).count { it })
        assertEquals(0, ObjectMask.select(BooleanArray(w * h), seed, w, h).count { it })
    }

    @Test
    fun outlinesFollowObjectsAndAreSimplified() {
        val w = 120
        val h = 100
        val mask = disc(w, h, 40f, 50f, 25f)
        for (y in 20..39) for (x in 80..109) mask[y * w + x] = true
        val outlines = ObjectMask.outlines(mask, w, h)
        assertEquals(2, outlines.size)
        val circle = outlines.first { it.any { p -> p.x < 0.5f } }
        val square = outlines.first { it.all { p -> p.x > 0.5f } }
        // Контур по центрам пикселей: площадь чуть меньше площади области.
        assertEquals(PI * 25 * 25, area(circle, w, h).toDouble(), PI * 25 * 25 * 0.1)
        assertEquals(29f * 19f, area(square, w, h), 1f)
        assertTrue("Прямоугольник упрощён до углов: ${square.size}", square.size in 4..6)
        assertTrue("Окружность упрощена: ${circle.size}", circle.size in 12..80)
        // Одиночный пиксель и линия в один пиксель не ломают обход.
        val dot = BooleanArray(w * h).also { it[10 * w + 10] = true }
        assertEquals(1, ObjectMask.outlines(dot, w, h, minPixels = 1).single().size)
        val bar = BooleanArray(w * h).also { for (x in 10..30) it[60 * w + x] = true }
        assertEquals(2, ObjectMask.outlines(bar, w, h).single().size)
    }

    @Test
    fun objectClippedByStrokeBoxGetsWiderBox() {
        val w = 100
        val h = 100
        val obj = disc(w, h, 50f, 50f, 30f)
        // Мазок по трети круга: круг упирается в рамку мазка → нужна рамка шире.
        val partial = MaskStroke(listOf(NPoint(0.4f, 0.5f), NPoint(0.6f, 0.5f)), 0.04f, false)
        assertTrue(ObjectMask.clipped(obj, w, h, ObjectMask.box(partial, w, h)))
        // Мазок, охвативший весь круг: рамка круг не режет.
        val around = MaskStroke(listOf(NPoint(0.1f, 0.1f), NPoint(0.9f, 0.9f)), 0.04f, false)
        assertTrue(!ObjectMask.clipped(obj, w, h, ObjectMask.box(around, w, h)))
        // Тонкий мазок через круг: круг упирается и в бока, и в верх/низ рамки 38..62 × 48..52.
        val tight = ObjectMask.box(partial, w, h)
        assertEquals(true to true, ObjectMask.clippedAxes(obj, w, h, tight))
        // Рамка растёт вдвое по нужным осям с тем же центром: 24×4 → 48×8 → 96×16 → … пока круг не поместится.
        val wide = ObjectMask.widen(tight, horizontal = true, vertical = true, imageW = w, imageH = h)
        assertEquals(48f, wide[2] - wide[0], 0.01f)
        assertEquals(8f, wide[3] - wide[1], 0.01f)
        assertEquals((tight[0] + tight[2]) / 2, (wide[0] + wide[2]) / 2, 0.01f)
        val prompt = ObjectMask.prompt(partial, w, h, wide)
        assertEquals(listOf(wide[0], wide[1], wide[2], wide[3]), listOf(prompt[0].x, prompt[0].y, prompt[1].x, prompt[1].y))
        // Надпись-полоса шире рамки только по горизонтали: рамка растёт вдоль строки, высота прежняя.
        val line = BooleanArray(w * h) { it / w in 47..53 && it % w in 10..90 }
        assertEquals(true to false, ObjectMask.clippedAxes(line, w, h, floatArrayOf(38f, 40f, 62f, 60f)))
        val along = ObjectMask.widen(floatArrayOf(38f, 40f, 62f, 60f), horizontal = true, vertical = false, imageW = w, imageH = h)
        assertEquals(listOf(26f, 40f, 74f, 60f), along.toList())
        // Рамка не выходит за кадр, а объект у края кадра рамкой не считается обрезанным.
        val big = ObjectMask.widen(floatArrayOf(10f, 10f, 90f, 90f), horizontal = true, vertical = true, imageW = w, imageH = h)
        assertEquals(listOf(0f, 0f, 100f, 100f), big.toList())
        val edge = BooleanArray(w * h) { it % w < 30 }
        assertTrue(!ObjectMask.clipped(edge, w, h, floatArrayOf(0f, 0f, 50f, 100f)))
        assertTrue(ObjectMask.isTap(MaskStroke(listOf(NPoint(0.5f, 0.5f), NPoint(0.502f, 0.5f)), 0.03f, false), w, h))
    }

    @Test
    fun widerBoxKeepsObjectButNotItsBackingPlate() {
        val w = 100
        val h = 100
        val tight = ObjectMask.box(MaskStroke(listOf(NPoint(0.4f, 0.5f), NPoint(0.6f, 0.5f)), 0.04f, false), w, h)
        // Часть круга в тесной рамке → весь круг: внутри рамки то же самое.
        val circle = disc(w, h, 50f, 50f, 30f)
        val part = BooleanArray(w * h) { circle[it] && it / w in 48..52 && it % w in 38..62 }
        assertTrue(ObjectMask.continues(part, circle, w, h, tight))
        // Буквы в рамке → плашка под ними: внутри рамки маска другая — шире не берём.
        val letters = BooleanArray(w * h) { it / w in 48..52 && it % w in 38..62 && (it % w) % 4 == 0 }
        val plate = BooleanArray(w * h) { it / w in 20..80 && it % w in 10..90 }
        assertTrue(!ObjectMask.continues(letters, plate, w, h, tight))
    }

    @Test
    fun rasterizedStrokeCoversItsWidth() {
        val m = ObjectMask.rasterize(MaskStroke(listOf(NPoint(0.1f, 0.5f), NPoint(0.9f, 0.5f)), 0.1f, false), 100, 100)
        assertTrue(m[50 * 100 + 50] && m[46 * 100 + 50] && m[54 * 100 + 50])
        assertTrue(!m[40 * 100 + 50] && !m[60 * 100 + 50])
        assertTrue(m[50 * 100 + 6] && !m[50 * 100 + 2])
    }
}
