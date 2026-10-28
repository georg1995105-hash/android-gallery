package io.personal.gallery.data.inpaint

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.core.edit.PromptPoint
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Автоопределение объекта для умного ластика: MobileSAM (Apache-2.0, ONNX, кодировщик + декодер) на CPU.
 * Полностью локально: модели лежат в APK, сеть не используется.
 *
 * Кодировщик (≈1 с) считается один раз на кадр — пока не изменились уже сделанные удаления, —
 * декодер (десятки мс) — на каждый мазок. Найденный объект возвращается закрашенными контурами
 * ([MaskStroke.fill]) в долях исходника: дальше они работают как обычная маска ластика.
 */
class ObjectSegmenter(private val context: Context) : Closeable {
    companion object {
        const val ENCODER_ASSET = "models/mobilesam_encoder.onnx"
        const val DECODER_ASSET = "models/mobilesam_decoder.onnx"

        /** Обводка контура найденного объекта (доля длинной стороны): запас на неточность края маски модели. */
        const val OUTLINE_WIDTH = 0.006f

        private val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)
        private const val SIDE = ObjectMask.MODEL_SIDE
        private const val EMBEDDING = 256 * 64 * 64

        fun isAvailable(context: Context): Boolean {
            if (Build.SUPPORTED_64_BIT_ABIS.none { it == "arm64-v8a" || it == "x86_64" }) return false
            return listOf(ENCODER_ASSET, DECODER_ASSET).all { asset ->
                runCatching { context.assets.openFd(asset).use { it.length > 1_000_000 } }.getOrDefault(false)
            }
        }
    }

    // workLock — на время загрузки и запуска моделей; главный поток его не ждёт.
    private val workLock = Any()
    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var encoder: OrtSession? = null
    private var decoder: OrtSession? = null
    private var running: OrtSession.RunOptions? = null

    private var embeddingKey: Any? = null
    private var embedding: FloatBuffer? = null
    private var frameW = 0
    private var frameH = 0

    @Volatile
    private var closed = false

    /** Время последнего расчёта кодировщика, мс (0 — взят готовый). */
    var lastEncoderMs: Long = 0
        private set

    private fun load(asset: String, environment: OrtEnvironment): OrtSession {
        val buffer = context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            options.setCPUArenaAllocator(false)
            environment.createSession(buffer, options)
        }
    }

    private fun sessions(): Pair<OrtSession, OrtSession> {
        val e = encoder
        val d = decoder
        if (e != null && d != null) return e to d
        if (!isAvailable(context)) throw InpaintException("Модель выделения объектов не входит в эту сборку")
        val environment = try {
            OrtEnvironment.getEnvironment()
        } catch (t: Throwable) {
            throw InpaintException("ONNX Runtime не запускается на этом устройстве: ${t.javaClass.simpleName}")
        }
        try {
            val enc = e ?: load(ENCODER_ASSET, environment).also { encoder = it }
            val dec = d ?: load(DECODER_ASSET, environment).also { decoder = it }
            env = environment
            return enc to dec
        } catch (x: OrtException) {
            throw InpaintException("Не удалось загрузить модель выделения: ${x.message.orEmpty().take(160)}")
        } catch (x: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти, чтобы загрузить модель выделения")
        }
    }

    private fun <T> run(session: OrtSession, inputs: Map<String, OnnxTensor>, read: (OrtSession.Result) -> T): T {
        val options = OrtSession.RunOptions()
        try {
            synchronized(lock) {
                if (closed) throw InpaintException("Отменено")
                running = options
            }
            return session.run(inputs, options).use(read)
        } catch (e: OrtException) {
            if (e.message.orEmpty().contains("terminate", ignoreCase = true)) throw InpaintException("Отменено")
            throw InpaintException("Не удалось выделить объект: ${e.message.orEmpty().take(160)}")
        } finally {
            synchronized(lock) { running = null }
            options.close()
            inputs.values.forEach { it.close() }
        }
    }

    /** Кадр уже посчитан кодировщиком для ключа [key] — иначе считается из [image] (в ориентации исходника). */
    private fun embed(key: Any, image: () -> Bitmap, encoder: OrtSession, environment: OrtEnvironment) {
        if (key == embeddingKey && embedding != null) {
            lastEncoderMs = 0
            return
        }
        embeddingKey = null
        val src = image()
        val k = SIDE.toFloat() / max(src.width, src.height)
        val w = max(1, (src.width * k).roundToInt())
        val h = max(1, (src.height * k).roundToInt())
        val scaled = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== src) scaled.recycle()
        val plane = SIDE * SIDE
        val input = ByteBuffer.allocateDirect(plane * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (c in 0 until 3) for (i in 0 until plane) input.put(c * plane + i, MEAN[c])
        for (y in 0 until h) for (x in 0 until w) {
            val p = pixels[y * w + x]
            val i = y * SIDE + x
            input.put(i, ((p shr 16) and 0xFF).toFloat())
            input.put(plane + i, ((p shr 8) and 0xFF).toFloat())
            input.put(2 * plane + i, (p and 0xFF).toFloat())
        }
        val start = System.nanoTime()
        val tensor = OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong()))
        val out = run(encoder, mapOf(encoder.inputNames.first() to tensor)) { result ->
            val buffer = (result.get(0) as OnnxTensor).floatBuffer
            ByteBuffer.allocateDirect(EMBEDDING * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(buffer)
                rewind()
            }
        }
        lastEncoderMs = (System.nanoTime() - start) / 1_000_000
        embedding = out
        frameW = w
        frameH = h
        embeddingKey = key
    }

    /**
     * Объект под мазком [stroke] (доли исходника). [key] — что изображено на кадре: при том же ключе кодировщик
     * не пересчитывается. Пустой список — объект не найден (или модель выделила фон). Вызывать не из главного потока.
     */
    fun detect(key: Any, image: () -> Bitmap, stroke: MaskStroke, isCancelled: () -> Boolean = { false }): List<MaskStroke> =
        synchronized(workLock) {
            if (closed || isCancelled()) throw InpaintException("Отменено")
            val (enc, dec) = sessions()
            val environment = env!!
            embed(key, image, enc, environment)
            if (isCancelled()) throw InpaintException("Отменено")
            val w = frameW
            val h = frameH
            val seed = ObjectMask.rasterize(stroke, w, h)
            // Мазок: сначала рамка мазка; пока объект в неё упирается (мазок прошёл по части объекта) — рамка
            // вдвое больше по той оси, где упёрся. Если шире модель выделила уже фон (select его отбросил) или
            // подложку объекта (внутри прежней рамки маска другая), остаётся последний найденный объект.
            var box = ObjectMask.box(stroke, w, h)
            var selected = ObjectMask.select(decode(dec, environment, ObjectMask.prompt(stroke, w, h, box), w, h), seed, w, h)
            var widened = 0
            while (!ObjectMask.isTap(stroke, w, h) && widened < ObjectMask.MAX_WIDEN) {
                val (horizontal, vertical) = ObjectMask.clippedAxes(selected, w, h, box)
                if (!horizontal && !vertical) break
                if (isCancelled()) throw InpaintException("Отменено")
                widened++
                val wider = ObjectMask.widen(box, horizontal, vertical, w, h)
                val found = ObjectMask.select(decode(dec, environment, ObjectMask.prompt(stroke, w, h, wider), w, h), seed, w, h)
                if (found.none { it } || !ObjectMask.continues(selected, found, w, h, box)) break
                selected = found
                box = wider
            }
            if (isCancelled()) throw InpaintException("Отменено")
            ObjectMask.outlines(selected, w, h).filter { it.size >= 3 }.map { MaskStroke(it, OUTLINE_WIDTH, erase = false, fill = true) }
        }

    /** Маска декодера по подсказке [prompt] (пиксели кадра w×h): true — объект. */
    private fun decode(dec: OrtSession, environment: OrtEnvironment, prompt: List<PromptPoint>, w: Int, h: Int): BooleanArray {
        val coords = FloatArray(prompt.size * 2)
        prompt.forEachIndexed { i, p -> coords[2 * i] = p.x; coords[2 * i + 1] = p.y }
        val labels = FloatArray(prompt.size) { prompt[it].label.toFloat() }
        val n = prompt.size.toLong()
        val inputs = mapOf(
            "image_embeddings" to OnnxTensor.createTensor(environment, embedding!!.duplicate(), longArrayOf(1, 256, 64, 64)),
            "point_coords" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(coords), longArrayOf(1, n, 2)),
            "point_labels" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(labels), longArrayOf(1, n)),
            "mask_input" to OnnxTensor.createTensor(environment, FloatBuffer.allocate(256 * 256), longArrayOf(1, 1, 256, 256)),
            "has_mask_input" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(0f)), longArrayOf(1)),
            "orig_im_size" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(h.toFloat(), w.toFloat())), longArrayOf(2)),
        )
        return run(dec, inputs) { result ->
            val logits = (result.get(0) as OnnxTensor).floatBuffer
            BooleanArray(w * h) { logits.get(it) > 0f }
        }
    }

    /** Прерывает текущий расчёт модели (если он идёт). */
    fun cancel() {
        synchronized(lock) { running?.runCatching { setTerminate(true) } }
    }

    private fun release() {
        encoder?.runCatching { close() }
        decoder?.runCatching { close() }
        encoder = null
        decoder = null
        embedding = null
        embeddingKey = null
    }

    /** Освобождает модели, не блокируя вызывающий поток. */
    override fun close() {
        closed = true
        cancel()
        Thread({ synchronized(workLock) { release() } }, "segmenter-release").start()
    }
}
