package io.personal.gallery.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.data.inpaint.CloudKeyStore
import io.personal.gallery.ui.theme.GalleryColors

/**
 * Облачный ластик (FLUX Erase, BFL) — в «Настройках»: платный, по ключу владельца. Пока ключа нет, в ластике
 * кнопки «Облако» нет и приложение в сеть не обращается.
 */
@Composable
internal fun CloudEraserSettings() {
    val context = LocalContext.current
    var hasKey by remember { mutableStateOf(CloudKeyStore.hasKey(context)) }
    var dialog by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { dialog = true }.padding(vertical = 14.dp).testTag("settings_cloud"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Облачный ластик", color = GalleryColors.PrimaryText, fontSize = 15.sp)
            Text(
                if (hasKey) "Ключ сохранён — в ластике есть кнопка «Облако» (платно, по тарифу BFL)"
                else "Не подключён. Ластик работает на телефоне бесплатно",
                color = GalleryColors.SecondaryText, fontSize = 13.sp,
                modifier = Modifier.testTag("settings_cloud_state"),
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = GalleryColors.MutedText)
    }
    if (dialog) {
        CloudKeyDialog(
            hasKey = hasKey,
            onDismiss = { dialog = false },
            onSave = { key ->
                CloudKeyStore.save(context, key)
                hasKey = true
                dialog = false
            },
            onForget = {
                CloudKeyStore.clear(context)
                hasKey = false
                dialog = false
            },
        )
    }
}

/** Ввод ключа BFL для облачного ластика. Ключ хранится зашифрованным только на телефоне. */
@Composable
private fun CloudKeyDialog(onDismiss: () -> Unit, onSave: (String) -> Unit, onForget: () -> Unit, hasKey: Boolean) {
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onSave(key) }, enabled = key.isNotBlank(), modifier = Modifier.testTag("cloud_key_save")) { Text("Сохранить") }
        },
        dismissButton = {
            Row {
                if (hasKey) TextButton(onClick = onForget, modifier = Modifier.testTag("cloud_key_forget")) { Text("Удалить ключ") }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
        title = { Text("Облачный ластик") },
        text = {
            Column {
                Text("FLUX Erase от Black Forest Labs удаляет объекты на сложном фоне лучше ластика на телефоне. " +
                    "Платно: нужен API-ключ с bfl.ai, каждое облачное удаление оплачивается по их тарифу. Фрагмент фото " +
                    "с маской отправляется на api.bfl.ai только когда в ластике выбрано «Облако».", fontSize = 13.sp)
                OutlinedTextField(value = key, onValueChange = { key = it.trim() }, singleLine = true,
                    label = { Text(if (hasKey) "Новый ключ" else "Ключ API") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("cloud_key_field"))
            }
        },
        containerColor = GalleryColors.SurfaceElevated,
    )
}
