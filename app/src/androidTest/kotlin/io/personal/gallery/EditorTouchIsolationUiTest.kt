package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.Collections
import kotlin.math.min

/**
 * Редактор — самостоятельный слой: касания в его полях и промежутках панелей не доходят до сетки,
 * меню и вкладок галереи под ним; системный «Назад» не теряет черновик маски, а мазок от края фото
 * не превращается в «Назад».
 *
 * Класс включает жестовую навигацию на время своих тестов (как на vivo) и возвращает прежнюю.
 * Системные свайпы вводятся через UiAutomation и проходят обработчик жестов SystemUI;
 * касания Compose-теста идут прямо в окно и проверяют только раскладку обработчиков приложения.
 */
@RunWith(AndroidJUnit4::class)
class EditorTouchIsolationUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun startOnPhotosTab() {
        compose.onNodeWithTag("tab_photos").performClick()
    }

    @Test
    fun editorMarginsAndPanelGapsDoNotReachGalleryUnderneath() {
        openEditor()
        tool("Обрезка")
        val width = windowWidth()
        val save = bounds("editor_save")
        val canvas = bounds("editor_canvas")
        val toolsTop = bounds("tool_Обрезка").top
        val points = buildList {
            // Справа от «Сохранить» под редактором лежит меню ⋮ галереи.
            add("справа от «Сохранить»" to Offset(width - px(6.dp), save.center.y))
            var y = canvas.top
            while (y < canvas.bottom) {
                add("поле слева от фото" to Offset(canvas.left / 2, y))
                add("поле справа от фото" to Offset((canvas.right + width) / 2, y))
                y += px(24.dp)
            }
            for (i in 1..9) {
                add("поле над фото" to Offset(width * i / 10f, canvas.top - px(6.dp)))
                add("поле под фото" to Offset(width * i / 10f, canvas.bottom + px(6.dp)))
            }
            y = canvas.bottom + px(16.dp)
            while (y < toolsTop - px(4.dp)) {
                add("край панели слева" to Offset(px(6.dp), y))
                add("край панели справа" to Offset(width - px(6.dp), y))
                y += px(16.dp)
            }
        }
        for ((where, p) in points) {
            compose.onNodeWithTag("photo_editor").performTouchInput { click(p) }
            compose.mainClock.advanceTimeBy(400)
            assertEditorIsolated("касание: $where $p")
        }
        // Удержание с протягиванием в поле: под ним — выбор ячеек сетки.
        compose.mainClock.autoAdvance = false
        val start = Offset(canvas.left / 2, canvas.top + canvas.height * .3f)
        compose.onNodeWithTag("photo_editor").performTouchInput { down(start) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("photo_editor").performTouchInput {
            for (i in 1..10) moveTo(start + Offset(0f, canvas.height * .05f * i))
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("photo_editor").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        assertEditorIsolated("удержание и протягивание в поле слева от фото")
        assertEquals(PhotoEditState(), state())

        // Выход возвращает к тому же фото в просмотре, а галерея осталась как была.
        back()
        compose.waitUntil(10_000) { exists("viewer") }
        compose.onNodeWithTag("photo_$targetId").assertIsDisplayed()
        back()
        compose.waitUntil(10_000) { !exists("viewer") }
        assertEquals("Под редактором включился выбор", 0, count("selection_count"))
        compose.onNodeWithTag("tab_photos").assertIsSelected()
    }

    @Test
    fun maskStrokeCancelledBySystemIsNotCommitted() {
        openEditor()
        tool("Убрать")
        dot(Offset(0f, 0f))
        val masked = state()
        compose.onNodeWithTag("editor_canvas").performTouchInput {
            // В долях стороны фото: на широком холсте планшета мазок тоже начинается на снимке.
            val side = min(width, height).toFloat()
            val from = center + Offset(-side * .2f, side * .1f)
            down(from)
            for (i in 1..8) moveTo(from + Offset(side * .05f * i, 0f), delayMillis = 20)
            // Так Android отбирает касание у окна, когда распознал системный жест.
            cancel()
        }
        compose.waitForIdle()
        assertEquals("Отменённый системой жест записан как мазок маски", masked, state())
        dot(Offset(.1f, 0f))
        assertEquals(masked.maskStrokes.size + 1, state().maskStrokes.size)
    }

    @Test
    fun backWithMaskDraftAsksBeforeDiscarding() {
        openEditor()
        tool("Убрать")
        dot(Offset(0f, 0f))
        val masked = state()
        back()
        assertTrue("«Назад» закрыл редактор и потерял черновик маски", exists("photo_editor"))
        compose.onNodeWithText("Выйти без сохранения?").assertExists()
        compose.onNodeWithText("Остаться").performClick()
        assertEquals(masked, state())
        compose.onNodeWithTag("editor_cancel").performClick()
        compose.onNodeWithText("Выйти").performClick()
        compose.waitUntil(10_000) { !exists("photo_editor") && exists("viewer") }
        assertArrayEquals(original, context.contentResolver.openInputStream(targetUri)!!.use { it.readBytes() })
    }

    @Test
    fun strokeFromPhotoEdgeDrawsInsteadOfSystemBack() {
        val insets = requireGestureNavigation()
        openEditor()
        tool("Убрать")
        dot(Offset(0f, 0f))
        val masked = state()
        // После включения жестовой навигации отступы окна приходят в композицию не сразу.
        pollUntil(10_000) {
            val c = boundsInWindow("editor_canvas")
            c.left >= insets.left && c.right <= windowWidth() - insets.right
        }
        val canvas = boundsInWindow("editor_canvas")
        val width = windowWidth()
        val side = min(canvas.width, canvas.height)
        val imageLeft = canvas.left + (canvas.width - side) / 2
        val y = canvas.center.y
        val diag = systemSwipe(Offset(imageLeft + 3f, y), Offset(imageLeft + side * .4f, y)) +
            " canvas=$canvas insets=$insets"
        assertTrue("Мазок от края фото закрыл редактор как «Назад»: $diag", exists("photo_editor"))
        assertEquals("Мазок от края фото вызвал «Назад»: $diag", 0, dialogCount())
        assertEquals("Мазок от края фото не записан: $diag", masked.maskStrokes.size + 1, state().maskStrokes.size)
        assertTrue("Холст заходит в зону «Назад» слева: canvas=$canvas insets=$insets", canvas.left >= insets.left)
        assertTrue("Холст заходит в зону «Назад» справа: canvas=$canvas insets=$insets width=$width",
            canvas.right <= width - insets.right)
    }

    @Test
    fun systemBackFromScreenEdgeKeepsMaskDraftBehindConfirmation() {
        requireGestureNavigation()
        openEditor()
        tool("Убрать")
        dot(Offset(0f, 0f))
        val masked = state()
        val y = boundsInWindow("editor_canvas").center.y
        val diag = systemSwipe(Offset(1f, y), Offset(windowWidth() * .5f, y))
        val reacted = pollUntil(5_000) { dialogCount() > 0 || !exists("photo_editor") }
        assertTrue("Системный «Назад» не сработал: $diag", reacted)
        assertTrue("Системный «Назад» закрыл редактор и потерял черновик маски: $diag", exists("photo_editor"))
        compose.onNodeWithText("Остаться").performClick()
        assertEquals(masked, state())
    }

    @Test
    fun viewerEdgeTapsStayInViewer() {
        openViewer()
        val viewer = bounds("viewer")
        for (i in 3..7) {
            for (x in listOf(px(6.dp), viewer.width - px(6.dp))) {
                val p = Offset(x, viewer.height * i / 10f)
                compose.onNodeWithTag("viewer").performTouchInput { click(p) }
                compose.mainClock.advanceTimeBy(400)
                compose.onNodeWithTag("photo_$targetId").assertIsDisplayed()
                assertEquals("Касание в $p открыло меню галереи", 0, count("menu_settings"))
            }
        }
        back()
        compose.waitUntil(10_000) { !exists("viewer") }
        assertEquals("Под просмотром включился выбор", 0, count("selection_count"))
        compose.onNodeWithTag("tab_photos").assertIsSelected()
    }

    private fun assertEditorIsolated(after: String) {
        assertEquals("Меню галереи открылось — $after", 0, count("menu_settings"))
        assertEquals("Поверх редактора открылся просмотр — $after", 0, count("viewer"))
        assertEquals("Редактор закрыт — $after", 1, count("photo_editor"))
        assertEquals("Изменилась правка — $after", PhotoEditState(), state())
    }

    private fun openViewer() {
        compose.waitUntil(30_000) { exists("media_$targetId") }
        compose.onNodeWithTag("media_$targetId").performClick()
        compose.waitUntil(10_000) { exists("viewer") }
    }

    private fun openEditor() {
        openViewer()
        compose.onNodeWithTag("viewer_edit").performClick()
        waitRendered(PhotoEditState())
    }

    private fun tool(label: String, auto: Boolean = false) {
        compose.onNodeWithTag("tool_$label").performScrollTo().performClick()
        if (label == "Убрать" && !auto) compose.manualMask()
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

    /** Точка маски: [shift] — смещение от центра холста в долях его меньшей стороны. */
    private fun dot(shift: Offset) = compose.onNodeWithTag("editor_canvas").performTouchInput {
        val side = min(width, height).toFloat()
        click(center + shift * side)
    }

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]
    private fun count(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size
    private fun exists(tag: String) = count(tag) > 0
    private fun dialogCount() = compose.onAllNodesWithText("Выйти без сохранения?").fetchSemanticsNodes().size
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun boundsInWindow(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
    private fun px(value: Dp): Float = with(compose.density) { value.toPx() }
    private fun windowWidth(): Float = compose.runOnUiThread { compose.activity.window.decorView.width.toFloat() }

    private fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    /** После системного жеста событие «Назад» приходит асинхронно — даём ему время проявиться. */
    private fun settle() {
        Thread.sleep(1_500)
        compose.waitForIdle()
    }

    private fun gestureInsets(): Insets = compose.runOnUiThread {
        compose.activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemGestures()) ?: Insets.NONE
    }

    private fun requireGestureNavigation(): Insets {
        var insets = gestureInsets()
        val ready = pollUntil(20_000) {
            insets = gestureInsets()
            insets.left > 0 && insets.right > 0
        }
        assertTrue("Жестовая навигация не включилась: insets=$insets, mode=${shell("settings get secure navigation_mode")}", ready)
        ensureAppFocused()
        return insets
    }

    private fun focusedWindow(): String =
        shell("dumpsys window").lineSequence().map { it.trim() }.firstOrNull { it.startsWith("mCurrentFocus") } ?: "?"

    /**
     * После смены режима навигации эмулятор CI иногда показывает диалог ANR лаунчера или системы:
     * он забирает системный ввод. Закрываем его и ждём фокуса окна приложения.
     */
    private fun ensureAppFocused() {
        val app = context.packageName
        val focused = pollUntil(30_000) {
            val focus = focusedWindow()
            if ("Not Responding" in focus) shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
            app in focus
        }
        assertTrue("Окно приложения не в фокусе: ${focusedWindow()}", focused)
    }

    /**
     * Свайп через системный ввод (как пальцем): его видит обработчик жеста «Назад» SystemUI.
     * Возвращает диагностику: окно в фокусе и события, дошедшие до окна приложения (CANCEL — система забрала жест).
     */
    private fun systemSwipe(from: Offset, to: Offset, steps: Int = 20): String {
        ensureAppFocused()
        val focus = focusedWindow()
        val received = Collections.synchronizedList(mutableListOf<String>())
        var restore: () -> Unit = {}
        val origin = compose.runOnUiThread {
            val window = compose.activity.window
            val original = window.callback
            window.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java),
                InvocationHandler { _, method, args ->
                    if (method.name == "dispatchTouchEvent") {
                        val e = args!![0] as MotionEvent
                        received += "${MotionEvent.actionToString(e.actionMasked)}@${e.x.toInt()}"
                    }
                    if (args == null) method.invoke(original) else method.invoke(original, *args)
                }) as Window.Callback
            restore = { window.callback = original }
            IntArray(2).also { window.decorView.getLocationOnScreen(it) }
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, p: Offset) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, origin[0] + p.x, origin[1] + p.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("Событие не введено: $event", automation.injectInputEvent(event, true))
            event.recycle()
        }
        try {
            send(MotionEvent.ACTION_DOWN, from)
            for (i in 1..steps) {
                Thread.sleep(12)
                send(MotionEvent.ACTION_MOVE, from + (to - from) * (i / steps.toFloat()))
            }
            send(MotionEvent.ACTION_UP, to)
            settle()
        } finally {
            compose.runOnUiThread { restore() }
        }
        val events = synchronized(received) { received.toList() }
        val diag = "focus=[$focus] origin=${origin.toList()} $from→$to window получило ${events.size}: " +
            "${events.take(2)}…${events.takeLast(2)}"
        Log.i(TAG, diag)
        return diag
    }

    companion object {
        private const val TAG = "EditorTouchIsolationUiTest"
        private const val FOLDER = "Pictures/EditorTouchIsolationUiTest/"
        private const val FILLERS = 60
        private const val GESTURAL = "com.android.internal.systemui.navbar.gestural"
        private val NAV_OVERLAYS = mapOf(
            "0" to "com.android.internal.systemui.navbar.threebutton",
            "1" to "com.android.internal.systemui.navbar.twobutton",
            "2" to GESTURAL,
        )
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private lateinit var targetUri: Uri
        private var targetId = 0L
        private lateinit var original: ByteArray
        private var restoreNavMode: String? = null
        private var restoreHideErrorDialogs: String? = null

        private fun shell(command: String): String {
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }.trim()
        }

        private fun pollUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
            val end = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < end) {
                if (condition()) return true
                Thread.sleep(200)
            }
            return condition()
        }

        private fun switchNavigation(mode: String) {
            val overlay = NAV_OVERLAYS[mode] ?: return
            shell("cmd overlay enable-exclusive --category $overlay")
            pollUntil(30_000) { shell("settings get secure navigation_mode") == mode }
            // Новые отступы системных жестов доходят до процесса приложения после смены режима.
            Thread.sleep(3_000)
        }

        private fun insertPng(name: String, dateTaken: Long, bitmap: Bitmap): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.DATE_TAKEN, dateTaken)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }

        @JvmStatic @BeforeClass
        fun setUpClass() {
            deleteFixtures()
            // Сетка под редактором заполнена ячейками: любое просочившееся касание попадёт в фото.
            val now = System.currentTimeMillis()
            val filler = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            for (i in 0 until FILLERS) {
                filler.eraseColor(Color.HSVToColor(floatArrayOf((i * 37 % 360).toFloat(), .6f, .9f)))
                insertPng("touch_filler_$i.png", now - 60_000L - i * 1000L, filler)
            }
            filler.recycle()
            val target = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
            Canvas(target).drawRect(240f, 240f, 272f, 272f, Paint().apply { color = Color.BLACK })
            targetUri = insertPng("touch_target_${System.nanoTime()}.png", now, target)
            target.recycle()
            targetId = ContentUris.parseId(targetUri)
            original = context.contentResolver.openInputStream(targetUri)!!.use { it.readBytes() }

            // Диалоги ANR эмулятора не должны перехватывать ввод во время смены навигации и свайпов.
            restoreHideErrorDialogs = shell("settings get global hide_error_dialogs")
            shell("settings put global hide_error_dialogs 1")
            val mode = shell("settings get secure navigation_mode")
            if (mode != "2") {
                restoreNavMode = mode
                switchNavigation("2")
            }
        }

        private fun deleteFixtures() {
            context.contentResolver.delete(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(FOLDER))
        }

        @JvmStatic @AfterClass
        fun tearDownClass() {
            deleteFixtures()
            restoreNavMode?.let { switchNavigation(it) }
            restoreHideErrorDialogs?.let {
                if (it == "null") shell("settings delete global hide_error_dialogs") else shell("settings put global hide_error_dialogs $it")
            }
        }
    }
}
