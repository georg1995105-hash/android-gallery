package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class InpaintCleanTest {
    private val size = 160
    private val white = 0xFFE8E8E6.toInt()
    private val ink = 0xFF191919.toInt()

    private fun hole() = BooleanArray(size * size) { (it % size) in 70..110 && (it / size) in 60..100 }

    @Test
    fun lettersNearHoleOnFlatLabelBecomeBackgroundButLongLineStays() {
        val pixels = IntArray(size * size) { white }
        // «Буквы» 5×8 px в 6 px слева от дыры — как строка у QR-кода.
        for (k in 0 until 4) for (y in 76..83) for (x in (40 + k * 7)..(44 + k * 7)) pixels[y * size + x] = ink
        // Край этикетки: длинная линия 2 px в 10 px над дырой.
        for (y in 48..49) for (x in 10..150) pixels[y * size + x] = ink
        // Буква далеко от дыры (вне полосы) — не трогать.
        for (y in 140..147) for (x in 5..9) pixels[y * size + x] = ink
        val out = InpaintClean.declutter(pixels, hole(), size)
        assertTrue("Буквы у дыры остались", (76..83).all { y -> (40..65).all { x -> out[y * size + x] == white } })
        assertTrue("Длинная линия стёрта", (10..150).all { x -> out[48 * size + x] == ink && out[49 * size + x] == ink })
        assertEquals(ink, out[143 * size + 7])
        assertEquals(white, out[5 * size + 5])
    }

    @Test
    fun largeObjectNextToHoleStaysVisibleToModel() {
        // «Рука» 50×50 на ровной тёмной «футболке» рядом с дырой — не мелкая деталь, остаётся.
        val shirt = 0xFF1C1C1E.toInt()
        val skin = 0xFFC8987A.toInt()
        val pixels = IntArray(size * size) { shirt }
        for (y in 65..114) for (x in 15..64) pixels[y * size + x] = skin
        assertSame(pixels, InpaintClean.declutter(pixels, hole(), size))
    }

    @Test
    fun textureIsLeftAlone() {
        val random = Random(3)
        val pixels = IntArray(size * size) {
            val v = 90 + random.nextInt(-70, 70)
            (0xFF shl 24) or (v shl 16) or ((v + 20) shl 8) or (v / 2)
        }
        assertSame(pixels, InpaintClean.declutter(pixels, hole(), size))
    }

    @Test
    fun flatSurfaceWithoutDetailsIsUnchanged() {
        val pixels = IntArray(size * size) { white }
        assertSame(pixels, InpaintClean.declutter(pixels, hole(), size))
        assertSame(pixels, InpaintClean.declutter(pixels, BooleanArray(size * size), size))
    }
}
