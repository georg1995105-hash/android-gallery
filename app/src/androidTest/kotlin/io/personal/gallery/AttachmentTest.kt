package io.personal.gallery

import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class AttachmentTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val uri = Uri.parse("content://example.test/opaque/13072")

    @Suppress("DEPRECATION")
    private fun resolves(intent: Intent): Boolean {
        val pm = context.packageManager
        val match = pm.resolveActivity(intent.setPackage(context.packageName), PackageManager.MATCH_DEFAULT_ONLY)
            ?: return false
        assertTrue(
            match.activityInfo.name in setOf(AttachmentActivity::class.java.name, "io.personal.gallery.NamedMediaAttachment"),
        )
        assertTrue(match.activityInfo.exported)
        assertNotNull(match.loadIcon(pm))
        return true
    }

    @Test
    fun chooserMatchesPhotosAndVideosButNotArbitraryDocuments() {
        val supported = listOf(
            "image/jpeg", "image/png", "image/webp", "image/avif", "image/heic", "image/*",
            "video/mp4", "video/quicktime", "video/webm", "video/x-matroska", "video/*",
        )
        for (type in supported) {
            assertTrue(type, resolves(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)))
            assertTrue(type, resolves(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)))
        }
        for (type in listOf("application/octet-stream", "application/pdf", "application/zip", "text/plain", "audio/mpeg")) {
            assertFalse(type, resolves(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)))
            assertFalse(type, resolves(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)))
        }
        assertFalse(resolves(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")))
    }

    @Test
    fun genericViewUsesAnActualMediaSuffixOnAndroid12OrNewer() {
        for (file in listOf("image.jpg", "file.with.dots.JPG", "clip.mp4", "clip.MOV")) {
            for (type in listOf("application/octet-stream", "text/plain", null)) {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri.buildUpon().appendPath(file).build(), type)
                assertEquals("$file $type", Build.VERSION.SDK_INT >= 31, resolves(view))
            }
        }
        for (file in listOf("zip.zip", "img.jpg.zip", "clip.mp4.pdf", "payload", "picture.jpg/child")) {
            for (type in listOf("application/octet-stream", "text/plain", null)) {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri.buildUpon().appendEncodedPath(file).build(), type)
                assertFalse("$file $type", resolves(view))
            }
        }
        val photo = uri.buildUpon().appendPath("image.jpg").build()
        assertFalse(resolves(Intent(Intent.ACTION_VIEW).setDataAndType(photo, "application/pdf")))
        assertFalse(resolves(Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, photo)))
    }

    @Test
    fun acceptsOneContentUriFromViewStreamOrClip() {
        assertEquals(uri, Intent(Intent.ACTION_VIEW, uri).attachmentUri())
        assertEquals(uri, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri).attachmentUri())
        val clip = Intent(Intent.ACTION_SEND).apply { clipData = ClipData.newRawUri("test", uri) }
        assertEquals(uri, clip.attachmentUri())
        clip.clipData!!.addItem(ClipData.Item(uri))
        assertNull(clip.attachmentUri())
    }

    @Test
    fun noPathsNetworkOrUnexpectedActions() {
        assertNull(Intent(Intent.ACTION_EDIT, uri).attachmentUri())
        assertNull(Intent(Intent.ACTION_SEND).attachmentUri())
        assertNull(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, "not a URI").attachmentUri())
        for (value in listOf("file:///data/not-a-photo.jpg", "https://example.test/a.jpg", "content:///bad")) {
            val invalid = Uri.parse(value)
            assertNull(Intent(Intent.ACTION_VIEW, invalid).attachmentUri())
            assertNull(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, invalid).attachmentUri())
            if (invalid.scheme != "content") {
                assertFalse(resolves(Intent(Intent.ACTION_VIEW).setDataAndType(invalid, "image/jpeg")))
            }
        }
    }

    @Test
    fun manualOpenChecksBytesAndLeavesSourceIntact() {
        val image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val png = java.io.ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        checkDocument(png.toByteArray(), "attachment_photo")
        checkDocument("%PDF-1.6".toByteArray(), "attachment_error")
    }

    @Test
    fun manualOpenAndTypedViewDecodeVideoFramesWithoutChangingTheFile() {
        val video = InstrumentationRegistry.getInstrumentation().context.assets.open("attachments/synthetic.mp4").use { it.readBytes() }
        checkDocument(video, "attachment_video_frame")
        checkDocument(video, "attachment_video_frame", "video/mp4")
    }

    // Тестируем ровно тот Intent, который получает viewer после выбора файла в системном проводнике.
    private fun checkDocument(bytes: ByteArray, expectedTag: String, type: String? = null) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "gallery-test-${System.nanoTime()}.bin")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val document = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(document)).use { it.write(bytes) }
            val intent = AttachmentActivity.forDocument(context, document)
            if (type != null) intent.setDataAndType(document, type)
            ActivityScenario.launch<AttachmentActivity>(intent).use {
                compose.waitUntil(60_000) {
                    compose.onAllNodesWithTag(expectedTag).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag(expectedTag).assertIsDisplayed()
            }
            assertTrue(checkNotNull(resolver.openInputStream(document)).use { bytes.contentEquals(it.readBytes()) })
        } finally {
            resolver.delete(document, null, null)
        }
    }
}
