package io.personal.gallery.ui

import io.personal.gallery.data.smart.StartupContentPhase
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import io.personal.gallery.ui.tools.CleanupScreen
import io.personal.gallery.ui.tools.LargeFilesScreen
import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.personal.gallery.AppContainer
import io.personal.gallery.AttachmentActivity
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.MediaAccess
import io.personal.gallery.ui.common.BottomBar
import io.personal.gallery.ui.common.EmptyState
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MediaOps
import io.personal.gallery.ui.common.MenuAction
import io.personal.gallery.ui.common.rememberSystemRequestLauncher
import io.personal.gallery.ui.editor.photo.PhotoEditorScreen
import io.personal.gallery.ui.editor.video.VideoEditorScreen
import io.personal.gallery.ui.folders.FoldersTab
import io.personal.gallery.ui.gallery.MediaCollectionScreen
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.nav.Overlay
import io.personal.gallery.ui.nav.Tab
import io.personal.gallery.ui.settings.SettingsScreen
import io.personal.gallery.ui.theme.GalleryColors
import io.personal.gallery.ui.theme.managementBackdrop
import io.personal.gallery.ui.viewer.ViewerScreen

private val overlaySaver = listSaver<SnapshotStateList<Overlay>, Overlay>(
    save = { ArrayList(it) },
    restore = { mutableStateListOf<Overlay>().apply { addAll(it) } },
)

@Composable
fun GalleryRoot(
    container: AppContainer,
    canAskPermission: Boolean,
    onRequestAccess: () -> Unit,
    startupReady: StateFlow<Boolean>,
    onStartupContentApplied: (StartupContentPhase) -> Unit,
) {
    val context = LocalContext.current
    val launcher = rememberSystemRequestLauncher()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ops = remember(launcher) { MediaOps(context, container, launcher, snackbar, scope) }
    val access by container.media.access.collectAsStateWithLifecycle()
    val faceVisibilityLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(faceVisibilityLifecycle, container) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) container.pauseFaceAlbums()
        }
        faceVisibilityLifecycle.addObserver(observer)
        onDispose { faceVisibilityLifecycle.removeObserver(observer) }
    }
    // Непрозрачный URI с общим MIME нельзя отличить от документа в меню Android.
    // Разрешаем выбрать такой файл вручную, но не регистрируем Галерею для всех документов.
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (uri.scheme != "content" || uri.authority.isNullOrBlank()) {
                ops.message("Не удалось открыть выбранный файл")
            } else try {
                context.startActivity(AttachmentActivity.forDocument(context, uri))
            } catch (_: SecurityException) {
                ops.message("Нет доступа к выбранному файлу")
            }
        }
    }
    fun openFile() {
        try {
            openDocument.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            ops.message("Не удалось открыть список файлов")
        }
    }

    CompositionLocalProvider(LocalAppContainer provides container, LocalMediaOps provides ops) {
        var tab by rememberSaveable {
            mutableStateOf(container.settings.lastTab?.let { name -> Tab.entries.firstOrNull { it.name == name } } ?: Tab.PHOTOS)
        }
        val overlays = rememberSaveable(saver = overlaySaver) { mutableStateListOf<Overlay>() }
        val reveal = remember { RevealState() }
        val tabStates = rememberSaveableStateHolder()
        val focusManager = LocalFocusManager.current

        fun openViewer(source: MediaSource, item: MediaItem) {
            // A retained search field must not leave the keyboard visible over the viewer.
            focusManager.clearFocus(force = true)
            overlays.add(Overlay.Viewer(source, item.id))
        }

        fun closeTop() {
            if (overlays.isNotEmpty()) overlays.removeAt(overlays.lastIndex)
        }

        val menu = emptyList<MenuAction>()
        val openSettings = { overlays.add(Overlay.Settings); Unit }

        val libraryNow by container.media.library.collectAsStateWithLifecycle()
        val faceConsent = remember(context) { io.personal.gallery.data.face.FaceConsent.forApp(context.applicationContext) }
        val faceSaved by faceConsent.saved.collectAsStateWithLifecycle()
        val facePaused by faceConsent.paused.collectAsStateWithLifecycle()
        LaunchedEffect(faceConsent) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { faceConsent.refresh() }
        }
        // A hardware commit from the loading spinner is insufficient. Report the
        // current applied content phase on each resume and after MediaStore loads.
        // A genuinely empty collection is also GALLERY; permission/error screens
        // complete their own frame without running library work.
        val startupContent = when {
            access == MediaAccess.NONE || libraryNow.error != null -> StartupContentPhase.OTHER
            libraryNow.checkingAccess -> StartupContentPhase.LOADING
            libraryNow.loaded -> StartupContentPhase.GALLERY
            else -> StartupContentPhase.LOADING
        }
        LaunchedEffect(startupContent, faceVisibilityLifecycle) {
            faceVisibilityLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                onStartupContentApplied(startupContent)
            }
        }
        // One owner for all smart views. Folder, search and cleanup navigation never starts an index.
        LaunchedEffect(startupContent, libraryNow.items, access, faceVisibilityLifecycle, startupReady) {
            if (startupContent != StartupContentPhase.GALLERY) return@LaunchedEffect
            val snapshot = libraryNow.items
            faceVisibilityLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                // Ensure this applied loaded phase owns the gate, even if a
                // permission/error frame was just submitted earlier.
                onStartupContentApplied(StartupContentPhase.GALLERY)
                startupReady.first { it }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    container.searchIndex.start(snapshot)
                    container.analyzer.start(snapshot.filterNot { it.ambiguousId })
                }
            }
        }
        LaunchedEffect(startupContent, libraryNow.items, access, faceSaved, facePaused, faceVisibilityLifecycle, startupReady) {
            if (faceSaved != true || facePaused || access == MediaAccess.NONE) {
                if (faceSaved == false || facePaused || access == MediaAccess.NONE) container.faceAlbums.clear()
                return@LaunchedEffect
            }
            if (startupContent != StartupContentPhase.GALLERY) return@LaunchedEffect
            val snapshot = libraryNow.items
            faceVisibilityLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                onStartupContentApplied(StartupContentPhase.GALLERY)
                startupReady.first { it }
                val eligible=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    io.personal.gallery.data.face.eligibleFaceItems(snapshot)
                }
                container.faceAlbums.start(eligible)
            }
        }

        val checking = libraryNow.checkingAccess
        Box(Modifier.fillMaxSize().managementBackdrop()
            .then(if (checking) Modifier.clearAndSetSemantics { } else Modifier)) {
            // A saved search or collection must never cover the permission screen.
            // NONE before the first permission check is provisional on process restore.
            val covered = access != MediaAccess.NONE && overlays.isNotEmpty()
            if (access == MediaAccess.NONE && libraryNow.loaded && overlays.isNotEmpty()) {
                androidx.compose.runtime.SideEffect {
                    if (container.media.access.value == MediaAccess.NONE) overlays.clear()
                }
            }
            // Register the tab fallback before composing tab contents, so inner album, folder
            // and selection callbacks always take priority, also after state restoration.
            BackHandler(enabled = !covered && tab != Tab.PHOTOS) {
                tab = Tab.PHOTOS
                container.settings.lastTab = Tab.PHOTOS.name
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier),
            ) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (access == MediaAccess.NONE) {
                        PermissionScreen(canAskPermission, onRequestAccess, ::openFile)
                    } else {
                        tabStates.SaveableStateProvider(tab.name) {
                            TabContent(
                                tab = tab,
                                access = access,
                                menu = menu,
                                reveal = reveal,
                                onRequestAccess = onRequestAccess,
                                onOpen = ::openViewer,
                                onTool = { overlays.add(it) },
                                onSettings = openSettings,
                            )
                        }
                    }
                }
                BottomBar(current = tab, onSelect = {
                    tab = it
                    container.settings.lastTab = it.name
                })
            }

            // Системное «Назад» на любом экране поверх галереи возвращает к галерее, а не закрывает приложение.
            // Свои обработчики экранов (выход из редактора с вопросом, снятие выделения) объявлены позже и важнее.
            BackHandler(enabled = covered) { closeTop() }

            val top = if (covered) overlays.lastOrNull() else null
            // The tab itself is already kept alive. A viewer opened from Search,
            // Large files or Cleanup must likewise reveal that actual collection,
            // not a different tab, and keep its query/scroll position. The editor
            // remains opaque and the hidden viewer/player is still disposed.
            val precedingIndex = when (top) {
                is Overlay.Viewer -> overlays.lastIndex - 1
                is Overlay.PhotoEditor, is Overlay.VideoEditor ->
                    if (overlays.getOrNull(overlays.lastIndex - 1) is Overlay.Viewer) overlays.lastIndex - 2 else -1
                else -> -1
            }
            val preceding = overlays.getOrNull(precedingIndex)
            val retainCollection = preceding == Overlay.Search || preceding == Overlay.LargeFiles || preceding == Overlay.Cleanup
            val layers = when {
                top == null -> emptyList()
                retainCollection -> listOf(precedingIndex, overlays.lastIndex)
                else -> listOf(overlays.lastIndex)
            }
            for (index in layers) key(index) {
                val layer = overlays[index]
                val isTop = index == overlays.lastIndex
                Box(
                    Modifier
                        .fillMaxSize()
                        // The ViewerScreen alone owns its dissolving backdrop. An opaque
                        // managementBackdrop here would hide the live gallery during the drag.
                        .then(if (layer is Overlay.Viewer) Modifier else Modifier.managementBackdrop())
                        .then(if (isTop) Modifier else Modifier.clearAndSetSemantics { })
                        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                ) {
                    when (layer) {
                        is Overlay.Viewer -> key(layer.source, layer.startId) {
                            ViewerScreen(
                                source = layer.source,
                                startId = layer.startId,
                                focusId = layer.focusId,
                                onEdit = { item ->
                                    overlays.add(if (item.isVideo) Overlay.VideoEditor(item.id) else Overlay.PhotoEditor(item.id))
                                },
                                onClose = { lastId ->
                                    closeTop()
                                    reveal.id = lastId
                                },
                            )
                        }
                        is Overlay.PhotoEditor, is Overlay.VideoEditor -> {
                            val library by container.media.library.collectAsStateWithLifecycle()
                            val itemId = if (layer is Overlay.PhotoEditor) layer.itemId else (layer as Overlay.VideoEditor).itemId
                            val item = library.byId[itemId]
                            val onSaved: (Long?) -> Unit = { savedId ->
                                closeTop()
                                // Просмотр под редактором переходит к сохранённой копии, когда она появится в медиатеке.
                                val viewerIndex = overlays.lastIndex
                                val viewer = overlays.getOrNull(viewerIndex) as? Overlay.Viewer
                                if (savedId != null && viewer != null) {
                                    overlays[viewerIndex] = viewer.copy(focusId = savedId)
                                    container.media.requestRefresh()
                                }
                            }
                            when {
                                item == null -> LaunchedEffect(layer) { closeTop() }
                                layer is Overlay.VideoEditor -> VideoEditorScreen(item, onSaved)
                                else -> PhotoEditorScreen(item, onSaved)
                            }
                        }
                        // Restore historical navigation state without reopening the retired diagnostics screen.
                        Overlay.Settings, Overlay.Diagnostics -> SettingsScreen(onBack = ::closeTop)

                        Overlay.LargeFiles -> LargeFilesScreen(reveal, onBack = ::closeTop, onOpen = ::openViewer, active = isTop)
                        Overlay.Cleanup -> CleanupScreen(onBack = ::closeTop, onOpen = ::openViewer, active = isTop)
                        Overlay.Search -> io.personal.gallery.ui.tools.SearchScreen(reveal, onBack = ::closeTop, onOpen = ::openViewer, active = isTop)
                    }
                }
            }

            SnackbarHost(
                snackbar,
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 72.dp),
            )
            if (checking) {
                Box(Modifier.fillMaxSize().background(GalleryColors.Background)
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                    contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(color = GalleryColors.Accent)
                }
            }
        }
    }
}

@Composable
private fun TabContent(
    tab: Tab,
    access: MediaAccess,
    menu: List<MenuAction>,
    reveal: RevealState,
    onRequestAccess: () -> Unit,
    onOpen: (MediaSource, MediaItem) -> Unit,
    onTool: (Overlay) -> Unit,
    onSettings: () -> Unit,
) {
    when (tab) {
        Tab.PHOTOS -> MediaCollectionScreen(
            source = MediaSource.All,
            title = "Галерея",
            onSettings = onSettings,
            titleIcon = Icons.Outlined.PhotoLibrary,
            onBack = null,
            menu = menu,
            onOpen = onOpen,
            reveal = reveal,
            header = { access.limitedMessage?.let { PartialAccessBanner(it, onRequestAccess) } },

            empty = {
                EmptyState(
                    Icons.Outlined.PhotoLibrary,
                    "Нет фото и видео",
                    access.limitedMessage?.let { "$it. Доступ можно изменить." }
                    ?: "Новые снимки, скриншоты и загрузки появятся здесь автоматически.",
                )
            },
        )
        Tab.FOLDERS -> FoldersTab(menu = menu, reveal = reveal, onOpen = onOpen, onTool = onTool, onSettings = onSettings)
        Tab.FAVORITES -> MediaCollectionScreen(
            source = MediaSource.Favorites,
            title = "Избранное",
            onSettings = onSettings,
            titleIcon = Icons.Outlined.StarOutline,
            onBack = null,
            menu = menu,
            onOpen = onOpen,
            reveal = reveal,
            empty = {
                EmptyState(
                    Icons.Outlined.StarOutline,
                    "Пока ничего нет",
                    "Отметьте фото или видео звёздочкой — они появятся здесь. Файлы не копируются.",
                )
            },
        )
        Tab.TRASH -> TrashTab(reveal = reveal, onOpen = onOpen, onSettings = onSettings)
    }
}

@Composable
private fun TrashTab(reveal: RevealState, onOpen: (MediaSource, MediaItem) -> Unit, onSettings: () -> Unit) {
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    MediaCollectionScreen(
        source = MediaSource.Trash,
        title = "Корзина",
        onSettings = onSettings,
        titleIcon = Icons.Outlined.DeleteOutline,
        onBack = null,
        menu = emptyList(),
        onOpen = onOpen,
        reveal = reveal,
        header = {
            library.trashError?.let {
                Text(
                    "Системная корзина недоступна: $it",
                    color = GalleryColors.Danger,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        },
        empty = {
            EmptyState(
                Icons.Outlined.DeleteOutline,
                "Корзина пуста",
                "Здесь можно восстановить удалённые фото и видео.",
            )
        },
    )

}

@Composable
private fun PartialAccessBanner(message: String, onRequestAccess: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(GalleryColors.SurfaceElevated, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            color = GalleryColors.SecondaryText,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRequestAccess) { Text("Изменить") }
    }
}

@Composable
private fun PermissionScreen(canAsk: Boolean, onRequestAccess: () -> Unit, onOpenFile: () -> Unit) {
    Box(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()),
        propagateMinConstraints = true,
    ) {
        EmptyState(
            Icons.Outlined.PhotoLibrary,
            "Нужен доступ к фото и видео",
            "Чтобы увидеть медиатеку, " +
                (if (canAsk) "разрешите доступ." else "включите «Фото и видео» в настройках.") +
                " Одно фото можно открыть и без него.",
            action = {
                Button(
                    onClick = onRequestAccess,
                    colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent),
                ) { Text(if (canAsk) "Разрешить доступ" else "Открыть настройки") }
                TextButton(onClick = onOpenFile) { Text("Открыть файл") }
            },
        )
    }
}
