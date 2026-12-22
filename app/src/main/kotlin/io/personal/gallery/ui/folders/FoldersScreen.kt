package io.personal.gallery.ui.folders

import io.personal.gallery.ui.nav.Overlay
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.Inventory2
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
fun FoldersTab(menu: List<MenuAction>, reveal: RevealState, onOpen: (MediaSource, MediaItem) -> Unit, onTool: (Overlay) -> Unit = {}) {
    var open by rememberSaveable { mutableStateOf<MediaSource?>(null) }
    val overviewState = rememberLazyGridState()
    val current = open
    if (current == null) {
        FoldersOverview(menu = menu, state = overviewState, onOpenFolder = { open = it }, onTool = onTool)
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
private fun FoldersOverview(menu: List<MenuAction>, state: LazyGridState, onOpenFolder: (MediaSource) -> Unit, onTool: (Overlay) -> Unit) {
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
    val config = LocalConfiguration.current
    val columns = if (config.smallestScreenWidthDp >= 600) (config.screenWidthDp / 200).coerceIn(3, 5) else 2
    val cellPx = with(LocalDensity.current) { (config.screenWidthDp.dp / columns).toPx() }.toInt()
    val thumbPx = ThumbnailSize.bucket(cellPx)
    val sorting = if (smart)
        MenuAction("Папки: по дате", "folder_sort_date") { container.settings.setSmartFolders(false) }
    else
        MenuAction("Умная сортировка папок", "folder_sort_smart") { container.settings.setSmartFolders(true) }

    Column(Modifier.fillMaxSize()) {
        TitleBar(title = "Папки", icon = Icons.Outlined.Folder, menu = listOf(sorting) + menu)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !library.loaded -> CircularProgressIndicator(color = GalleryColors.Accent, modifier = Modifier.align(Alignment.Center))
                cards.isEmpty() -> EmptyState(Icons.Outlined.Folder, "Нет папок с медиа", "Фото и видео на устройстве не найдены.")
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = state,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize().testTag("folders_grid"),
                ) {
                    // Инструменты места на устройстве — одна строка над папками, без новых вкладок и кнопок на панелях.
                    item(key = "tools", span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Поиск — здесь, а не на главной ленте: там по замыслу только фото по датам.
                            ToolCard(Icons.Outlined.Search, "Поиск по фото", "По содержимому и тексту на фото", "tool_search",
                                Modifier.fillMaxWidth()) { onTool(Overlay.Search) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ToolCard(Icons.Outlined.AutoAwesomeMosaic, "Разобрать", "Дубликаты и похожие", "tool_cleanup",
                                    Modifier.weight(1f)) { onTool(Overlay.Cleanup) }
                                ToolCard(Icons.Outlined.Inventory2, "Крупные файлы", "От самых больших", "tool_large",
                                    Modifier.weight(1f)) { onTool(Overlay.LargeFiles) }
                            }
                        }
                    }
                    items(cards, key = { it.source.toString() }) { card ->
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
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "${card.title}, $countText" }
            .testTag("folder_${card.title}"),
    ) {
        AsyncImage(
            model = remember(card.cover.id, card.cover.dateModifiedSec, thumbPx) {
                ThumbRequest(MediaStoreSource.uriOf(card.cover), card.cover.dateModifiedSec, thumbPx)
            },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(GalleryColors.Surface),
        )
        Spacer(Modifier.height(6.dp))
        Text(card.title, color = GalleryColors.PrimaryText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(countText, color = GalleryColors.MutedText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ToolCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, tag: String,
    modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(GalleryColors.Surface)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$title, $text" }
            .testTag(tag)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = GalleryColors.Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, color = GalleryColors.PrimaryText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text, color = GalleryColors.MutedText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
