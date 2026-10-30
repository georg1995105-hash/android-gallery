package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.TextFill
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.ui.editor.TextDraftKey
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoFrameKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Надписи (ввод поверх фото, жесты, привязка, корзина, заливка) и холст с размытым фоном. */
@RunWith(AndroidJUnit4::class)
class PhotoTextCanvasUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var item: MediaItem
    private lateinit var uri: Uri
    private lateinit var original: ByteArray
    private var closed = false

    @Before
    fun fixture() {
        deleteFolder(FOLDER)
        // Горизонтальный градиент: по цвету видно, где на кадре какая часть фото.
        val w = 600
        val h = 400
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bitmap.setPixel(x, y, Color.rgb(255 * x / w, 255 * y / h, 120))
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val (i, u) = publishFixture(bytes, "canvas_${System.nanoTime()}.png", "image/png", FOLDER, w, h)
        item = i
        uri = u
        original = bytes
        compose.setContent { EditorHost { PhotoEditorScreen(item) { closed = true } } }
        waitRendered()
    }

    @After
    fun cleanup() = deleteFolder(FOLDER)

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun frame(): Rect = compose.onNodeWithTag("editor_preview").fetchSemanticsNode().config[PhotoFrameKey]
    private fun layerOrigin(): Offset = compose.onNodeWithTag("text_layer").fetchSemanticsNode().boundsInRoot.topLeft
    private fun text(): TextItem = state().texts.single()
    private fun px(v: Float) = with(compose.density) { v.dp.toPx() }

    private fun waitRendered() {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                val shown = it.config[PhotoRenderedStateKey]
                val s = state()
                shown.annotations == s.annotations && shown.crop == s.crop
            }
        }
    }

    /** Центр надписи в координатах слоя надписей. */
    private fun textCenter(t: TextItem = text()): Offset {
        val f = frame()
        return Offset(f.left + t.x * f.width, f.top + t.y * f.height) - layerOrigin()
    }

    private fun shot(name: String) { runCatching { logShot("photo_$name", compose.onRoot().captureToImage().asAndroidBitmap()) } }

    @Test
    fun textTypedOverPhotoMovesScalesRotatesSnapsEditsAndDeletes() {
        compose.onNodeWithTag("tool_Текст").performScrollTo().performClick()
        // Ввод открывается сразу: без промежуточной кнопки и отдельного окна.
        compose.onNodeWithTag("text_editor").assertExists()
        compose.onNodeWithTag("text_input").performTextInput("Привет")
        // Заливка — ровно три состояния по кругу.
        compose.onNodeWithContentDescription("Заливка: нет").assertExists()
        compose.onNodeWithTag("text_fill").performClick()
        compose.onNodeWithContentDescription("Заливка: чёрная").assertExists()
        compose.onNodeWithTag("text_fill").performClick()
        compose.onNodeWithContentDescription("Заливка: белая").assertExists()
        compose.onNodeWithTag("text_fill").performClick()
        compose.onNodeWithContentDescription("Заливка: нет").assertExists()
        compose.onNodeWithTag("text_fill").performClick()
        shot("text_input")
        compose.onNodeWithTag("text_done").performClick()
        assertEquals(0, compose.onAllNodesWithTag("text_editor").fetchSemanticsNodes().size)
        var t = text()
        assertEquals("Привет", t.text)
        assertEquals(TextFill.BLACK, t.fill)
        assertEquals(0.5f, t.x, 0.001f)

        // Перемещение одним пальцем: положение меняется во время жеста, редактирование не открывается.
        val f = frame()
        val start = textCenter()
        val target = start + Offset(f.width * .2f, f.height * .1f)
        compose.onNodeWithTag("text_layer").performTouchInput {
            down(start)
            for (i in 1..10) moveTo(start + (target - start) * (i / 10f), delayMillis = 16)
        }
        val draft = compose.onNodeWithTag("text_layer").fetchSemanticsNode().config.getOrElseNullable(TextDraftKey) { null }
        assertTrue("Надпись не двигается во время жеста: $draft", draft != null && draft.x > 0.6f)
        assertEquals("В историю попало до отпускания", 0.5f, text().x, 0.001f)
        compose.onNodeWithTag("text_layer").performTouchInput { up() }
        t = text()
        assertEquals(0.7f, t.x, 0.02f)
        assertEquals(0.6f, t.y, 0.02f)
        assertEquals("Перемещение открыло редактирование", 0, compose.onAllNodesWithTag("text_editor").fetchSemanticsNodes().size)

        // Возле центра — притяжение точно в центр кадра.
        val near = Offset(f.left + f.width / 2 + 3f, f.top + f.height / 2 - 3f) - layerOrigin()
        val from = textCenter()
        compose.onNodeWithTag("text_layer").performTouchInput {
            down(from)
            for (i in 1..12) moveTo(from + (near - from) * (i / 12f), delayMillis = 16)
            up()
        }
        assertEquals(0.5f, text().x, 0f)
        assertEquals(0.5f, text().y, 0f)

        // Два пальца одновременно: поворот на 30° и увеличение в 1,5 раза.
        val c = textCenter()
        val sizeBefore = text().size
        val d = px(24f)
        compose.onNodeWithTag("text_layer").performTouchInput {
            down(0, c - Offset(d, 0f))
            down(1, c + Offset(d, 0f))
            for (i in 1..10) {
                val a = Math.toRadians(30.0 * i / 10)
                val r = d * (1 + 0.5f * i / 10)
                val v = Offset((r * cos(a)).toFloat(), (r * sin(a)).toFloat())
                moveTo(0, c - v, delayMillis = 16)
                moveTo(1, c + v, delayMillis = 16)
            }
            up(1)
            up(0)
        }
        t = text()
        assertEquals("Поворот: ${t.rotationDeg}", 30f, t.rotationDeg, 4f)
        assertEquals("Размер: ${t.size} при $sizeBefore", sizeBefore * 1.5f, t.size, sizeBefore * 0.15f)
        waitRendered()
        shot("text_rotated")

        // Касание без движения — редактирование прямо поверх фото.
        compose.onNodeWithTag("text_layer").performTouchInput { click(textCenter(t)) }
        compose.onNodeWithTag("text_editor").assertExists()
        compose.onNodeWithTag("text_input").performTextInput(" мир")
        compose.onNodeWithTag("text_done").performClick()
        assertEquals("Привет мир", text().text)
        assertEquals("Редактирование сбросило поворот", t.rotationDeg, text().rotationDeg, 0f)

        // Перетаскивание вниз — корзина; удаление по отпусканию над ней, Undo возвращает надпись.
        val layer = compose.onNodeWithTag("text_layer").fetchSemanticsNode().size
        val trash = Offset(layer.width / 2f, layer.height - px(20f) - px(30f))
        val p = textCenter()
        compose.onNodeWithTag("text_layer").performTouchInput {
            down(p)
            for (i in 1..14) moveTo(p + (trash - p) * (i / 14f), delayMillis = 16)
        }
        compose.onNodeWithTag("text_trash").assertExists()
        compose.onNodeWithTag("text_layer").performTouchInput { up() }
        assertTrue("Надпись не удалена корзиной", state().texts.isEmpty())
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals("Привет мир", text().text)
    }

    @Test
    fun canvasWithBlurredBackgroundAndTextSavesExactlyWhatPreviewShows() {
        compose.onNodeWithTag("tool_Холст").performScrollTo().performClick()
        compose.onNodeWithText("9:16").performClick()
        assertEquals(CanvasAspect.R9_16, state().canvas.aspect)
        // Два пальца — уменьшить фото; свободное место заполняет размытая копия.
        compose.onNodeWithTag("canvas_gesture").performTouchInput {
            val d = minOf(width, height) / 4f
            down(0, center - Offset(d, 0f))
            down(1, center + Offset(d, 0f))
            for (i in 1..8) {
                moveTo(0, center - Offset(d * (1 - .3f * i / 8), 0f), delayMillis = 16)
                moveTo(1, center + Offset(d * (1 - .3f * i / 8), 0f), delayMillis = 16)
            }
            up(1)
            up(0)
        }
        val scaled = state().canvas
        assertTrue("Масштаб не изменился: $scaled", scaled.scale < 0.85f)
        compose.onNodeWithTag("canvas_gesture").performTouchInput {
            down(center)
            for (i in 1..6) moveTo(center + Offset(0f, -height * .02f * i), delayMillis = 16)
            up()
        }
        assertTrue("Сдвиг не применился: ${state().canvas}", state().canvas.offsetY < -0.02f)
        // Ползунок «Размытие»: слабее, чем по умолчанию; копия должна совпасть с предпросмотром и при этой силе.
        compose.onNodeWithTag("canvas_blur").performSemanticsAction(SemanticsActions.SetProgress) { it(0.1f) }
        assertEquals("Сила размытия: ${state().canvas}", 0.1f, state().canvas.blur, 0.01f)

        compose.onNodeWithTag("tool_Текст").performScrollTo().performClick()
        compose.onNodeWithTag("text_input").performTextInput("ХОЛСТ")
        compose.onNodeWithTag("text_fill").performClick()
        compose.onNodeWithTag("text_fill").performClick()
        compose.onNodeWithTag("text_done").performClick()
        assertEquals(TextFill.WHITE, text().fill)
        // Белая заливка с белым текстом нечитаема: текст стал чёрным.
        assertEquals(0xFF000000.toInt(), text().color)
        compose.onNodeWithTag("tool_Текст").performScrollTo().performClick()
        compose.onNodeWithTag("text_done").performClick()
        assertEquals("Пустой ввод создал надпись", 1, state().texts.size)
        waitRendered()
        compose.waitForIdle()
        shot("canvas")

        val node = compose.onNodeWithTag("editor_preview")
        val origin = node.fetchSemanticsNode().boundsInRoot.topLeft
        val f = frame().translate(-origin)
        val pixels = node.captureToImage().toPixelMap()
        compose.onNodeWithTag("editor_save").performClick()
        compose.onNodeWithTag("export_confirm").performClick()
        compose.waitUntil(30_000) { closed }
        val copy = copies().single()
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(testContext.contentResolver, copy)) { dec, _, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        Log.i(TAG, "copy ${decoded.width}x${decoded.height}, frame on screen $f")
        assertEquals("Пропорции копии", 9f / 16f, decoded.width.toFloat() / decoded.height, 0.01f)
        logShot("photo_canvas_saved", decoded)
        var close = 0
        var total = 0
        val worst = mutableListOf<String>()
        for (j in 1..15) for (i in 1..8) {
            val nx = i / 9f
            val ny = j / 16f
            val sx = (f.left + nx * f.width).toInt().coerceIn(0, pixels.width - 1)
            val sy = (f.top + ny * f.height).toInt().coerceIn(0, pixels.height - 1)
            val shown = pixels[sx, sy].toArgb()
            val actual = decoded.getPixel((nx * decoded.width).toInt(), (ny * decoded.height).toInt())
            val diff = maxOf(abs(Color.red(shown) - Color.red(actual)), abs(Color.green(shown) - Color.green(actual)),
                abs(Color.blue(shown) - Color.blue(actual)))
            total++
            if (diff <= 24) close++ else worst += "($nx,$ny): $diff"
        }
        Log.i(TAG, "preview vs copy: $close/$total close; worst=${worst.take(10)}")
        assertTrue("Предпросмотр и копия различаются: $close/$total, ${worst.take(10)}", close >= total * 0.9)
        // Фон — размытая копия фото, а не чёрные поля.
        val top = decoded.getPixel(decoded.width / 2, decoded.height / 40)
        assertTrue("Поле холста чёрное: ${Integer.toHexString(top)}", Color.red(top) + Color.green(top) + Color.blue(top) > 120)
        assertFalse("Поле холста не размыто: одинаковое с краем фото", top == decoded.getPixel(decoded.width / 2, decoded.height / 2))
        assertArrayEquals("Оригинал изменён", original, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        decoded.recycle()
    }

    @Test
    fun toolbarAndPanelsFitWithoutWrapping() {
        val labels = listOf("Обрезка", "Холст", "Текст", "Замазать", "Убрать", "Наброски")
        for (label in labels) {
            if (label == "Текст") continue
            compose.onNodeWithTag("tool_$label").performScrollTo().performClick()
            compose.waitForIdle()
            shot("tool_$label")
            // Подпись инструмента — в одну строку.
            val node = compose.onAllNodesWithTag("tool_$label").fetchSemanticsNodes().single()
            assertTrue("Панель инструментов высокая (перенос?): ${node.size}", node.size.height <= px(76f))
            val stage = compose.onNodeWithTag("editor_viewport").fetchSemanticsNode().size
            val root = compose.onRoot().fetchSemanticsNode().size
            Log.i(TAG, "$label: stage=$stage root=$root")
            assertTrue("Фото меньше половины экрана в «$label»: $stage из $root", stage.height * stage.width >= root.height * root.width * 0.4f)
            compose.onNodeWithTag("tool_$label").performScrollTo().performClick()
        }
    }

    private fun copies(): List<Uri> {
        val list = mutableListOf<Uri>()
        testContext.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(FOLDER), null)!!.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id != item.id) list += android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            }
        }
        return list
    }

    private companion object {
        const val TAG = "PhotoTextCanvasUiTest"
        const val FOLDER = "Pictures/PhotoTextCanvasUiTest/"
    }
}
