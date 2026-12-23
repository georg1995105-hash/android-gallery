package io.personal.gallery.data.inpaint

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import io.personal.gallery.core.edit.InpaintClean
import io.personal.gallery.core.edit.FlatSurfaceInpaint
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

class InpaintException(message: String) : Exception(message)

/**
 * Удаление объектов моделью Big-LaMa (Apache-2.0, ONNX: веса float16, расчёт float32, вход 512×512) через ONNX Runtime на CPU.
 * Полностью локально: модель лежит в APK, сеть не используется.
 *
 * Сессия создаётся при первом удалении (несколько секунд) и живёт, пока открыт редактор: [close].
 * Вызовы [inpaint] последовательны; отмена — [cancel] (прерывает текущий запуск модели).
 */
class LamaInpainter(private val context: Context) : Closeable {
    companion object {
        const val MODEL_ASSET = "models/lama_fp16.onnx"
        const val SIZE = 512

        /** Свободная память, ниже которой запуск не начинается: модель ~210 МБ + промежуточные тензоры. */
        private const val MIN_AVAILABLE_MB = 1000L

        /** Причина, по которой функция недоступна на этом устройстве/сборке, или null. */
        fun unsupportedReason(context: Context): String? {
            if (Build.SUPPORTED_64_BIT_ABIS.none { it == "arm64-v8a" || it == "x86_64" }) {
                return "Удаление объектов требует 64-битного процессора"
            }
            val bundled = runCatching { context.assets.openFd(MODEL_ASSET).use { it.length > 50_000_000 } }.getOrDefault(false)
            if (!bundled) return "Модель удаления объектов не входит в эту сборку"
            return null
        }
    }

    // workLock удерживается на время загрузки и запуска модели (секунды) — его никогда не ждёт главный поток.
    // lock — короткий, для отмены.
    private val workLock = Any()
    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var running: OrtSession.RunOptions? = null

    @Volatile
    private var closed = false

    @Volatile
    private var cancelRequested = false

    /** Время последнего запуска модели, мс (без подготовки данных). */
    var lastRunMs: Long = 0
        private set
    var lastSurfaceComplete: Boolean = false
        private set

    private fun availableMb(): Long {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return info.availMem / (1024 * 1024)
    }

    private fun ensureSession(): OrtSession {
        session?.let { return it }
        unsupportedReason(context)?.let { throw InpaintException(it) }
        val environment = try {
            OrtEnvironment.getEnvironment()
        } catch (e: Throwable) {
            // UnsatisfiedLinkError и подобное — библиотека не загрузилась на этом устройстве.
            throw InpaintException("ONNX Runtime не запускается на этом устройстве: ${e.javaClass.simpleName}")
        }
        // Модель хранится в APK без сжатия и отображается в память без копирования файла.
        val buffer = context.assets.openFd(MODEL_ASSET).use { fd ->
            FileInputStream(fd.fileDescriptor).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            // Без арены: память промежуточных тензоров возвращается системе после каждого запуска.
            setCPUArenaAllocator(false)
            // Веса хранятся в float16 с Cast в float32: полная оптимизация сворачивает Cast при загрузке, дальше расчёт
            // в float32 (tools/models/fp16_weights.py).
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val created = try {
            options.use { environment.createSession(buffer, it) }
        } catch (e: OrtException) {
            throw describe(e, "загрузить модель")
        } catch (e: OutOfMemoryError) {
            throw InpaintException("Недостаточно памяти, чтобы загрузить модель")
        }
        env = environment
        session = created
        return created
    }

    private fun describe(e: OrtException, action: String): InpaintException {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("terminate", ignoreCase = true) -> InpaintException("Отменено")
            msg.contains("alloc", ignoreCase = true) || msg.contains("memory", ignoreCase = true) ->
                InpaintException("Недостаточно памяти, чтобы $action")
            else -> InpaintException("Не удалось $action: ${msg.take(160)}")
        }
    }

    /**
     * [image] — 512×512 (цвета берутся в sRGB), [hole] — ALPHA_8 512×512, альфа > 50% означает «удалить».
     * Возвращает новое изображение 512×512 в sRGB. Вызывать не из главного потока.
     */
    fun inpaint(image: Bitmap, hole: Bitmap, isCancelled: () -> Boolean = { false }, surfaceHole: Bitmap? = null): Bitmap {
        if (closed || isCancelled()) throw InpaintException("Отменено")
        cancelRequested = false
        lastSurfaceComplete = false
        lastRunMs = 0
        require(image.width == SIZE && image.height == SIZE && hole.width == SIZE && hole.height == SIZE)
        require(hole.config == Bitmap.Config.ALPHA_8 && hole.rowBytes == SIZE)
        val plane = SIZE * SIZE
        val read = IntArray(plane)
        image.getPixels(read, 0, SIZE, 0, 0, SIZE, SIZE)
        val alpha = ByteBuffer.allocate(plane)
        hole.copyPixelsToBuffer(alpha)
        // Мелкие детали рядом с дырой на ровной поверхности (буквы у QR-кода) модель иначе продолжает в дыру.
        val selected = BooleanArray(plane) { (alpha.get(it).toInt() and 0xFF) > 127 }
        if (selected.none { it }) throw InpaintException("Выделение пустое — выделите объект ещё раз")
        val surfaceSelected = surfaceHole?.let { visible ->
            require(visible.width == SIZE && visible.height == SIZE && visible.config == Bitmap.Config.ALPHA_8)
            val bytes = ByteBuffer.allocate(visible.rowBytes * SIZE).also { visible.copyPixelsToBuffer(it) }
            BooleanArray(plane) { (bytes.get((it / SIZE) * visible.rowBytes + it % SIZE).toInt() and 255) > 127 }
        } ?: selected
        // A confirmed surface does not need a neural guess, model loading or a gigabyte of free RAM.
        val surface = IntArray(plane) // opaque fitted pixels; zero means this component needs LaMa
        val restored = FlatSurfaceInpaint.restore(read, surfaceSelected, SIZE, surface)
        if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
        if (restored > 0 && restored == surfaceSelected.count { it }) {
            for (i in surface.indices) if (surface[i] == 0) surface[i] = read[i]
            return synchronized(workLock) {
                if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
                // The bitmap is sampled bilinearly during compositing. Extend its colours by two cells
                // so original text just outside a low-resolution mask cannot bleed into selected edge pixels.
                var filled = surfaceSelected.copyOf()
                repeat(2) {
                    val before = surface.copyOf()
                    val next = filled.copyOf()
                    for (i in surface.indices) if (!filled[i]) {
                        val x = i % SIZE; val y = i / SIZE
                        val neighbour = when {
                            x > 0 && filled[i-1] -> i-1
                            x+1 < SIZE && filled[i+1] -> i+1
                            y > 0 && filled[i-SIZE] -> i-SIZE
                            y+1 < SIZE && filled[i+SIZE] -> i+SIZE
                            else -> -1
                        }
                        if (neighbour >= 0) { surface[i] = before[neighbour]; next[i] = true }
                    }
                    filled = next
                }
                if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
                lastSurfaceComplete = true
                Bitmap.createBitmap(surface, SIZE, SIZE, Bitmap.Config.ARGB_8888)
            }
        }
        val pixels = InpaintClean.declutter(read, selected, SIZE)
        val img = ByteBuffer.allocateDirect(plane * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val msk = ByteBuffer.allocateDirect(plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until plane) {
            val c = pixels[i]
            img.put(i, ((c shr 16) and 0xFF) / 255f)
            img.put(plane + i, ((c shr 8) and 0xFF) / 255f)
            img.put(2 * plane + i, (c and 0xFF) / 255f)
            msk.put(i, if ((alpha.get(i).toInt() and 0xFF) > 127) 1f else 0f)
        }

        return synchronized(workLock) {
            if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
            if (session == null && availableMb() < MIN_AVAILABLE_MB) {
                throw InpaintException(
                    "Недостаточно свободной памяти (${availableMb()} МБ, нужно не меньше $MIN_AVAILABLE_MB МБ). " +
                        "Закройте другие приложения и повторите",
                )
            }
            val s = ensureSession()
            // Отмена во время загрузки модели: запуск не начинается.
            if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
            if (availableMb() < MIN_AVAILABLE_MB / 2) {
                throw InpaintException("Недостаточно свободной памяти (${availableMb()} МБ). Закройте другие приложения и повторите")
            }
            val environment = env!!
            val runOptions = OrtSession.RunOptions()
            try {
                // Публикация RunOptions и проверка отмены атомарны относительно cancel().
                synchronized(lock) {
                    if (closed || cancelRequested || isCancelled()) throw InpaintException("Отменено")
                    running = runOptions
                }
                val names = s.inputNames.toList()
                val maskName = names.firstOrNull { it.contains("mask", ignoreCase = true) } ?: names.last()
                val imageName = names.first { it != maskName }
                val imageTensor = OnnxTensor.createTensor(environment, img, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong()))
                val output = imageTensor.use {
                    OnnxTensor.createTensor(environment, msk, longArrayOf(1, 1, SIZE.toLong(), SIZE.toLong())).use { maskTensor ->
                        val start = System.nanoTime()
                        s.run(mapOf(imageName to imageTensor, maskName to maskTensor), runOptions).use { result ->
                            lastRunMs = (System.nanoTime() - start) / 1_000_000
                            (result.get(0) as OnnxTensor).floatBuffer
                        }
                    }
                }
                if (cancelRequested || isCancelled()) throw InpaintException("Отменено")
                toBitmap(output, if (restored > 0) surface else null, isCancelled)
            } catch (e: OrtException) {
                throw describe(e, "обработать фото")
            } catch (e: OutOfMemoryError) {
                throw InpaintException("Недостаточно памяти для обработки")
            } finally {
                synchronized(lock) { running = null }
                runOptions.close()
                if (closed) release()
            }
        }
    }

    /** Выход модели [1,3,512,512]: значения 0..255 (или 0..1 — определяется по диапазону). */
    private fun toBitmap(out: FloatBuffer, fitted: IntArray?, isCancelled: () -> Boolean): Bitmap {
        val plane = SIZE * SIZE
        require(out.remaining() >= plane * 3) { "Неожиданный размер результата модели" }
        var max = 0f
        for (i in 0 until plane * 3) {
            max = maxOf(max, out.get(i))
            if (max > 1.5f) break
        }
        val k = if (max <= 1.5f) 255f else 1f
        val pixels = IntArray(plane)
        for (i in 0 until plane) {
            if ((i and 8191) == 0 && (closed || cancelRequested || isCancelled())) throw InpaintException("Отменено")
            val pixel = fitted?.get(i) ?: 0
            if (pixel != 0) { pixels[i] = pixel; continue }
            val r = (out.get(i) * k).roundToInt().coerceIn(0, 255)
            val g = (out.get(plane + i) * k).roundToInt().coerceIn(0, 255)
            val b = (out.get(2 * plane + i) * k).roundToInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        // The fit was already computed against the unchanged source+mask before inference.
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    /** Используется диагностикой и инструментальной проверкой отмены нативного запуска. */
    val isRunning: Boolean get() = synchronized(lock) { running != null }

    /** Прерывает текущий запуск модели (если он идёт). */
    fun cancel() {
        cancelRequested = true
        synchronized(lock) { running?.runCatching { setTerminate(true) } }
    }

    private fun release() {
        session?.runCatching { close() }
        session = null
    }

    /**
     * Освобождает модель, не блокируя вызывающий поток: идущий запуск прерывается,
     * память освобождается в фоне после его завершения.
     */
    override fun close() {
        closed = true
        cancel()
        Thread({ synchronized(workLock) { release() } }, "lama-release").start()
    }
}
