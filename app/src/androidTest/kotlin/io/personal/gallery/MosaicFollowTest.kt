package io.personal.gallery

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.edit.MosaicKey
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicShape
import io.personal.gallery.ui.editor.video.MosaicFollower
import io.personal.gallery.ui.editor.video.VideoTools
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Мозаика следует за объектом: настоящий путь приложения (кадры видео → VitTrack → точки движения) на видео
 * с объектом по известной траектории (tools/track/make_follow_videos.py). Мозаика ставится на середине видео —
 * слежение идёт и вперёд, и назад. В каждом кадре под мозаикой должен оказаться весь объект.
 * Второе видео — те же кадры, записанные повёрнутыми, с поворотом в метаданных (как у вертикальных видео).
 */
@RunWith(AndroidJUnit4::class)
class MosaicFollowTest {
    private val folder = "Movies/MosaicFollowTest/"

    @After
    fun cleanup() = deleteFolder(folder)

    /** Рамка объекта в кадре [t] (как в make_follow_videos.py), пиксели 640×428. */
    private fun truth(t: Int): IntArray {
        val k = 0.8 + 0.4 * t / 89
        val w = (108 * k).toInt()
        val h = (84 * k).toInt()
        val x = (40 + 4.5 * t).roundToInt()
        val y = (150 + 60 * sin(t / 14.0)).roundToInt()
        return intArrayOf(x, y, x + w, y + h)
    }

    @Test
    fun followsMovingObjectInPlainVideo() = check("follow_plain.mp4")

    @Test
    fun followsMovingObjectInRotatedVideo() = check("follow_rot.mp4")

    @Test
    fun followsMovingObjectAfterEditorQuarterTurn() = check("follow_plain.mp4", turns = 1)

    @Test
    fun followsMovingObjectAfterEditorHalfTurn() = check("follow_plain.mp4", turns = 2)

    private fun rotatedTruth(t: Int, turns: Int): IntArray {
        var box = truth(t)
        var width = 640
        var height = 428
        repeat(turns) {
            box = intArrayOf(height - box[3], box[0], height - box[1], box[2])
            val oldWidth = width
            width = height
            height = oldWidth
        }
        return box
    }

    @Test
    fun cancelledTrackingCanBeRepeatedAndClosedFollowerRejectsWork() = runBlocking {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("follow/follow_plain.mp4").use { it.readBytes() }
        val (_, uri) = publishFixture(bytes, "cancel_follow_${System.nanoTime()}.mp4", "video/mp4", folder, 640, 428, 3000)
        val info = VideoTools.probe(testContext, uri)
        val g = truth(45)
        val time = info.framesUs[45] / 1000
        val region = MosaicRegion(1, MosaicShape.RECT, (g[2] - g[0]) * 1.2f / 640, (g[3] - g[1]) * 1.2f / 428,
            keys = listOf(MosaicKey(time, (g[0] + g[2]) / 1280f, (g[1] + g[3]) / 856f)), startMs = 0, endMs = 3000)
        val follower = MosaicFollower(testContext)
        try {
            val progressed = CompletableDeferred<Unit>()
            val cancelled = async(Dispatchers.Default) { follower.follow(uri, info, region, time) { progressed.complete(Unit) } }
            progressed.await()
            cancelled.cancelAndJoin()
            assertTrue(cancelled.isCancelled)
            val repeated = follower.follow(uri, info, region, time) {}
            assertTrue(repeated.keys.isNotEmpty())
            assertTrue(repeated.fromMs <= 40 && repeated.toMs >= 2900)
        } finally { follower.close() }
        assertTrue(runCatching { follower.follow(uri, info, region, time) {} }.isFailure)
    }

    private fun check(asset: String, turns: Int = 0) {
        assertTrue("VitTrack нет в сборке", MosaicFollower.isAvailable(testContext))
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("follow/$asset").use { it.readBytes() }
        val (_, uri) = publishFixture(bytes, "follow_${System.nanoTime()}.mp4", "video/mp4", folder, 640, 428, 3000)
        val info = VideoTools.probe(testContext, uri)
        assertEquals(640, info.displayWidth)
        assertEquals(428, info.displayHeight)
        val w = if (turns % 2 == 0) 640f else 428f
        val h = if (turns % 2 == 0) 428f else 640f
        // Мозаика на кадре 45 (1,5 с) — рамка объекта с запасом 10 % с каждой стороны.
        val g = rotatedTruth(45, turns)
        // Fixed mask must be large enough for the largest object in this particular scaling fixture.
        val bw = (g[2] - g[0]) * 1.4f / w
        val bh = (g[3] - g[1]) * 1.4f / h
        val t0 = info.framesUs[45] / 1000
        val region = MosaicRegion(1, MosaicShape.RECT, bw, bh,
            keys = listOf(MosaicKey(t0, (g[0] + g[2]) / 2f / w, (g[1] + g[3]) / 2f / h)), startMs = 0, endMs = 3000)
        val started = System.nanoTime()
        val result = MosaicFollower(testContext).use { f -> runBlocking { f.follow(uri, info, region, t0, turns) {} } }
        val ms = (System.nanoTime() - started) / 1_000_000
        val followed = result.applyTo(region)
        var hidden = 0
        var worst = 1f
        val ratios = mutableListOf<Float>()
        for (i in info.framesUs.indices) {
            val t = info.framesUs[i] / 1000
            val pose = MosaicMath.pose(followed, t) ?: continue
            assertEquals("Tracking resized the selected mask at frame $i", 1f, pose.scale, 0f)
            val b = MosaicMath.bounds(followed, pose, w, h)
            val gt = rotatedTruth(i, turns)
            val ix = max(0f, min(b.right * w, gt[2].toFloat()) - max(b.left * w, gt[0].toFloat()))
            val iy = max(0f, min(b.bottom * h, gt[3].toFloat()) - max(b.top * h, gt[1].toFloat()))
            val area = ((gt[2] - gt[0]) * (gt[3] - gt[1])).toFloat()
            val cover = ix * iy / area
            if (cover >= 0.95f) hidden++
            worst = min(worst, cover)
            ratios += (b.right - b.left) * w * (b.bottom - b.top) * h / area
        }
        val n = info.framesUs.size
        ratios.sort()
        Log.i(TAG, "$asset (editor turns $turns): frames $n, hidden $hidden, worst cover $worst, size ratio median ${ratios[ratios.size / 2]}, " +
            "keys ${followed.keys.size}, lost ${result.lost}, ${result.fromMs}..${result.toMs} ms, $ms ms")
        assertTrue("Слежение не дошло до концов: ${result.fromMs}..${result.toMs}", result.fromMs <= 40 && result.toMs >= 2900)
        assertTrue("Объект закрыт только в $hidden из $n кадров", hidden >= n * 0.95)
        assertTrue("Объект вылез из мозаики: $worst", worst >= 0.8f)
        assertTrue("Мозаика слишком велика: ${ratios[ratios.size / 2]}", ratios[ratios.size / 2] < 2.5f)
        assertTrue("Объект не терялся, а отмечен потерянным: ${result.lost}", result.lost.isEmpty())
    }

    /**
     * Как у владельца: небольшой объект (логотип) на общем плане → склейка на другой план без объекта (1,2 с) →
     * снова общий план, объект сдвинут. Пока объекта нет — мозаики нет; вернулся — мозаика снова на нём;
     * ни в одном кадре мозаика не раздувается.
     */
    @Test
    fun mosaicHidesAfterCutAndReturnsWithObject() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val bytes = assets.open("follow/follow_cut.mp4").use { it.readBytes() }
        val gt = assets.open("follow/follow_cut_gt.txt").bufferedReader().readLines().map { l ->
            if (l.trim() == "-") null else l.trim().split(" ").map { it.toInt() }.toIntArray()
        }
        val (_, uri) = publishFixture(bytes, "follow_cut_${System.nanoTime()}.mp4", "video/mp4", folder, 640, 428, 4000)
        val info = VideoTools.probe(testContext, uri)
        val w = 640f
        val h = 428f
        val g = gt[10]!!
        val t0 = info.framesUs[10] / 1000
        val region = MosaicRegion(1, MosaicShape.RECT, (g[2] - g[0]) * 1.2f / w, (g[3] - g[1]) * 1.2f / h,
            keys = listOf(MosaicKey(t0, (g[0] + g[2]) / 2f / w, (g[1] + g[3]) / 2f / h)), startMs = 0, endMs = 4000)
        val result = MosaicFollower(testContext).use { f -> runBlocking { f.follow(uri, info, region, t0) {} } }
        val followed = result.applyTo(region)
        var shownWhileAway = 0
        var present = 0
        var hidden = 0
        var maxArea = 0f
        for (i in info.framesUs.indices) {
            val pose = MosaicMath.pose(followed, info.framesUs[i] / 1000)
            val b = pose?.let { MosaicMath.bounds(followed, it, w, h) }
            if (b != null) maxArea = max(maxArea, (b.right - b.left) * (b.bottom - b.top))
            val box = gt[i]
            if (box == null) {
                if (b != null) shownWhileAway++
                continue
            }
            present++
            if (b == null) continue
            val ix = max(0f, min(b.right * w, box[2].toFloat()) - max(b.left * w, box[0].toFloat()))
            val iy = max(0f, min(b.bottom * h, box[3].toFloat()) - max(b.top * h, box[1].toFloat()))
            if (ix * iy / ((box[2] - box[0]) * (box[3] - box[1])) >= 0.95f) hidden++
        }
        Log.i(TAG, "follow_cut.mp4: present $present, hidden $hidden, shown while away $shownWhileAway, max area $maxArea, " +
            "away ${result.lost}, keys ${followed.keys.size}")
        assertEquals("Мозаика осталась, когда объекта нет", 0, shownWhileAway)
        assertTrue("Объект закрыт только в $hidden из $present кадров", hidden >= present * 0.95)
        assertTrue("Мозаика раздулась: $maxArea кадра", maxArea < 0.05f)
        assertTrue("Не отмечен уход объекта: ${result.lost}", result.lost.isNotEmpty())
    }

    @Test
    fun smallWristMovesIndependentlyOfBodyWithoutEnlargingMask() {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("follow/follow_wrist.mp4").use { it.readBytes() }
        val (_, uri) = publishFixture(bytes, "wrist_${System.nanoTime()}.mp4", "video/mp4", folder, 640, 428, 4000)
        val info = VideoTools.probe(testContext, uri)
        fun center(i: Int) = Pair((320 + 120 * sin(i / 18.0)).roundToInt(), (190 - 95 * kotlin.math.cos(i / 20.0)).roundToInt())
        val (x, y) = center(60)
        val time = info.framesUs[60] / 1000
        val region = MosaicRegion(1, MosaicShape.RECT, 56/640f, 50/428f,
            keys = listOf(MosaicKey(time, x/640f, y/428f)), startMs = 0, endMs = 4000)
        val result = MosaicFollower(testContext).use { f -> runBlocking { f.follow(uri, info, region, time) {} } }
        val followed = result.applyTo(region)
        var covered = 0
        var worst = 0f
        for (i in info.framesUs.indices) {
            val pose = MosaicMath.pose(followed, info.framesUs[i]/1000) ?: continue
            assertEquals("Wrist mask enlarged at $i", 1f, pose.scale, 0f)
            val (tx, ty) = center(i)
            val error = max(kotlin.math.abs(pose.cx * 640 - tx), kotlin.math.abs(pose.cy * 428 - ty))
            worst = max(worst,error)
            if (kotlin.math.abs(pose.cx * 640 - tx) <= 10 && kotlin.math.abs(pose.cy * 428 - ty) <= 10) covered++
        }
        Log.i(TAG,"independent wrist: $covered/${info.framesUs.size} fully covered, worst center error $worst px, lost ${result.lost}")
        assertTrue("Wrist left its fixed mask: $covered/${info.framesUs.size}, worst $worst", covered >= info.framesUs.size * .95)
        assertTrue("Large tracking jump: $worst", worst <= 15f)
        assertTrue(result.lost.isEmpty())
    }

    private companion object {
        const val TAG = "MosaicFollowTest"
    }
}
