package io.personal.gallery.ui.viewer

import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.matteBento
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MenuAction
import io.personal.gallery.ui.common.OverflowMenu
import io.personal.gallery.ui.gallery.ConfirmDeleteDialog
import io.personal.gallery.ui.nav.usesFavoritesForOrdering
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.nav.itemsFor
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.delay
import java.time.ZoneId

private const val CHROME_HIDE_MS = 3_000L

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
    var dismissProgress by remember { mutableFloatStateOf(0f) }
    val videoPositions = remember { HashMap<Long, Long>() }
    LaunchedEffect(pagerState.settledPage) { dismissProgress = 0f }
    val hold = textOwner != null || trashPending || holdChrome || infoFor != null || confirmDelete != null || showTracks

    LaunchedEffect(chromeVisible, interactions, hold) {
        if (chromeVisible && !hold) {
            delay(CHROME_HIDE_MS)
            chromeVisible = false
        }
    }
    SystemBarsEffect(visible = chromeVisible)
    BackHandler { onClose(current.id) }

    fun touch() {
        interactions++
    }

    // Во время свайпа-закрытия фон растворяется, и под фото видна сетка, куда оно вернётся.
    Box(
        Modifier
            .fillMaxSize()
            .background(GalleryColors.ViewerBackground.copy(alpha = 1f - 0.85f * dismissProgress))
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
                    controlsVisible = chromeVisible && dismissProgress == 0f,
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
                    onDismissProgress = { if (page == pagerState.settledPage) dismissProgress = it },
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
                    onDismissProgress = { if (page == pagerState.settledPage) dismissProgress = it },
                    onDismiss = { if (page == pagerState.settledPage) onClose(item.id) },
                )
            }
        }

        AnimatedVisibility(
            visible = chromeVisible && textOwner == null && dismissProgress == 0f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val zone = remember { ZoneId.systemDefault() }
            val isFavorite = current.id in favorites
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal=8.dp, vertical=4.dp)
                    .height(54.dp)
                    .matteBento(MatteBento.floating, MatteBento.featureRadius)
                    .padding(horizontal=3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { onClose(current.id) }, modifier = Modifier.testTag("viewer_back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = GalleryColors.PrimaryText)
                }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        RuFormats.shortDate(current.sortTimeMs, zone),
                        color = GalleryColors.PrimaryText,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(RuFormats.time(current.sortTimeMs, zone), color = GalleryColors.SecondaryText, fontSize = 13.sp)
                }
                if (!isTrash) {
                    IconButton(
                        onClick = {
                            ops.setFavorite(listOf(current), favorite = !isFavorite)
                            touch()
                        },
                        modifier = Modifier.testTag("viewer_favorite"),
                    ) {
                        Icon(
                            if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            contentDescription = if (isFavorite) "Убрать из избранного" else "В избранное",
                            tint = if (isFavorite) GalleryColors.Accent else GalleryColors.PrimaryText,
                        )
                    }
                }
                val menu = buildList {
                    add(MenuAction("Сведения", "viewer_menu_info") { infoFor = current })
                    if (current.isVideo && player != null) {
                        add(MenuAction("Звуковые дорожки и субтитры", "viewer_menu_tracks") { showTracks = true })
                    }
                }
                OverflowMenu(menu)
            }
        }

        AnimatedVisibility(
            visible = chromeVisible && textOwner == null && dismissProgress == 0f,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal=10.dp, vertical=6.dp)
                    .matteBento(MatteBento.floating, MatteBento.navigationRadius)
                    .padding(vertical=4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (isTrash) {
                        ViewerAction(Icons.Outlined.RestoreFromTrash, "Восстановить", "viewer_restore") {
                            ops.restore(listOf(current))
                        }
                    } else {
                        ViewerAction(Icons.Outlined.Share, "Поделиться", "viewer_share") { ops.share(listOf(current)) }
                    }
                }
                if (!isTrash) {
                    IconButton(
                        enabled = !trashPending,
                        onClick = {
                            if (!trashPending) {
                                trashPending = true
                                player?.pause()
                                ops.moveToTrash(listOf(current)) {
                                    // MediaStore refresh, not an optimistic hide, determines what stays visible.
                                    trashPending = false
                                    touch()
                                }
                            }
                        },
                        modifier = Modifier.testTag("viewer_trash"),
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = "В корзину", tint = GalleryColors.Danger)
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (isTrash) {
                        ViewerAction(Icons.Outlined.DeleteForever, "Удалить навсегда", "viewer_delete_forever") {
                            confirmDelete = current
                        }
                    } else {
                        ViewerAction(Icons.Outlined.Edit, "Изменить", "viewer_edit") { onEdit(current) }
                    }
                }
            }
        }
    }

    infoFor?.let { item -> InfoSheet(item = item, onDismiss = { infoFor = null }) }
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
private fun ViewerAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    Column(
        Modifier
            .widthIn(min = 72.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = GalleryColors.PrimaryText, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, color = GalleryColors.PrimaryText, fontSize = 11.sp, maxLines = 1)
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
