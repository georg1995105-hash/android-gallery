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

    private fun check(asset: String) {
        assertTrue("VitTrack нет в сборке", MosaicFollower.isAvailable(testContext))
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("follow/$asset").use { it.readBytes() }
        val (_, uri) = publishFixture(bytes, "follow_${System.nanoTime()}.mp4", "video/mp4", folder, 640, 428, 3000)
        val info = VideoTools.probe(testContext, uri)
        assertEquals(640, info.displayWidth)
        assertEquals(428, info.displayHeight)
        val w = 640f
        val h = 428f
        // Мозаика на кадре 45 (1,5 с) — рамка объекта с запасом 10 % с каждой стороны.
        val g = truth(45)
        val bw = (g[2] - g[0]) * 1.2f / w
        val bh = (g[3] - g[1]) * 1.2f / h
        val t0 = info.framesUs[45] / 1000
        val region = MosaicRegion(1, MosaicShape.RECT, bw, bh,
            keys = listOf(MosaicKey(t0, (g[0] + g[2]) / 2f / w, (g[1] + g[3]) / 2f / h)), startMs = 0, endMs = 3000)
        val started = System.nanoTime()
        val result = MosaicFollower(testContext).use { f -> runBlocking { f.follow(uri, info, region, t0) {} } }
        val ms = (System.nanoTime() - started) / 1_000_000
        val followed = result.applyTo(region)
        var hidden = 0
        var worst = 1f
        val ratios = mutableListOf<Float>()
        for (i in info.framesUs.indices) {
            val t = info.framesUs[i] / 1000
            val pose = MosaicMath.pose(followed, t) ?: continue
            val b = MosaicMath.bounds(followed, pose, w, h)
            val gt = truth(i)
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
        Log.i(TAG, "$asset: frames $n, hidden $hidden, worst cover $worst, size ratio median ${ratios[ratios.size / 2]}, " +
            "keys ${followed.keys.size}, lost ${result.lost}, ${result.fromMs}..${result.toMs} ms, $ms ms")
        assertTrue("Слежение не дошло до концов: ${result.fromMs}..${result.toMs}", result.fromMs <= 40 && result.toMs >= 2900)
        assertTrue("Объект закрыт только в $hidden из $n кадров", hidden >= n * 0.95)
        assertTrue("Объект вылез из мозаики: $worst", worst >= 0.8f)
        assertTrue("Мозаика слишком велика: ${ratios[ratios.size / 2]}", ratios[ratios.size / 2] < 2.5f)
        assertTrue("Объект не терялся, а отмечен потерянным: ${result.lost}", result.lost.isEmpty())
    }

    private companion object {
        const val TAG = "MosaicFollowTest"
    }
}
