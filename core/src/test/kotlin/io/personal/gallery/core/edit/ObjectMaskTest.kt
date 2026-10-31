package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

class ObjectMaskTest {
    private fun assertBoundariesKeepMask(mask: BooleanArray, w: Int, h: Int) {
        val paths = ObjectMask.boundaries(mask, w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = NPoint((x + .5f) / w, (y + .5f) / h)
            assertEquals("cell $x,$y", mask[y * w + x], paths.count { ObjectMask.contains(it, p) } % 2 == 1)
        }
    }

    @Test fun protectionContoursPreserveEnclosedSelectionAndNestedIslands() {
        val w = 32
        val mask = BooleanArray(w * w) { i ->
            val x = i % w; val y = i / w
            (x in 2..29 && y in 2..29 && !(x in 6..25 && y in 6..25)) || (x in 12..19 && y in 12..19)
        }
        // The old outer-only representation erases a selected object inside the frame.
        val old = ObjectMask.fill(ObjectMask.outlines(mask, w, w), w, w)
        assertTrue(old[8 * w + 8])
        assertTrue(!mask[8 * w + 8])
        assertBoundariesKeepMask(mask, w, w)
    }

    @Test fun protectionContoursKeepDiagonalContactsEdgesAndSingleCells() {
        val w = 13; val h = 11
        assertBoundariesKeepMask(BooleanArray(w * h) { i -> (i % w + i / w) % 2 == 0 }, w, h)
        assertBoundariesKeepMask(BooleanArray(w * h) { true }, w, h)
        assertBoundariesKeepMask(BooleanArray(w * h), w, h)
        val random = kotlin.random.Random(51)
        repeat(20) { assertBoundariesKeepMask(BooleanArray(w * h) { random.nextBoolean() }, w, h) }
    }

    @Test fun reopenOnlySelectedHoleWhileKeepingNeighbouringLetterCountersProtected() {
        val w = 48; val h = 24
        val foreign = BooleanArray(w * h) { i ->
            val x = i % w; val y = i / w
            (x in 2..21 && y in 2..21 && !(x in 5..18 && y in 5..18)) ||
                (x in 28..43 && y in 4..19 && !(x in 32..39 && y in 8..15))
        }
        val old = ObjectMask.fill(ObjectMask.outlines(foreign, w, h), w, h)
        val selected = BooleanArray(w * h) { i -> i % w in 8..15 && i / w in 8..15 }
        val safe = ObjectMask.preserveSelectedHoles(old, foreign, selected, w, h)
        assertTrue("Selected object inside frame must stay erasable", selected.indices.none { selected[it] && safe[it] })
        assertTrue("Background inside frame must stay available for the object's margin", !safe[6*w+6])
        assertTrue("Counter of an unselected letter remains protected", safe[10*w+35])
        assertTrue("Frame remains protected", safe[3*w+10])
    }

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
    fun widerBoxKeepsObjectButNotNeighbour() {
        val w = 100
        val h = 100
        // Часть круга → весь круг: прежнее выделение целиком внутри нового.
        val circle = disc(w, h, 50f, 50f, 30f)
        val part = BooleanArray(w * h) { circle[it] && it / w in 40..60 }
        assertTrue(ObjectMask.continues(part, circle))
        // Шире модель выделила соседний круг, а прежний потеряла — шире не берём.
        val neighbour = disc(w, h, 85f, 50f, 12f)
        assertTrue(!ObjectMask.continues(part, neighbour))
        assertTrue(!ObjectMask.continues(BooleanArray(w * h), circle))
    }

    @Test
    fun rasterizedStrokeCoversItsWidth() {
        val m = ObjectMask.rasterize(MaskStroke(listOf(NPoint(0.1f, 0.5f), NPoint(0.9f, 0.5f)), 0.1f, false), 100, 100)
        assertTrue(m[50 * 100 + 50] && m[46 * 100 + 50] && m[54 * 100 + 50])
        assertTrue(!m[40 * 100 + 50] && !m[60 * 100 + 50])
        assertTrue(m[50 * 100 + 6] && !m[50 * 100 + 2])
    }

    @Test
    fun outlineFillAndContainmentMatchMask() {
        val w = 100
        val h = 80
        val mask = disc(w, h, 40f, 40f, 20f)
        val outlines = ObjectMask.outlines(mask, w, h)
        val filled = ObjectMask.fill(outlines, w, h)
        val inter = mask.indices.count { mask[it] && filled[it] }
        val union = mask.indices.count { mask[it] || filled[it] }
        // Контур по центрам пикселей: закраска чуть меньше маски.
        assertTrue("IoU ${inter.toFloat() / union}", inter.toFloat() / union > 0.9f)
        assertTrue(ObjectMask.contains(outlines.single(), NPoint(0.4f, 0.5f)))
        assertTrue(!ObjectMask.contains(outlines.single(), NPoint(0.8f, 0.5f)))
        assertEquals(40, ObjectMask.side(mask, w, h))
    }

    @Test
    fun tapPicksObjectLevelOptionAndRepeatedTapGrowsToNextLarger() {
        // Самый крупный из почти так же уверенных: 495 (0,97 ≥ 0,99 − 0,05), но не 900 с оценкой 0,80.
        assertEquals(1, ObjectMask.chooseTap(intArrayOf(58, 495, 900), floatArrayOf(0.93f, 0.97f, 0.80f)))
        assertEquals(0, ObjectMask.chooseTap(intArrayOf(58, 495, 900), floatArrayOf(0.99f, 0.90f, 0.80f)))
        // Пустой вариант не берётся, даже самый уверенный.
        assertEquals(2, ObjectMask.chooseTap(intArrayOf(40, 0, 1070), floatArrayOf(0.8f, 0.99f, 0.9f)))
        assertEquals(-1, ObjectMask.chooseTap(intArrayOf(0, 0, 0), floatArrayOf(0.9f, 0.9f, 0.9f)))
        // Касание середины щита (фото владельца): грань 0,74, середина 0,62, весь щит 0,30 — но весь щит устойчив.
        val shield = intArrayOf(5100, 10700, 17300)
        assertEquals(2, ObjectMask.chooseTap(shield, floatArrayOf(0.742f, 0.616f, 0.298f), floatArrayOf(0.97f, 0.77f, 0.89f)))
        // Неустойчивый крупный вариант («полкадра») не берётся.
        assertEquals(1, ObjectMask.chooseTap(intArrayOf(3400, 16800, 82300), floatArrayOf(0.711f, 0.467f, 0.089f), floatArrayOf(0.85f, 0.97f, 0.08f)))
        // Нет устойчивых — прежнее правило.
        assertEquals(1, ObjectMask.chooseTap(intArrayOf(58, 495, 900), floatArrayOf(0.93f, 0.97f, 0.80f), floatArrayOf(0.5f, 0.6f, 0.7f)))
        val areas = intArrayOf(100, 0, 900)
        // Выделено 100 → следующий крупнее 900; почти такой же (110) не считается; с самого крупного — по кругу
        // к самому крупному из меньших (QR, а не его крошечная часть); единственный вариант — других нет.
        assertEquals(2, ObjectMask.nextOption(intArrayOf(100, 110, 900), 100))
        assertEquals(0, ObjectMask.nextOption(areas, 900))
        assertEquals(1, ObjectMask.nextOption(intArrayOf(2, 58, 495), 495))
        assertEquals(-1, ObjectMask.nextOption(intArrayOf(0, 0, 900), 900))
    }

    @Test
    fun regionMappingRoundTripsAndKeepsPixelWidth() {
        val region = NRect(.4f, .45f, .6f, .55f)
        val stroke = MaskStroke(listOf(NPoint(.5f, .5f), NPoint(.55f, .52f)), .01f, false)
        val local = ObjectMask.toRegion(stroke, region, 3000, 2000)
        assertEquals(.5f, local.points[0].x, 1e-5f)
        assertEquals(.5f, local.points[0].y, 1e-5f)
        // 30 px of a 3000 px photo stay 30 px of the 600 px fragment.
        assertEquals(.05f, local.width, 1e-5f)
        val back = ObjectMask.fromRegion(local, region, 3000, 2000)
        assertEquals(stroke.points[1].x, back.points[1].x, 1e-5f)
        assertEquals(stroke.points[1].y, back.points[1].y, 1e-5f)
        assertEquals(stroke.width, back.width, 1e-6f)
    }

    @Test
    fun zoomedObjectRejectedAsBackgroundNeedsFullPhotoContext() {
        val w = 100
        val seed = BooleanArray(w * w).apply { this[50 * w + 50] = true }
        // The same object fills 64% of a zoomed fragment, but only 16% of the full photo.
        val cropped = BooleanArray(w * w) { i -> i % w in 10..89 && i / w in 10..89 }
        assertTrue(ObjectMask.select(cropped, seed, w, w).none { it })
        assertEquals(6400, ObjectMask.select(cropped, seed, w, w,
            ObjectMask.maxFraction(NRect(.25f, .25f, .75f, .75f))).count { it })
        assertEquals(.5f, ObjectMask.maxFraction(NRect.FULL), 1e-6f)
        val wholeFragment = ObjectMask.select(BooleanArray(w * w) { true }, seed, w, w, 1f)
        assertTrue(ObjectMask.needsFullFrame(ObjectMask.outlines(wholeFragment, w, w)
            .map { MaskStroke(it, .001f, false, fill = true) }))
        assertTrue(ObjectMask.needsFullFrame(emptyList()))
        val full = BooleanArray(w * w) { i -> i % w in 30..69 && i / w in 30..69 }
        val selected = ObjectMask.select(full, seed, w, w)
        assertEquals(1600, selected.count { it })
        val outlines = ObjectMask.outlines(selected, w, w).map { MaskStroke(it, .001f, false, fill = true) }
        assertTrue(!ObjectMask.needsFullFrame(outlines))
        val clipped = MaskStroke(listOf(NPoint(0f, .4f), NPoint(.8f, .4f), NPoint(.4f, .8f)), .001f, false, fill = true)
        assertTrue(ObjectMask.needsFullFrame(listOf(clipped)))
    }
}
