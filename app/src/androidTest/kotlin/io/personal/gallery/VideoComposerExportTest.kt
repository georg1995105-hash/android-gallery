package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.CanvasState
import io.personal.gallery.core.edit.MosaicKey
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicShape
import io.personal.gallery.core.edit.TextFill
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.core.edit.TimelineMath
import io.personal.gallery.core.edit.VideoEditState
import io.personal.gallery.ui.editor.video.VideoTools
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Экспорт видео с холстом, надписью и мозаикой через собственный GL-эффект: размеры кадра,
 * размытый фон, интервал надписи по времени исходника, пикселизация и движение области по контрольным точкам.
 */
@RunWith(AndroidJUnit4::class)
class VideoComposerExportTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    private val work get() = File(testContext.cacheDir, "composer-test").apply { mkdirs() }

    private fun diff(a: Int, b: Int) = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))
    private fun sum(c: Int) = Color.red(c) + Color.green(c) + Color.blue(c)

    private fun frames(file: File, vararg timesMs: Long): List<Bitmap> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            timesMs.map { requireNotNull(r.getFrameAtTime(it * 1000, MediaMetadataRetriever.OPTION_CLOSEST)) { "Нет кадра $it мс" } }
        } finally {
            r.release()
        }
    }

    @Test
    fun probeListsEveryFrameTimestampInOrder() {
        val info = VideoTools.probe(testContext, uri)
        Log.i(TAG, "frames=${info.framesUs.size} first=${info.framesUs.take(4)}")
        assertTrue("Кадров: ${info.framesUs.size}", info.framesUs.size in 80..100)
        assertTrue(info.framesUs.toList().zipWithNext().all { (a, b) -> b > a })
        val second = info.framesUs[1]
        assertEquals(second, TimelineMath.nextFrameUs(info.framesUs, info.framesUs[0]))
        assertEquals(info.framesUs[0], TimelineMath.previousFrameUs(info.framesUs, second + 1))
    }

    @Test
    fun canvasTextAndMosaicAreExportedAtTheirPlacesAndTimes() = runBlocking {
        val info = VideoTools.probe(testContext, uri)
        val d = info.durationUs / 1000
        val state = VideoEditState(
            startMs = 1000, endMs = 2500, durationMs = d,
            // Сила 1 — самое сильное размытие: шахматка в фоне не должна различаться.
            canvas = CanvasState(CanvasAspect.R9_16, blur = 1f),
            texts = listOf(TextItem("MMMM", x = .5f, y = .12f, size = .1f, color = 0xFF000000.toInt(), fill = TextFill.BLACK,
                startMs = 1600, endMs = 2500)),
            mosaics = listOf(MosaicRegion(1, MosaicShape.RECT, .3f, .3f, keys = listOf(MosaicKey(0, .5f, .7f)),
                startMs = 0, endMs = 10_000, block = .08f)),
        )
        val out = File(work, "composed.mp4")
        VideoTools.exportWithTransformer(testContext, uri, info, state, out, false, {})
        val check = VideoTools.checkOutput(out)
        Log.i(TAG, "composed: $check size=${out.length()}")
        assertTrue("Нет видео: $check", check.hasVideo)
        assertTrue("Пропал звук: $check", check.hasAudio)
        assertEquals("Длительность", 1500.0, check.durationMs.toDouble(), 200.0)
        VideoTools.verifyNoHiddenContent(out)

        val (early, late) = frames(out, 200, 1200)
        val w = early.width
        val h = early.height
        Log.i(TAG, "frame ${w}x$h")
        logShot("video_composed_early", early)
        logShot("video_composed_late", late)
        assertEquals("Пропорции 9:16", 9f / 16f, w.toFloat() / h, 0.02f)
        // Видео вписано по ширине; сверху и снизу — размытая копия кадра, а не чёрные поля.
        val k = w.toFloat() / TestVideo.WIDTH
        val top = (h - TestVideo.HEIGHT * k) / 2
        val bg = early.getPixel(w / 2, (top / 3).toInt())
        assertTrue("Фон холста чёрный: ${Integer.toHexString(bg)}", sum(bg) > 150)
        // Шахматка внутри видео: соседние клетки различаются; в размытом фоне — нет.
        fun video(x: Float, y: Float, b: Bitmap) = b.getPixel((x * k).toInt().coerceIn(0, w - 1), (top + y * k).toInt().coerceIn(0, h - 1))
        assertTrue("Шахматка не видна вне мозаики", diff(video(12f, 12f, early), video(20f, 12f, early)) > 60)
        assertTrue("Фон не размыт", diff(early.getPixel(w / 2, 4), early.getPixel(w / 2 + 6, 4)) < 30)
        // Мозаика: блок 0,08 × 320 = 25,6 px видео; две точки одного блока внутри области почти одинаковы.
        val bx0 = 25.6f * 5 + 4
        val bx1 = 25.6f * 6 - 4
        val by = 25.6f * 6 + 8
        assertTrue("Нет пикселизации в области мозаики", diff(video(bx0, by, early), video(bx1, by, early)) < 30)
        // Надпись — только в своём интервале (время исходника: 1,6–2,5 с при обрезке с 1 с).
        val textPoint = Pair(w / 2, (h * .12f).toInt())
        val before = early.getPixel(textPoint.first, textPoint.second)
        val after = late.getPixel(textPoint.first, textPoint.second)
        Log.i(TAG, "text pixel before=${Integer.toHexString(before)} after=${Integer.toHexString(after)}")
        assertTrue("Надпись видна раньше своего интервала", sum(before) > 150)
        assertTrue("Надписи нет в своём интервале", sum(after) < 90)
        early.recycle()
        late.recycle()
        assertArrayEquals("Оригинал изменён", original, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    @Test
    fun canvasBlurZeroExportsSharpBackgroundAndStrongBlurFlattensIt() = runBlocking {
        val info = VideoTools.probe(testContext, uri)
        val d = info.durationUs / 1000
        // Размах яркости по строке фона над видео: фон закрывает кадр по высоте, строка — по центру
        // третьего ряда клеток шахматки (y = 20 px видео), а не на стыке рядов.
        suspend fun rowRange(blur: Float, name: String): Int {
            val out = File(work, "canvas_$name.mp4")
            val state = VideoEditState(startMs = 0, endMs = 600, durationMs = d, canvas = CanvasState(CanvasAspect.R9_16, blur = blur))
            VideoTools.exportWithTransformer(testContext, uri, info, state, out, false, {})
            val frame = frames(out, 200).single()
            logShot("video_canvas_$name", frame)
            val y = (2.5f * TestVideo.CHECKER * frame.height / TestVideo.HEIGHT).toInt()
            val row = (frame.width / 10 until frame.width * 9 / 10).map { sum(frame.getPixel(it, y)) / 3 }
            frame.recycle()
            return row.max() - row.min()
        }
        val sharp = rowRange(0f, "sharp")
        val strong = rowRange(1f, "strong")
        Log.i(TAG, "background range: sharp=$sharp strong=$strong")
        assertTrue("Сила 0 — фон должен быть чётким: $sharp", sharp > 120)
        assertTrue("Сила 1 — фон должен быть размыт: $strong", strong < sharp / 3)
    }

    @Test
    fun movingMosaicFollowsKeyframes() = checkMovingMosaic(0)

    @Test
    fun movingMosaicStillCoversTheObjectAfterEditorRotation() = checkMovingMosaic(1)

    private fun checkMovingMosaic(turns: Int) = runBlocking {
        val info = VideoTools.probe(testContext, uri)
        val d = info.durationUs / 1000
        // Контрольные точки по центру красного квадрата в 0,5 с и 2,5 с; между ними — интерполяция.
        fun centerX(ms: Long) = (TestVideo.squareLeft((ms / 33.3).toInt()) + TestVideo.SQUARE / 2) / TestVideo.WIDTH
        val cy = (TestVideo.SQUARE_TOP + TestVideo.SQUARE / 2) / TestVideo.HEIGHT
        val region = MosaicRegion(1, MosaicShape.RECT, .25f, .3f,
            keys = listOf(MosaicKey(500, centerX(500), cy), MosaicKey(2500, centerX(2500), cy)), startMs = 0, endMs = d, block = .06f)
        val state = VideoEditState(0, d, d, quarterTurns = turns, mosaics = listOf(MosaicMath.rotated(region, turns)))
        val out = File(work, "moving_$turns.mp4")
        VideoTools.exportWithTransformer(testContext, uri, info, state, out, false, {})
        val block = 0.06f * TestVideo.WIDTH
        val y = 90f // внутри области, над квадратом: здесь шахматка
        for (t in listOf(500L, 1500L, 2500L)) {
            val f = frames(out, t).single()
            val k = f.width.toFloat() / (if (turns == 0) TestVideo.WIDTH else TestVideo.HEIGHT)
            assertEquals(if (turns == 0) TestVideo.WIDTH else TestVideo.HEIGHT, f.width)
            assertEquals(if (turns == 0) TestVideo.HEIGHT else TestVideo.WIDTH, f.height)
            fun px(x: Float, yy: Float) = f.getPixel((x * k).toInt().coerceIn(0, f.width - 1), (yy * k).toInt().coerceIn(0, f.height - 1))
            // Блок под центром области в этот момент: две точки в 10 px внутри одного блока почти одинаковы.
            val cx = centerX(t) * TestVideo.WIDTH
            val b0 = kotlin.math.floor(cx / block) * block
            fun sample(along: Float): Int = if (turns == 0) px(along, y) else px(TestVideo.HEIGHT - y, along)
            val inside = diff(sample(b0 + 4), sample(b0 + 14))
            // Там, где область была в 0,5 с, к 2,5 с снова видна шахматка.
            val oldX = centerX(500) * TestVideo.WIDTH
            val old = diff(sample(oldX - 4), sample(oldX + 4))
            Log.i(TAG, "turns=$turns t=$t inside=$inside old=$old")
            logShot("video_moving_${turns}_$t", f)
            assertTrue("t=$t: область не пикселизована ($inside)", inside < 30)
            if (t == 2500L) assertTrue("Мозаика осталась на старом месте ($old)", old > 60)
            f.recycle()
        }
    }

    companion object {
        private const val TAG = "VideoComposerExportTest"
        private const val FOLDER = "Movies/VideoComposerExportTest/"
        private lateinit var uri: Uri
        private lateinit var original: ByteArray

        @JvmStatic @BeforeClass
        fun fixture() {
            deleteFolder(FOLDER)
            val file = File(testContext.cacheDir, "composer_fixture.mp4")
            TestVideo.write(file)
            original = file.readBytes()
            uri = publishFixture(original, "composer_${System.nanoTime()}.mp4", "video/mp4", FOLDER,
                TestVideo.WIDTH, TestVideo.HEIGHT, 3000).second
            file.delete()
        }

        @JvmStatic @AfterClass
        fun cleanup() {
            deleteFolder(FOLDER)
            File(testContext.cacheDir, "composer-test").deleteRecursively()
        }
    }
}
