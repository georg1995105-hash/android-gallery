package io.personal.gallery.ui.editor.video

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import io.personal.gallery.core.edit.EdgeTamMemory
import io.personal.gallery.core.edit.VitTracker
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * EdgeTAM (Meta, Apache-2.0) — видеотрекер семейства SAM 2 с памятью объекта: на каждом кадре даёт маску объекта
 * и ответ «объект в кадре или нет» (обучен на загораживании и уходе из кадра). Четыре ONNX-графа
 * (tools/track/export_edgetam.py): кадр → признаки; первая рамка → маска; слежение по памяти → маска; маска → память.
 * Порядок работы и память — как в проверке tools/track/edgetam_onnx.py ([EdgeTamMemory]).
 */
internal class EdgeTam(private val context: Context) : Closeable {
    companion object {
        private const val DIR = "models/"
        private val GRAPHS = listOf("image", "init", "track", "memory")
        const val TPOS = "models/edgetam_tpos.bin"

        fun isAvailable(context: Context): Boolean = runCatching {
            GRAPHS.all { g -> context.assets.openFd("${DIR}edgetam_$g.onnx").use { it.length > 1_000_000 } } &&
                context.assets.open(TPOS).use { it.readBytes().size == 7 * 64 * 4 }
        }.getOrDefault(false)
    }

    /** Маска кадра: логиты (сетка [grid]×[grid]) и логит «объект в кадре». */
    class Output(val logits: FloatArray, val grid: Int, val score: Float) {
        val present: Boolean get() = score > 0f

        /** Рамка маски (логит > 0) в пикселях кадра w×h; null — маска пустая или объекта нет. */
        fun box(w: Int, h: Int, minCells: Int = 2): VitTracker.Box? {
            if (!present) return null
            var x0 = grid
            var y0 = grid
            var x1 = -1
            var y1 = -1
            var count = 0
            for (i in logits.indices) if (logits[i] > 0f) {
                val x = i % grid
                val y = i / grid
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                count++
            }
            if (count < minCells) return null
            val l = (x0 * w.toFloat() / grid).roundToInt()
            val t = (y0 * h.toFloat() / grid).roundToInt()
            val r = ((x1 + 1) * w.toFloat() / grid).roundToInt()
            val b = ((y1 + 1) * h.toFloat() / grid).roundToInt()
            return VitTracker.Box(l, t, max(1, r - l), max(1, b - t))
        }
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val sessions: Map<String, OrtSession>
    private val memory: EdgeTamMemory

    /** Сторона кадра модели (1024 или 512) и сетка маски. */
    val side: Int
    private val grid: Int

    /** Время графов, мс (для журнала проверки). */
    val ms = LongArray(4)

    init {
        sessions = GRAPHS.associateWith { g -> open("${DIR}edgetam_$g.onnx") }
        side = (sessions.getValue("image").inputInfo.getValue("image").info as ai.onnxruntime.TensorInfo).shape[3].toInt()
        grid = side / 4
        val tpos = context.assets.open(TPOS).use { it.readBytes() }
        val fb = ByteBuffer.wrap(tpos).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        memory = EdgeTamMemory(FloatArray(fb.remaining()).also { fb.get(it) })
    }

    private fun open(asset: String): OrtSession {
        val buffer = context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        return OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            // Веса float16 с Cast в float32 — полная оптимизация сворачивает Cast при загрузке.
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            env.createSession(buffer, o)
        }
    }

    private fun tensor(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    /** Запуск графа [name]: входы, которых у графа нет, не передаются; выходы — массивы по порядку. */
    private fun run(name: String, index: Int, inputs: Map<String, OnnxTensor>): List<FloatArray> {
        val s = sessions.getValue(name)
        val used = inputs.filterKeys { it in s.inputNames }
        val start = System.nanoTime()
        try {
            s.run(used).use { r ->
                ms[index] += (System.nanoTime() - start) / 1_000_000
                return (0 until r.size()).map { i ->
                    val b = (r.get(i) as OnnxTensor).floatBuffer
                    FloatArray(b.remaining()).also { b.get(it) }
                }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    private class Features(val feat: FloatArray, val s0: FloatArray, val s1: FloatArray)

    private fun encode(frame: TrackFrame): Features {
        val src = Bitmap.createBitmap(frame.pixels, frame.w, frame.h, Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(src, side, side, true)
        if (scaled !== src) src.recycle()
        val px = IntArray(side * side)
        scaled.getPixels(px, 0, side, 0, 0, side, side)
        scaled.recycle()
        val plane = side * side
        val x = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val c = px[i]
            x[i] = ((c shr 16) and 0xFF).toFloat()
            x[plane + i] = ((c shr 8) and 0xFF).toFloat()
            x[2 * plane + i] = (c and 0xFF).toFloat()
        }
        val g = side / 16
        val out = run("image", 0, mapOf("image" to tensor(x, 1, 3, side.toLong(), side.toLong())))
        check(out[0].size == 256 * g * g)
        return Features(out[0], out[1], out[2])
    }

    private fun featureInputs(f: Features): Map<String, OnnxTensor> {
        val g = (side / 16).toLong()
        return mapOf(
            "feat" to tensor(f.feat, 1, 256, g, g),
            "s0" to tensor(f.s0, 1, 32, 4 * g, 4 * g),
            "s1" to tensor(f.s1, 1, 64, 2 * g, 2 * g),
        )
    }

    private fun remember(f: Features, mask: FloatArray, score: Float): Pair<FloatArray, FloatArray> {
        val g = (side / 16).toLong()
        val out = run("memory", 3, mapOf(
            "feat" to tensor(f.feat, 1, 256, g, g),
            "mask" to tensor(mask, 1, 1, grid.toLong(), grid.toLong()),
            "score" to tensor(floatArrayOf(score), 1, 1),
        ))
        return out[0] to out[1]
    }

    /** Первый кадр: рамка [box] (пиксели кадра) → маска объекта; память начинается с этого кадра. */
    fun start(frame: TrackFrame, box: VitTracker.Box): Output {
        val f = encode(frame)
        val kx = 1024f / frame.w
        val ky = 1024f / frame.h
        val b = floatArrayOf(box.x * kx, box.y * ky, (box.x + box.w) * kx, (box.y + box.h) * ky)
        val out = run("init", 1, featureInputs(f) + ("box" to tensor(b, 1, 2, 2)))
        val (mask, ptr, score) = Triple(out[0], out[1], out[2][0])
        val (mem, pos) = remember(f, mask, score)
        memory.start(mem, pos, ptr)
        return Output(mask, grid, score)
    }

    /** Следующий кадр (по порядку слежения). */
    fun step(frame: TrackFrame): Output {
        val f = encode(frame)
        val m = memory.inputs()
        val out = run("track", 2, featureInputs(f) + mapOf(
            "mem" to tensor(m.mem, 1, m.memTokens.toLong(), EdgeTamMemory.DIM.toLong()),
            "mem_pos" to tensor(m.memPos, 1, m.memTokens.toLong(), EdgeTamMemory.DIM.toLong()),
            "ptrs" to tensor(m.ptrs, 1, m.ptrTokens.toLong(), EdgeTamMemory.DIM.toLong()),
        ))
        val (mask, ptr, score) = Triple(out[0], out[1], out[2][0])
        val (mem, pos) = remember(f, mask, score)
        memory.add(mem, pos, ptr)
        return Output(mask, grid, score)
    }

    override fun close() {
        sessions.values.forEach { runCatching { it.close() } }
    }
}
