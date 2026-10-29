package io.personal.gallery.core.edit

/**
 * Память видеотрекера EdgeTAM (как SAM2VideoPredictor для одного объекта, tools/track/edgetam_onnx.py): кадр-условие
 * (первый, с рамкой) и до [FRAMES] последних кадров; указатели объекта — кадра-условия и до [POINTERS] − 1 последних.
 * Кадр памяти — [TOKENS] токенов по [DIM] чисел и их позиции; к позиции добавляется временное смещение: кадру-условию —
 * tpos[6], кадру d шагов назад — tpos[d − 1] ([tpos] — 7×[DIM], edgetam_tpos.bin). Указатель — 256 чисел, т. е.
 * 4 токена без позиции. Порядок токенов для модели не важен (внимание к ним без позиционного кодирования порядка).
 */
class EdgeTamMemory(private val tpos: FloatArray) {
    companion object {
        const val TOKENS = 512
        const val DIM = 64
        const val PTR = 256
        const val FRAMES = 6
        const val POINTERS = 16
    }

    init {
        require(tpos.size == 7 * DIM)
    }

    private class Entry(val mem: FloatArray, val pos: FloatArray, val ptr: FloatArray)

    private var cond: Entry? = null
    private val recent = ArrayDeque<Entry>()

    /** Первый кадр: память, позиции и указатель объекта. */
    fun start(mem: FloatArray, pos: FloatArray, ptr: FloatArray) {
        require(mem.size == TOKENS * DIM && pos.size == TOKENS * DIM && ptr.size == PTR)
        cond = Entry(mem, pos, ptr)
        recent.clear()
    }

    /** Очередной обработанный кадр. */
    fun add(mem: FloatArray, pos: FloatArray, ptr: FloatArray) {
        require(mem.size == TOKENS * DIM && pos.size == TOKENS * DIM && ptr.size == PTR)
        recent.addLast(Entry(mem, pos, ptr))
        while (recent.size > POINTERS) recent.removeFirst()
    }

    /** Входы графа слежения: mem [1,Nm,64], mem_pos [1,Nm,64], ptrs [1,Np,64] (Nm = 512·кадров, Np = 4·указателей). */
    class Inputs(val mem: FloatArray, val memPos: FloatArray, val memTokens: Int, val ptrs: FloatArray, val ptrTokens: Int)

    fun inputs(): Inputs {
        val c = checkNotNull(cond) { "Нет первого кадра" }
        val frames = listOf(c) + recent.toList().asReversed().take(FRAMES)
        val mem = FloatArray(frames.size * TOKENS * DIM)
        val pos = FloatArray(frames.size * TOKENS * DIM)
        frames.forEachIndexed { k, e ->
            // k = 0 — кадр-условие (tpos[6]), k = d ≥ 1 — кадр d шагов назад (tpos[d − 1]).
            val t = (if (k == 0) 6 else k - 1) * DIM
            val off = k * TOKENS * DIM
            System.arraycopy(e.mem, 0, mem, off, TOKENS * DIM)
            for (i in 0 until TOKENS * DIM) pos[off + i] = e.pos[i] + tpos[t + i % DIM]
        }
        val pointers = listOf(c) + recent.toList().asReversed().take(POINTERS - 1)
        val ptrs = FloatArray(pointers.size * PTR)
        pointers.forEachIndexed { k, e -> System.arraycopy(e.ptr, 0, ptrs, k * PTR, PTR) }
        return Inputs(mem, pos, frames.size * TOKENS, ptrs, pointers.size * PTR / DIM)
    }
}
