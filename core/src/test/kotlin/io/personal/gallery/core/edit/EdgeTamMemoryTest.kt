package io.personal.gallery.core.edit

import org.junit.Assert.assertEquals
import org.junit.Test

class EdgeTamMemoryTest {
    private val n = EdgeTamMemory.TOKENS * EdgeTamMemory.DIM

    private fun entry(v: Float) = Triple(FloatArray(n) { v }, FloatArray(n) { v / 10 }, FloatArray(EdgeTamMemory.PTR) { v })

    @Test
    fun conditionFrameAndRecentFramesWithTemporalOffsets() {
        val tpos = FloatArray(7 * 64) { (it / 64) * 100f }
        val m = EdgeTamMemory(tpos)
        val (cm, cp, cptr) = entry(1f)
        m.start(cm, cp, cptr)
        for (k in 2..10) { val (a, b, c) = entry(k.toFloat()); m.add(a, b, c) }
        val x = m.inputs()
        // Кадр-условие + 6 последних (10, 9, …, 5); указатели — условие + 9 добавленных (не больше 15).
        assertEquals(7 * EdgeTamMemory.TOKENS, x.memTokens)
        assertEquals(10 * 4, x.ptrTokens)
        assertEquals(1f, x.mem[0])
        assertEquals(10f, x.mem[n])
        assertEquals(5f, x.mem[6 * n])
        // Позиции: условие + tpos[6], кадр 1 шаг назад + tpos[0], 6 шагов назад + tpos[5].
        assertEquals(0.1f + 600f, x.memPos[0], 1e-4f)
        assertEquals(1f + 0f, x.memPos[n], 1e-4f)
        assertEquals(0.5f + 500f, x.memPos[6 * n], 1e-4f)
        assertEquals(1f, x.ptrs[0])
        assertEquals(10f, x.ptrs[EdgeTamMemory.PTR])
    }

    @Test
    fun pointersAreCappedAtSixteen() {
        val m = EdgeTamMemory(FloatArray(7 * 64))
        val (a, b, c) = entry(0f)
        m.start(a, b, c)
        repeat(40) { m.add(a, b, c) }
        assertEquals(16 * 4, m.inputs().ptrTokens)
        assertEquals(7 * EdgeTamMemory.TOKENS, m.inputs().memTokens)
    }
}
