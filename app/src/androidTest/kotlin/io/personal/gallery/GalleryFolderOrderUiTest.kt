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
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag(tag).assertIsDisplayed()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("folder_sort_smart").performClick()
            compose.onNodeWithTag("tab_photos").performClick()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("sort_smart").assertDoesNotExist()
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.activityRule.scenario.recreate()
            compose.onNodeWithTag("tab_folders").performClick()
            compose.onNodeWithTag("menu").performClick()
            compose.onNodeWithTag("folder_sort_date").assertExists()
            assertTrue(SettingsStore(context).smartFolders.value)
            assertEquals(previousFiles, SettingsStore(context).fileOrder("library"))
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            val docs = hasTestTag("content_album_documents")
            compose.onNodeWithTag("folders_grid").performScrollToNode(docs)
            compose.onNodeWithTag("content_album_documents").assertIsDisplayed().performClick()
            compose.onNodeWithText("Документы").assertIsDisplayed()
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithTag("folders_grid").assertExists()
        } finally {
            SettingsStore(context).apply { setSmartFolders(previous); setFileOrder("library", previousFiles) }
            inserted.forEach { resolver.delete(it, null, null) }
        }
    }
}
