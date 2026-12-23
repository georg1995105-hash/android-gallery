package io.personal.gallery.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.data.face.FaceConsent
import io.personal.gallery.ui.common.LocalAppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FaceGroupingControl() {
    val context=LocalContext.current.applicationContext
    val container=LocalAppContainer.current
    val consent=remember(context){FaceConsent.forApp(context)}
    val saved by consent.saved.collectAsStateWithLifecycle()
    val paused by consent.paused.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    LaunchedEffect(consent) { withContext(Dispatchers.IO) { consent.refresh() } }
    fun change(enable:Boolean) {
        busy=true
        error=false
        val ticket=consent.begin(enable)
        if(!enable) container.faceAlbums.clear()
        scope.launch {
            val actual=withContext(Dispatchers.IO){consent.saveAndReadBack(enable,ticket)}
            error=actual!=enable
            busy=false
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Группировать фото",style=MaterialTheme.typography.titleSmall)
            Text("Зашифрованный индекс только на устройстве, без имён и облака. При отключении удаляется.",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                modifier=Modifier.padding(top=4.dp))
        }
        Switch(checked=saved==true && !paused, enabled=!busy && saved!=null,
            onCheckedChange=::change,modifier=Modifier.testTag("face_groups_enable"))
    }
    if(error || paused && saved==true) {
        Text("Выбор не сохранён. Анализ остановлен.",color=MaterialTheme.colorScheme.error,
            style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={change(false)},enabled=!busy){Text("Выключить")}
    }
}
