package io.personal.gallery

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.MediaItem
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MediaOps
import io.personal.gallery.ui.common.rememberSystemRequestLauncher
import io.personal.gallery.ui.theme.GalleryTheme
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Редактор без галереи вокруг: те же зависимости, что в приложении. */
@Composable
internal fun EditorHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as GalleryApp).container
    val launcher = rememberSystemRequestLauncher()
    val scope = rememberCoroutineScope()
    val ops = remember { MediaOps(context, container, launcher, SnackbarHostState(), scope) }
    CompositionLocalProvider(LocalAppContainer provides container, LocalMediaOps provides ops) {
        GalleryTheme { content() }
    }
}

internal val testContext get() = InstrumentationRegistry.getInstrumentation().targetContext

/**
 * Ластик без автовыделения объекта: тесты кисти считают мазки и шаги отмены, асинхронный контур найденного
 * объекта им мешает. Автовыделение проверяют ObjectSegmenterTest и PhotoEraserUiTest отдельно.
 */
internal fun SemanticsNodeInteractionsProvider.manualMask() {
    val node = onAllNodesWithTag("remove_auto").fetchSemanticsNodes().firstOrNull() ?: return
    if (node.config.getOrNull(SemanticsProperties.Selected) == true) onNodeWithTag("remove_manual").performClick()
}

/** Публикует файл в MediaStore и возвращает элемент медиатеки, как его видит приложение. */
internal fun publishFixture(bytes: ByteArray, name: String, mime: String, folder: String, width: Int, height: Int, durationMs: Long = 0): Pair<MediaItem, Uri> {
    val video = mime.startsWith("video/")
    val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = testContext.contentResolver
    val uri = requireNotNull(resolver.insert(collection, values))
    resolver.openOutputStream(uri)!!.use { it.write(bytes) }
    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    val id = ContentUris.parseId(uri)
    val item = MediaItem(
        id = id, volume = MediaStore.VOLUME_EXTERNAL_PRIMARY, isVideo = video, mimeType = mime, displayName = name,
        sortTimeMs = System.currentTimeMillis(), dateSource = DateSource.TAKEN, dateModifiedSec = System.currentTimeMillis() / 1000,
        durationMs = durationMs, width = width, height = height, orientation = 0, sizeBytes = bytes.size.toLong(),
        bucketId = 0, bucketName = null, relativePath = folder,
    )
    return item to uri
}

internal fun deleteFolder(folder: String) {
    val resolver = testContext.contentResolver
    for (collection in listOf(
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
    )) runCatching { resolver.delete(collection, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(folder)) }
}

/**
 * Снимок экрана в журнал (logcat, тег UiShot): JPEG в base64 частями — облачный эмулятор не отдаёт файлы,
 * а журнал задания доступен. Только для визуальной проверки раскладки.
 */
internal fun logShot(name: String, bitmap: Bitmap, maxWidth: Int = 270) = runCatching {
    val k = minOf(1f, maxWidth.toFloat() / bitmap.width)
    val small = if (k < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * k).roundToInt(), (bitmap.height * k).roundToInt(), true) else bitmap
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 50, out)
    if (small !== bitmap) small.recycle()
    val data = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    val chunks = data.chunked(3000)
    chunks.forEachIndexed { i, c -> Log.i("UiShot", "$name ${i + 1}/${chunks.size} $c") }
}
