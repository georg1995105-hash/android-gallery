import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.personal.gallery.core.edit.MosaicKey
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicShape
import io.personal.gallery.core.edit.MosaicTracking
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.ObjectFollow
import io.personal.gallery.core.edit.VitTracker
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.FloatBuffer
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/**
 * Слежение мозаики на DAVIS 2017 val тем же кодом, что в приложении (VitTracker, ObjectFollow, MosaicTracking):
 * 1) «склейка»: первая половина видео с объектом → 1,5–2 с чужого видео (объекта нет) → вторая половина;
 * 2) обычное видео без склеек (не хуже ли простое слежение).
 * Меры: «закрыт» — под мозаикой ≥ 95 % объекта (кадры, где объект есть); «лишняя мозаика» — мозаика видна, когда
 * объекта нет; «раздута» — мозаика больше половины кадра; задержка возврата — кадров от возвращения объекта до
 * мозаики на нём. Варианты: hold — прежнее поведение (рамка держится, мозаика не исчезает); follow — новые
 * правила с разными порогами.
 */
const val SIDE = 640
const val FPS = 24.0
const val UNION_MS = 160L

class Seq(val name: String, val frames: List<IntArray>, val masks: List<IntArray>, val w: Int, val h: Int)

fun load(root: File, name: String): Seq {
    val jpgs = File(root, "JPEGImages/480p/$name").listFiles()!!.filter { it.name.endsWith(".jpg") }.sortedBy { it.name }
    var w = 0
    var h = 0
    val frames = jpgs.map { f ->
        val img = ImageIO.read(f)
        w = SIDE
        h = (img.height * SIDE.toDouble() / img.width).toInt()
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        out.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, w, h, null)
            dispose()
        }
        out.getRGB(0, 0, w, h, null, 0, w)
    }
    val masks = jpgs.map { f ->
        val m = ImageIO.read(File(root, "Annotations/480p/$name/${f.name.replace(".jpg", ".png")}"))
        val r = m.raster
        IntArray(w * h) { i -> r.getSample(min(m.width - 1, (i % w) * m.width / w), min(m.height - 1, (i / w) * m.height / h), 0) }
    }
    return Seq(name, frames, masks, w, h)
}

class Env(path: String) {
    val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    val s: OrtSession = env.createSession(path, OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) })
    fun model(): (FloatArray, FloatArray) -> VitTracker.Output = { t, search ->
        val inputs = mapOf(
            "template" to OnnxTensor.createTensor(env, FloatBuffer.wrap(t), longArrayOf(1, 3, 128, 128)),
            "search" to OnnxTensor.createTensor(env, FloatBuffer.wrap(search), longArrayOf(1, 3, 256, 256)),
        )
        s.run(inputs).use { r ->
            fun f(i: Int): FloatArray { val b = (r.get(i) as OnnxTensor).floatBuffer; return FloatArray(b.remaining()).also { b.get(it) } }
            VitTracker.Output(f(0), f(1), f(2)).also { inputs.values.forEach { it.close() } }
        }
    }
}

/** Кадр клипа: пиксели и маска объекта (null — кадр чужого видео, объекта нет). */
class Clip(val frames: List<IntArray>, val gt: List<BooleanArray?>, val w: Int, val h: Int)

fun bbox(m: BooleanArray, w: Int): IntArray? {
    var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
    for (i in m.indices) if (m[i]) { val x = i % w; val y = i / w; x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y) }
    return if (x1 < 0) null else intArrayOf(x0, y0, x1 + 1, y1 + 1)
}

/** Для подбора порогов: уверенность поиска на чужом плане (ложные находки) и после возврата объекта. */
object Diag {
    val distractor = mutableListOf<Float>()
    val returned = mutableListOf<Float>()
    val distractorColor = mutableListOf<Float>()
    val returnedColor = mutableListOf<Float>()
    var gapStarts = 0
    var gapCutsFound = 0
    var returnStarts = 0
    var returnCutsFound = 0
    var falseCutsPlain = 0
    var plainFrames = 0
    fun pct(l: List<Float>, q: Double) = l.sorted().let { if (it.isEmpty()) -1f else it[min(it.size - 1, (q * it.size).toInt())] }
    fun json() = "{\"gap_cut_found\":$gapCutsFound,\"gap_starts\":$gapStarts,\"return_cut_found\":$returnCutsFound,\"return_starts\":$returnStarts," +
        "\"false_cuts_plain\":$falseCutsPlain,\"plain_frames\":$plainFrames," +
        "\"distractor_p50\":${pct(distractor, .5)},\"distractor_p90\":${pct(distractor, .9)},\"distractor_p99\":${pct(distractor, .99)},\"distractor_n\":${distractor.size}," +
        "\"returned_p10\":${pct(returned, .1)},\"returned_p50\":${pct(returned, .5)},\"returned_n\":${returned.size}," +
        "\"distractor_color_p50\":${pct(distractorColor, .5)},\"distractor_color_p90\":${pct(distractorColor, .9)}," +
        "\"returned_color_p10\":${pct(returnedColor, .1)},\"returned_color_p50\":${pct(returnedColor, .5)}}"
}

class Stats {
    var present = 0; var hidden = 0; var mostly = 0
    var absent = 0; var falseShown = 0; var blown = 0
    val delays = mutableListOf<Int>()
    var frames = 0; var ms = 0L
    fun json() = "{\"present\":$present,\"hidden_share\":${r(hidden, present)},\"mostly_hidden_share\":${r(mostly, present)}," +
        "\"absent\":$absent,\"false_mosaic_share\":${r(falseShown, absent)},\"blown_share\":${r(blown, present + absent)}," +
        "\"reacquire_delay_median\":${delays.sorted().getOrNull(delays.size / 2) ?: -1},\"reacquire_never\":${delays.count { it < 0 }}," +
        "\"returns\":${delays.size},\"ms_per_frame\":${if (frames > 0) ms.toDouble() / frames else 0.0}}"
    private fun r(a: Int, b: Int) = if (b == 0) 0.0 else Math.round(a * 1000.0 / b) / 1000.0
}

/** Прогон: рамки по кадрам → точки мозаики (как в приложении) → меры. [returnAt] — кадр возвращения объекта. */
fun evaluate(clip: Clip, first: Int, variant: String, params: ObjectFollow.Params?, env: Env, stats: Stats, returnAt: Int?,
             gapAt: Int? = null, diag: Boolean = false) {
    val w = clip.w; val h = clip.h
    val g = bbox(clip.gt[first]!!, w)!!
    val start = VitTracker.Box(g[0], g[1], g[2] - g[0], g[3] - g[1])
    val tracker = VitTracker(env.model())
    val time = { i: Int -> (i * 1000 / FPS).toLong() }
    val frac = { b: VitTracker.Box -> NRect(b.x / w.toFloat(), b.y / h.toFloat(), (b.x + b.w) / w.toFloat(), (b.y + b.h) / h.toFloat()) }
    val samples = ArrayList<MosaicTracking.Sample>()
    samples += MosaicTracking.Sample(time(first), frac(start))
    val t0 = System.nanoTime()
    if (params == null) {
        tracker.init(clip.frames[first], w, h, start)
        for (i in first + 1 until clip.frames.size) {
            val b = tracker.update(clip.frames[i], w, h) ?: tracker.rect
            samples += MosaicTracking.Sample(time(i), frac(b))
        }
    } else {
        val follow = ObjectFollow(tracker, params)
        follow.init(ObjectFollow.Frame(time(first), clip.frames[first], w, h), start)
        for (i in first + 1 until clip.frames.size) {
            val step = follow.next(ObjectFollow.Frame(time(i), clip.frames[i], w, h))
            samples += MosaicTracking.Sample(time(i), step.box?.let(frac))
            if (diag) {
                if (gapAt == null) { Diag.plainFrames++; if (follow.lastCut) Diag.falseCutsPlain++ }
                if (i == gapAt) { Diag.gapStarts++; if (follow.lastCut) Diag.gapCutsFound++ }
                if (i == returnAt) { Diag.returnStarts++; if (follow.lastCut) Diag.returnCutsFound++ }
                if (follow.lastSearchScore >= 0) {
                    if (clip.gt[i] == null) { Diag.distractor += follow.lastSearchScore; Diag.distractorColor += follow.lastSearchColor }
                    else if (returnAt != null && i in returnAt until returnAt + 6) { Diag.returned += follow.lastSearchScore; Diag.returnedColor += follow.lastSearchColor }
                }
            }
        }
    }
    stats.ms += (System.nanoTime() - t0) / 1_000_000
    stats.frames += clip.frames.size - first - 1
    // Область — рамка объекта с запасом 10 % с каждой стороны (как ставит пользователь).
    val bw = (g[2] - g[0]) * 1.2f / w
    val bh = (g[3] - g[1]) * 1.2f / h
    val pose = MosaicKey(time(first), (g[0] + g[2]) / 2f / w, (g[1] + g[3]) / 2f / h)
    val keys = MosaicTracking.simplify(MosaicTracking.follow(pose, samples, UNION_MS))
    val region = MosaicRegion(1, MosaicShape.RECT, bw, bh, keys = keys, startMs = 0, endMs = Long.MAX_VALUE / 4)
    var returned = -1
    for (i in first + 1 until clip.frames.size) {
        val p = MosaicMath.pose(region, time(i))
        val b = p?.let { MosaicMath.bounds(region, it, w.toFloat(), h.toFloat()) }
        val m = clip.gt[i]
        val area = m?.count { it } ?: 0
        if (b != null && (b.right - b.left) * (b.bottom - b.top) > 0.5f) stats.blown++
        if (area < 30) {
            stats.absent++
            if (b != null) stats.falseShown++
            continue
        }
        stats.present++
        var inside = 0
        if (b != null) {
            val x0 = (b.left * w).toInt(); val x1 = (b.right * w).toInt(); val y0 = (b.top * h).toInt(); val y1 = (b.bottom * h).toInt()
            for (k in m!!.indices) if (m[k]) { val x = k % w; val y = k / w; if (x in x0 until x1 && y in y0 until y1) inside++ }
        }
        val cover = inside.toFloat() / area
        if (cover >= 0.95f) stats.hidden++
        if (cover >= 0.8f) stats.mostly++
        if (returnAt != null && i >= returnAt && returned < 0 && cover >= 0.5f) returned = i - returnAt
    }
    if (returnAt != null) stats.delays += returned
}

fun main(args: Array<String>) {
    val root = File(args[0])
    val env = Env(args[1])
    val out = File(args[2]).apply { mkdirs() }
    val names = File(root, "ImageSets/2017/val.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
    val variants = linkedMapOf<String, ObjectFollow.Params?>("hold" to null)
    variants["cutonly re0.45"] = ObjectFollow.Params(lostAfter = Int.MAX_VALUE, reacquire = 0.45f)
    variants["hyst8 re0.45"] = ObjectFollow.Params(lostAfter = 8)
    variants["hyst8 re0.55"] = ObjectFollow.Params(lostAfter = 8, reacquire = 0.55f)
    variants["hyst8 keep0.3 re0.45"] = ObjectFollow.Params(lostAfter = 8, keep = 0.3f)
    variants["hyst8 re0.45 cut-low"] = ObjectFollow.Params(lostAfter = 8, cut = 0.08f, cutHist = 0.12f)
    variants["hyst8 re0.5 cut-low"] = ObjectFollow.Params(lostAfter = 8, reacquire = 0.5f, cut = 0.08f, cutHist = 0.12f)
    variants["hyst8 re0.45 color0.6"] = ObjectFollow.Params(lostAfter = 8, minColor = 0.6f)
    variants["hyst8 re0.45 color0.75 cut-low"] = ObjectFollow.Params(lostAfter = 8, minColor = 0.75f, cut = 0.08f, cutHist = 0.12f)
    val cutStats = variants.keys.associateWith { Stats() }
    val plainStats = variants.keys.associateWith { Stats() }
    var prev: Seq? = null
    val seqs = names.map { it }
    for ((si, name) in seqs.withIndex()) {
        val a = load(root, name)
        val other = load(root, seqs[(si + 7) % seqs.size])
        for (oid in a.masks[0].toSet().filter { it != 0 }) {
            val gt = a.masks.map { m -> BooleanArray(m.size) { m[it] == oid } }
            val first = gt.indexOfFirst { g -> g.count { it } >= 30 }
            if (first < 0 || other.w != a.w || other.h != a.h) continue
            // Без склеек.
            val plain = Clip(a.frames, gt, a.w, a.h)
            // Со склейкой: середина видео заменена чужим планом (объекта нет), затем объект возвращается.
            val split = first + (a.frames.size - first) / 2
            val gap = min(other.frames.size, 42)
            val frames = a.frames.subList(0, split) + other.frames.subList(0, gap) + a.frames.subList(split, a.frames.size)
            val gts: List<BooleanArray?> = gt.subList(0, split) + List(gap) { null } + gt.subList(split, gt.size)
            val cut = Clip(frames, gts, a.w, a.h)
            for ((v, p) in variants) {
                val d = v == "hyst8 re0.45"
                evaluate(plain, first, v, p, env, plainStats.getValue(v), null, null, d)
                evaluate(cut, first, v, p, env, cutStats.getValue(v), split + gap, split, d)
            }
        }
        println("$name done")
        prev = a
    }
    val json = buildString {
        append("{\n \"cut\": {\n")
        append(cutStats.entries.joinToString(",\n") { "  \"${it.key}\": ${it.value.json()}" })
        append("\n },\n \"plain\": {\n")
        append(plainStats.entries.joinToString(",\n") { "  \"${it.key}\": ${it.value.json()}" })
        append("\n },\n \"diag_hyst8\": ${Diag.json()}\n}\n")
    }
    File(out, "follow_eval.json").writeText(json)
    println(json)
}
