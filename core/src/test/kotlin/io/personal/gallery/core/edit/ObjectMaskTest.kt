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
    fun haloGrowsOverObjectRimButNotIntoSeparateNeighbour() {
        val w = 120
        val h = 100
        val white = 0xFFE8E8E8.toInt()
        val pixels = IntArray(w * h) { white }
        // Объект: тёмный круг r=20 со светло-голубой каймой 3 px; справа через 6 px фона — строка «текста».
        val rim = disc(w, h, 50f, 50f, 23f)
        val core = disc(w, h, 50f, 50f, 20f)
        for (i in pixels.indices) {
            if (rim[i]) pixels[i] = 0xFFB4D2DC.toInt()
            if (core[i]) pixels[i] = 0xFF2C7076.toInt()
            val x = i % w
            val y = i / w
            if (x in 79..110 && y in 45..55) pixels[i] = 0xFF191919.toInt()
        }
        // Модель выделила круг чуть меньше (как SAM по краю): кайма должна добраться, текст — нет.
        val model = disc(w, h, 50f, 50f, 18f)
        val grown = ObjectMask.growHalo(model, pixels, w, h, maxPx = 8)
        assertTrue("Кайма не добрана", rim.indices.all { !rim[it] || grown[it] })
        assertTrue("Рост ушёл на фон", grown.indices.none { grown[it] && !rim[it] })
        assertTrue("Задет соседний текст", (45..55).none { y -> (79..110).any { x -> grown[y * w + x] } })
        // Пустая маска и нулевой рост — без изменений.
        assertTrue(ObjectMask.growHalo(BooleanArray(w * h), pixels, w, h, 8).none { it })
        assertEquals(model.toList(), ObjectMask.growHalo(model, pixels, w, h, 0).toList())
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
        // QR на этикетке: часть, сам QR, вся этикетка (самая уверенная) — берётся средний, сам QR.
        assertEquals(1, ObjectMask.chooseTap(intArrayOf(2, 58, 495), floatArrayOf(0.89f, 0.93f, 0.99f)))
        assertEquals(0, ObjectMask.chooseTap(intArrayOf(40, 0, 1070), floatArrayOf(0.8f, 0.99f, 0.9f)))
        assertEquals(-1, ObjectMask.chooseTap(intArrayOf(0, 0, 0), floatArrayOf(0.9f, 0.9f, 0.9f)))
        val areas = intArrayOf(100, 0, 900)
        // Выделено 100 → следующий крупнее 900; выделено 900 → крупнее нет; почти такой же (110) не считается.
        assertEquals(2, ObjectMask.nextLarger(intArrayOf(100, 110, 900), 100))
        assertEquals(-1, ObjectMask.nextLarger(areas, 900))
    }

    @Test
    fun shadowUnderObjectIsTakenButSeparateDarkSpotIsNot() {
        val w = 160
        val h = 120
        fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        val pixels = IntArray(w * h) { rgb(210, 202, 192) }
        // Тень: эллипс под предметом, темнее пола на 40 %, того же оттенка.
        val shadow = BooleanArray(w * h) {
            val dx = (it % w + 0.5f - 70f) / 34f
            val dy = (it / w + 0.5f - 92f) / 10f
            dx * dx + dy * dy <= 1f
        }
        // Отдельное тёмное пятно справа (через полосу пола) — не тень предмета.
        val spot = BooleanArray(w * h) { it % w in 125..150 && it / w in 40..80 }
        val obj = BooleanArray(w * h) { it % w in 50..90 && it / w in 30..90 }
        for (i in pixels.indices) {
            if (shadow[i] || spot[i]) pixels[i] = rgb(126, 121, 115)
            if (obj[i]) pixels[i] = rgb(40, 70, 150)
        }
        val grown = ObjectMask.growShadow(obj, pixels, w, h, maxPx = 20)
        assertTrue("Тень не взята", shadow.indices.all { !shadow[it] || grown[it] })
        assertTrue("Взято пятно рядом", spot.indices.none { spot[it] && grown[it] })
        assertTrue("Рост ушёл на пол", grown.indices.none { grown[it] && !obj[it] && !shadow[it] })
        // Тёмный пол вокруг всего предмета — не тень (больше полутора площадей): маска не меняется.
        val dark = IntArray(w * h) { if (obj[it]) rgb(40, 70, 150) else if (it % w < 150) rgb(126, 121, 115) else rgb(210, 202, 192) }
        assertEquals(obj.toList(), ObjectMask.growShadow(obj, dark, w, h, maxPx = 60).toList())
    }
}
