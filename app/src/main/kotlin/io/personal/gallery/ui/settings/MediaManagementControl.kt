package io.personal.gallery.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.personal.gallery.ui.theme.GalleryColors

/** Optional special access, never requested on launch or while deleting a file.
 * No permission is inferred from Activity.RESULT_OK: the system setting is read again. */
@Composable
fun MediaManagementControl() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    fun current(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try { MediaStore.canManageMedia(context) } catch (_: RuntimeException) { false }
    } else false
    var granted by remember(context) { mutableStateOf(current()) }
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        granted = current()
    }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = current()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Text("Управление медиафайлами", color = GalleryColors.PrimaryText, fontSize = 15.sp)
    Text(
        if (!supported) "На этой версии Android операции подтверждаются системным окном."
        else if (granted) "Доступ включён. Корзина и восстановление без повторного окна Android."
        else "Можно разрешить операции с фото и видео без повторного окна Android.",
        color = GalleryColors.SecondaryText, fontSize = 12.sp,
        modifier = Modifier.padding(top = 6.dp).testTag("media_management_status"),
    )
    if (supported) {
        Text(
            "Право позволяет изменять и удалять медиа. Доступ к фото и видео нужен отдельно. " +
                "Окончательное удаление по-прежнему требует подтверждения в Галерее. " +
                "Отключить право можно в том же системном экране.",
            color = GalleryColors.SecondaryText, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
        TextButton(
            onClick = {
                error = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val request = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA)
                    try {
                        launcher.launch(Intent(request).setData(Uri.parse("package:" + context.packageName)))
                    } catch (_: RuntimeException) {
                        // Some OEMs expose only the list, not the per-package destination.
                        try { launcher.launch(request) } catch (_: RuntimeException) {
                            error = "Системный экран недоступен. Операции продолжат работать с подтверждением Android."
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("media_management_settings"),
        ) {
            Text(if (granted) "Изменить доступ в Android" else "Разрешить в Android")
        }
    }
    error?.let { Text(it, color = GalleryColors.SecondaryText, fontSize = 12.sp) }
}
