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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoEditorStateKey
import io.personal.gallery.ui.editor.photo.PhotoFrameKey
import io.personal.gallery.ui.editor.photo.PhotoRenderedStateKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/** Ползунок «Размытие» холста: 0 — фон чёткий, дальше размытие плавно растёт; копия повторяет предпросмотр. */
@RunWith(AndroidJUnit4::class)
class PhotoCanvasBlurUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var item: MediaItem
    private var closed = false

    @Before
    fun fixture() {
        deleteFolder(FOLDER)
        // Чёрно-белые вертикальные полосы: по контрасту фона видно, насколько он размыт.
        val w = 600
        val h = 400
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) for (x in 0 until w) bitmap.setPixel(x, y, if (x / 12 % 2 == 0) Color.BLACK else Color.WHITE)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        item = publishFixture(bytes, "stripes_${System.nanoTime()}.png", "image/png", FOLDER, w, h).first
        compose.setContent { EditorHost { PhotoEditorScreen(item) { closed = true } } }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("editor_preview").fetchSemanticsNodes().any {
                it.config[PhotoRenderedStateKey] == PhotoEditState()
            }
        }
    }

    @After
    fun cleanup() = deleteFolder(FOLDER)

    private fun state(): PhotoEditState = compose.onNodeWithTag("photo_editor").fetchSemanticsNode().config[PhotoEditorStateKey]

    /** Контраст фона: СКО яркости по строке у верхнего края кадра (там только фон). */
    private fun previewContrast(): Double {
        val node = compose.onNodeWithTag("editor_preview")
        val f = node.fetchSemanticsNode().let { it.config[PhotoFrameKey].translate(-it.boundsInRoot.topLeft) }
        val pixels = node.captureToImage().toPixelMap()
        val y = (f.top + f.height * 0.04f).toInt().coerceIn(0, pixels.height - 1)
        val x0 = (f.left + f.width * 0.05f).toInt().coerceIn(0, pixels.width - 1)
        val x1 = (f.left + f.width * 0.95f).toInt().coerceIn(x0 + 1, pixels.width)
        return contrast((x0 until x1).map { pixels[it, y].toArgb() })
    }

    private fun contrast(row: List<Int>): Double {
        val l = row.map { (Color.red(it) + Color.green(it) + Color.blue(it)) / 3.0 }
        val mean = l.average()
        return sqrt(l.sumOf { (it - mean) * (it - mean) } / l.size)
    }

    private fun setBlur(value: Float): Double {
        compose.onNodeWithTag("canvas_blur").performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        assertEquals("Сила размытия", value, state().canvas.blur, 0.01f)
        compose.waitForIdle()
        return previewContrast()
    }

    @Test
    fun blurSliderGoesFromSharpToStrongAndCopyMatches() {
        compose.onNodeWithTag("tool_Холст").performScrollTo().performClick()
        compose.onNodeWithText("9:16").performClick()
        assertEquals(CanvasAspect.R9_16, state().canvas.aspect)
        compose.onNodeWithTag("canvas_scale").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        assertEquals(0.5f, state().canvas.scale, 0.01f)

        val levels = listOf(0f, 0.15f, 0.5f, 1f)
        val contrasts = levels.map { setBlur(it) }
        Log.i(TAG, "contrast by blur $levels: $contrasts")
        assertTrue("Сила 0 — фон должен быть чётким: $contrasts", contrasts[0] > 80)
        assertTrue("Слабое размытие сохраняет полосы: $contrasts", contrasts[1] > 40)
        assertTrue("Размытие не растёт с ползунком: $contrasts", contrasts.zipWithNext().all { (a, b) -> b <= a + 3 })
        assertTrue("Середина заметно мягче нуля: $contrasts", contrasts[2] < contrasts[0] * 0.75)
        assertTrue("Сила 1 — полосы полностью размыты: $contrasts", contrasts[3] < 12)

        // Сила 0 в сохранённой копии: фон такой же чёткий, как на экране.
        setBlur(0f)
        compose.onNodeWithTag("editor_save").performClick()
        compose.onNodeWithTag("export_confirm").performClick()
        compose.waitUntil(30_000) { closed }
        val copy = copies().single()
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(testContext.contentResolver, copy)) { dec, _, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        logShot("photo_canvas_sharp_saved", decoded)
        val y = decoded.height / 25
        val saved = contrast((decoded.width / 20 until decoded.width * 19 / 20).map { decoded.getPixel(it, y) })
        decoded.recycle()
        Log.i(TAG, "saved contrast at blur 0: $saved")
        assertTrue("Фон копии размыт при силе 0: $saved", saved > 80)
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
        const val TAG = "PhotoCanvasBlurUiTest"
        const val FOLDER = "Pictures/PhotoCanvasBlurUiTest/"
    }
}
