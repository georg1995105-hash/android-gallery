package io.personal.gallery.ui.gallery

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.core.GridProfile
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.selection.rememberSelectionState
import io.personal.gallery.ui.common.BarAction
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MenuAction
import io.personal.gallery.ui.common.OverflowMenu
import io.personal.gallery.ui.common.SelectionBar
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.nav.gridModelFor
import io.personal.gallery.ui.nav.itemsFor
import io.personal.gallery.ui.theme.GalleryColors

@Composable
fun currentGridProfile(): GridProfile {
    val config = LocalConfiguration.current
    return GridProfile.of(config.smallestScreenWidthDp, config.orientation == Configuration.ORIENTATION_LANDSCAPE)
}

/** Состояние «показать элемент после возврата из просмотра». */
class RevealState {
    var id: Long? by mutableStateOf(null)
}

/**
 * Общий экран сетки для «Фото», папки, «Избранного» и «Корзины»:
 * одинаковые просмотр, выделение и действия (ТЗ D: «внутри папки та же сетка»).
 */
@Composable
fun MediaCollectionScreen(
    source: MediaSource,
    title: String,
    titleIcon: ImageVector?,
    onBack: (() -> Unit)?,
    menu: List<MenuAction>,
    onOpen: (MediaItem) -> Unit,
    reveal: RevealState,
    empty: @Composable () -> Unit,
    header: @Composable () -> Unit = {},
) {
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val favorites by container.favorites.ids.collectAsStateWithLifecycle()
    val columnsMap by container.settings.columns.collectAsStateWithLifecycle()

    val favoritesKey = if (source == MediaSource.Favorites) favorites else null
    val items = remember(source, library, favoritesKey) { itemsFor(source, library, favorites) }
    val model = remember(source, library, items) { gridModelFor(source, library, items) }

    val profile = currentGridProfile()
    val columns = columnsMap[profile] ?: profile.default
    val gridState = rememberLazyGridState()
    val selection = rememberSelectionState()
    val isTrash = source == MediaSource.Trash
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }

    BackHandler(enabled = selection.active) { selection.clear() }

    fun selectedItems(): List<MediaItem> = items.filter { it.id in selection.selected }

    Column(Modifier.fillMaxSize()) {
        if (selection.active) {
            SelectionBar(count = selection.count, onClose = selection::clear) {
                if (isTrash) {
                    BarAction(Icons.Outlined.RestoreFromTrash, "Восстановить", "action_restore", selection.count > 0) {
                        ops.restore(selectedItems()) { ok -> if (ok) selection.clear() }
                    }
                    BarAction(Icons.Outlined.DeleteForever, "Удалить навсегда", "action_delete_forever", selection.count > 0) {
                        confirmDelete = selectedItems()
                    }
                } else {
                    val allFavorite = selection.count > 0 && selection.selected.all { it in favorites }
                    BarAction(Icons.Outlined.Share, "Поделиться", "action_share", selection.count > 0) {
                        ops.share(selectedItems())
                    }
                    BarAction(
                        if (allFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        if (allFavorite) "Убрать из избранного" else "В избранное",
                        "action_favorite",
                        selection.count > 0,
                    ) {
                        ops.setFavorite(selectedItems(), favorite = !allFavorite)
                    }
                    BarAction(Icons.Outlined.Delete, "В корзину", "action_trash", selection.count > 0) {
                        ops.moveToTrash(selectedItems()) { ok -> if (ok) selection.clear() }
                    }
                }
                OverflowMenu(
                    listOf(MenuAction("Выбрать все", "action_select_all") { selection.selectAll(items.map { it.id }) }),
                )
            }
        } else {
            TitleBar(title = title, icon = titleIcon, onBack = onBack, menu = menu)
        }
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !library.loaded -> CircularProgressIndicator(
                    color = GalleryColors.Accent,
                    modifier = Modifier.align(Alignment.Center),
                )
                model.isEmpty -> empty()
                else -> MediaGrid(
                    model = model,
                    columns = columns,
                    state = gridState,
                    selection = selection,
                    onOpen = onOpen,
                    onPinch = { zoomIn -> container.settings.setColumns(profile, profile.step(columns, zoomIn)) },
                    trashMode = isTrash,
                    revealId = reveal.id,
                    onRevealHandled = { reveal.id = null },
                )
            }
        }
    }

    confirmDelete?.let { targets ->
        ConfirmDeleteDialog(
            count = targets.size,
            onConfirm = {
                confirmDelete = null
                ops.deleteForever(targets) { ok -> if (ok) selection.clear() }
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

/** Отдельное явное подтверждение окончательного удаления (ТЗ F). Затем Android спросит ещё раз. */
@Composable
fun ConfirmDeleteDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить навсегда ${RuFormats.plural(count, "файл", "файла", "файлов")}?") },
        text = { Text("Файлы будут удалены с устройства без возможности восстановления. Android дополнительно запросит подтверждение.") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Удалить навсегда", color = GalleryColors.Danger) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
        containerColor = GalleryColors.SurfaceElevated,
    )
}
