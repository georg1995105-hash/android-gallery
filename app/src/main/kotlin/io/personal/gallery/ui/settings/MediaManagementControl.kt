package io.personal.gallery.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import io.personal.gallery.ui.common.GalleryDialog
import androidx.compose.runtime.saveable.rememberSaveable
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
    var explain by rememberSaveable { mutableStateOf(false) }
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

    fun openAndroid() {
        error = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val request = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA)
            try {
                launcher.launch(Intent(request).setData(Uri.parse("package:" + context.packageName)))
            } catch (_: RuntimeException) {
                try { launcher.launch(request) } catch (_: RuntimeException) {
                    error = "Системный экран недоступен. Подтверждение Android сохранится."
                }
            }
        }
    }

    Text("Управление медиафайлами", color = GalleryColors.PrimaryText, fontSize = 15.sp)
    Text(if (!supported) "Недоступно на этой версии Android" else if (granted) "Включено" else "Выключено",
        color = if (granted) GalleryColors.Accent else GalleryColors.SecondaryText,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 4.dp).testTag("media_management_status"))
    Text(if (supported) "Меньше системных подтверждений при работе с корзиной."
        else "Android подтверждает операции с корзиной.", color = GalleryColors.SecondaryText,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    if (supported) TextButton(onClick = {
        if (granted) openAndroid() else explain = true
    }, modifier = Modifier.testTag("media_management_settings")) { Text("Изменить в Android") }
    if (explain) GalleryDialog(
        onDismissRequest = { explain = false },
        title = { Text("Управление медиафайлами") },
        text = { Text("Этот доступ позволяет изменять и удалять фото и видео без повторных системных запросов. "
            + "Окончательное удаление требует подтверждения в Галерее. Доступ можно отключить в Android.") },
        confirmButton = { TextButton(onClick = { explain = false; openAndroid() }) { Text("Продолжить") } },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("Отмена") } },
    )
    error?.let { Text(it, color = GalleryColors.SecondaryText, fontSize = 12.sp) }
}
