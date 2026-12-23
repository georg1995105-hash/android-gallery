package io.personal.gallery.ui.folders

import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.matteBento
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
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val allEligible=remember(library.items) { io.personal.gallery.data.face.eligibleFaceItems(library.items) }
    val eligible=remember(allEligible,parent) {
        allEligible.filter { item -> when(parent) {
            null, MediaSource.All, MediaSource.AllPhotos -> true
            is MediaSource.Bucket -> item.bucketId==parent.bucketId
            else -> false
        } }
    }
    val scanner = container.faceAlbums
    val scan by scanner.state.collectAsStateWithLifecycle()
    // Remember the owner's opt-in on this device only. No descriptor or name is stored.
    val consent=remember(context){FaceConsent.forApp(context)}
    val paused by consent.paused.collectAsState()
    val saved by consent.saved.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    val enabled=saved==true && !paused
    var ready by remember { mutableStateOf(false) }
    var settingError by remember { mutableStateOf(false) }
    LaunchedEffect(consent){
        withContext(Dispatchers.IO){consent.refresh()}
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
            settingError=actual!=value
            ready=true
        }
    }
    var selected by remember(enabled) { mutableIntStateOf(-1) }
    var selectedItems by remember(enabled) { mutableStateOf<List<MediaItem>?>(null) }
    LaunchedEffect(enabled,allEligible,library.loaded,owner) {
        if (!enabled || !library.loaded) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { scanner.start(allEligible) }
    }
    val lookup = remember(eligible) { eligible.associateBy { it.id } }
    val groups = remember(scan.result, scan.scanned, lookup, enabled) {
        if (!enabled) emptyList() else {
            val scanned = scan.scanned.associateBy { it.id }
            scan.result?.groups.orEmpty().mapIndexedNotNull { index, ids ->
                val valid = ids.filter { id -> lookup[id] != null && lookup[id] == scanned[id] }
                if (valid.size < 2) null else {
                    val cover = scan.result?.covers?.getOrNull(index)?.firstOrNull {
                        lookup[it.item.id] == it.item && it.item.id in valid
                    }
                    VisibleFaceGroup(valid,cover)
                }
            }
        }
    }
    val group = selectedItems?.filter { item -> lookup[item.id] == item }?.map { it.id }?.takeIf { it.isNotEmpty() }
    if(group!=null) {
        BackHandler { selected=-1; selectedItems=null }
        MediaCollectionScreen(source=MediaSource.Picked(group),title="Группа "+(selected+1),titleIcon=Icons.Outlined.People,
            onBack={selected=-1; selectedItems=null},menu=emptyList(),onOpen=onOpen,reveal=reveal,sortable=false,
            empty={ Text("В этой группе нет доступных фото.",modifier=Modifier.padding(16.dp)) })
        return
    }
    BackHandler(onBack=onBack)
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal=16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=onBack){Icon(Icons.AutoMirrored.Outlined.ArrowBack,"Назад")}
            Text("По лицам",style=MaterialTheme.typography.titleLarge)
        }
        if (enabled) Text("На устройстве · без имён",
            color=MaterialTheme.colorScheme.onSurfaceVariant,
            style=MaterialTheme.typography.bodySmall, modifier=Modifier.padding(start=8.dp,bottom=4.dp))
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
            !enabled -> Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Text("Похожие лица группируются только на устройстве, без имён и облака. Фото остаются на месте.",
                    style=MaterialTheme.typography.bodyMedium)
                TextButton(onClick={change(true)},enabled=ready && saved==false,
                    modifier=Modifier.testTag("face_groups_enable")) { Text("Включить группировку") }
                Text("Выключить можно в настройках.",style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            scan.failed && scan.result == null ->
                Text("Не удалось обработать фото на этом устройстве. Исходные файлы не изменены.",modifier=Modifier.testTag("face_groups_error"))
            else -> {
                if (scan.running) {
                    LinearProgressIndicator(
                        progress = { if (scan.total > 0) scan.done.toFloat() / scan.total else 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Группировка: " + scan.done + " из " + scan.total,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                }
                if (!scan.running && groups.isEmpty()) {
                    Text("Похожих лиц пока не найдено.",modifier=Modifier.testTag("face_groups_empty"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (groups.isNotEmpty()) {
                    LazyVerticalGrid(columns=GridCells.Adaptive(140.dp), horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(groups){i,g->
                            Card(onClick={selected=i; selectedItems=g.ids.mapNotNull(lookup::get)},shape=MatteBento.radius,
                                colors=CardDefaults.cardColors(containerColor=androidx.compose.ui.graphics.Color.Transparent, contentColor=MaterialTheme.colorScheme.onSurface),
                                modifier=Modifier.matteBento(MatteBento.paper).testTag("face_group_"+i)) {
                                val cover=g.cover
                                if(cover!=null) AsyncImage(
                                    model=remember(cover) { io.personal.gallery.data.media.FaceCoverRequest(
                                        MediaStoreSource.uriOf(cover.item),cover.item.dateModifiedSec,
                                        cover.item.sizeBytes,cover.bounds,orientation=cover.item.orientation) },
                                    contentDescription=null,contentScale=ContentScale.Crop,
                                    modifier=Modifier.fillMaxWidth().aspectRatio(1f).testTag("face_crop_"+i))
                                else Box(Modifier.fillMaxWidth().aspectRatio(1f),contentAlignment=Alignment.Center) {
                                    Icon(Icons.Outlined.People,null,tint=MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("Группа "+(i+1),style=MaterialTheme.typography.titleSmall,modifier=Modifier.padding(start=12.dp,top=8.dp))
                                Text(io.personal.gallery.core.RuFormats.plural(g.ids.size,"фото","фото","фото"),
                                    color=MaterialTheme.colorScheme.onSurfaceVariant,
                                    style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(start=12.dp,bottom=10.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class VisibleFaceGroup(val ids:List<Long>,val cover:io.personal.gallery.data.face.FaceCover?)
