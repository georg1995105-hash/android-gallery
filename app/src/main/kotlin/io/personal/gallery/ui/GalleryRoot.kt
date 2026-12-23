package io.personal.gallery.ui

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

        fun openViewer(source: MediaSource, item: MediaItem) {
            overlays.add(Overlay.Viewer(source, item.id))
        }

        fun closeTop() {
            if (overlays.isNotEmpty()) overlays.removeAt(overlays.lastIndex)
        }

        val menu = listOf(
            MenuAction("Открыть файл", "menu_open_file", ::openFile),
            MenuAction("Настройки", "menu_settings") { overlays.add(Overlay.Settings) },
        )

        // Индекс поиска дополняется новыми снимками, только если поиском уже пользовались, и не сразу после запуска.
        val libraryNow by container.media.library.collectAsStateWithLifecycle()
        LaunchedEffect(libraryNow.loaded, libraryNow.items) {
            if (!libraryNow.loaded) return@LaunchedEffect
            kotlinx.coroutines.delay(15_000)
            val index = container.searchIndex
            if (index.enabled) index.start(libraryNow.items)
        }

        Box(Modifier.fillMaxSize().background(GalleryColors.Background)) {
            val covered = overlays.isNotEmpty()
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

            val top = overlays.lastOrNull()
            // Слой целиком принимает касания: поля, подписи и промежутки панелей без своих обработчиков
            // не пропускают их к сетке, меню и вкладкам под ним (Compose отдаёт касание соседу снизу,
            // если в точке нет обработчика). Касания не потребляются, жесты содержимого не меняются.
            if (top != null) Box(
                Modifier
                    .fillMaxSize()
                    // Слой непрозрачен: экраны без своего фона («Поиск», «Крупные файлы») не просвечивают вкладку под ними.
                    .background(GalleryColors.Background)
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            ) {
                when (top) {
                    is Overlay.Viewer -> key(top.source, top.startId) {
                        ViewerScreen(
                            source = top.source,
                            startId = top.startId,
                            focusId = top.focusId,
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
                        val itemId = if (top is Overlay.PhotoEditor) top.itemId else (top as Overlay.VideoEditor).itemId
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
                            item == null -> LaunchedEffect(top) { closeTop() }
                            top is Overlay.VideoEditor -> VideoEditorScreen(item, onSaved)
                            else -> PhotoEditorScreen(item, onSaved)
                        }
                    }
                    // Restore historical navigation state without reopening the retired diagnostics screen.
                Overlay.Settings, Overlay.Diagnostics -> SettingsScreen(onBack = ::closeTop)
                    
                    Overlay.LargeFiles -> LargeFilesScreen(reveal, onBack = ::closeTop, onOpen = ::openViewer)
                    Overlay.Cleanup -> CleanupScreen(onBack = ::closeTop, onOpen = ::openViewer)
                    Overlay.Search -> io.personal.gallery.ui.tools.SearchScreen(reveal, onBack = ::closeTop, onOpen = ::openViewer)
                }
            }

            SnackbarHost(
                snackbar,
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 72.dp),
            )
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
) {
    when (tab) {
        Tab.PHOTOS -> MediaCollectionScreen(
            source = MediaSource.All,
            title = "Галерея",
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
        Tab.FOLDERS -> FoldersTab(menu = menu, reveal = reveal, onOpen = onOpen, onTool = onTool)
        Tab.FAVORITES -> MediaCollectionScreen(
            source = MediaSource.Favorites,
            title = "Избранное",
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
        Tab.TRASH -> TrashTab(menu = menu, reveal = reveal, onOpen = onOpen)
    }
}

@Composable
private fun TrashTab(menu: List<MenuAction>, reveal: RevealState, onOpen: (MediaSource, MediaItem) -> Unit) {
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val library by container.media.library.collectAsStateWithLifecycle()
    var confirmAll by remember { mutableStateOf(false) }
    val trash = library.trash
    val trashMenu = buildList {
        if (trash.isNotEmpty()) {
            add(MenuAction("Восстановить все", "trash_restore_all") { ops.restore(trash) })
            add(MenuAction("Удалить все навсегда", "trash_delete_all") { confirmAll = true })
        }
        addAll(menu)
    }
    MediaCollectionScreen(
        source = MediaSource.Trash,
        title = "Корзина",
        titleIcon = Icons.Outlined.DeleteOutline,
        onBack = null,
        menu = trashMenu,
        onOpen = onOpen,
        reveal = reveal,
        header = {
            if (trash.isNotEmpty()) {
                Text(
                    "Срок хранения в корзине определяет Android. Под миниатюрой — сколько осталось по данным системы.",
                    color = GalleryColors.SecondaryText,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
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
                "Удалённые в этой галерее фото и видео можно будет восстановить отсюда. " +
                    "Файлы, удалённые в других галереях с собственной корзиной, здесь могут не отображаться.",
            )
        },
    )
    if (confirmAll) {
        io.personal.gallery.ui.gallery.ConfirmDeleteDialog(
            count = trash.size,
            onConfirm = {
                confirmAll = false
                ops.deleteForever(trash)
            },
            onDismiss = { confirmAll = false },
        )
    }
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
