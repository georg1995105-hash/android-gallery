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
 * Автоопределение объекта для умного ластика: SAM 2.1 small (Apache-2.0, ONNX, кодировщик + декодер) на CPU.
 * Полностью локально: модели лежат в APK, сеть не используется. На 840 касаниях по фото COCO выделение
 * у него вылезает за объект вдвое реже, чем у MobileSAM (tools/segment/coco_bench.py).
 *
 * Кодировщик (секунды) считается один раз на кадр — пока не изменились уже сделанные удаления, —
 * декодер (десятки мс) — на каждый мазок. Найденный объект возвращается закрашенными контурами
 * ([MaskStroke.fill]) в долях исходника: дальше они работают как обычная маска ластика.
 */
class ObjectSegmenter(private val context: Context, private val recycleImages: Boolean = false) : Closeable {
    companion object {
        const val ENCODER_ASSET = "models/sam2_small_encoder.onnx"
        const val DECODER_ASSET = "models/sam2_small_decoder.onnx"

        /** Обводка контура найденного объекта (доля длинной стороны): запас на неточность края маски модели. */
        const val OUTLINE_WIDTH = 0.006f

        private const val SIDE = ObjectMask.MODEL_SIDE

        /** Выходы кодировщика: image_embed, high_res_feats_0, high_res_feats_1. */
        private val FEATURES = listOf(
            "image_embed" to longArrayOf(1, 256, 64, 64),
            "high_res_feats_0" to longArrayOf(1, 32, 256, 256),
            "high_res_feats_1" to longArrayOf(1, 64, 128, 128),
        )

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

    /** Ключ кадра, который сейчас считает кодировщик (null — кодировщик не работает). */
    private var encodingKey: Any? = null

    private var embeddingKey: Any? = null
    private var embedding: List<FloatBuffer>? = null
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
            // Веса в float16 с Cast в float32 сворачиваются при загрузке (tools/models/fp16_weights.py).
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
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

    private fun <T> run(
        session: OrtSession,
        inputs: Map<String, OnnxTensor>,
        key: Any? = null,
        read: (OrtSession.Result) -> T,
    ): T {
        val options = OrtSession.RunOptions()
        try {
            synchronized(lock) {
                if (closed) throw InpaintException("Отменено")
                running = options
                encodingKey = key
            }
            return session.run(inputs, options).use(read)
        } catch (e: OrtException) {
            if (e.message.orEmpty().contains("terminate", ignoreCase = true)) throw InpaintException("Отменено")
            throw InpaintException("Не удалось выделить объект: ${e.message.orEmpty().take(160)}")
        } finally {
            synchronized(lock) {
                running = null
                encodingKey = null
            }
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
        // Вход SAM 2.1 — кадр, растянутый до 1024×1024 (как SAM2Transforms), RGB 0..255; нормализация в модели.
        val squarePixels = IntArray(SIDE * SIDE)
        try {
            val square = Bitmap.createScaledBitmap(src, SIDE, SIDE, true)
            try {
                square.getPixels(squarePixels, 0, SIDE, 0, 0, SIDE, SIDE)
            } finally {
                if (square !== src) square.recycle()
            }
        } finally {
            // The editor supplies a fresh composite; tests and other callers may supply a borrowed image.
            if (recycleImages) src.recycle()
        }
        val plane = SIDE * SIDE
        val input = ByteBuffer.allocateDirect(plane * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until plane) {
            val p = squarePixels[i]
            input.put(i, ((p shr 16) and 0xFF).toFloat())
            input.put(plane + i, ((p shr 8) and 0xFF).toFloat())
            input.put(2 * plane + i, (p and 0xFF).toFloat())
        }
        val start = System.nanoTime()
        val tensor = OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong()))
        val out = run(encoder, mapOf(encoder.inputNames.first() to tensor), key) { result ->
            FEATURES.map { (name, _) ->
                val buffer = (result.get(name).get() as OnnxTensor).floatBuffer
                ByteBuffer.allocateDirect(buffer.remaining() * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(buffer)
                    rewind()
                }
            }
        }
        lastEncoderMs = (System.nanoTime() - start) / 1_000_000
        embedding = out
        frameW = w
        frameH = h
        embeddingKey = key
    }

    /**
     * Заранее загружает модели и считает кодировщик для кадра [key] (из [image]), чтобы касание потом
     * занимало только декодер. Тот же ключ, что у [detect]; если кадр уже посчитан — ничего не делает.
     * Вызывать не из главного потока.
     */
    fun prepare(key: Any, image: () -> Bitmap, isCancelled: () -> Boolean = { false }) =
        synchronized(workLock) {
            if (closed || isCancelled()) return@synchronized
            val (enc, _) = sessions()
            if (isCancelled()) return@synchronized
            embed(key, image, enc, env!!)
        }

    /**
     * Объект под мазком [stroke] (доли исходника). [key] — что изображено на кадре: при том же ключе кодировщик
     * не пересчитывается. [larger] — уже выделенный объект, по которому коснулись ещё раз: тогда берётся
     * следующий по размеру вариант (часть → объект → объект целиком → снова часть). Пустой список — объект
     * не найден (модель выделила фон или других вариантов нет). Вызывать не из главного потока.
     */
    fun detect(
        key: Any,
        image: () -> Bitmap,
        stroke: MaskStroke,
        larger: List<MaskStroke>? = null,
        maxFraction: Float = ObjectMask.MAX_FRACTION,
        isCancelled: () -> Boolean = { false },
    ): List<MaskStroke> =
        synchronized(workLock) {
            if (closed || isCancelled()) throw InpaintException("Отменено")
            val (enc, dec) = sessions()
            val environment = env!!
            embed(key, image, enc, environment)
            if (isCancelled()) throw InpaintException("Отменено")
            val w = frameW
            val h = frameH
            val seed = ObjectMask.rasterize(stroke, w, h)
            val selected = if (ObjectMask.isTap(stroke, w, h)) {
                tapObject(dec, environment, stroke, seed, w, h, larger, maxFraction)
            } else {
                strokeObject(dec, environment, stroke, seed, w, h, maxFraction, isCancelled)
            }
            if (isCancelled()) throw InpaintException("Отменено")
            if (selected.none { it }) return@synchronized emptyList()
            // Маска модели без роста по кайме: рост по «непохожим на фон» пикселям захватывал соседей (ободок
            // чашки при выделении блюдца) и на 60 вклейках COCO ухудшал удаление. Запас края — InpaintMath.dilationPx.
            ObjectMask.outlines(selected, w, h).filter { it.size >= 3 }.map { MaskStroke(it, OUTLINE_WIDTH, erase = false, fill = true) }
        }

    /**
     * Касание: вариант модели по [ObjectMask.chooseTap] (оценка и устойчивость маски); при [larger] — следующий по
     * размеру ([ObjectMask.nextOption]).
     */
    private fun tapObject(
        dec: OrtSession,
        environment: OrtEnvironment,
        stroke: MaskStroke,
        seed: BooleanArray,
        w: Int,
        h: Int,
        larger: List<MaskStroke>?,
        maxFraction: Float,
    ): BooleanArray {
        val decoded = decode(dec, environment, ObjectMask.prompt(stroke, w, h), w, h, keepLogits = true)
        val options = decoded.tapOptions().map { ObjectMask.select(decoded.masks[it], seed, w, h, maxFraction) }
        val scores = decoded.tapOptions().map { decoded.scores[it] }.toFloatArray()
        val areas = options.map { m -> m.count { it } }.toIntArray()
        // Устойчивость варианта: доля уверенных пикселей (логит > 1) в его широкой маске (логит > −1).
        val stability = decoded.tapOptions().mapIndexed { k, m ->
            if (areas[k] == 0) 0f else {
                val logits = decoded.logits!![m]
                val wide = ObjectMask.select(BooleanArray(w * h) { logits[it] > -1f }, seed, w, h, maxFraction)
                var all = 0
                var sure = 0
                for (i in wide.indices) if (wide[i]) { all++; if (logits[i] > 1f) sure++ }
                if (all == 0) 0f else sure.toFloat() / all
            }
        }.toFloatArray()
        val pick = if (larger == null) {
            ObjectMask.chooseTap(areas, scores, stability)
        } else {
            ObjectMask.nextOption(areas, ObjectMask.fill(larger.map { it.points }, w, h).count { it })
        }
        return if (pick < 0) BooleanArray(w * h) else options[pick]
    }

    /** Мазок: рамка мазка; пока объект в неё упирается — рамка вдвое больше по оси упора. */
    private fun strokeObject(
        dec: OrtSession,
        environment: OrtEnvironment,
        stroke: MaskStroke,
        seed: BooleanArray,
        w: Int,
        h: Int,
        maxFraction: Float,
        isCancelled: () -> Boolean,
    ): BooleanArray {
        // Если шире модель выделила уже фон (select его отбросил) или другой объект (прежний не вошёл в новую
        // маску), остаётся последний найденный объект.
        var box = ObjectMask.box(stroke, w, h)
        var selected = ObjectMask.select(decode(dec, environment, ObjectMask.prompt(stroke, w, h, box), w, h).strokeMask(), seed, w, h, maxFraction)
        var widened = 0
        while (widened < ObjectMask.MAX_WIDEN) {
            val (horizontal, vertical) = ObjectMask.clippedAxes(selected, w, h, box)
            if (!horizontal && !vertical) break
            if (isCancelled()) throw InpaintException("Отменено")
            widened++
            val wider = ObjectMask.widen(box, horizontal, vertical, w, h)
            val found = ObjectMask.select(decode(dec, environment, ObjectMask.prompt(stroke, w, h, wider), w, h).strokeMask(), seed, w, h, maxFraction)
            if (found.none { it } || !ObjectMask.continues(selected, found)) break
            selected = found
            box = wider
        }
        return selected
    }

    /**
     * Маски декодера (true — объект) и их оценки. Декодер со всеми вариантами даёт 4 маски: 0 — для подсказки из
     * многих точек (рамка мазка), 1–3 — для одной точки; старый декодер — одну.
     */
    private class Decoded(val masks: List<BooleanArray>, val scores: FloatArray, val logits: List<FloatArray>? = null) {
        fun strokeMask() = masks[0]
        fun tapOptions(): List<Int> = if (masks.size >= 4) listOf(1, 2, 3) else listOf(0)
    }

    /** Маски декодера по подсказке [prompt] (пиксели кадра w×h). */
    private fun decode(dec: OrtSession, environment: OrtEnvironment, prompt: List<PromptPoint>, w: Int, h: Int, keepLogits: Boolean = false): Decoded {
        val coords = FloatArray(prompt.size * 2)
        prompt.forEachIndexed { i, p -> coords[2 * i] = p.x; coords[2 * i + 1] = p.y }
        val labels = FloatArray(prompt.size) { prompt[it].label.toFloat() }
        val n = prompt.size.toLong()
        val features = embedding!!
        val inputs = FEATURES.mapIndexed { i, (name, shape) ->
            name to OnnxTensor.createTensor(environment, features[i].duplicate(), shape)
        }.toMap() + mapOf(
            // Координаты — в пикселях кадра w×h; пересчёт в 1024×1024 — внутри декодера.
            "point_coords" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(coords), longArrayOf(1, n, 2)),
            "point_labels" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(labels), longArrayOf(1, n)),
            "orig_im_size" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(h.toFloat(), w.toFloat())), longArrayOf(2)),
        )
        return run(dec, inputs) { result ->
            val logits = (result.get(0) as OnnxTensor).floatBuffer
            val scores = (result.get(1) as OnnxTensor).floatBuffer
            val count = scores.remaining()
            val plane = w * h
            val raw = if (keepLogits) List(count) { m -> FloatArray(plane) { logits.get(m * plane + it) } } else null
            Decoded(List(count) { m -> BooleanArray(plane) { logits.get(m * plane + it) > 0f } }, FloatArray(count) { scores.get(it) }, raw)
        }
    }

    /** Прерывает текущий расчёт модели (если он идёт). */
    fun cancel() {
        synchronized(lock) { running?.runCatching { setTerminate(true) } }
    }

    /**
     * Прерывает текущий расчёт, кроме кодировщика кадра [key]: его результат нужен новому касанию (заранее
     * начатый расчёт того же кадра не выбрасывается).
     */
    fun cancelStale(key: Any) {
        synchronized(lock) { if (encodingKey != key) running?.runCatching { setTerminate(true) } }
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
