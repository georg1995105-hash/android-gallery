package io.personal.gallery

import android.Manifest
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.TimelineMath
import io.personal.gallery.core.edit.VideoEditState
import io.personal.gallery.ui.editor.video.TimelineOriginTimeKey
import io.personal.gallery.ui.editor.video.TimelineOriginXKey
import io.personal.gallery.ui.editor.video.TimelineZoomKey
import io.personal.gallery.ui.editor.video.VideoEditKey
import io.personal.gallery.ui.editor.video.VideoEditorScreen
import io.personal.gallery.ui.editor.video.VideoFramesKey
import io.personal.gallery.ui.editor.video.VideoPositionKey
import io.personal.gallery.ui.editor.video.VideoTools
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Видеоредактор: шкала времени и покадровый переход, обрезка, интервал надписи, мозаика, холст. */
@RunWith(AndroidJUnit4::class)
class VideoEditorUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun open() {
        compose.setContent { EditorHost { VideoEditorScreen(item) {} } }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("video_stage").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("timeline").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onNodeWithTag("video_time").fetchSemanticsNode().config[VideoFramesKey] > 0 }
    }

    /** Предпросмотр показывает кадр: средняя яркость TextureView не нулевая (шахматка ~130). */
    private fun previewBrightness(): Int = compose.runOnUiThread {
        fun find(v: android.view.View): android.view.TextureView? = when (v) {
            is android.view.TextureView -> v
            is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        val tv = find(compose.activity.window.decorView) ?: return@runOnUiThread -1
        val b = tv.getBitmap(64, 48) ?: return@runOnUiThread -2
        var sum = 0L
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val c = b.getPixel(x, y)
            sum += (android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c)) / 3
        }
        (sum / (b.width * b.height)).toInt()
    }

    private fun edit(): VideoEditState = compose.onNodeWithTag("video_editor").fetchSemanticsNode().config[VideoEditKey]
    private fun position(): Long = compose.onNodeWithTag("video_time").fetchSemanticsNode().config[VideoPositionKey]
    private fun zoom(): Float = compose.onNodeWithTag("timeline").fetchSemanticsNode().config[TimelineZoomKey]
    private fun timelineX(t: Long): Float = compose.onNodeWithTag("timeline").fetchSemanticsNode().config.let {
        it[TimelineOriginXKey] + (t - it[TimelineOriginTimeKey]) * it[TimelineZoomKey]
    }
    private fun px(v: Float) = with(compose.density) { v.dp.toPx() }
    private fun shot(name: String) { runCatching { logShot("video_$name", compose.onRoot().captureToImage().asAndroidBitmap()) } }
    private fun tool(label: String) = compose.onNodeWithTag("tool_$label").performClick()

    @Test
    fun timelineScrubsZoomsStepsFramesAndTrimHandlesAreSeparate() {
        compose.waitUntil(10_000) { previewBrightness() > 20 }
        val brightness = previewBrightness()
        Log.i(TAG, "preview brightness=$brightness")
        shot("trim")
        assertTrue("The paused editor has no first video frame: $brightness", brightness > 20)
        // Обычный масштаб: вся лента на экране; линия кадра идёт за пальцем, лента не прокручивается.
        run {
            val node = compose.onNodeWithTag("timeline").fetchSemanticsNode()
            assertTrue("Лента шире экрана: конец ${timelineX(frames.last() / 1000)} из ${node.size.width}",
                timelineX(edit().endMs) <= node.size.width.toFloat())
            assertTrue("Начало ленты за краем экрана", timelineX(0) >= 0f)
        }
        compose.onNodeWithTag("timeline").performTouchInput {
            val y = height * .3f
            down(Offset(width * .7f, y))
            for (i in 1..10) moveTo(Offset(width * (.7f - .03f * i), y), delayMillis = 16)
        }
        val during = position()
        compose.onNodeWithTag("timeline").performTouchInput { up() }
        assertTrue("Позиция не изменилась при перемотке: $during", during > 100)
        assertEquals("Лента прокрутилась вместо линии кадра", 0L,
            compose.onNodeWithTag("timeline").fetchSemanticsNode().config[TimelineOriginTimeKey])
        val expectedAtFinger = (compose.onNodeWithTag("timeline").fetchSemanticsNode().size.width * .4f - timelineX(0)) / zoom()
        assertEquals("Линия кадра не под пальцем", expectedAtFinger.toDouble(), position().toDouble(), edit().endMs * .03)
        // Масштаб шкалы двумя пальцами.
        val z0 = zoom()
        compose.onNodeWithTag("timeline").performTouchInput {
            val y = height * .3f
            down(0, Offset(width * .45f, y))
            down(1, Offset(width * .55f, y))
            for (i in 1..8) {
                moveTo(0, Offset(width * (.45f - .03f * i), y), delayMillis = 16)
                moveTo(1, Offset(width * (.55f + .03f * i), y), delayMillis = 16)
            }
            up(1)
            up(0)
        }
        assertTrue("Масштаб шкалы не вырос: $z0 → ${zoom()}", zoom() > z0 * 1.5f)
        shot("trim_zoomed")
        // Покадровый переход по реальным меткам.
        val before = position()
        compose.onNodeWithTag("frame_next").performClick()
        val next = position()
        val expected = TimelineMath.nextFrameUs(frames, before * 1000 + 999)!!
        assertEquals("Следующий кадр", TimelineMath.seekMsForFrame(expected), next)
        compose.onNodeWithTag("frame_prev").performClick()
        assertTrue("Предыдущий кадр: ${position()} после $next", position() < next)
        // Маркер начала берётся отдельно от перемотки: позиция ленты при этом не уезжает.
        compose.onNodeWithTag("trim_start_here").performClick()
        val trimmed = edit()
        assertEquals(position(), trimmed.startMs)
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(0L, edit().startMs)
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(trimmed.startMs, edit().startMs)
        compose.onNodeWithTag("trim_reset").performClick()
        assertEquals(0L, edit().startMs)
    }

    @Test
    fun textHasItsOwnIntervalOnTimeline() {
        tool("Текст")
        compose.onNodeWithTag("text_input").performTextInput("Надпись")
        compose.onNodeWithTag("text_done").performClick()
        val t = edit().texts.single()
        assertEquals(0L, t.startMs)
        assertEquals(edit().endMs, t.endMs)
        shot("text")
        // Касание ленты справа — переход к середине: конец отрезка надписи виден на шкале.
        compose.onNodeWithTag("timeline").performTouchInput { click(Offset(width * .95f, height * .2f)) }
        compose.waitForIdle()
        assertTrue("Касание шкалы не перешло к месту: ${position()}", position() > 1000)
        // Край отрезка надписи — под шкалой миниатюр; тянем правый край влево.
        val node = compose.onNodeWithTag("timeline").fetchSemanticsNode()
        val strip = px(48f)
        val segY = strip + px(12f)
        // Отрезок до конца видео; положение по привязке шкалы (обычный масштаб — вся лента на экране).
        val endX = timelineX(t.endMs)
        val grab = endX
        assertTrue("Конец отрезка вне шкалы: $endX из ${node.size.width}", endX <= node.size.width - 2f)
        run {
            compose.onNodeWithTag("timeline").performTouchInput {
                down(Offset(grab, segY))
                for (i in 1..8) moveTo(Offset(grab - width * .04f * i, segY), delayMillis = 16)
                up()
            }
            val shortened = edit().texts.single()
            Log.i(TAG, "text interval ${shortened.startMs}..${shortened.endMs}")
            assertTrue("Конец надписи не сдвинулся: $shortened", shortened.endMs < t.endMs - 200)
            assertEquals(0L, shortened.startMs)
        }
        // Перемещение отрезка целиком.
        val cur = edit().texts.single()
        val midX = timelineX((cur.startMs + cur.endMs) / 2)
        compose.onNodeWithTag("timeline").performTouchInput {
            down(Offset(midX, segY))
            for (i in 1..6) moveTo(Offset(midX + width * .03f * i, segY), delayMillis = 16)
            up()
        }
        val moved = edit().texts.single()
        assertTrue("Отрезок не сдвинулся: $moved", moved.startMs > cur.startMs)
        assertTrue("Длина изменилась при сдвиге: $cur → $moved",
            kotlin.math.abs((cur.endMs - cur.startMs) - (moved.endMs - moved.startMs)) <= 40)
    }

    @Test
    fun mosaicRectangleMovesWithKeyframesAndIsDeletedWithUndo() {
        tool("Мозаика")
        compose.onNodeWithTag("mosaic_auto_follow").performClick()
        compose.onNodeWithTag("mosaic_gesture").performTouchInput {
            val a = Offset(width * .4f, height * .4f)
            val b = Offset(width * .6f, height * .6f)
            down(a)
            for (i in 1..8) moveTo(a + (b - a) * (i / 8f), delayMillis = 16)
            up()
        }
        val region = edit().mosaics.single()
        assertEquals(1, region.keys.size)
        shot("mosaic")
        // Перемещение неподвижной области — целиком.
        compose.onNodeWithTag("mosaic_gesture").performTouchInput {
            down(center)
            for (i in 1..6) moveTo(center + Offset(width * .02f * i, 0f), delayMillis = 16)
            up()
        }
        val moved = edit().mosaics.single()
        assertEquals(1, moved.keys.size)
        assertTrue("Область не сдвинулась", moved.keys.single().cx > region.keys.single().cx + .05f)
        // Другая позиция → точка движения → своё положение в этот момент.
        compose.onNodeWithTag("timeline").performTouchInput {
            val y = height * .3f
            down(Offset(width * .8f, y))
            for (i in 1..6) moveTo(Offset(width * (.8f - .05f * i), y), delayMillis = 16)
            up()
        }
        compose.onNodeWithTag("mosaic_key").performClick()
        assertEquals(2, edit().mosaics.single().keys.size)
        compose.onNodeWithTag("mosaic_delete").performClick()
        assertTrue(edit().mosaics.isEmpty())
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(2, edit().mosaics.single().keys.size)
    }

    @Test
    fun canvasFormatAndPinch() {
        tool("Холст")
        compose.onNodeWithText("9:16").performClick()
        assertEquals(CanvasAspect.R9_16, edit().canvas.aspect)
        compose.onNodeWithTag("canvas_gesture").performTouchInput {
            val d = minOf(width, height) / 5f
            down(0, center - Offset(d, 0f))
            down(1, center + Offset(d, 0f))
            for (i in 1..8) {
                moveTo(0, center - Offset(d * (1 - .3f * i / 8), 0f), delayMillis = 16)
                moveTo(1, center + Offset(d * (1 - .3f * i / 8), 0f), delayMillis = 16)
            }
            up(1)
            up(0)
        }
        assertTrue("Масштаб видео не изменился: ${edit().canvas}", edit().canvas.scale < .85f)
        compose.waitForIdle()
        Thread.sleep(500)
        shot("canvas")
        for (label in listOf("Звук", "Кадр")) {
            tool(label)
            compose.waitForIdle()
            shot("tool_$label")
        }
    }

    @Test
    fun rotatingCanvasKeepsExistingMosaicAttachedAndUndoRestoresIt() {
        tool("Мозаика")
        compose.onNodeWithTag("mosaic_auto_follow").performClick()
        compose.onNodeWithTag("mosaic_gesture").performTouchInput {
            val a = center - Offset(width * .15f, height * .05f)
            val b = center + Offset(width * .05f, height * .08f)
            down(a)
            moveTo(b, delayMillis = 120)
            up()
        }
        val original = edit().mosaics.single()
        tool("Холст")
        compose.onNodeWithTag("video_rotate").performClick()
        val rotated = edit().mosaics.single()
        assertEquals(1, edit().quarterTurns)
        assertEquals(original.height, rotated.width)
        assertEquals(original.width, rotated.height)
        assertEquals(1f - original.keys.single().cy, rotated.keys.single().cx, 1e-5f)
        assertEquals(original.keys.single().cx, rotated.keys.single().cy, 1e-5f)
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(0, edit().quarterTurns)
        assertEquals(original, edit().mosaics.single())
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(rotated, edit().mosaics.single())
    }

    companion object {
        private const val TAG = "VideoEditorUiTest"
        private const val FOLDER = "Movies/VideoEditorUiTest/"
        private lateinit var item: MediaItem
        private lateinit var uri: Uri
        private var frames = LongArray(0)

        @JvmStatic @BeforeClass
        fun fixture() {
            deleteFolder(FOLDER)
            val file = File(testContext.cacheDir, "editor_fixture.mp4")
            TestVideo.write(file)
            val (i, u) = publishFixture(file.readBytes(), "editor_${System.nanoTime()}.mp4", "video/mp4", FOLDER,
                TestVideo.WIDTH, TestVideo.HEIGHT, 3000)
            item = i
            uri = u
            file.delete()
            frames = VideoTools.probe(testContext, uri).framesUs
        }

        @JvmStatic @AfterClass
        fun cleanup() = deleteFolder(FOLDER)
    }
}
