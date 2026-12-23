package io.personal.gallery.ui.gallery

import io.personal.gallery.ui.theme.MatteBento
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.personal.gallery.core.selection.HoldReview
import io.personal.gallery.core.GridModel
import io.personal.gallery.core.HeaderEntry
import io.personal.gallery.core.MediaEntry
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.ThumbnailSize
import io.personal.gallery.core.TrashInfo
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.selection.GridGestureCallbacks
import io.personal.gallery.selection.SelectionState
import io.personal.gallery.selection.mediaGridGestures
import io.personal.gallery.ui.nav.itemById
import io.personal.gallery.ui.theme.GalleryColors
import java.time.ZoneId

private val GAP = 3.dp

/**
 * Плотная сетка медиа с заголовками месяцев, выделением протягиванием и масштабом щипком.
 * [revealId] — после возврата из просмотра прокрутить к этому элементу, если он вне экрана.
 */
@Composable
fun MediaGrid(
    model: GridModel,
    columns: Int,
    state: LazyGridState,
    selection: SelectionState,
    onOpen: (MediaItem) -> Unit,
    onPinch: (zoomIn: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    trashMode: Boolean = false,
    sizeLabels: Boolean = false,
    revealId: Long? = null,
    onRevealHandled: () -> Unit = {},
    leadingCount: Int = 0,
    leadingCell: @Composable (Int, Int) -> Unit = { _, _ -> },
    onReviewTrash: ((MediaItem) -> Unit)? = null,
    onReviewShare: ((MediaItem) -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val frameScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val edgePx = with(density) { 72.dp.toPx() }
    val maxSpeed = with(density) { 1600.dp.toPx() }

    val currentTrashMode by rememberUpdatedState(trashMode)
    val currentReview by rememberUpdatedState(onReviewTrash)
    val currentShare by rememberUpdatedState(onReviewShare)
    val currentModel by rememberUpdatedState(model)
    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentOnPinch by rememberUpdatedState(onPinch)

    val review = rememberHeldSession(
        allowed = { io.personal.gallery.core.selection.HoldPreviewZone.allowed(
            currentReview != null, selection.active, currentTrashMode) }, resolve = { currentModel.itemById(it) },
        requestTrash = { currentReview?.invoke(it) }, selectOne = { selection.selectSingle(it) },
        selectRecent = {
            val ids = recentHeldIds(currentModel.entries.asSequence().filterIsInstance<MediaEntry>().map { it.item })
            if (ids.isNotEmpty()) selection.selectAll(ids)
        },
        shareOne = { currentShare?.invoke(it) },
    )
    val callbacks = remember(selection, review) {
        object : GridGestureCallbacks {
            override fun onPreviewStart(id: Long) = review.onPreviewStart(id)
            override fun hitTarget(pointInRoot: Offset?, delta: Offset, inferred: HoldReview.Choice) =
                review.hitTarget(pointInRoot, delta, inferred)
            override fun onPreviewDirection(choice: HoldReview.Choice) = review.onPreviewDirection(choice)
            override fun onPreviewFinish(id: Long, choice: HoldReview.Choice, stationary: Boolean) =
                review.onPreviewFinish(id, choice, stationary)
            override fun onTap(id: Long) {
                if (id !in currentModel.order) return
                if (selection.active) selection.toggle(id)
                else currentModel.itemById(id)?.let(currentOnOpen)
            }

            override fun onLongPress(id: Long): Boolean {
                if (id !in currentModel.order) return false
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                selection.startDrag(id, currentModel.order)
                return true
            }

            override fun onDragOver(id: Long) = selection.dragTo(id, currentModel.order)
            override fun onDragEnd() = selection.endDrag()
            override fun onPinch(zoomIn: Boolean) = currentOnPinch(zoomIn)
        }
    }

    // Выбор не должен ссылаться на исчезнувшие файлы и не должен получать новые сам по себе.
    LaunchedEffect(model) {
        if (!selection.dragging) selection.retain { it in model.order }
    }

    LaunchedEffect(revealId, model, leadingCount) {
        val id = revealId ?: return@LaunchedEffect
        val index = model.entryIndexOf(id)
        if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.key == id }) state.scrollToItem(leadingCount + index)
        onRevealHandled()
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val cellPx = with(density) { ((maxWidth - GAP * (columns - 1)) / columns).toPx() }.toInt()
        val thumbPx = ThumbnailSize.bucket(cellPx)
        val zone = remember { ZoneId.systemDefault() }
        val nowMs = remember(model) { System.currentTimeMillis() }

        // Невидимая метка для инструментальных тестов: идёт протягивание выделения.
        if (selection.dragging) Box(Modifier.size(0.dp).testTag("drag_active"))
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .testTag("media_grid")
                // Keep DOWN, every MOVE and UP on the same outer node. Only the
                // visual child layer changes when the held card appears.
                .mediaGridGestures(state, callbacks, frameScope, edgePx, maxSpeed),
            horizontalArrangement = Arrangement.spacedBy(GAP),
            verticalArrangement = Arrangement.spacedBy(GAP),
        ) {
            // Folder keys are strings; media hit testing only accepts actual media identifiers.
            items(count = leadingCount, key = { "virtual-folder-cell:$it" }, contentType = { "folder" }) {
                leadingCell(it, thumbPx)
            }
            items(
                count = model.entries.size,
                key = { model.entries[it].key },
                span = { if (model.entries[it] is HeaderEntry) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { if (model.entries[it] is HeaderEntry) 0 else 1 },
            ) { index ->
                when (val entry = model.entries[index]) {
                    is HeaderEntry -> MonthHeader(entry.label)
                    is MediaEntry -> {
                        val item = entry.item
                        val isSelected by remember(item.id, item.ambiguousId, selection) { derivedStateOf { !item.ambiguousId && item.id in selection.selected } }
                        MediaCell(
                            item = item,
                            thumbPx = thumbPx,
                            selected = isSelected,
                            selectionActive = selection.active,
                            trashDaysLeft = null, // Android retention is unchanged; the owner requested no expiry badge.
                            sizeLabel = sizeLabels,
                            zone = zone,
                            onA11yClick = { callbacks.onTap(item.id) },
                            onA11yLongClick = { selection.selectSingle(item.id) },
                        )
                    }
                }
            }
        }
        HeldReviewOverlay(review, thumbPx)
    }
}

@Composable
private fun MonthHeader(label: String) {
    Text(
        text = label,
        color = GalleryColors.PrimaryText,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = .1.sp,
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 4.dp),
    )
}

@Composable
private fun MediaCell(
    item: MediaItem,
    thumbPx: Int,
    selected: Boolean,
    selectionActive: Boolean,
    trashDaysLeft: Int?,
    sizeLabel: Boolean = false,
    zone: ZoneId,
    onA11yClick: () -> Unit,
    onA11yLongClick: () -> Unit,
) {
    val inset by animateDpAsState(if (selected) 8.dp else 0.dp, label = "selectionInset")
    val request = remember(item.id, item.volume, item.isVideo, item.dateModifiedSec, thumbPx) {
        ThumbRequest(MediaStoreSource.uriOf(item), item.dateModifiedSec, thumbPx)
    }
    val thumbnail = rememberThumbnailStatus(request)
    val kind = if (item.isVideo) "Видео" else "Фото"
    val description = "$kind, ${RuFormats.shortDate(item.sortTimeMs, zone)}" + if (sizeLabel) ", ${RuFormats.size(item.sizeBytes)}" else ""

    Box(
        Modifier
            .aspectRatio(1f)
            .clip(MatteBento.mediaRadius)
            .background(if (selected) GalleryColors.SelectionOverlay else GalleryColors.Surface)
            .testTag("media_${item.id}")
            .semantics(mergeDescendants = true) {
                contentDescription = if (item.ambiguousId) "$description. Совпадающие номера файлов на разных носителях. Выбор недоступен." else description
                if (item.ambiguousId) return@semantics
                if (selectionActive) this.selected = selected
                onClick(label = if (selectionActive) "Выбрать или снять выбор" else "Открыть") { onA11yClick(); true }
                onLongClick(label = "Выбрать") { onA11yLongClick(); true }
            },
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { thumbnail.failure() },
                onSuccess = { thumbnail.success() },
            modifier = Modifier
                .fillMaxSize()
                .padding(inset)
                .clip(if (selected) RoundedCornerShape(6.dp) else MatteBento.mediaRadius),
        )
        if (item.ambiguousId) {
            Text("Два носителя", color = GalleryColors.PrimaryText, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopStart).background(GalleryColors.Surface).padding(4.dp))
        }
        if (thumbnail.failed) {
            Icon(
                Icons.Outlined.BrokenImage,
                contentDescription = null,
                tint = GalleryColors.MutedText,
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
        }
        if (item.isVideo) VideoBadge(item.durationMs, Modifier.align(Alignment.BottomStart))
        val corner = when {
            trashDaysLeft != null -> RuFormats.plural(trashDaysLeft, "день", "дня", "дней")
            sizeLabel -> RuFormats.size(item.sizeBytes)
            else -> null
        }
        if (corner != null) {
            Text(
                text = corner,
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color(0x99000000), RoundedCornerShape(topStart = 6.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
        if (selectionActive) SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

@Composable
private fun VideoBadge(durationMs: Long, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000))))
            .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        if (durationMs > 0) Text(RuFormats.duration(durationMs), color = Color.White, fontSize = 11.sp)
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier) {
    if (selected) {
        Box(
            modifier.size(22.dp).background(GalleryColors.Accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = GalleryColors.Background, modifier = Modifier.size(16.dp))
        }
    } else {
        Box(
            modifier
                .size(22.dp)
                .background(Color(0x55000000), CircleShape)
                .border(2.dp, Color.White, CircleShape),
        )
    }
}

/** A late result for an old Coil request must never mark its replacement as broken. */
internal class ThumbnailStatus {
    var failed by mutableStateOf(false)
        private set
    fun failure() { failed = true }
    fun success() { failed = false }
}

@Composable
internal fun rememberThumbnailStatus(request: ThumbRequest): ThumbnailStatus =
    remember(request) { ThumbnailStatus() }
