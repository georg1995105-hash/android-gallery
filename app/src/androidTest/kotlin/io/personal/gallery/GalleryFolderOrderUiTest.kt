package io.personal.gallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.core.SizeOrder
import io.personal.gallery.data.SettingsStore
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class GalleryFolderOrderUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    private fun systemBack() {
        // A DropdownMenu owns a separate Android PopupWindow. Calling Activity's dispatcher
        // directly bypasses that window and can finish MainActivity instead of closing the menu.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun assertReturnedToFolder(expectedTitle: String) {
        // Input dispatch can complete before the next Compose frame and subtree attachment.
        // Wait for this physical folder, not simply any screen that contains a Documents card.
        fun tag(s: String) = compose.onAllNodesWithTag(s).fetchSemanticsNodes().isNotEmpty()
        fun title(s: String) = compose.onAllNodesWithText(s).fetchSemanticsNodes().isNotEmpty()
        try {
            compose.waitUntil(5_000) {
                title(expectedTitle) && tag("media_grid") && tag("content_album_documents") && !tag("folders_grid")
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "Back did not restore expected folder: title=" + title(expectedTitle) +
                    ", media_grid=" + tag("media_grid") + ", overview=" + tag("folders_grid") +
                    ", face_page=" + title("Группировать фото") + ", album_card=" + tag("content_album_documents"),
                e,
            )
        }
        compose.onNodeWithTag("content_album_documents").assertIsDisplayed()
    }

    // Isolated QA only; cleanup is by the exact URIs just inserted, never by folder or a broad query.
    @Test fun folderReturnsToScrolledPositionAndSmartChoicesSurviveRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val prefix = "FolderOrderQA_" + System.nanoTime() + "_"
        val image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val data = ByteArrayOutputStream().use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
        image.recycle()
        val inserted = mutableListOf<Uri>()
        val now = System.currentTimeMillis()
        val settings = SettingsStore(context)
        val previous = settings.smartFolders.value
        val previousFiles = settings.fileOrder("library")
        try {
            for (i in 0 until 36) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "fixture.png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/${prefix}$i/")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.Images.ImageColumns.DATE_TAKEN, now - i * 86_400_000L)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
                inserted.add(uri)
                requireNotNull(resolver.openOutputStream(uri)).use { it.write(data) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            compose.onNodeWithTag("tab_folders").performClick()
            compose.waitUntil(20_000) {
                compose.onAllNodesWithTag("folders_grid").fetchSemanticsNodes().isNotEmpty()
            }
            if (previous) {
                compose.onNodeWithTag("menu").performClick()
                compose.onNodeWithTag("folder_sort_date").performClick()
            }
            val tag = "folder_${prefix}35"
            // Wait for the repository's complete, asynchronous MediaStore refresh, not just "grid exists".
            compose.waitUntil(30_000) {
                val app = context.applicationContext as GalleryApp
                app.container.media.library.value.folders.any { it.name == "${prefix}35" }
            }
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
            compose.onNodeWithTag("media_grid").assertExists()
            compose.onNodeWithTag("content_album_face_groups").assertIsDisplayed().performClick()
            compose.onNodeWithText("Группировать фото").assertIsDisplayed()
            systemBack()
            assertReturnedToFolder("${prefix}35")
            systemBack()
            compose.onNodeWithTag(tag).assertIsDisplayed()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("folder_sort_smart").performClick()
            compose.onNodeWithTag("tab_photos").performClick()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("sort_smart").assertDoesNotExist()
            systemBack()
            compose.onNodeWithTag("media_grid").assertExists()
            compose.onNodeWithTag("sort_largest").assertDoesNotExist()
            assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, compose.activityRule.scenario.state)
            compose.activityRule.scenario.recreate()
            compose.onNodeWithTag("tab_folders").performClick()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("folder_sort_date").assertExists()
            assertTrue(SettingsStore(context).smartFolders.value)
            assertEquals(previousFiles, SettingsStore(context).fileOrder("library"))
            systemBack()
            val docs = hasTestTag("content_album_documents")
            compose.onNodeWithTag("folders_grid").performScrollToNode(docs)
            compose.onNodeWithTag("content_album_documents").assertIsDisplayed().performClick()
            compose.onNodeWithText("Документы").assertIsDisplayed()
            systemBack()
            compose.onNodeWithTag("folders_grid").assertExists()
        } finally {
            SettingsStore(context).apply { setSmartFolders(previous); setFileOrder("library", previousFiles) }
            inserted.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test fun documentsAreDetectedByContentAndScopedWithoutMovingOriginals() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = ctx.contentResolver
        val app = ctx.applicationContext as GalleryApp
        assertTrue("This acceptance requires the packaged offline model",
            io.personal.gallery.data.smart.SmartAssets.searchAvailable(ctx))
        val root = "DocsQA_" + System.nanoTime()
        val pathA = "Pictures/" + root + "a/"
        val pathB = "Pictures/" + root + "b/"
        val inserted = mutableListOf<Uri>()
        fun store(bytes: ByteArray, path: String, name: String): Uri {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
            inserted.add(uri)
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        }
        try {
            val bmp = Bitmap.createBitmap(1100, 700, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            canvas.drawColor(android.graphics.Color.rgb(248,246,240))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.DKGRAY; textSize = 40f; typeface = android.graphics.Typeface.SERIF
            }
            listOf("Договор аренды квартиры", "Счёт на оплату № 1452", "Сумма: 25000", "Подпись сторон")
                .forEachIndexed { index, text -> canvas.drawText(text, 60f, 110f + index * 80f, paint) }
            val paper = ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, out); out.toByteArray() }
            bmp.recycle()
            val cat = InstrumentationRegistry.getInstrumentation().context.assets.open("photos/chelsea.jpg").use { it.readBytes() }
            val docA = store(paper, pathA, "IMG_1.jpg"); val catA = store(cat, pathA, "document.jpg")
            val docB = store(paper, pathB, "IMG_2.jpg")
            val a = android.content.ContentUris.parseId(docA); val b = android.content.ContentUris.parseId(docB)
            val c = android.content.ContentUris.parseId(catA)
            app.container.media.requestRefresh()
            compose.waitUntil(30_000) { listOf(a,b,c).all { it in app.container.media.library.value.byId } }
            compose.onNodeWithTag("tab_folders").performClick()
            val folder = "folder_" + root + "a"
            compose.onNodeWithTag("folders_grid").performScrollToNode(hasTestTag(folder))
            compose.onNodeWithTag(folder).performClick()
            compose.onNodeWithTag("content_album_documents").performClick()
            compose.waitUntil(150_000) {
                val ix = app.container.searchIndex
                !ix.state.value.running && listOf(a,b,c).all { ix.isIndexed(it) } &&
                    compose.onAllNodesWithTag("media_" + a).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("media_" + a).assertIsDisplayed()
            compose.onNodeWithTag("media_" + b).assertDoesNotExist()
            compose.onNodeWithTag("media_" + c).assertDoesNotExist()
            for ((uri, path) in listOf(docA to pathA, docB to pathB, catA to pathA)) {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!.use {
                    assertTrue(it.moveToFirst()); assertEquals(path, it.getString(0))
                }
            }
            systemBack()
            assertReturnedToFolder(root + "a")
        } finally { inserted.forEach { resolver.delete(it, null, null) } }
    }
}
