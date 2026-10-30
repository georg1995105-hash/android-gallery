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
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.AspectPreset
import io.personal.gallery.data.inpaint.ObjectSegmenter
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import io.personal.gallery.ui.editor.photo.PhotoViewportKey
import io.personal.gallery.ui.editor.photo.PhotoDetectingKey
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    private var fixtureToRestore: ByteArray? = null
    @get:Rule(order = 0)
    val permissions = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun cancelRemovalKeepsMaskAndOriginalAndDoesNotCommitEdit() {
        fixtureToRestore = original
        val textured = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
        val pixels = IntArray(512*512) { i -> if ((i/512/8+i%512/8)%2==0) Color.DKGRAY else Color.LTGRAY }
        textured.setPixels(pixels,0,512,0,0,512,512)
        Canvas(textured).drawRect(252f,252f,260f,260f,Paint().apply { color=Color.BLACK })
        original = java.io.ByteArrayOutputStream().also { textured.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
        textured.recycle()
        context.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(original) }
        openEditor()
        tool("Убрать")
        // A textured source exercises native cancellation; the ordinary flat fixture now finishes immediately.
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        compose.onNodeWithTag("remove_apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Отменить", useUnmergedTree = true).performClick()
        compose.waitUntil(90_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("remove_apply").assertIsEnabled()
        assertTrue("Отменённый результат попал в историю", state().annotations.isEmpty())
        assertTrue("Отмена удалила маску", state().maskStrokes.isNotEmpty())
        // Черновик маски требует подтверждения выхода; без него выход сразу — значит, правок в истории нет.
        compose.onNodeWithTag("editor_undo").performClick()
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
    private fun tool(label: String, auto: Boolean = false) {
        compose.onNodeWithTag("tool_$label").performScrollTo().performClick()
        if (label == "Убрать" && !auto) compose.manualMask()
        if (label == "Убрать" && auto) compose.onNodeWithTag("remove_auto").assertIsSelected()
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
    fun cropAspectControlsFollowSequentialUndoRedo() {
        openEditor()
        tool("Обрезка")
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
    fun autoDetectOutlinesObjectUnderTapAsSeparateUndoStepAndRemovalUsesIt() {
        openEditor()
        tool("Убрать", auto = true)
        compose.onNodeWithTag("remove_auto").assertIsSelected()
        // Касание по чёрному квадрату 8×8 в центре: модель выделяет его целиком отдельным шагом истории.
        dot()
        val brush = state().maskStrokes.single()
        val detecting = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoDetectingKey]
        if (detecting) compose.onNodeWithTag("remove_apply").assertIsNotEnabled()
        compose.waitUntil(90_000) { state().maskStrokes.any { it.fill } }
        val found = state()
        val outline = found.maskStrokes.filter { it.fill }
        assertEquals(brush, found.maskStrokes.first())
        val xs = outline.flatMap { s -> s.points.map { it.x } }
        val ys = outline.flatMap { s -> s.points.map { it.y } }
        // Контур — вокруг квадрата 252..260 из 512, не весь кадр.
        assertTrue("Контур не вокруг объекта: ${xs.minOrNull()}..${xs.maxOrNull()}", xs.min() > 0.4f && xs.max() < 0.6f)
        assertTrue("Контур не вокруг объекта: ${ys.minOrNull()}..${ys.maxOrNull()}", ys.min() > 0.4f && ys.max() < 0.6f)
        // Контур идёт по центрам крайних пикселей маски модели; край закрывает его обводка (OUTLINE_WIDTH).
        val pad = ObjectSegmenter.OUTLINE_WIDTH / 2
        assertTrue(
            "Контур не охватывает квадрат 252..260/512: x ${xs.min()}..${xs.max()}, y ${ys.min()}..${ys.max()}, обводка ±$pad",
            xs.min() - pad < 252f / 512 && xs.max() + pad > 260f / 512 && ys.min() - pad < 252f / 512 && ys.max() + pad > 260f / 512,
        )
        undo(PhotoEditState(maskStrokes = listOf(brush)))
        redo(found)
        // Подсказка о повторном касании показывается один раз и не должна закрывать «Убрать».
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Коснитесь выделенного ещё раз", substring = true).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("remove_apply").performClick()
        compose.waitUntil(120_000) { state().annotations.isNotEmpty() }
        val removed = state().annotations.single() as io.personal.gallery.core.edit.Annotation.Inpaint
        assertEquals("Apply silently changed the displayed selection", found.maskStrokes, removed.strokes)
        assertTrue("Удаление без найденного контура", removed.strokes.any { it.fill })
        assertTrue(state().maskStrokes.isEmpty())
    }

    @Test
    fun maskBrushAndEraserAreSequentialTopBarUndoSteps() {
        openEditor()
        tool("Убрать")
        compose.onNodeWithTag("editor_undo").assertIsNotEnabled()
        dot()
        val paint = state()
        assertEquals(1, paint.maskStrokes.size)
        compose.onNodeWithTag("toggle_Ластик").performClick()
        dot()
        val erase = state()
        assertTrue(erase.maskStrokes.last().erase)
        undo(paint)
        undo(PhotoEditState())
        compose.onNodeWithTag("editor_undo").assertIsNotEnabled()
        redo(paint)
        redo(erase)
        undo(paint)
        compose.onNodeWithTag("toggle_Кисть").performClick()
        dot()
        assertEquals(2, state().maskStrokes.size)
        assertTrue(!state().maskStrokes.last().erase)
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
        compose.onNodeWithTag("toggle_Ластик").performClick()
        canvas.performTouchInput { click(target) }
        assertTrue("Касание не записало стирание маски", state().maskStrokes.last().erase)
        assertEquals(painted, state().maskStrokes.last().points.single())
    }

    @Test
    fun holdOriginalPreservesCroppedZoomedAndPannedImageAndBackKeepsWork() {
        openEditor()
        // Keep an actual edit outside the later crop. The visible pixels must then be identical
        // during comparison, while still exercising the separate edited/original preview paths.
        tool("Наброски")
        line(.1f)
        tool("Обрезка")
        compose.onNodeWithText("16:9").performClick()
        tool("Убрать")
        val edited = state()
        assertTrue(edited.annotations.isNotEmpty())
        val canvas = compose.onNodeWithTag("editor_canvas")
        canvas.performTouchInput {
            val d = minOf(width, height) / 10f
            down(0, center + Offset(-d, 0f))
            down(1, center + Offset(d, 0f))
            for (i in 1..8) {
                moveTo(0, center + Offset(-d * (1 + i / 4f), 0f), delayMillis = 20)
                moveTo(1, center + Offset(d * (1 + i / 4f), 0f), delayMillis = 20)
            }
            up(0)
            up(1)
        }
        canvas.performTouchInput {
            down(0, center + Offset(-25f, 0f))
            down(1, center + Offset(25f, 0f))
            moveBy(0, Offset(30f, 20f), delayMillis = 30)
            moveBy(1, Offset(30f, 20f), delayMillis = 30)
            up(0)
            up(1)
        }
        val view = viewport()
        assertTrue("Zoom did not apply: $view", view.zoom > 2f)
        assertTrue("Pan did not apply: $view", maxOf(kotlin.math.abs(view.panX), kotlin.math.abs(view.panY)) > 1f)
        assertEquals("Pinch or pan painted a mask", edited, state())
        val before = compose.onNodeWithTag("editor_viewport").captureToImage().toPixelMap()
        val compare = compose.onNodeWithTag("editor_compare")
        compare.performTouchInput { down(center) }
        try {
            waitRendered(PhotoEditState(crop = edited.crop))
            assertEquals("Holding comparison changed the viewport", view, viewport())
            val during = compose.onNodeWithTag("editor_viewport").captureToImage().toPixelMap()
            assertEquals(before.width, during.width)
            assertEquals(before.height, during.height)
            var error = 0L
            for (y in 0 until before.height) for (x in 0 until before.width) {
                val a = before[x, y].toArgb()
                val b = during[x, y].toArgb()
                error += kotlin.math.abs(Color.red(a) - Color.red(b)) +
                    kotlin.math.abs(Color.green(a) - Color.green(b)) + kotlin.math.abs(Color.blue(a) - Color.blue(b))
            }
            val meanError = error.toDouble() / (before.width.toLong() * before.height * 3)
            assertTrue("Comparison moved or rescaled the image: mean error=$meanError", meanError <= .1)
        } finally {
            compare.performTouchInput { up() }
        }
        waitRendered(edited)
        assertEquals("Releasing comparison changed edits", edited, state())
        assertEquals("Releasing comparison changed the viewport", view, viewport())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Остаться").performClick()
        assertEquals(edited, state())
        assertEquals(view, viewport())
        assertArrayEquals(original, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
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
        // «Текст» сразу открывает ввод поверх фото.
        tool("Текст")
        compose.onNodeWithTag("text_input").performTextInput("История")
        compose.onNodeWithTag("text_done").performClick(); snapshots += state()
        assertEquals("История", state().texts.single().text)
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
        // Сразу после публикации MediaStore на медленном эмуляторе иногда ещё отвечает «No item» — ждём, пока копия
        // откроется (до 10 с). Копия при этом должна быть ровно одна.
        var copy: Uri? = null
        compose.waitUntil(10_000) {
            copy = copies().singleOrNull()?.takeIf { c ->
                runCatching { context.contentResolver.openInputStream(c)!!.use { it.read() } }.isSuccess
            }
            copy != null
        }
        assertEquals(1, copies().size)
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, copy!!)) { d, _, _ ->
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
    fun removeCopies() {
        // Stop the viewer's asynchronous tile reads before deleting the image it is displaying.
        compose.activityRule.scenario.close()
        copies().forEach { context.contentResolver.delete(it, null, null) }
        fixtureToRestore?.let { bytes ->
            context.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) }
            original = bytes
        }
    }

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
