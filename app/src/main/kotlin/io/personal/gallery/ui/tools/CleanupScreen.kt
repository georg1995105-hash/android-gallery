package io.personal.gallery.ui.tools

import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.matteBento
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.cleanup.CleanupGroup
import io.personal.gallery.core.cleanup.GroupKind
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.ui.common.EmptyState
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.common.SelectionBar
import io.personal.gallery.ui.common.SelectionActionRail
import io.personal.gallery.ui.common.SelectionAction
import androidx.compose.ui.semantics.onLongClick
import io.personal.gallery.selection.ReviewCallbacks
import io.personal.gallery.selection.heldReviewTile
import io.personal.gallery.ui.gallery.rememberHeldSession
import io.personal.gallery.ui.gallery.HeldReviewOverlay
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.theme.GalleryColors

/**
 * «Разобрать»: точные копии, серии, похожие фото и видео. Для каждой группы предложен кадр, который стоит
 * оставить (лучший по резкости, лицам и экспозиции; у копий — самый ранний). Ничего не выбирается и не удаляется
 * само: пользователь отмечает файлы или нажимает «Оставить лучший», затем — «В корзину» (с подтверждением Android).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CleanupScreen(onBack: () -> Unit, onOpen: (MediaSource, MediaItem) -> Unit) {
    val container = LocalAppContainer.current
    val ops = LocalMediaOps.current
    val previewEnabled by container.settings.holdPreviewHome.collectAsStateWithLifecycle()
    val library by container.media.library.collectAsStateWithLifecycle()
    val analyzer = container.analyzer
    val state by analyzer.state.collectAsStateWithLifecycle()
    LaunchedEffect(library.items, library.loaded) { if (library.loaded) analyzer.start(library.items.filterNot { it.ambiguousId }) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    BackHandler { if (selected.isNotEmpty()) selected = emptyList() else onBack() }

    // Только существующие файлы: удалённые в корзину сразу пропадают из групп.
    val groups = remember(state.groups, library) {
        state.groups.mapNotNull { g ->
            val ids = g.ids.filter { it in library.byId }
            if (ids.size < 2) null else g.copy(ids = ids, keep = if (g.keep in ids) g.keep else ids.first())
        }
    }
    val selectedSet = selected.toSet()
    val eligibleIds = remember(groups, library) { groups.flatMap { it.ids }.distinct().filter { library.byId[it]?.ambiguousId == false } }
    val selectedItems = remember(eligibleIds, selected, library) { eligibleIds.filter { it in selectedSet }.mapNotNull { library.byId[it] } }
    val favorites by container.favorites.ids.collectAsStateWithLifecycle()
    val allSelected = eligibleIds.isNotEmpty() && eligibleIds.all { it in selectedSet }
    fun size(id: Long) = library.byId[id]?.sizeBytes ?: 0L
    fun toggle(id: Long) { selected = if (id in selectedSet) selected - id else selected + id }
    fun keepBest(g: CleanupGroup) {
        val extra = g.ids.filter { it != g.keep }
        selected = (selected.filter { it !in g.ids } + extra)
    }

    val review = rememberHeldSession(
        allowed = { io.personal.gallery.core.selection.HoldPreviewZone.allowed(previewEnabled, selected.isNotEmpty(), false) }, resolve = { library.byId[it] },
        requestTrash = { ops.moveToTrash(listOf(it)) }, selectOne = { selected = listOf(it) },
    )
    val allFavorite = selectedItems.isNotEmpty() && selectedItems.all { it.id in favorites }
    val secondaryActions = listOf(
        SelectionAction(if (allFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
            if (allFavorite) "Убрать из избранного" else "В избранное", "action_favorite", selectedItems.isNotEmpty()) {
            ops.setFavorite(selectedItems, favorite = !allFavorite)
        },
        SelectionAction(if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
            if (allSelected) "Снять выделение" else "Выбрать все", "action_select_all", eligibleIds.isNotEmpty()) {
            selected = if (allSelected) emptyList() else eligibleIds
        },
    )
    Column(Modifier.fillMaxSize().background(GalleryColors.Background)) {
        if (selected.isNotEmpty()) SelectionBar(count = selectedItems.size, onClose = { selected = emptyList() }, secondaryActions = secondaryActions)
        else TitleBar(title = "Разобрать", onBack = onBack)
        if (state.running) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("cleanup_progress")) {
                Text("${state.stage}: ${state.done} из ${state.total}", color = GalleryColors.SecondaryText, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                    color = GalleryColors.Accent,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
            if (state.analyzed && groups.isEmpty()) {
                EmptyState(Icons.Outlined.AutoAwesomeMosaic, "Всё в порядке", "Копий, серий и похожих снимков не найдено.")
            } else LazyColumn(Modifier.fillMaxSize().blur(if (review.item != null) 12.dp else 0.dp).testTag("cleanup_list")) {
                for (kind in GroupKind.entries) {
                    val ofKind = groups.filter { it.kind == kind }
                    if (ofKind.isEmpty()) continue
                    val reclaim = ofKind.sumOf { g -> g.ids.filter { it != g.keep }.sumOf(::size) }
                    item(key = "h_${kind.name}") {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(kind.title, color = GalleryColors.PrimaryText, fontSize = 16.sp)
                                Text("${RuFormats.plural(ofKind.size, "группа", "группы", "групп")} · можно освободить ${RuFormats.size(reclaim)}",
                                    color = GalleryColors.SecondaryText, fontSize = 12.sp)
                            }
                            TextButton(onClick = { ofKind.forEach(::keepBest) }, modifier = Modifier.testTag("cleanup_pick_${kind.name}")) {
                                Text("Выбрать лишние", fontSize = 13.sp)
                            }
                        }
                    }
                    items(ofKind, key = { g -> "${kind.name}_${g.ids.first()}" }) { g ->
                        GroupCard(g, library.byId, state.reasons[g.keep].orEmpty(), selectedSet, ::size,
                            review = review, onToggle = ::toggle, onKeepBest = { keepBest(g) },
                            onOpen = { item -> onOpen(MediaSource.Picked(g.ids), item) })
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
            val heldId = review.item?.id
            val keepGroup = if (heldId == null) null else groups.firstOrNull { it.keep == heldId }
            HeldReviewOverlay(review, with(LocalDensity.current) { 112.dp.toPx().toInt() },
                designation = keepGroup?.let { if (it.kind == GroupKind.DUPLICATE) "Оригинал" else "Лучший" })
            if (selected.isNotEmpty()) {
                SelectionActionRail(listOf(
                    SelectionAction(Icons.Outlined.Share, "Поделиться", "action_share", selectedItems.isNotEmpty()) {
                        ops.share(selectedItems)
                    },
                    SelectionAction(Icons.Outlined.Delete, "В корзину", "cleanup_trash", selectedItems.isNotEmpty(), danger = true) {
                        ops.moveToTrash(selectedItems) { ok -> if (ok) selected = emptyList() }
                    },
                ))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupCard(
    g: CleanupGroup,
    byId: Map<Long, MediaItem>,
    reasons: List<String>,
    selected: Set<Long>,
    sizeOf: (Long) -> Long,
    review: ReviewCallbacks,
    onToggle: (Long) -> Unit,
    onKeepBest: () -> Unit,
    onOpen: (MediaItem) -> Unit,
) {
    val reclaim = g.ids.filter { it != g.keep }.sumOf(sizeOf)
    val keepLabel = if (g.kind == GroupKind.DUPLICATE) "Оригинал" else "Лучший"
    val thumbDp = 112.dp
    val thumbPx = with(LocalDensity.current) { thumbDp.toPx() }.toInt()
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        .matteBento(MatteBento.paper).padding(12.dp)
        .testTag("cleanup_group")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${RuFormats.plural(g.ids.size, "файл", "файла", "файлов")} · освободится ${RuFormats.size(reclaim)}" +
                if (reasons.isNotEmpty()) " · лучший: ${reasons.joinToString(", ")}" else "",
                color = GalleryColors.SecondaryText, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            TextButton(onClick = onKeepBest, modifier = Modifier.testTag("cleanup_keep_best")) {
                Text(if (g.kind == GroupKind.DUPLICATE) "Оставить оригинал" else "Оставить лучший", fontSize = 12.sp)
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(g.ids, key = { it }) { id ->
                val item = byId[id] ?: return@items
                val isSelected = id in selected
                Column(Modifier.width(thumbDp)) {
                    Box(
                        Modifier.size(thumbDp).clip(RoundedCornerShape(8.dp))
                            .then(if (isSelected) Modifier.border(3.dp, GalleryColors.Danger, RoundedCornerShape(8.dp)) else Modifier)
                            .heldReviewTile(id, if (selected.isEmpty()) review else null, onSelect = onToggle)
                            .combinedClickable(
                                onClickLabel = if (selected.isEmpty()) "Открыть" else "Изменить выбор",
                                onClick = { if (selected.isEmpty()) onOpen(item) else onToggle(id) },
                                onLongClick = null, // heldReviewTile owns the complete long-press gesture.
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = "${if (item.isVideo) "Видео" else "Фото"}, ${RuFormats.size(item.sizeBytes)}" +
                                    if (id == g.keep) ", $keepLabel" else ""
                                this.selected = isSelected
                                onLongClick("Изменить выбор") { onToggle(id); true }
                            }
                            .testTag("cleanup_item_$id"),
                    ) {
                        AsyncImage(
                            model = remember(item.id, item.dateModifiedSec, thumbPx) {
                                ThumbRequest(MediaStoreSource.uriOf(item), item.dateModifiedSec, thumbPx)
                            },
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().background(GalleryColors.SurfaceElevated),
                        )
                        if (id == g.keep) Text(keepLabel, color = Color.White, fontSize = 11.sp,
                            modifier = Modifier.align(Alignment.TopStart).background(GalleryColors.Accent, RoundedCornerShape(bottomEnd = 6.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp))
                        Box(
                            modifier = Modifier.align(Alignment.TopEnd).size(48.dp)
                                .toggleable(value = isSelected, role = androidx.compose.ui.semantics.Role.Checkbox) { onToggle(id) }
                                .semantics { contentDescription = "Выбор файла" }
                                .testTag("cleanup_select_$id"),
                            contentAlignment = Alignment.TopEnd,
                        ) {
                            Box(
                                Modifier.padding(4.dp).size(22.dp)
                                    .background(if (isSelected) Color.White else Color.Black.copy(alpha = 0.45f), CircleShape)
                                    .border(1.5.dp, Color.White, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) Icon(Icons.Filled.CheckCircle, null, tint = GalleryColors.Danger)
                            }
                        }
                    }
                    Text(RuFormats.size(item.sizeBytes), color = GalleryColors.MutedText, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
    }
}
