package io.personal.gallery.data.smart

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import io.personal.gallery.core.search.ConceptVocabulary
import io.personal.gallery.core.search.Ctc
import io.personal.gallery.core.search.TextBoxes
import org.json.JSONObject
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Модели умного поиска и «Улучшить» из APK (tools/smart, служебный выпуск models-smart-*): CLIP-кодировщик снимков,
 * векторы понятий словаря, PP-OCRv5 (строки + восточнославянский распознаватель), RealPLKSR 2×. Всё локально.
 */
object SmartAssets {
    const val CLIP = "models/clip_image.onnx"
    const val CONCEPTS = "models/concepts.bin"
    const val CONCEPT_NAMES = "models/concepts.txt"
    const val META = "models/smart_meta.json"
    const val OCR_DET = "models/ocr_det.onnx"
    const val OCR_REC = "models/ocr_rec.onnx"
    const val OCR_DICT = "models/ocr_dict.txt"
    const val ENHANCE = "models/enhance_x2.onnx"
    const val ENHANCE4 = "models/enhance_x4.onnx"

    private fun present(context: Context, asset: String, min: Long) =
        runCatching { context.assets.openFd(asset).use { it.length >= min } }.getOrDefault(false)

    private val abiOk get() = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" || it == "x86_64" }

    fun searchAvailable(context: Context) = abiOk && present(context, CLIP, 1_000_000) && present(context, OCR_DET, 100_000) &&
        present(context, OCR_REC, 100_000) && runCatching { context.assets.open(META).close(); true }.getOrDefault(false)

    fun enhanceAvailable(context: Context) = abiOk && present(context, ENHANCE, 200_000)

    fun enhance4Available(context: Context) = abiOk && present(context, ENHANCE4, 200_000)

    fun text(context: Context, asset: String) = context.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) }

    fun session(context: Context, asset: String, threads: Int = 4): OrtSession {
        val buffer = context.assets.openFd(asset).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        // XNNPACK проверялся (30.10.2026): процесс падал в нативном коде на модели «Улучшить» — только CPU.
        val n = threads.coerceIn(1, Runtime.getRuntime().availableProcessors())
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(n)
            options.setCPUArenaAllocator(false)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            OrtEnvironment.getEnvironment().createSession(buffer, options)
        }
    }

    /** Параметры CLIP из smart_meta.json (размер входа, нормализация, правило понятий). */
    class ClipMeta(
        val size: Int, val mean: FloatArray, val std: FloatArray, val dim: Int, val logitScale: Float,
        val topK: Int, val minProb: Float, val relaxedMinProb: Float, val key: String,
    )

    fun clipMeta(context: Context): ClipMeta {
        val clip = JSONObject(text(context, META)).getJSONObject("clip")
        fun arr(name: String) = clip.getJSONArray(name).let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
        val relaxedMinProb = clip.optDouble("relaxed_min_prob", 0.08).toFloat().takeIf { it > 0f && it <= 1f } ?: 0.08f
        return ClipMeta(
            clip.getInt("size"), arr("mean"), arr("std"), clip.getInt("dim"), clip.getDouble("logit_scale").toFloat(),
            clip.getInt("top_k"), clip.getDouble("min_prob").toFloat(), relaxedMinProb,
            "${clip.getString("model")}/${clip.getInt("concepts")}",
        )
    }

    /**
     * Русские слова понятий — из приложения (`assets/search/concepts_ru.tsv`, копия tools/smart/concepts.tsv), чтобы
     * синонимы правились без пересборки моделей; если набор понятий не совпал с векторами — слова из выпуска моделей.
     */
    fun vocabulary(context: Context): ConceptVocabulary {
        val published = ConceptVocabulary.parse(text(context, CONCEPT_NAMES))
        val local = runCatching { ConceptVocabulary.parse(text(context, "search/concepts_ru.tsv")) }.getOrNull()
        return if (local != null && local.labels == published.labels) local else published
    }

    /** Векторы понятий C×D (float16, little-endian) → float32. */
    fun conceptBank(context: Context): FloatArray {
        val bytes = context.assets.open(CONCEPTS).use { it.readBytes() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(buf.remaining()) { halfToFloat(buf.get(it)) }
    }

    private fun halfToFloat(h: Short): Float {
        val bits = h.toInt() and 0xffff
        val sign = (bits ushr 15) and 1
        val exp = (bits ushr 10) and 0x1f
        val mant = bits and 0x3ff
        val v = when (exp) {
            0 -> mant / 1024f * Math.pow(2.0, -14.0).toFloat()
            31 -> if (mant == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> (1 + mant / 1024f) * Math.pow(2.0, (exp - 15).toDouble()).toFloat()
        }
        return if (sign == 1) -v else v
    }
}

/** Кодировщик снимков CLIP: короткая сторона к размеру входа, центральный квадрат, нормализация → вектор длины 1. */
class ClipEncoder(context: Context, private val meta: SmartAssets.ClipMeta) : Closeable {
    // Фоновая индексация — один поток: телефон остаётся отзывчивым.
    private val session = SmartAssets.session(context, SmartAssets.CLIP, threads = 1)
    private val env = OrtEnvironment.getEnvironment()

    fun embed(bitmap: Bitmap): FloatArray {
        val s = meta.size
        val k = s.toFloat() / min(bitmap.width, bitmap.height)
        val sw = max(s, (bitmap.width * k).roundToInt())
        val sh = max(s, (bitmap.height * k).roundToInt())
        val square = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        Canvas(square).drawBitmap(bitmap, null, RectF((s - sw) / 2f, (s - sh) / 2f, (s + sw) / 2f, (s + sh) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(s * s).also { square.getPixels(it, 0, s, 0, 0, s, s) }
        square.recycle()
        val input = FloatBuffer.allocate(3 * s * s)
        for (c in 0..2) {
            val shift = 16 - 8 * c
            for (i in 0 until s * s) input.put((((px[i] shr shift) and 255) / 255f - meta.mean[c]) / meta.std[c])
        }
        input.rewind()
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, s.toLong(), s.toLong())).use { t ->
            session.run(mapOf(session.inputNames.first() to t)).use { out ->
                @Suppress("UNCHECKED_CAST")
                val v = (out[0].value as Array<FloatArray>)[0]
                return io.personal.gallery.core.search.ConceptScores.normalize(v)
            }
        }
    }

    override fun close() = session.close()
}

/** Текст на фото: PP-OCRv5 mobile — строки детектором, затем распознавание каждой строки (русский и английский). */
class OcrEngine(context: Context) : Closeable {
    private val det = SmartAssets.session(context, SmartAssets.OCR_DET, threads = 1)
    private val rec = SmartAssets.session(context, SmartAssets.OCR_REC, threads = 1)
    private val dict = SmartAssets.text(context, SmartAssets.OCR_DICT).split('\n').let { lines ->
        // Последняя строка словаря может быть пробелом (use_space_char) — не обрезать её.
        if (lines.lastOrNull()?.isEmpty() == true) lines.dropLast(1) else lines
    }
    private val env = OrtEnvironment.getEnvironment()

    /** Строки текста в координатах [bitmap] (детектор на кадре не больше [limit] по длинной стороне). */
    fun detect(bitmap: Bitmap, limit: Int = 960): List<RectF> {
        val k = min(1f, limit.toFloat() / max(bitmap.width, bitmap.height))
        val w = max(32, ((bitmap.width * k) / 32f).roundToInt() * 32)
        val h = max(32, ((bitmap.height * k) / 32f).roundToInt() * 32)
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
        if (scaled !== bitmap) scaled.recycle()
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val input = FloatBuffer.allocate(3 * w * h)
        // Порядок каналов BGR, нормализация по порядку mean/std (как в PaddleOCR).
        for (c in 0..2) {
            val shift = 8 * c // B, G, R
            for (i in 0 until w * h) input.put((((px[i] shr shift) and 255) / 255f - mean[c]) / std[c])
        }
        input.rewind()
        val prob = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            det.run(mapOf(det.inputNames.first() to t)).use { out ->
                val tensor = out[0] as OnnxTensor
                val fb = tensor.floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
        val sx = bitmap.width.toFloat() / w
        val sy = bitmap.height.toFloat() / h
        return TextBoxes.find(prob, w, h).map {
            RectF((it.left * sx).coerceAtLeast(0f), (it.top * sy).coerceAtLeast(0f),
                (it.right * sx).coerceAtMost(bitmap.width.toFloat()), (it.bottom * sy).coerceAtMost(bitmap.height.toFloat()))
        }
    }

    /** Распознанный текст строк [boxes] (не больше [maxLines] крупнейших). */
    fun read(bitmap: Bitmap, boxes: List<RectF>, maxLines: Int = 40): List<String> {
        val chosen = boxes.sortedByDescending { it.width() * it.height() }.take(maxLines).toSet()
        return boxes.filter { it in chosen }.mapNotNull { box -> line(bitmap, box).takeIf { it.isNotBlank() } }
    }

    private fun line(bitmap: Bitmap, box: RectF): String = readLine(bitmap, box, false).text

    /** CTC horizontal emission positions within the exact crop. They approximate glyph boundaries,
     * not pixel-perfect quadrilateral character detections. No new model/inference. */
    internal fun locatedLine(bitmap: Bitmap, box: RectF): OcrLocatedLine = readLine(bitmap, box, true)

    private fun readLine(bitmap: Bitmap, box: RectF, layout: Boolean): OcrLocatedLine {
        val r = Rect(box.left.toInt(), box.top.toInt(), ceil(box.right).toInt(), ceil(box.bottom).toInt())
        if (r.width() < 4 || r.height() < 4 || !r.intersect(0, 0, bitmap.width, bitmap.height)) return OcrLocatedLine("", emptyList())
        val h = 48
        val w = (ceil(h.toFloat() * r.width() / r.height()).toInt()).coerceIn(16, 1280)
        val crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(crop).drawBitmap(bitmap, r, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(w * h).also { crop.getPixels(it, 0, w, 0, 0, w, h) }
        crop.recycle()
        val input = FloatBuffer.allocate(3 * w * h)
        for (c in 0..2) {
            val shift = 8 * c
            for (i in 0 until w * h) input.put((((px[i] shr shift) and 255) / 255f - 0.5f) / 0.5f)
        }
        input.rewind()
        return OnnxTensor.createTensor(env, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            rec.run(mapOf(rec.inputNames.first() to t)).use { out ->
                val tensor = out[0] as OnnxTensor
                val shape = tensor.info.shape
                val fb = tensor.floatBuffer
                val arr = FloatArray(fb.remaining()).also { fb.get(it) }
                val steps = shape[1].toInt()
                val classes = shape[2].toInt()
                val text = Ctc.decode(arr, steps, classes, dict).first
                OcrLocatedLine(text, if (layout) OcrCharCoordinates.cuts(arr, steps, classes, dict, text)
                    .map { (r.left + it * r.width()) / bitmap.width } else emptyList())
            }
        }
    }

    override fun close() {
        det.close()
        rec.close()
    }
}
