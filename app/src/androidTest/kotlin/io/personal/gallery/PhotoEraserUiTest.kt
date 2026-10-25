package io.personal.gallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.AfterClass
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
        val id = android.content.ContentUris.parseId(uri)
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("media_$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media_$id").performClick()
        compose.onNodeWithTag("viewer_edit").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor_canvas").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Убрать").performScrollTo().performClick()
        compose.onNodeWithTag("editor_canvas").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        compose.onNodeWithTag("remove_apply").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Отменить", useUnmergedTree = true).performClick()
        compose.waitUntil(90_000) { compose.onAllNodesWithTag("remove_progress").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("remove_apply").assertIsEnabled()
        // Если отменённый результат попал в историю, появится диалог выхода с потерей правок.
        compose.onNodeWithTag("editor_cancel").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("photo_editor").fetchSemanticsNodes().isEmpty() }
        assertArrayEquals(original, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/PhotoEraserUiTest/"), null)!!.use {
            org.junit.Assert.assertEquals("Отмена создала копию", 1, it.count)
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
            context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            original = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        }

        @JvmStatic @AfterClass
        fun cleanup() { if (::uri.isInitialized) context.contentResolver.delete(uri, null, null) }
    }
}
