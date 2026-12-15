package io.personal.gallery

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import io.personal.gallery.ui.theme.GalleryColors
import io.personal.gallery.ui.theme.GalleryTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Только просмотр: без импорта, MediaStore, редактора, запросов разрешений и сохранения URI. */
class AttachmentActivity : ComponentActivity() {
    companion object {
        internal fun forDocument(context: Context, uri: Uri): Intent =
            Intent(context, AttachmentActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private var request by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        volumeControlStream = AudioManager.STREAM_MUSIC
        request = intent
        setContent {
            GalleryTheme {
                request?.let { current ->
                    // Даже одинаковый URI может указывать на другой файл при следующем открытии.
                    key(current) { AttachmentPreview(current, ::finish) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        request = intent
    }
}

private sealed interface Preview {
    data object Loading : Preview
    data class Photo(val bitmap: Bitmap) : Preview
    data class Video(val uri: Uri) : Preview
    data class Failed(val message: String) : Preview
}

@Composable
private fun AttachmentPreview(request: Intent, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preview by produceState<Preview>(Preview.Loading, request) {
        value = withContext(Dispatchers.IO) { loadPreview(context, request) }
    }
    var controls by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize().background(GalleryColors.ViewerBackground), contentAlignment = Alignment.Center) {
        when (val state = preview) {
            Preview.Loading -> CircularProgressIndicator()
            is Preview.Photo -> ZoomableAsyncImage(
                model = state.bitmap,
                contentDescription = "Открытое фото",
                modifier = Modifier.fillMaxSize().testTag("attachment_photo"),
                onClick = { controls = !controls },
            )
            is Preview.Video -> AttachmentVideo(state.uri)
            is Preview.Failed -> Text(
                state.message,
                modifier = Modifier.safeDrawingPadding().padding(32.dp).testTag("attachment_error"),
                textAlign = TextAlign.Center,
                color = GalleryColors.PrimaryText,
            )
        }
        if (controls) {
            IconButton(
                onClick = close,
                modifier = Modifier.align(
                    if (preview is Preview.Video) Alignment.TopStart else Alignment.BottomCenter,
                ).safeDrawingPadding().padding(16.dp)
                    .background(GalleryColors.Surface.copy(alpha = 0.9f), CircleShape),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Закрыть", tint = GalleryColors.PrimaryText)
            }
        }
    }
}

internal fun Intent.attachmentUri(): Uri? {
    val uri = when (action) {
        Intent.ACTION_VIEW -> data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
            ?: clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
        else -> null
    }
    return uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() }
}

private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "3g2", "mkv", "webm")
private const val MAX_FILE_BYTES = 96L * 1024 * 1024
private const val MAX_STREAM_BYTES = 24 * 1024 * 1024

private fun loadPreview(context: Context, request: Intent): Preview {
    val denied = Preview.Failed("Нет доступа к файлу. Откройте его заново из исходного приложения.")
    return try {
        val uri = request.attachmentUri() ?: return denied
        // Внешний провайдер должен выдать доступ именно к URI. Для системного MediaStore
        // Android может не создавать отдельный grant, если фото уже доступно приложению.
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val hasGrant = context.checkUriPermission(uri, Process.myPid(), Process.myUid(), read) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasGrant && !(uri.authority == MediaStore.AUTHORITY && request.flags and read != 0)) return denied
        val mime = request.type?.lowercase()
        val providerMime = context.contentResolver.getType(uri)?.lowercase()
        val isTypedVideo = mime?.startsWith("video/") == true ||
            (mime?.startsWith("image/") != true && providerMime?.startsWith("video/") == true)
        val isTypedImage = mime?.startsWith("image/") == true ||
            (mime?.startsWith("video/") != true && providerMime?.startsWith("image/") == true)
        val isNamedVideo = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase() in VIDEO_EXTENSIONS

        when {
            isTypedVideo || (!isTypedImage && isNamedVideo) -> Preview.Video(uri)
            isTypedImage -> loadPhoto(context, uri, denied)
            else -> {
                // URI непрозрачен, а MIME общий. Проверяем байты фото или пробуем локальный видеофайл.
                val photo = loadPhoto(context, uri, denied)
                if (photo is Preview.Photo || photo == denied) photo else Preview.Video(uri)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        denied
    } catch (_: RuntimeException) {
        Preview.Failed("Не удалось открыть файл. Повторите попытку из исходного приложения.")
    }
}

private fun loadPhoto(context: Context, uri: Uri, denied: Preview.Failed): Preview {
    val tooLarge = Preview.Failed("Фото слишком большое для просмотра.")
    return try {
        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: return denied
        descriptor.use { file ->
            val size = file.parcelFileDescriptor.statSize
            if (file.length > MAX_FILE_BYTES || size > MAX_FILE_BYTES) return tooLarge
            // Один и тот же дескриптор для проверки и чтения, в том числе у одноразовых провайдеров.
            val source = if (size < 0 || file.length == AssetFileDescriptor.UNKNOWN_LENGTH) {
                val data = readBoundedStream(file) ?: return tooLarge
                ImageDecoder.createSource(data)
            } else {
                ImageDecoder.createSource(Callable { file })
            }
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val pixels = width.toLong() * height
                require(width > 0 && height > 0 && pixels <= 256_000_000L)
                // Ограничиваем и число пикселей, и длинную сторону панорамы до декодирования.
                val scale = min(4096.0 / maxOf(width, height), sqrt(8_000_000.0 / pixels))
                if (scale < 1.0) {
                    decoder.setTargetSize(
                        (width * scale).roundToInt().coerceAtLeast(1),
                        (height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
            Preview.Photo(bitmap)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        denied
    } catch (_: OutOfMemoryError) {
        tooLarge
    } catch (_: Exception) {
        Preview.Failed("Не удалось открыть фото. Файл недоступен, повреждён или формат не поддерживается.")
    }
}

/** Поток без объявленной длины (например, из облачного провайдера) не читаем без ограничения. */
private fun readBoundedStream(file: AssetFileDescriptor): ByteBuffer? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    file.createInputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0 || output.size() + read > MAX_STREAM_BYTES) return null
            output.write(buffer, 0, read)
        }
    }
    return ByteBuffer.wrap(output.toByteArray())
}
