package io.personal.gallery.ui.editor.video

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import io.personal.gallery.core.edit.MosaicKey
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicTracking
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.ObjectFollow
import io.personal.gallery.core.edit.VitTracker
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Мозаика, которая сама следует за объектом: трекер ведёт объект по кадрам от текущего момента вперёд до конца
 * области и назад до её начала; рамки становятся контрольными точками ([MosaicTracking]). Трекер — EdgeTAM
 * ([EdgeTam], память объекта, ответ «объект в кадре»; tools/track/edgetam_check.py), если он есть в сборке, иначе
 * VitTrack (OpenCV zoo, 0,7 МБ) с правилами ухода и возврата ([ObjectFollow]; tools/track/jvm).
 */
class MosaicFollower(private val context: Context) : Closeable {
    companion object {
        const val ASSET = "models/vittrack.onnx"

        /** Длинная сторона кадра для слежения (DAVIS, на котором проверен трекер, — 854×480). */
        const val TRACK_SIDE = 640

        /**
         * Мозаика кадра закрывает рамки соседних кадров в пределах ±UNION_MS: не отстаёт при быстром движении.
         * На DAVIS 2017 (tools/track/track_eval2.py) объект целиком под мозаикой в 92 % кадров против 86 % без этого.
         */
        const val UNION_MS = 160L

        /** Память на пачку декодированных кадров. */
        internal const val BATCH_BYTES = 96L * 1024 * 1024

        fun isAvailable(context: Context): Boolean =
            runCatching { context.assets.openFd(ASSET).use { it.length > 100_000 } }.getOrDefault(false)
    }

    /** Итог: точки движения на промежутке [fromMs]..[toMs] и где объекта в кадре не было (там мозаика скрыта). */
    class Result(val keys: List<MosaicKey>, val fromMs: Long, val toMs: Long, val lost: List<LongRange>) {
        /** Область [region] с движением по следу (точки вне промежутка остаются). */
        fun applyTo(region: MosaicRegion) = MosaicTracking.apply(region, keys, fromMs, toMs)
    }

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private val workLock = Mutex()
    @Volatile private var closed = false

    private fun session(): Pair<OrtEnvironment, OrtSession> {
        session?.let { return env!! to it }
        val environment = OrtEnvironment.getEnvironment()
        val buffer = context.assets.openFd(ASSET).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        val s = OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            environment.createSession(buffer, o)
        }
        env = environment
        session = s
        return environment to s
    }

    private fun model(environment: OrtEnvironment, s: OrtSession): (FloatArray, FloatArray) -> VitTracker.Output = { t, search ->
        val inputs = mapOf(
            "template" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(t), longArrayOf(1, 3, 128, 128)),
            "search" to OnnxTensor.createTensor(environment, FloatBuffer.wrap(search), longArrayOf(1, 3, 256, 256)),
        )
        try {
            s.run(inputs, setOf("output1", "output2", "output3")).use { r ->
                fun read(name: String): FloatArray {
                    val b = (r.get(name).get() as OnnxTensor).floatBuffer
                    return FloatArray(b.remaining()).also { b.get(it) }
                }
                VitTracker.Output(read("output1"), read("output2"), read("output3"))
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    /**
     * Ведёт область [region] от момента [timeMs] (мс исходного файла) до её концов. [onProgress] — 0..1.
     * Отмена — через корутину. Вызывать не из главного потока.
     */
    suspend fun follow(uri: Uri, info: VideoInfo, region: MosaicRegion, timeMs: Long, quarterTurns: Int = 0, onProgress: (Float) -> Unit): Result = workLock.withLock {
        currentCoroutineContext().ensureActive()
        check(!closed) { "Слежение закрыто" }
        // Decode/track in the file's display orientation. Only the region and resulting keys rotate:
        // this preserves the tracker's original pixels and avoids another bitmap transform per frame.
        val sourceRegion = MosaicMath.rotated(region, -quarterTurns)
        val result = followLocked(uri, info, sourceRegion, timeMs, onProgress)
        val shown = MosaicMath.rotated(sourceRegion.copy(keys = result.keys), quarterTurns)
        Result(shown.keys, result.fromMs, result.toMs, result.lost)
    }

    private suspend fun followLocked(uri: Uri, info: VideoInfo, region: MosaicRegion, timeMs: Long, onProgress: (Float) -> Unit): Result {
        val pose = MosaicMath.pose(region, timeMs) ?: error("Область в этот момент не показывается")
        val (environment, s) = session()
        val times = info.framesUs.takeIf { it.isNotEmpty() } ?: error("Нет списка кадров видео")
        val endUs = min(region.endMs, info.durationUs / 1000) * 1000
        val first = times.indexOfFirst { it >= region.startMs * 1000 }.coerceAtLeast(0)
        val last = times.indexOfLast { it < endUs }.coerceAtLeast(first)
        val start = times.indices.minBy { abs(times[it] - timeMs * 1000) }.coerceIn(first, last)
        // Больше ~30 кадров в секунду трекеру не нужно: у видео 60 к/с — каждый второй кадр.
        val step = if (info.frameRate > 40f) 2 else 1
        val forward = (start + step..last step step).toList()
        val backward = (start - step downTo first step step).toList()
        val total = max(1, forward.size + backward.size)
        var done = 0

        FrameReader(context, uri, info, times).use { frames ->
            val f0 = frames.frame(start)
            if (EdgeTam.isAvailable(context)) {
                followWithMemory(frames, f0, times, region, pose, info, timeMs, start, forward, backward, total, onProgress)?.let { return it }
            }
            val dw = f0.w.toFloat()
            val dh = f0.h.toFloat()
            val b = MosaicMath.bounds(region, pose, dw, dh)
            val box = VitTracker.clip(
                VitTracker.Box((b.left * dw).roundToInt(), (b.top * dh).roundToInt(),
                    ((b.right - b.left) * dw).roundToInt(), ((b.bottom - b.top) * dh).roundToInt()),
                f0.w, f0.h, 10,
            )
            val startSample = MosaicTracking.Sample(timeMs, toFraction(box, dw, dh))
            suspend fun run(indices: List<Int>): List<MosaicTracking.Sample> {
                // Уход и возвращение объекта (склейки, выход из кадра) — ObjectFollow: пока объекта нет, мозаики нет.
                val follow = ObjectFollow(VitTracker(model(environment, s)))
                follow.init(ObjectFollow.Frame(timeMs, f0.pixels, f0.w, f0.h), box)
                val out = ArrayList<MosaicTracking.Sample>(indices.size + 1)
                out += startSample
                frames.each(indices) { i, fr ->
                    follow.next(ObjectFollow.Frame(times[i] / 1000, fr.pixels, fr.w, fr.h))
                    done++
                    onProgress(done.toFloat() / total)
                }
                // Итоги — после прохода: ложный «возврат» объекта отменяется задним числом.
                for (st in follow.result()) out += MosaicTracking.Sample(st.timeMs, st.box?.let { toFraction(it, dw, dh) })
                return out
            }
            val ahead = run(forward)
            currentCoroutineContext().ensureActive()
            val behind = run(backward)
            val keys = MosaicTracking.follow(pose, behind, UNION_MS).drop(1).reversed() +
                MosaicTracking.follow(pose, ahead, UNION_MS)
            val simple = MosaicTracking.simplify(keys)
            val fromMs = behind.last().timeMs
            val toMs = ahead.last().timeMs
            return Result(simple, fromMs, toMs, MosaicTracking.lostRanges(ahead + behind))
        }
    }

    private fun toFraction(b: VitTracker.Box, w: Float, h: Float) = NRect(b.x / w, b.y / h, (b.x + b.w) / w, (b.y + b.h) / h)

    private var edgeTam: EdgeTam? = null

    /**
     * Слежение трекером с памятью ([EdgeTam]): на каждом кадре — маска объекта и ответ «объект в кадре»; мозаика идёт
     * за рамкой маски, где объекта нет — скрыта. null — модель не нашла объект в рамке области (тогда — VitTrack).
     */
    private suspend fun followWithMemory(
        frames: FrameReader,
        f0: TrackFrame,
        times: LongArray,
        region: MosaicRegion,
        pose: MosaicKey,
        info: VideoInfo,
        timeMs: Long,
        start: Int,
        forward: List<Int>,
        backward: List<Int>,
        total: Int,
        onProgress: (Float) -> Unit,
    ): Result? {
        val tam = edgeTam ?: EdgeTam(context).also { edgeTam = it }
        val dw = f0.w.toFloat()
        val dh = f0.h.toFloat()
        val b = MosaicMath.bounds(region, pose, dw, dh)
        val box = VitTracker.clip(
            VitTracker.Box((b.left * dw).roundToInt(), (b.top * dh).roundToInt(),
                ((b.right - b.left) * dw).roundToInt(), ((b.bottom - b.top) * dh).roundToInt()),
            f0.w, f0.h, 10,
        )
        var done = 0
        suspend fun run(indices: List<Int>): List<MosaicTracking.Sample>? {
            // Рамка маски первого кадра — опорная (MosaicTracking.follow): мозаика стоит, как её поставили.
            val first = tam.start(f0, box).box(f0.w, f0.h) ?: return null
            val out = ArrayList<MosaicTracking.Sample>(indices.size + 1)
            out += MosaicTracking.Sample(timeMs, toFraction(first, dw, dh))
            frames.each(indices) { i, fr ->
                out += MosaicTracking.Sample(times[i] / 1000, tam.step(fr).box(fr.w, fr.h)?.let { toFraction(it, dw, dh) })
                done++
                onProgress(done.toFloat() / total)
            }
            return out
        }
        val ahead = run(forward) ?: return null
        currentCoroutineContext().ensureActive()
        val behind = run(backward) ?: return null
        val keys = MosaicTracking.follow(pose, behind, UNION_MS).drop(1).reversed() + MosaicTracking.follow(pose, ahead, UNION_MS)
        return Result(MosaicTracking.simplify(keys), behind.last().timeMs, ahead.last().timeMs, MosaicTracking.lostRanges(ahead + behind))
    }

    override fun close() {
        closed = true
        // Disposal may happen while a cancelled coroutine is still decoding or running native inference.
        CoroutineScope(Dispatchers.Default).launch {
            workLock.withLock {
                session?.runCatching { close() }
                session = null
                edgeTam?.runCatching { close() }
                edgeTam = null
            }
        }
    }
}

/** Кадр для слежения: ARGB, длинная сторона [MosaicFollower.TRACK_SIDE], в ориентации зрителя. */
internal class TrackFrame(val pixels: IntArray, val w: Int, val h: Int)

/**
 * Кадры видео по номерам (в порядке показа, [times] — их метки). Пачкой подряд — MediaMetadataRetriever.
 * getFramesAtIndex (один проход декодера); если число кадров у него не совпадает с [times] или пачка не
 * читается — по одному кадру по времени (getScaledFrameAtTime, OPTION_CLOSEST).
 */
internal class FrameReader(context: Context, uri: Uri, private val info: VideoInfo, private val times: LongArray) : Closeable {
    private val retriever = MediaMetadataRetriever().apply { setDataSource(context, uri) }
    private var byIndex = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() == times.size
    private val outW: Int
    private val outH: Int

    init {
        val k = MosaicFollower.TRACK_SIDE.toFloat() / max(info.displayWidth, info.displayHeight)
        outW = max(16, (info.displayWidth * k).roundToInt())
        outH = max(16, (info.displayHeight * k).roundToInt())
    }

    fun frame(index: Int): TrackFrame {
        if (byIndex) {
            runCatching { retriever.getFrameAtIndex(index) }.getOrNull()?.let { return convert(it) }
            byIndex = false
        }
        return convert(byTime(index))
    }

    /** Кадры [indices] (по возрастанию или убыванию номера) по порядку. */
    suspend fun each(indices: List<Int>, use: (Int, TrackFrame) -> Unit) {
        if (indices.isEmpty()) return
        // Пачка подряд идущих кадров (с пропусками при шаге 2 декодируются и пропущенные) в пределах памяти.
        val step = if (indices.size < 2) 1 else abs(indices[1] - indices[0])
        val perFrame = max(1L, info.width.toLong() * info.height * 4)
        val batch = (MosaicFollower.BATCH_BYTES / perFrame / step).toInt().coerceIn(1, 16)
        var pos = 0
        while (pos < indices.size) {
            currentCoroutineContext().ensureActive()
            val chunk = indices.subList(pos, min(indices.size, pos + batch))
            val lo = chunk.min()
            val hi = chunk.max()
            val decoded: List<Bitmap>? = if (byIndex) {
                runCatching { retriever.getFramesAtIndex(lo, hi - lo + 1) }.getOrNull().also { if (it == null) byIndex = false }
            } else null
            try {
                for (i in chunk) {
                    currentCoroutineContext().ensureActive()
                    val bmp = decoded?.getOrNull(i - lo) ?: byTime(i)
                    use(i, convert(bmp))
                }
            } finally {
                decoded?.forEach { it.recycle() }
            }
            pos += chunk.size
        }
    }

    private fun byTime(index: Int): Bitmap =
        retriever.getScaledFrameAtTime(times[index], MediaMetadataRetriever.OPTION_CLOSEST, outW, outH)
            ?: retriever.getFrameAtTime(times[index], MediaMetadataRetriever.OPTION_CLOSEST)
            ?: error("Кадр ${times[index] / 1000} мс не читается")

    /** В ориентацию зрителя (если кадр отдан без поворота) и к размеру слежения. */
    private fun convert(src: Bitmap): TrackFrame {
        var b = src
        val wantLandscape = info.displayWidth >= info.displayHeight
        if (info.rotation % 180 != 0 && (b.width >= b.height) != wantLandscape) {
            val m = Matrix().apply { postRotate(info.rotation.toFloat()) }
            b = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also { if (it !== src) src.recycle() }
        }
        val scaled = if (b.width == outW && b.height == outH) b else Bitmap.createScaledBitmap(b, outW, outH, true).also { if (it !== b) b.recycle() }
        val argb = if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, false).also { scaled.recycle() }
        val px = IntArray(outW * outH)
        argb.getPixels(px, 0, outW, 0, 0, outW, outH)
        argb.recycle()
        return TrackFrame(px, outW, outH)
    }

    override fun close() = retriever.release()
}
