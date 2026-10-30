package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.personal.gallery.ui.settings.SettingsScreen
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.data.inpaint.CloudKeyStore
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.RemoteEraser
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.random.Random

/**
 * Облачный ластик без сети и ключа: подставной сервис проверяет, что уходит (фрагмент и маска одного размера,
 * кратные 16, белое — объект) и как результат накладывается (полная замена, вычитание общего сдвига цвета).
 */
@RunWith(AndroidJUnit4::class)
class CloudEraserTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = "Pictures/CloudEraserTest/"

    @After fun cleanup() {
        compose.activityRule.scenario.close()
        CloudKeyStore.clear(testContext)
        deleteFolder(folder)
    }

    private fun photo(): Pair<Bitmap, ByteArray> {
        val random = Random(5)
        val px = IntArray(800 * 600) { val v = 140 + random.nextInt(-5, 6); Color.rgb(v, v, v) }
        val image = Bitmap.createBitmap(px, 800, 600, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        Canvas(image).drawRect(330f, 270f, 470f, 330f, Paint().apply { color = Color.rgb(30, 20, 90) })
        return image to ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test fun cloudResultReplacesSelectionAndCompensatesColourShift() {
        val (image, bytes) = photo()
        val (item, uri) = publishFixture(bytes, "cloud_${System.nanoTime()}.png", "image/png", folder, 800, 600)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        var calls = 0
        val fake = object : RemoteEraser {
            override fun erase(image: Bitmap, mask: Bitmap, isCancelled: () -> Boolean): Bitmap {
                calls++
                assertEquals(image.width, mask.width)
                assertEquals(image.height, mask.height)
                assertEquals(0, image.width % 16)
                assertEquals(0, image.height % 16)
                val out = image.copy(Bitmap.Config.ARGB_8888, true)
                var white = 0
                for (y in 0 until out.height) for (x in 0 until out.width) {
                    val hole = Color.red(mask.getPixel(x, y)) > 127
                    if (hole) white++
                    // The service fills the hole with background and shifts the whole frame by +12 levels.
                    val v = if (hole) 140 else Color.red(out.getPixel(x, y))
                    out.setPixel(x, y, Color.rgb(minOf(255, v + 12), minOf(255, v + 12), minOf(255, v + 12)))
                }
                assertTrue("Mask is empty", white > 0)
                return out
            }
        }
        val stroke = MaskStroke(listOf(NPoint(340 / 800f, 300 / 600f), NPoint(460 / 800f, 300 / 600f)), 80f / 800, false)
        LamaInpainter(testContext).use { model ->
            val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), listOf(stroke), model, fake)
            assertEquals(1, calls)
            // Without added texture the comparison measures only the cloud result and the colour correction.
            val out = PhotoRenderer.composite(image.copy(Bitmap.Config.ARGB_8888, true), listOf(result.annotation.copy(grainAmount = 0f)), 800, 600,
                scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch))
            var maximum = 0
            for (y in 270 until 330) for (x in 330 until 470) maximum = maxOf(maximum, abs(Color.red(out.getPixel(x, y)) - 140))
            assertTrue("Object or colour shift remained: $maximum", maximum <= 3)
            // Far from the selection nothing changes.
            for (y in 0 until 600 step 3) for (x in 0 until 800 step 3) {
                if (x in 260..540 && y in 200..400) continue
                assertEquals("Changed far pixel $x,$y", image.getPixel(x, y), out.getPixel(x, y))
            }
            result.patch.recycle(); out.recycle()
        }
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        image.recycle(); source.preview.recycle()
    }

    /** Without a key the eraser has no «Облако» button; the key is entered in Settings, then the button appears. */
    @Test fun cloudIsHiddenWithoutKeyAndConfiguredInSettings() {
        CloudKeyStore.clear(testContext)
        val (image, bytes) = photo()
        image.recycle()
        val (item, _) = publishFixture(bytes, "cloud_ui_${System.nanoTime()}.png", "image/png", folder, 800, 600)
        var screen by mutableStateOf("editor")
        compose.setContent {
            EditorHost {
                key(screen) {
                    if (screen == "settings") SettingsScreen(onBack = {}, onOpenDiagnostics = {}) else PhotoEditorScreen(item) {}
                }
            }
        }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("tool_Убрать").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Убрать").performScrollTo().performClick()
        compose.onNodeWithTag("remove_auto").assertExists()
        compose.onNodeWithTag("remove_cloud").assertDoesNotExist()

        screen = "settings"
        compose.waitForIdle()
        compose.onNodeWithTag("settings_cloud").performScrollTo().performClick()
        compose.onNodeWithTag("cloud_key_field").performTextInput("test-key-not-real")
        compose.onNodeWithTag("cloud_key_save").performClick()
        compose.onNodeWithTag("settings_cloud_state", useUnmergedTree = true).assertTextContains("Ключ сохранён", substring = true)
        assertEquals("test-key-not-real", CloudKeyStore.load(testContext))
        assertFalse("Saving the key must not switch the eraser to the paid cloud", CloudKeyStore.enabled(testContext))

        screen = "editor"
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("tool_Убрать").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Убрать").performScrollTo().performClick()
        compose.onNodeWithTag("remove_cloud").performClick()
        compose.onNodeWithTag("remove_cloud").assertIsSelected()
        compose.onNodeWithTag("remove_mode_hint").assertTextContains("Облако", substring = true)
        assertTrue(CloudKeyStore.enabled(testContext))
        compose.onNodeWithTag("remove_cloud").performClick()
        assertFalse(CloudKeyStore.enabled(testContext))
        assertTrue(CloudKeyStore.hasKey(testContext))
        CloudKeyStore.clear(testContext)
    }
}
