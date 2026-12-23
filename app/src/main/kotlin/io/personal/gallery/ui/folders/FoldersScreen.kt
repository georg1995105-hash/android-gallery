package io.personal.gallery.ui.folders

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.BentoPair
import io.personal.gallery.ui.theme.matteBento
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.font.FontWeight
import io.personal.gallery.ui.nav.Overlay
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import io.personal.gallery.core.SmartFolderOrder
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.ThumbnailSize
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.ui.common.EmptyState
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.MenuAction
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.gallery.MediaCollectionScreen
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.theme.GalleryColors

private data class FolderCard(val source: MediaSource, val title: String, val count: Int, val sizeBytes: Long, val cover: MediaItem)

/** Раздел «Папки»: обзор папок и открытая папка (та же сетка, просмотр и выделение). */
@Composable
fun FoldersTab(menu: List<MenuAction>, reveal: RevealState, onOpen: (MediaSource, MediaItem) -> Unit, onTool: (Overlay) -> Unit = {}, onSettings: (() -> Unit)? = null) {
    var open by rememberSaveable { mutableStateOf<MediaSource?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = io.personal.gallery.core.search.ContentAlbum.entries.find { it.name == category }
    val overviewState = rememberLazyGridState()
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    if (category == "FACE_GROUPS") {
        FaceGroupsScreen(null, reveal, { category = null }, onOpen)
        return
    }
    if (chosen != null) {
        ContentAlbumScreen(chosen, reveal, { category = null }, onOpen)
        return
    }
    val current = open
    if (current == null) {
        FoldersOverview(menu = menu, state = overviewState, onOpenFolder = { open = it }, onContentAlbum = { category = it }, onTool = onTool, onSettings = onSettings)
    } else {
        BackHandler { open = null }
        MediaCollectionScreen(
            source = current,
            title = titleOf(current),
            titleIcon = null,
            onBack = { open = null },
            menu = menu,
            onOpen = onOpen,
            reveal = reveal,
            empty = {
                EmptyState(
                    Icons.Outlined.FolderOff,
                    "Нет доступных файлов",
                    "Папка пуста, удалена или к её файлам нет доступа.",
                )
            },
        )
    }
}

private fun titleOf(source: MediaSource): String = when (source) {
    MediaSource.AllPhotos -> "Все фото"
    MediaSource.AllVideos -> "Все видео"
    is MediaSource.Bucket -> source.name
    else -> "Папка"
}

@Composable
private fun FoldersOverview(menu: List<MenuAction>, state: LazyGridState, onOpenFolder: (MediaSource) -> Unit, onContentAlbum: (String) -> Unit, onTool: (Overlay) -> Unit, onSettings: (() -> Unit)?) {
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val smart by container.settings.smartFolders.collectAsStateWithLifecycle()
    val visits by container.settings.folderVisits.collectAsStateWithLifecycle()
    val cards = remember(library.folders, library.photosInfo, library.videosInfo, smart, visits) {
        buildList {
            val photos = library.photosInfo
            val videos = library.videosInfo
            photos.cover?.let { add(FolderCard(MediaSource.AllPhotos, "Все фото", photos.count, photos.sizeBytes, it)) }
            videos.cover?.let { add(FolderCard(MediaSource.AllVideos, "Все видео", videos.count, videos.sizeBytes, it)) }
            val physical = if (!smart) library.folders else SmartFolderOrder.sort(
                library.folders, visits, System.currentTimeMillis(), { it.bucketId }, { it.latestMs },
            )
            physical.forEach { f ->
                add(FolderCard(MediaSource.Bucket(f.bucketId, f.name), f.name, f.count, f.sizeBytes, f.cover))
            }
        }
    }
    val albums = rememberContentFolders()
    val config = LocalConfiguration.current
    val columns = if (config.smallestScreenWidthDp >= 600) (config.screenWidthDp / 200).coerceIn(3, 5) else 2
    val cellPx = with(LocalDensity.current) { (config.screenWidthDp.dp / columns).toPx() }.toInt()
    val thumbPx = ThumbnailSize.bucket(cellPx)
    val sorting = if (smart)
        MenuAction("Папки: по дате", "folder_sort_date") { container.settings.setSmartFolders(false) }
    else
        MenuAction("Часто открываемые выше", "folder_sort_smart") { container.settings.setSmartFolders(true) }

    Column(Modifier.fillMaxSize()) {
        TitleBar(title = "Папки", icon = Icons.Outlined.Folder, menu = listOf(sorting) + menu, onSettings = onSettings)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !library.loaded -> CircularProgressIndicator(color = GalleryColors.Accent, modifier = Modifier.align(Alignment.Center))
                cards.isEmpty() -> EmptyState(Icons.Outlined.Folder, "Нет папок с медиа", "Фото и видео на устройстве не найдены.")
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = state,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(MatteBento.gap),
                    verticalArrangement = Arrangement.spacedBy(MatteBento.gap),
                    modifier = Modifier.fillMaxSize().testTag("folders_grid"),
                ) {
                    // Инструменты места на устройстве — одна строка над папками, без новых вкладок и кнопок на панелях.
                    item(key = "tools", span = { GridItemSpan(maxLineSpan) }) {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val wide = maxWidth >= 640.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                            if (wide) {
                                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                    horizontalArrangement=Arrangement.spacedBy(MatteBento.gap)) {
                                    ToolCard(Icons.Outlined.Search, "Поиск по фото", "По содержимому и тексту на фото", "tool_search",
                                        Modifier.weight(1.45f).fillMaxHeight()) { onTool(Overlay.Search) }
                                    ToolCard(Icons.Outlined.AutoAwesomeMosaic, "Разобрать", "Дубликаты и похожие", "tool_cleanup",
                                        Modifier.weight(1f).fillMaxHeight()) { onTool(Overlay.Cleanup) }
                                    ToolCard(Icons.Outlined.Inventory2, "Крупные файлы", "От самых больших", "tool_large",
                                        Modifier.weight(1f).fillMaxHeight()) { onTool(Overlay.LargeFiles) }
                                }
                            } else Column(Modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(MatteBento.gap)) {
                                ToolCard(Icons.Outlined.Search, "Поиск по фото", "По содержимому и тексту на фото", "tool_search",
                                    Modifier.fillMaxWidth()) { onTool(Overlay.Search) }
                                BentoPair(142.dp, first = { tile ->
                                    ToolCard(Icons.Outlined.AutoAwesomeMosaic, "Разобрать", "Дубликаты и похожие", "tool_cleanup",
                                        tile) { onTool(Overlay.Cleanup) }
                                }, second = { tile ->
                                    ToolCard(Icons.Outlined.Inventory2, "Крупные файлы", "От самых больших", "tool_large",
                                        tile) { onTool(Overlay.LargeFiles) }
                                })
                            }
                        }
                    }
                    // Aggregate, virtual and physical folders share the same scrolling grid.
                    val before = cards.indexOfFirst { it.source is MediaSource.Bucket }.let { if (it < 0) cards.size else it }
                    items(cards.take(before), key = { it.source.toString() }) { card ->
                        FolderCardView(card, thumbPx) { onOpenFolder(card.source) }
                    }
                    items(albums, key = { "album:" + it.album.id }) { album ->
                        ContentFolderTile(album, thumbPx, onContentAlbum)
                    }
                    items(cards.drop(before), key = { it.source.toString() }) { card ->
                        FolderCardView(card, thumbPx) {
                        val bucket = card.source as? MediaSource.Bucket
                        if (smart && bucket != null) container.settings.openFolder(bucket.bucketId)
                        onOpenFolder(card.source)
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderCardView(card: FolderCard, thumbPx: Int, onClick: () -> Unit) {
    val countText = remember(card.count, card.sizeBytes) {
        "${RuFormats.plural(card.count, "файл", "файла", "файлов")} · ${RuFormats.size(card.sizeBytes)}"
    }
    FolderTile(card.title, countText, card.cover, Icons.Outlined.Folder, thumbPx, "folder_" + card.title, onClick)
}

/** The same cover, caption, density and accessibility for physical and virtual folders. */
@Composable
private fun FolderTile(title: String, subtitle: String, cover: MediaItem?,
    icon: androidx.compose.ui.graphics.vector.ImageVector, thumbPx: Int, tag: String, onClick: () -> Unit) {
    Column(Modifier.matteBento().clickable(onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = listOf(title, subtitle).filter { it.isNotBlank() }.joinToString(", ") }
        .testTag(tag)) {
        Box(Modifier.fillMaxWidth().padding(4.dp).aspectRatio(1.38f)
            .clip(RoundedCornerShape(12.dp)).background(GalleryColors.Surface), contentAlignment = Alignment.Center) {
            if (cover != null) {
                val request = remember(cover.volume, cover.id, cover.dateModifiedSec, thumbPx) {
                    ThumbRequest(MediaStoreSource.uriOf(cover), cover.dateModifiedSec, thumbPx)
                }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize())
            } else Icon(icon, contentDescription = null, tint = GalleryColors.MutedText, modifier = Modifier.size(32.dp))
        }
        Column(Modifier.fillMaxWidth().heightIn(min=49.dp).padding(horizontal = 10.dp, vertical = 5.dp)) {
            Text(title, color = GalleryColors.PrimaryText, fontWeight = FontWeight.Medium,
                fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, color = GalleryColors.SecondaryText, fontSize = 12.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ToolCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, tag: String,
    modifier: Modifier, onClick: () -> Unit) {
    val hero = tag == "tool_search"
    val ink = when (tag) {
        "tool_search" -> MatteBento.frost
        "tool_cleanup" -> MatteBento.dusk
        else -> MatteBento.paper
    }
    val shape = if (hero) MatteBento.featureRadius else MatteBento.radius
    val frame = modifier.matteBento(ink, shape).clickable(onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "$title, $text" }.testTag(tag)
    if (hero) {
        Row(frame.heightIn(min = 62.dp).padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ToolMark(icon, true)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, color = GalleryColors.PrimaryText, fontWeight = FontWeight.Medium, fontSize = 16.sp)
                Text(text, color = GalleryColors.SecondaryText, fontSize = 12.sp)
            }
        }
    } else {
        Column(frame.heightIn(min = 92.dp).padding(horizontal = 11.dp, vertical = 9.dp)) {
            ToolMark(icon, false)
            Spacer(Modifier.height(6.dp))
            Text(title, color = GalleryColors.PrimaryText, fontWeight = FontWeight.Medium,
                fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(text, color = GalleryColors.SecondaryText, fontSize = 11.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ToolMark(icon: androidx.compose.ui.graphics.vector.ImageVector, featured: Boolean) {
    val size = if (featured) 40.dp else 30.dp
    Box(Modifier.size(size).matteBento(MatteBento.recessed, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = GalleryColors.Accent,
            modifier = Modifier.size(if (featured) 23.dp else 18.dp))
    }
}

private data class AlbumShortcut(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val albumShortcuts = listOf(
    AlbumShortcut("DOCUMENTS", "Документы", Icons.Outlined.Description),
    AlbumShortcut("FACE_GROUPS", "По лицам", Icons.Outlined.Face),
    AlbumShortcut("SCREENSHOTS", "Снимки экрана", Icons.Outlined.CropFree),
)
private data class ContentFolder(val album: AlbumShortcut, val cover: MediaItem? = null, val count: Int? = null)
@Composable
private fun rememberContentFolders(): List<ContentFolder> {
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val results by container.searchIndex.albums.collectAsStateWithLifecycle()
    val faces by container.faceAlbums.state.collectAsStateWithLifecycle()
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val consent = remember(appContext) { io.personal.gallery.data.face.FaceConsent.forApp(appContext) }
    val faceEnabled by consent.saved.collectAsStateWithLifecycle()
    val facePaused by consent.paused.collectAsStateWithLifecycle()
    // Reopening the tab or a folder shows the last available results immediately. Never show
    // an indexed item that disappeared, changed identity, or is no longer accessible.
    return remember(results, library.byId, library.items, faces.result, faces.scanned, faceEnabled, facePaused) {
        albumShortcuts.mapNotNull { shortcut ->
            val category = io.personal.gallery.core.search.ContentAlbum.entries.find { it.name == shortcut.id }
            if (category == null) {
                val valid = if (faceEnabled == true && !facePaused) faces.result?.covers.orEmpty().flatten()
                    .filter { library.byId[it.item.id] == it.item } else emptyList()
                ContentFolder(shortcut,valid.firstOrNull()?.item,
                    if (valid.isNotEmpty()) valid.map { it.item.id }.distinct().size else null)
            }
            else {
                val matches = results[category]?.filter { library.byId[it.id] == it }
                // A physical screenshot folder already represents this exact set on many devices.
                // Keep one entry, but keep the unified album when screenshots span several folders.
                val bucket = matches?.firstOrNull()?.bucketId
                val isSamePhysicalFolder = shortcut.id == "SCREENSHOTS" && !matches.isNullOrEmpty() &&
                    bucket != null && bucket.toString().isNotBlank() && matches.all { it.bucketId == bucket } &&
                    library.items.count { it.bucketId == bucket } == matches.size
                if (isSamePhysicalFolder) null else ContentFolder(shortcut, matches?.firstOrNull(), matches?.size)
            }
        }
    }
}

@Composable
private fun ContentFolderTile(folder: ContentFolder, thumbPx: Int, open: (String) -> Unit) {
    val subtitle = folder.count?.let { RuFormats.plural(it, "файл", "файла", "файлов") }.orEmpty()
    FolderTile(folder.album.title, subtitle, folder.cover, folder.album.icon, thumbPx,
        "content_album_" + folder.album.id.lowercase()) { open(folder.album.id) }
}

@Composable
private fun ContentAlbumScreen(album: io.personal.gallery.core.search.ContentAlbum,
    reveal: RevealState, onBack: () -> Unit, onOpen: (MediaSource, MediaItem) -> Unit) {
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val ix = container.searchIndex
    val state by ix.state.collectAsStateWithLifecycle()
    val albums by ix.albums.collectAsStateWithLifecycle()
    val ids = remember(albums[album], library.byId) {
        albums[album].orEmpty().filter { library.byId[it.id] == it }.map { it.id }
    }
    BackHandler(onBack = onBack)
    MediaCollectionScreen(source = MediaSource.Picked(ids), title = album.title, titleIcon = null,
        onBack = onBack, menu = emptyList(), onOpen = onOpen, reveal = reveal, sortable = false,
        empty = {
            EmptyState(Icons.Outlined.Folder,
                if (!state.available) "Модель распознавания недоступна" else "Пока нет подходящих фото",
                if (state.running) "Альбом заполняется автоматически." else "Оригиналы остаются в своих папках.")
        })
}
