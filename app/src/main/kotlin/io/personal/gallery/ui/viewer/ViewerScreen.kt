package io.personal.gallery.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.outlined.Info
import io.personal.gallery.data.ViewerTool
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import io.personal.gallery.core.MediaItem
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.gallery.ConfirmDeleteDialog
import io.personal.gallery.ui.nav.usesFavoritesForOrdering
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.nav.itemsFor
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.delay

private const val PHOTO_CHROME_MS = 3_000L
private const val VIDEO_CHROME_MS = 2_000L

/**
 * Просмотр фото и видео из того же контекста (лента, папка, избранное, корзина).
 * Панели скрываются через ~3 с без действий; касание возвращает. Ориентация не фиксируется.
 */
@Composable
fun ViewerScreen(
    source: MediaSource,
    startId: Long,
    focusId: Long?,
    onEdit: (MediaItem) -> Unit,
    onClose: (lastId: Long?) -> Unit,
) {
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val favorites by container.favorites.ids.collectAsStateWithLifecycle()
    val favoritesKey = if (source.usesFavoritesForOrdering()) favorites else null
    val items = remember(source, library, favoritesKey) { itemsFor(source, library, favorites) }
    val currentOnClose by rememberUpdatedState(onClose)

    if (items.isEmpty()) {
        LaunchedEffect(Unit) { currentOnClose(null) }
        Box(Modifier.fillMaxSize().background(GalleryColors.ViewerBackground))
        return
    }

    val initialPage = remember { items.indexOfFirst { it.id == startId }.coerceAtLeast(0) }
    val pagerState = rememberPagerState(initialPage = initialPage) { items.size }
    val current = items.getOrNull(pagerState.currentPage) ?: items.last()

    // Переход к элементу, который появится позже (сохранённая копия после редактирования).
    var focusHandled by remember(focusId) { mutableStateOf(focusId == null) }
    LaunchedEffect(focusId, items) {
        if (focusHandled || focusId == null) return@LaunchedEffect
        val index = items.indexOfFirst { it.id == focusId }
        if (index >= 0) {
            pagerState.scrollToPage(index)
            focusHandled = true
        }
    }
    val isTrash = source == MediaSource.Trash
    var textOwner by remember { mutableStateOf<Long?>(null) }

    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    var interactions by remember { mutableIntStateOf(0) }
    var trashPending by remember { mutableStateOf(false) }
    var holdChrome by remember { mutableStateOf(false) }
    var infoFor by remember { mutableStateOf<MediaItem?>(null) }
    var confirmDelete by remember { mutableStateOf<MediaItem?>(null) }
    var player by remember { mutableStateOf<Player?>(null) }
    var showTracks by remember { mutableStateOf(false) }
    val dismissProgress = remember { mutableFloatStateOf(0f) }
    val dismissing by remember { derivedStateOf { dismissProgress.floatValue > 0f } }
    val videoPositions = remember { HashMap<Long, Long>() }
    LaunchedEffect(pagerState.settledPage) { dismissProgress.floatValue = 0f }
    val hold = textOwner != null || trashPending || holdChrome || infoFor != null || confirmDelete != null || showTracks

    val toolbarOrder by container.settings.viewerTools.collectAsStateWithLifecycle()
    LaunchedEffect(current.id, chromeVisible, interactions, hold) {
        if (chromeVisible && !hold) {
            delay(if (current.isVideo) VIDEO_CHROME_MS else PHOTO_CHROME_MS)
            chromeVisible = false
        }
    }
    SystemBarsEffect(visible = chromeVisible || dismissing)
    BackHandler { onClose(current.id) }

    fun touch() {
        interactions++
    }

    // Draw only the viewer backdrop, without recomposing the pager for every drag frame.
    // The existing collection underneath is never replaced with a screenshot or a gradient.
    val backdrop = GalleryColors.ViewerBackground
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val alpha = (1f - 2.5f * dismissProgress.floatValue).coerceIn(0f, 1f)
                if (alpha > 0f) drawRect(backdrop.copy(alpha = alpha))
            }
            .testTag("viewer"),
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = textOwner == null,
            key = { items[it].id },
            beyondViewportPageCount = 1,
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxSize().testTag("viewer_pager"),
        ) { page ->
            val item = items[page]
            if (item.isVideo) {
                VideoPage(
                    item = item,
                    isCurrent = page == pagerState.settledPage,
                    controlsVisible = chromeVisible && !dismissing,
                    onToggleControls = {
                        chromeVisible = !chromeVisible
                        touch()
                    },
                    onInteraction = ::touch,
                    onHoldControls = { holdChrome = it },
                    onPlayer = { player = it },
                    startPositionMs = videoPositions[item.id] ?: 0L,
                    onSavePosition = { videoPositions[item.id] = it },
                    dismissEnabled = true,
                    onDismissProgress = { if (page == pagerState.settledPage) dismissProgress.floatValue = it },
                    onDismiss = { if (page == pagerState.settledPage) onClose(item.id) },
                )
            } else {
                PhotoPage(
                    item = item,
                    liveTextEnabled = !isTrash && page == pagerState.settledPage && !pagerState.isScrollInProgress,
                    onTextModeChange = { open ->
                        if (open) textOwner = item.id else if (textOwner == item.id) textOwner = null
                    },
                    onTap = {
                        chromeVisible = !chromeVisible
                        touch()
                    },
                    dismissEnabled = page == pagerState.settledPage,
                    onDismissProgress = { if (page == pagerState.settledPage) dismissProgress.floatValue = it },
                    onDismiss = { if (page == pagerState.settledPage) onClose(item.id) },
                )
            }
        }

        // Do not float the previous toolbar over the grid while media is moving.
        // Ordinary tap/timeout transitions still use the existing fade.
        if (!dismissing) AnimatedVisibility(
            visible = chromeVisible && textOwner == null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 9.dp)
                    .widthIn(max = 400.dp)
                    .fillMaxWidth()
                    .background(GalleryColors.ViewerControls, RoundedCornerShape(22.dp))
                    .border(1.dp, Color.White.copy(alpha=.28f), RoundedCornerShape(22.dp))
                    .testTag("viewer_tools"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                for (tool in toolbarOrder) {
                    when (tool) {
                        ViewerTool.SHARE -> if (isTrash) {
                            ViewerAction(Icons.Outlined.RestoreFromTrash, "Восстановить", "viewer_restore") {
                                ops.restore(listOf(current))
                            }
                        } else ViewerAction(Icons.Outlined.Share, tool.label, "viewer_share") { ops.share(listOf(current)) }
                        ViewerTool.FAVORITE -> if (!isTrash) {
                            val marked = current.id in favorites
                            ViewerAction(if (marked) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                if (marked) "Убрать из избранного" else "В избранное", "viewer_favorite",
                                tint = if (marked) GalleryColors.Accent else Color.White) {
                                ops.setFavorite(listOf(current), favorite = !marked)
                                touch()
                            }
                        }
                        ViewerTool.TRASH -> if (isTrash) {
                            ViewerAction(Icons.Outlined.DeleteForever, "Удалить навсегда", "viewer_delete_forever",
                                tint = GalleryColors.Danger) { confirmDelete = current }
                        } else {
                            ViewerAction(Icons.Outlined.Delete, tool.label, "viewer_trash", enabled = !trashPending,
                                tint = GalleryColors.Danger) {
                                if (!trashPending) {
                                    trashPending = true
                                    player?.pause()
                                    ops.moveToTrash(listOf(current)) { trashPending = false; touch() }
                                }
                            }
                        }
                        ViewerTool.EDIT -> if (!isTrash) {
                            ViewerAction(Icons.Outlined.Edit, tool.label, "viewer_edit") { onEdit(current) }
                        }
                        ViewerTool.INFO -> ViewerAction(Icons.Outlined.Info, tool.label, "viewer_menu_info") { infoFor = current }
                    }
                }
            }
        }
    }

    infoFor?.let { item ->
        InfoSheet(item = item, onDismiss = { infoFor = null },
            onTracks = if (item.isVideo && player != null) ({ infoFor = null; showTracks = true }) else null)
    }
    confirmDelete?.let { item ->
        ConfirmDeleteDialog(
            count = 1,
            onConfirm = {
                confirmDelete = null
                ops.deleteForever(listOf(item))
            },
            onDismiss = { confirmDelete = null },
        )
    }
    val activePlayer = player
    if (showTracks && activePlayer != null) TracksDialog(activePlayer) { showTracks = false }
}

@Composable
private fun ViewerAction(
    icon: ImageVector, label: String, tag: String, enabled: Boolean = true,
    tint: Color = Color.White, onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).testTag(tag)) {
        Icon(icon, contentDescription = label, tint = if (enabled) tint else tint.copy(alpha = 0.45f),
            modifier = Modifier.size(22.dp))
    }
}

/** Скрытие системных панелей вместе с панелями просмотра; при выходе панели возвращаются. */
@Composable
private fun SystemBarsEffect(visible: Boolean) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    DisposableEffect(window) {
        onDispose {
            window?.let { WindowCompat.getInsetsController(it, view).show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
    LaunchedEffect(window, visible) {
        val w = window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(w, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) controller.show(WindowInsetsCompat.Type.systemBars())
        else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
