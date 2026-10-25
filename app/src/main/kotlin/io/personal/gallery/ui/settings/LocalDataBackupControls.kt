package io.personal.gallery.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import io.personal.gallery.data.LocalDataBackup
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LocalDataBackupControls() {
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use {
                        LocalDataBackup.write(it, container.favorites, container.settings)
                    }
                }
                ops.message("Локальные данные сохранены. Проверьте файл перед удалением приложения")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { ops.message("Не удалось сохранить резервную копию: ${e.message}")
            } finally { busy = false }
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val snapshot = context.contentResolver.openInputStream(uri)!!.use(LocalDataBackup::read)
                    val library = MediaStoreSource.query(context.contentResolver, trashed = false)
                    LocalDataBackup.restore(snapshot, library, container.favorites, container.settings)
                }
                ops.message("Избранное восстановлено: ${result.restored}. Не найдены или неоднозначны: ${result.unresolved}. " +
                    if (result.unresolved > 0) "Сохраните файл и повторите после предоставления доступа к фото и видео" else "Настройки восстановлены")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { ops.message("Не удалось восстановить резервную копию: ${e.message}")
            } finally { busy = false }
        }
    }
    Column {
        Text("Перед сменой подписи сохраните избранное и настройки в «Документы» и скопируйте файл на компьютер. " +
            "Фото и видео в этот файл не входят. При восстановлении существующее избранное сохраняется, настройки заменяются.",
            color = GalleryColors.SecondaryText)
        OutlinedButton(enabled = !busy, onClick = { export.launch("gallery-${System.currentTimeMillis()}.gallery-backup.json") },
            modifier = Modifier.testTag("backup_export")) { Text("Сохранить локальные данные") }
        OutlinedButton(enabled = !busy, onClick = { restore.launch(arrayOf("application/json", "application/octet-stream")) },
            modifier = Modifier.testTag("backup_restore")) { Text("Восстановить локальные данные") }
        if (busy) Text("Обработка резервного файла…", color = GalleryColors.SecondaryText)
    }
}
