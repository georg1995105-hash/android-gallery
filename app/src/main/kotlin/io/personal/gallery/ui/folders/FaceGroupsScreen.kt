package io.personal.gallery.ui.folders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.face.FaceAlbums
import io.personal.gallery.data.face.FaceScan
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.gallery.MediaCollectionScreen
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.nav.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import io.personal.gallery.data.face.FaceConsent

/** This is an opt-in grouping tool in Folders, not face search by identity. */
@Composable
fun FaceGroupsScreen(parent: MediaSource?, reveal: RevealState, onBack: ()->Unit, onOpen: (MediaSource,MediaItem)->Unit) {
    val context=LocalContext.current.applicationContext
    val owner=LocalLifecycleOwner.current
    val library by LocalAppContainer.current.media.library.collectAsStateWithLifecycle()
    val eligible=remember(library.items,parent) {
        val ids=library.items.groupingBy { it.id }.eachCount()
        library.items.filter { item -> !item.isVideo && ids[item.id]==1 && when(parent) {
            null, MediaSource.All, MediaSource.AllPhotos -> true
            is MediaSource.Bucket -> item.bucketId==parent.bucketId
            else -> false
        } }.sortedWith(compareBy<MediaItem> { it.volume }.thenBy { it.id })
    }
    val scanner=remember{ FaceAlbums() }
    DisposableEffect(scanner) { onDispose { scanner.clear() } }
    // Remember the owner's opt-in on this device only. No descriptor or name is stored.
    val consent=remember(context){FaceConsent.forApp(context)}
    val paused by consent.paused.collectAsState()
    var saved by remember(consent) { mutableStateOf<Boolean?>(null) }
    val scope=rememberCoroutineScope()
    val enabled=saved==true && !paused
    var ready by remember { mutableStateOf(false) }
    var settingError by remember { mutableStateOf(false) }
    LaunchedEffect(consent){
        saved=withContext(Dispatchers.IO){consent.read()}
        ready=true
    }
    fun change(value:Boolean) {
        ready=false
        settingError=false
        // Pause immediately even if the IO write fails or the user leaves this screen.
        val ticket=consent.begin(value)
        if (!value) scanner.clear()
        scope.launch {
            val actual=withContext(Dispatchers.IO){consent.saveAndReadBack(value,ticket)}
            saved=actual
            settingError=actual!=value
            ready=true
        }
    }
    var result by remember(eligible,enabled) { mutableStateOf<FaceScan?>(null) }
    var progress by remember(eligible,enabled){ mutableIntStateOf(0) }
    var failed by remember(eligible,enabled){ mutableStateOf(false) }
    var selected by remember(eligible,enabled){ mutableIntStateOf(-1) }
    LaunchedEffect(enabled,eligible,library.loaded,owner) {
        if (!enabled) { scanner.clear(); return@LaunchedEffect }
        if (!library.loaded) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if(result!=null) return@repeatOnLifecycle
            try {
                result=scanner.scan(context,eligible) { n -> withContext(Dispatchers.Main.immediate) { progress=n } }
            } catch (e:CancellationException){ throw e }
            catch (_:Exception){ failed=true }
        }
    }
    val group=result?.groups?.getOrNull(selected)
    if(group!=null) {
        BackHandler { selected=-1 }
        MediaCollectionScreen(source=MediaSource.Picked(group),title="Группа "+(selected+1),titleIcon=Icons.Outlined.People,
            onBack={selected=-1},menu=emptyList(),onOpen=onOpen,reveal=reveal,sortable=false,
            empty={ Text("В этой группе нет доступных фото.",modifier=Modifier.padding(16.dp)) })
        return
    }
    BackHandler(onBack=onBack)
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal=16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=onBack){Icon(Icons.AutoMirrored.Outlined.ArrowBack,"Назад")}
            Text("По лицам",style=MaterialTheme.typography.titleLarge)
        }
        Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end=8.dp)) {
                    Text("Группировать фото",style=MaterialTheme.typography.titleMedium)
                    Text("Только на устройстве, без имён. Оригиналы останутся на месте.",style=MaterialTheme.typography.bodySmall)
                }
                Switch(checked=saved==true,enabled=ready && saved!=null,onCheckedChange={ change(it) },modifier=Modifier.testTag("face_groups_enable"))
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            !ready -> LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            paused && saved!=false -> Column {
                Text("Анализ остановлен в этом сеансе. Не удалось подтвердить отключение. После перезапуска анализ может возобновиться.",modifier=Modifier.testTag("face_groups_disable_unsaved"))
                OutlinedButton(onClick={change(false)}) { Text("Повторить отключение") }
            }
            saved==null -> Column {
                Text("Не удалось прочитать настройку. Анализ не запущен.")
                OutlinedButton(onClick={change(false)}) { Text("Выключить группировку") }
            }
            settingError -> Text("Не удалось сохранить выбор на этом устройстве.")
            !enabled -> Text("Включите один раз, чтобы автоматически собирать фото с похожими лицами. Сами группы хранятся только в памяти.",style=MaterialTheme.typography.bodyMedium)
            failed -> Text("Не удалось обработать фото на этом устройстве. Исходные файлы не изменены.",modifier=Modifier.testTag("face_groups_error"))
            result==null -> { LinearProgressIndicator(modifier=Modifier.fillMaxWidth());Text("Обработано: "+progress+" из "+eligible.size) }
            else -> {
                val groups=result!!.groups
                if(result!!.missing>0) Text("Недоступных снимков: "+result!!.missing,style=MaterialTheme.typography.bodySmall)
                if(groups.isEmpty()) Text("Похожих лиц на разных доступных фото пока не найдено.",modifier=Modifier.testTag("face_groups_empty"))
                else {
                    val lookup=remember(eligible){eligible.associateBy { it.id }}
                    LazyVerticalGrid(columns=GridCells.Adaptive(140.dp), horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(groups){i,g->
                            Card(onClick={selected=i},shape=RoundedCornerShape(18.dp),modifier=Modifier.testTag("face_group_"+i)) {
                                val item=lookup[g.first()]
                                if(item!=null) AsyncImage(model=MediaStoreSource.uriOf(item),contentDescription=null,
                                    contentScale=ContentScale.Crop,modifier=Modifier.fillMaxWidth().aspectRatio(1.3f))
                                Text("Группа "+(i+1),style=MaterialTheme.typography.titleSmall,modifier=Modifier.padding(start=12.dp,top=8.dp))
                                Text("Фото: "+g.size,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(start=12.dp,bottom=12.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
