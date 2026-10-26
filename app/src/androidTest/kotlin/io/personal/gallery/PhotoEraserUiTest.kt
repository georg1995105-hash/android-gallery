package io.personal.gallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.AspectPreset
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoViewportKey
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Assert.assertArrayEquals
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Проверка кнопки отмены в редакторе, включая отмену при первой загрузке LaMa. */
@RunWith(AndroidJUnit4::class)
class PhotoEraserUiTest {
    @get:Rule(order = 0)
    val permissions = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun cancelRemovalKeepsMaskAndOriginalAndDoesNotCommitEdit() {
        openEditor()
        tool("Убрать")
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        compose.onNodeWithTag("remove_apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Отменить", useUnmergedTree = true).performClick()
        compose.waitUntil(90_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("remove_apply").assertIsEnabled()
        assertTrue("Отменённый результат попал в историю", state().annotations.isEmpty())
        assertTrue("Отмена удалила маску", state().maskStrokes.isNotEmpty())
        // Черновик маски требует подтверждения выхода; без него выход сразу — значит, правок в истории нет.
        compose.onNodeWithTag("remove_clear").performClick()
        compose.onNodeWithTag("editor_cancel").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("photo_editor").fetchSemanticsNodes().isEmpty() }
        assertArrayEquals(original, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/PhotoEraserUiTest/"), null)!!.use {
            org.junit.Assert.assertEquals("Отмена создала копию", 1, it.count)
        }
    }

    private fun openEditor() {
        val id = android.content.ContentUris.parseId(uri)
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media_$id").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty() }
        // На медленном эмуляторе панель просмотра успевает скрыться (3 с); одиночное касание показывает её.
        for (attempt in 1..5) {
            if (compose.onAllNodesWithTag("viewer_edit").fetchSemanticsNodes().isNotEmpty()) break
            compose.onNodeWithTag("viewer_pager").performTouchInput { click(Offset(width * .5f, height * .25f)) }
            // Одиночное касание срабатывает после окна двойного (реальное время): ждём, а не касаемся снова.
            runCatching {
                compose.waitUntil(1_500) { compose.onAllNodesWithTag("viewer_edit").fetchSemanticsNodes().isNotEmpty() }
            }
        }
        compose.onNodeWithTag("viewer_edit").performClick()
        waitRendered(PhotoEditState())
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun viewport(): PhotoViewport = compose.onNodeWithTag("editor_viewport").fetchSemanticsNode().config[PhotoViewportKey]
    private fun tool(label: String) {
        compose.onNodeWithTag("tool_$label").performClick()
        waitRendered(state())
    }
    private fun waitRendered(expected: PhotoEditState) {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                val shown = it.config[PhotoRenderedStateKey]
                shown.annotations == expected.annotations && shown.crop == expected.crop
            }
        }
    }
    private fun undo(expected: PhotoEditState) {
        compose.onNodeWithTag("editor_undo").performClick()
        assertEquals(expected, state())
        waitRendered(expected)
    }
    private fun redo(expected: PhotoEditState) {
        compose.onNodeWithTag("editor_redo").performClick()
        assertEquals(expected, state())
        waitRendered(expected)
    }
    private fun dot() = compose.onNodeWithTag("editor_canvas").performTouchInput { click(center) }
    private fun line(y: Float) = compose.onNodeWithTag("editor_canvas").performTouchInput {
        val side = minOf(width, height).toFloat()
        val from = center + Offset(-side * .3f, side * (y - .5f))
        val to = center + Offset(side * .3f, side * (y - .5f))
        down(from)
        for (i in 1..12) moveTo(from + (to - from) * (i / 12f), delayMillis = 20)
        up()
    }

    @Test
    fun textPanelFitsOneRowRotationSnapsResetsAndPreviewNeverBlanks() {
        openEditor()
        tool("Текст")
        compose.onNodeWithTag("text_add").performClick()
        compose.onNodeWithTag("text_input").performTextInput("Поворот")
        compose.onNodeWithText("Готово").performClick()
        waitRendered(state())
        val add = compose.onNodeWithTag("text_add").fetchSemanticsNode().boundsInRoot
        val edit = compose.onNodeWithTag("text_edit").fetchSemanticsNode().boundsInRoot
        val delete = compose.onNodeWithTag("text_delete").fetchSemanticsNode().boundsInRoot
        // Три кнопки в одной строке одинаковой высоты: «Удалить» не переносится по буквам.
        assertEquals("Изменить не в строке: $add $edit", add.top, edit.top, 1f)
        assertEquals("Удалить не в строке: $add $delete", add.top, delete.top, 1f)
        assertEquals("Удалить выше соседей: $add $delete", add.height, delete.height, 1f)
        fun text() = state().annotations.filterIsInstance<Annotation.Text>().single()
        fun previewShown() = compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().isNotEmpty()

        compose.onNodeWithTag("text_rotation").performTouchInput {
            down(center)
            for (i in 1..10) moveTo(center + Offset(width * .01f * i, 0f), delayMillis = 20)
            up()
        }
        // Пока готовится новый кадр, на экране остаётся предыдущий — без мигания.
        assertTrue("Предпросмотр пропал во время перерисовки", previewShown())
        val turned = text().rotationDeg
        assertTrue("Поворот не применился: $turned", turned >= 20f)
        assertEquals("Поворот не в целых градусах", Math.round(turned).toFloat(), turned, 0f)
        compose.onNodeWithTag("text_rotation_value").assertTextContains("${Math.round(turned)}°", substring = true)
        waitRendered(state())

        compose.onNodeWithTag("text_rotation_reset").performClick()
        assertEquals(0f, text().rotationDeg, 0f)
        assertTrue("Предпросмотр пропал после сброса", previewShown())
        // Касание в 3° от центра притягивается к 0°.
        compose.onNodeWithTag("text_rotation").performTouchInput { click(center + Offset(width * .008f, 0f)) }
        assertEquals(0f, text().rotationDeg, 0f)
        compose.onNodeWithTag("text_rotation").performTouchInput { click(center + Offset(width * .06f, 0f)) }
        assertTrue("Поворот касанием не применился: ${text().rotationDeg}", text().rotationDeg >= 10f)
        waitRendered(state())

        compose.onNodeWithTag("text_delete").performClick()
        assertTrue(state().annotations.none { it is Annotation.Text })
        waitRendered(state())
    }

    @Test
    fun cropAspectControlsFollowSequentialUndoRedo() {
        openEditor()
        compose.onNodeWithText("1:1").performClick()
        compose.onNodeWithText("1:1").assertIsSelected()
        assertEquals(AspectPreset.SQUARE, state().crop.aspect)
        compose.onNodeWithText("Исходные").performClick()
        assertEquals(AspectPreset.ORIGINAL, state().crop.aspect)
        compose.onNodeWithTag("editor_undo").performClick()
        compose.onNodeWithText("1:1").assertIsSelected()
        compose.onNodeWithTag("editor_undo").performClick()
        compose.onNodeWithText("Свободно").assertIsSelected()
        compose.onNodeWithTag("editor_redo").performClick()
        compose.onNodeWithText("1:1").assertIsSelected()
        compose.onNodeWithTag("editor_redo").performClick()
        compose.onNodeWithText("Исходные").assertIsSelected()
    }

    @Test
    fun maskEraseAndClearAreSequentialTopBarUndoSteps() {
        openEditor()
        tool("Убрать")
        compose.onNodeWithTag("editor_undo").assertIsNotEnabled()
        dot()
        val paint = state()
        assertEquals(1, paint.maskStrokes.size)
        compose.onNodeWithText("Стереть маску").performClick()
        dot()
        val erase = state()
        assertTrue(erase.maskStrokes.last().erase)
        compose.onNodeWithTag("remove_clear").performClick()
        val clear = state()
        assertTrue(clear.maskStrokes.isEmpty())
        undo(erase)
        undo(paint)
        undo(PhotoEditState())
        compose.onNodeWithTag("editor_undo").assertIsNotEnabled()
        redo(paint)
        redo(erase)
        redo(clear)
        undo(erase)
        dot()
        assertEquals(3, state().maskStrokes.size)
        compose.onNodeWithTag("editor_redo").assertIsNotEnabled()
    }

    @Test
    fun twoFingersZoomAndPanWithoutPaintingAndBrushCoordinatesStayAccurate() {
        openEditor()
        tool("Убрать")
        dot()
        val before = state()
        val canvas = compose.onNodeWithTag("editor_canvas")
        canvas.performTouchInput {
            val d = minOf(width, height) / 10f
            down(0, center + Offset(-d, 0f))
            down(1, center + Offset(d, 0f))
            for (i in 1..8) {
                moveTo(0, center + Offset(-d * (1 + i / 4f), 0f), delayMillis = 20)
                moveTo(1, center + Offset(d * (1 + i / 4f), 0f), delayMillis = 20)
            }
            up(1)
            moveBy(0, Offset(15f, 10f)) // переход к одному пальцу не должен начать мазок
            up(0)
        }
        assertEquals(before, state())
        assertTrue("zoom=${viewport()}", viewport().zoom > 2f)
        canvas.performTouchInput {
            down(0, center + Offset(-25f, 0f))
            down(1, center + Offset(25f, 0f))
            moveBy(0, Offset(30f, 20f), delayMillis = 30)
            moveBy(1, Offset(30f, 20f), delayMillis = 30)
            up(0)
            up(1)
        }
        assertEquals(before, state())
        val view = viewport()
        val size = canvas.fetchSemanticsNode().size
        val side = minOf(size.width, size.height).toFloat()
        val maxX = maxOf(0f, (side * view.zoom - size.width) / 2)
        val maxY = maxOf(0f, (side * view.zoom - size.height) / 2)
        android.util.Log.i("PhotoEraserUiTest", "viewport=$view, canvas=$size, bounds=$maxX,$maxY")
        // На широком планшете квадратное фото может ещё вписываться по X даже после zoom.
        if (maxX > .01f) assertTrue("Не перемещается по X: $view, $size", view.panX >= minOf(1f, maxX / 2))
        else assertEquals("X должен оставаться по центру", 0f, view.panX, .01f)
        if (maxY > .01f) assertTrue("Не перемещается по Y: $view, $size", view.panY >= minOf(1f, maxY / 2))
        else assertEquals("Y должен оставаться по центру", 0f, view.panY, .01f)
        val target = Offset(size.width / 2f + 10f, size.height / 2f + 5f)
        val base = view.toBase(NPoint(target.x, target.y), size.width.toFloat(), size.height.toFloat())
        val expected = NPoint((base.x - (size.width - side) / 2) / side, (base.y - (size.height - side) / 2) / side)
        canvas.performTouchInput { click(target) }
        val painted = state().maskStrokes.last().points.single()
        assertEquals(expected.x, painted.x, .005f)
        assertEquals(expected.y, painted.y, .005f)
        compose.onNodeWithText("Стереть маску").performClick()
        canvas.performTouchInput { click(target) }
        assertTrue("Касание не записало стирание маски", state().maskStrokes.last().erase)
        assertEquals(painted, state().maskStrokes.last().points.single())
    }

    @Test
    fun topBarHistoryAcrossToolsAndSaveAfterUndoMatchesPreview() {
        openEditor()
        val snapshots = mutableListOf(state())
        tool("Наброски")
        line(.2f); snapshots += state()
        line(.8f); snapshots += state()
        tool("Убрать")
        dot(); snapshots += state()
        compose.onNodeWithTag("remove_clear").performClick(); snapshots += state()
        tool("Замазать")
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            val side = minOf(width, height).toFloat()
            val from = center + Offset(-side * .3f, -side * .3f)
            val to = center + Offset(-side * .1f, -side * .1f)
            down(from)
            for (i in 1..8) moveTo(from + (to - from) * (i / 8f), delayMillis = 20)
            up()
        }
        snapshots += state()
        tool("Текст")
        compose.onNodeWithTag("text_add").performClick()
        compose.onNodeWithTag("text_input").performTextInput("История")
        compose.onNodeWithText("Готово").performClick(); snapshots += state()
        tool("Обрезка")
        compose.onNodeWithTag("crop_rotate").performClick(); snapshots += state()
        for (expected in snapshots.dropLast(1).asReversed()) undo(expected)
        compose.onNodeWithTag("editor_undo").assertIsNotEnabled()
        for (expected in snapshots.drop(1)) redo(expected)
        undo(snapshots[snapshots.lastIndex - 1])
        undo(snapshots[snapshots.lastIndex - 2])
        tool("Наброски")
        val savedState = state()
        line(.5f)
        compose.onNodeWithTag("editor_redo").assertIsNotEnabled()
        undo(savedState)
        saveAndComparePreview(savedState)
    }

    @Test
    fun lamaResultUndoRestoresMaskRedoReusesPatchAndCopyMatchesPreview() {
        openEditor()
        tool("Убрать")
        dot()
        val masked = state()
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(90_000) {
            compose.onAllNodesWithTag("photo_editor").fetchSemanticsNodes().any {
                it.config[PhotoEditorStateKey].annotations.any { a -> a is Annotation.Inpaint }
            }
        }
        val removed = state()
        assertTrue(removed.maskStrokes.isEmpty())
        val key = removed.annotations.filterIsInstance<Annotation.Inpaint>().single().patchKey
        waitRendered(removed)
        undo(masked)
        redo(removed)
        assertEquals(key, state().annotations.filterIsInstance<Annotation.Inpaint>().single().patchKey)
        saveAndComparePreview(removed)
    }

    private fun copies(): List<Uri> {
        val list = mutableListOf<Uri>()
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/PhotoEraserUiTest/"), null)!!.use { c ->
            while (c.moveToNext()) {
                val candidate = android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                if (android.content.ContentUris.parseId(candidate) != android.content.ContentUris.parseId(uri)) list += candidate
            }
        }
        return list
    }

    private fun saveAndComparePreview(expected: PhotoEditState) {
        waitRendered(expected)
        val pixels = compose.onNodeWithTag("editor_preview").captureToImage().toPixelMap()
        compose.onNodeWithTag("editor_save").performClick()
        compose.onNodeWithTag("export_confirm").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("photo_editor").fetchSemanticsNodes().isEmpty() }
        val copy = copies().single()
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, copy)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        val side = minOf(pixels.width, pixels.height).toFloat()
        for (n in listOf(.15f, .25f, .5f, .75f, .85f)) {
            val x = ((pixels.width - side) / 2 + side * n).toInt().coerceIn(0, pixels.width - 1)
            val y = ((pixels.height - side) / 2 + side * n).toInt().coerceIn(0, pixels.height - 1)
            val shown = pixels[x, y].toArgb()
            val actual = decoded.getPixel((n * 512).toInt(), (n * 512).toInt())
            val diff = maxOf(kotlin.math.abs(Color.red(shown) - Color.red(actual)),
                kotlin.math.abs(Color.green(shown) - Color.green(actual)), kotlin.math.abs(Color.blue(shown) - Color.blue(actual)))
            assertTrue("Превью и копия различаются при $n: $diff", diff <= 20)
        }
        assertArrayEquals(original, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        decoded.recycle()
    }

    @After
    fun removeCopies() { copies().forEach { context.contentResolver.delete(it, null, null) } }

    companion object {
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private lateinit var uri: Uri
        private lateinit var original: ByteArray

        @JvmStatic @BeforeClass
        fun createFixture() {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "eraser_ui_${System.nanoTime()}.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/PhotoEraserUiTest/")
                put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
            Canvas(bitmap).drawRect(252f, 252f, 260f, 260f, Paint().apply { color = Color.BLACK })
            context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            original = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        }

        @JvmStatic @AfterClass
        fun cleanup() { if (::uri.isInitialized) context.contentResolver.delete(uri, null, null) }
    }
}
