package io.personal.gallery.ui.gallery

import io.personal.gallery.ui.nav.showsSizes
import io.personal.gallery.core.SizeOrder
import io.personal.gallery.core.MediaSorting
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import io.personal.gallery.ui.common.GalleryDialog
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.core.GridProfile
import io.personal.gallery.core.actionableSelection
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.selection.rememberSelectionState
import io.personal.gallery.ui.common.BarAction
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.MenuAction
import io.personal.gallery.ui.common.OverflowMenu
import io.personal.gallery.ui.common.SelectionBar
import io.personal.gallery.ui.common.SelectionAction
import io.personal.gallery.ui.common.SelectionActionRail
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.nav.usesFavoritesForOrdering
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
    onOpen: (MediaSource, MediaItem) -> Unit,
    reveal: RevealState,
    empty: @Composable () -> Unit,
    header: @Composable () -> Unit = {},
    onSettings: (() -> Unit)? = null,
    leadingCount: Int = 0,
    leadingCell: @Composable (Int, Int) -> Unit = { _, _ -> },
    /** Своя верхняя строка вместо заголовка (например, строка поиска). */
    topBar: (@Composable () -> Unit)? = null,
    /** Меню «Сначала большие / маленькие / По дате». */
    sortable: Boolean = source != MediaSource.Trash && source !is MediaSource.Large,
) {
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val favorites by container.favorites.ids.collectAsStateWithLifecycle()
    val holdPreview by container.settings.holdPreviewHome.collectAsStateWithLifecycle()
    val columnsMap by container.settings.columns.collectAsStateWithLifecycle()

    // A fixed set of contexts, not file or folder identifiers. No history of opened media.
    val sortScope = when (source) {
        MediaSource.All -> "library"
        is MediaSource.Bucket -> "folders"
        MediaSource.AllPhotos -> "photos"
        MediaSource.AllVideos -> "videos"
        MediaSource.Favorites -> "favorites"
        else -> null
    }
    val smartInFolder = source is MediaSource.Bucket || source == MediaSource.AllPhotos || source == MediaSource.AllVideos
    var order by rememberSaveable(source) {
        val saved = if (sortable && sortScope != null) container.settings.fileOrder(sortScope) else SizeOrder.DATE
        mutableStateOf(if (!smartInFolder && saved == SizeOrder.SMART) SizeOrder.DATE else saved)
    }
    fun setOrder(value: SizeOrder) {
        order = value
        if (sortable && sortScope != null) container.settings.setFileOrder(sortScope, value)
    }
    // Порядок по размеру — тот же набор в другом порядке; просмотр листает так же, как сетка.
    val shown = if (order == SizeOrder.DATE || !sortable) source else MediaSource.Sorted(source, order)
    val favoritesKey = if (shown.usesFavoritesForOrdering()) favorites else null
    val items = remember(shown, library, favoritesKey) { itemsFor(shown, library, favorites) }
    val model = remember(shown, library, items) { gridModelFor(shown, library, items) }
    val sortMenu = if (!sortable) menu else listOfNotNull(
        MenuAction("Избранное в начале недели", "sort_smart") { setOrder(SizeOrder.SMART) }.takeIf { smartInFolder && order != SizeOrder.SMART },
        MenuAction("Сначала большие", "sort_largest") { setOrder(SizeOrder.LARGEST) }.takeIf { order != SizeOrder.LARGEST },
        MenuAction("Сначала маленькие", "sort_smallest") { setOrder(SizeOrder.SMALLEST) }.takeIf { order != SizeOrder.SMALLEST },
        MenuAction("По дате", "sort_date") { setOrder(SizeOrder.DATE) }.takeIf { order != SizeOrder.DATE },
    ) + menu

    val profile = currentGridProfile()
    val columns = columnsMap[profile] ?: profile.default
    var showGrid by rememberSaveable { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val selection = rememberSelectionState()
    val isTrash = source == MediaSource.Trash
    val selectableIds = remember(items) { items.filterNot { it.ambiguousId }.map { it.id } }
    val allSelected = selectableIds.isNotEmpty() && selectableIds.all { it in selection.selected }
    val selectedTargets = remember(items, selection.selected) { items.actionableSelection(selection.selected) }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }

    BackHandler(enabled = selection.active) { selection.clear() }

    fun selectedItems(): List<MediaItem> = items.actionableSelection(selection.selected)

    Column(Modifier.fillMaxSize()) {
        if (selection.active) {
            SelectionBar(count = selectedTargets.size, onClose = selection::clear)
        } else if (topBar != null) {
            topBar()
        } else {
            TitleBar(title = title, icon = titleIcon, onBack = onBack, onSettings = onSettings,
                menu = if(isTrash || items.isEmpty()) menu else listOf(MenuAction("Сетка · $columns", "menu_grid") { showGrid = true }) + (if (items.size > 1) sortMenu else menu))
        }
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !library.loaded -> Column(
                    modifier = Modifier.align(Alignment.Center).testTag("library_loading"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = GalleryColors.Accent)
                    Text("Загружаем фотографии…", color = GalleryColors.SecondaryText,
                        modifier = Modifier.padding(top = 12.dp))
                }
                model.isEmpty && leadingCount == 0 -> empty()
                else -> MediaGrid(
                    model = model,
                    leadingCount = leadingCount,
                    leadingCell = leadingCell,
                    columns = columns,
                    state = gridState,
                    selection = selection,
                    onOpen = { onOpen(shown, it) },
                    onPinch = { zoomIn -> container.settings.setColumns(profile, profile.step(columns, zoomIn)) },
                    trashMode = isTrash,
                    sizeLabels = shown.showsSizes(),
                    // The gesture belongs to the source, not a particular sort order.
                    onReviewTrash = if (!isTrash && holdPreview)
                        { item -> ops.moveToTrash(listOf(item)); Unit } else null,
                    revealId = reveal.id,
                    onRevealHandled = { reveal.id = null },
                )
            }
            if (selection.active && !isTrash) {
                val allFavorite = selectedTargets.isNotEmpty() && selectedTargets.all { it.id in favorites }
                SelectionActionRail(
                    actions = listOf(
                        SelectionAction(Icons.Outlined.Delete, "В корзину", "action_trash", selectedTargets.isNotEmpty(), danger = true) {
                            ops.moveToTrash(selectedTargets) { ok -> if (ok) selection.clear() }
                        },
                        SelectionAction(Icons.Outlined.Share, "Поделиться", "action_share", selectedTargets.isNotEmpty()) {
                            ops.share(selectedTargets)
                        },
                        SelectionAction(if (allFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            if (allFavorite) "Убрать из избранного" else "В избранное", "action_favorite", selectedTargets.isNotEmpty()) {
                            ops.setFavorite(selectedTargets, favorite = !allFavorite)
                        },
                        SelectionAction(if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                            if (allSelected) "Снять выделение" else "Выбрать все", "action_select_all", selectableIds.isNotEmpty()) {
                            if (allSelected) selection.clear() else selection.selectAll(selectableIds)
                        },
                    ),
                )
            }
            if (selection.active && isTrash) {
                // Restore/delete remain the two explicit bottom actions, never duplicated here.
                SelectionActionRail(listOf(
                    SelectionAction(if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                        if (allSelected) "Снять выделение" else "Выбрать все", "action_select_all", selectableIds.isNotEmpty()) {
                        if (allSelected) selection.clear() else selection.selectAll(selectableIds)
                    },
                ))
            }
        }
        if(isTrash && items.isNotEmpty()) {
            val targets = if(selection.active) selectedItems() else items.filterNot { it.ambiguousId }
            Column(Modifier.fillMaxWidth().background(GalleryColors.Glass)
                .padding(horizontal=16.dp,vertical=10.dp)) {
                if (!selection.active) Text("Все файлы: "+targets.size,
                    color=GalleryColors.SecondaryText,
                    style=androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    modifier=Modifier.padding(bottom=6.dp).testTag("trash_action_scope"))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick={ops.restore(targets){ok->if(ok)selection.clear()}},
                        enabled=targets.isNotEmpty(),modifier=Modifier.weight(1f).testTag("action_restore")) {
                        Text("Восстановить")
                    }
                    Button(onClick={confirmDelete=targets},enabled=targets.isNotEmpty(),
                        colors=ButtonDefaults.buttonColors(containerColor=GalleryColors.Danger.copy(alpha=.16f),
                            contentColor=GalleryColors.Danger),
                        modifier=Modifier.weight(1f).testTag("action_delete_forever")) { Text("Удалить") }
                }
            }
        }
    }

    if (showGrid) GridColumnsDialog(profile, columns, choose = { n ->
        container.settings.setColumns(profile, n)
        showGrid = false
    }, close = { showGrid = false })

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
    GalleryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить ${RuFormats.plural(count, "файл", "файла", "файлов")}?") },
        text = { Text("Безвозвратно. Восстановить эти файлы не получится.") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Удалить", color = GalleryColors.Danger) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
