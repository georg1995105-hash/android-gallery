package io.personal.gallery.selection

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.composed
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.selection.HoldReview
import kotlin.math.abs
import io.personal.gallery.core.selection.AutoScroll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Обработчики жестов сетки. Реализация должна читать актуальное состояние (rememberUpdatedState). */
interface ReviewCallbacks {
    fun onPreviewStart(id: Long): Boolean = false
    fun hitTarget(pointInRoot: Offset?, delta: Offset, inferred: HoldReview.Choice): HoldReview.Choice = inferred
    fun onPreviewDirection(choice: HoldReview.Choice) {}
    fun onPreviewFinish(id: Long, choice: HoldReview.Choice, stationary: Boolean) {}
}

interface GridGestureCallbacks : ReviewCallbacks {
    fun onTap(id: Long)
    fun onLongPress(id: Long): Boolean
    fun onDragOver(id: Long)
    fun onDragEnd()
    fun onPinch(zoomIn: Boolean)
}

private enum class Phase { TAP, LONG_PRESS, PINCH, CANCEL }

private class DragTracker(var position: Offset) {
    var speed = 0f
}

/**
 * Единый обработчик касаний сетки (ТЗ G):
 * - короткий тап — открыть / переключить выбор;
 * - удержание — выбор ячейки, затем протягивание с автопрокруткой у краёв, пока палец не отпущен;
 * - свайп без удержания — обычная прокрутка сетки (событие не трогаем);
 * - два пальца — изменение плотности сетки на одну ступень за жест.
 *
 * После срабатывания удержания все события потребляются на проходе Initial, поэтому прокрутка сетки
 * не стартует, а короткий клик после длинного не срабатывает. Второй палец, отмена жеста системой или
 * отпускание завершают протягивание; уже выбранное сохраняется.
 *
 * [frameScope] должен содержать часы кадров композиции (rememberCoroutineScope).
 */
fun Modifier.mediaGridGestures(
    state: LazyGridState,
    callbacks: GridGestureCallbacks,
    frameScope: CoroutineScope,
    edgePx: Float,
    maxSpeedPxPerSec: Float,
): Modifier = composed {
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    onGloballyPositioned { coordinates[0] = it }.pointerInput(state, callbacks) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val scrollingAtDown = state.isScrollInProgress
        when (awaitPhase(down.id, down.position)) {
            Phase.TAP -> {
                if (!scrollingAtDown) state.mediaIdAt(down.position)?.let(callbacks::onTap)
            }
            Phase.PINCH -> trackPinch(callbacks)
            Phase.CANCEL -> Unit
            Phase.LONG_PRESS -> {
                val id = state.mediaIdAt(down.position)
                if (id != null && !scrollingAtDown) {
                    var rangeStart: Offset? = down.position
                    val cell = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                    val inPreviewZone = cell != null &&
                        HoldReview.inPreviewHalf(
                            down.position.y-cell.offset.y,cell.size.height.toFloat())
                    if (inPreviewZone && callbacks.onPreviewStart(id)) {
                        rangeStart = trackPreview(down.id, down.position, id, callbacks,
                            allowRange=false, selectOnStill=false) {
                            coordinates[0]?.takeIf { it.isAttached }?.localToRoot(it)
                        }
                    }
                    if (rangeStart != null && callbacks.onLongPress(id)) {
                        state.mediaIdAt(rangeStart)?.let(callbacks::onDragOver)
                        trackDragSelect(down.id, rangeStart, state, callbacks, frameScope, edgePx, maxSpeedPxPerSec)
                    }
                }
            }
        }
        Unit
    }
}

}

private suspend fun AwaitPointerEventScope.awaitPhase(pointer: PointerId, start: Offset): Phase {
    val slop = viewConfiguration.touchSlop
    val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        var phase: Phase? = null
        while (phase == null) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == pointer }
            phase = when {
                event.changes.count { it.pressed } >= 2 -> Phase.PINCH
                change == null || change.isConsumed -> Phase.CANCEL
                !change.pressed -> Phase.TAP
                (change.position - start).getDistance() > slop -> Phase.CANCEL
                else -> null
            }
        }
        phase
    }
    return result ?: Phase.LONG_PRESS
}

/** Cleanup uses the same vertical split, retaining its independent top-end check box.
 * This detector owns long presses; combinedClickable below only owns short taps and semantics. */
@Composable
fun Modifier.heldReviewTile(id: Long, callbacks: ReviewCallbacks?, onSelect: (Long) -> Unit): Modifier {
    val latest by rememberUpdatedState(callbacks)
    val latestSelect by rememberUpdatedState(onSelect)
    val layout = LocalLayoutDirection.current
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { coordinates[0] = it }.pointerInput(id, layout) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val edge = 48.dp.toPx()
            val inEnd = if (layout == LayoutDirection.Ltr) down.position.x >= size.width - edge
                        else down.position.x < edge
            if (inEnd && down.position.y < minOf(edge, size.height * .5f)) return@awaitEachGesture
            if (awaitPhase(down.id, down.position) != Phase.LONG_PRESS) return@awaitEachGesture
            val cb = latest
            val inPreviewZone = HoldReview.inPreviewHalf(
                down.position.y, size.height.toFloat())
            if (inPreviewZone && cb != null && cb.onPreviewStart(id)) {
                trackPreview(down.id, down.position, id, cb, allowRange = false, selectOnStill = false) { pos ->
                    coordinates[0]?.takeIf { it.isAttached }?.localToRoot(pos)
                }
            } else {
                latestSelect(id)
                // Consume the eventual up before the short-click handler can open the viewer.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

/** The overlay does not replace the target under the finger. Only a genuine up may commit. */
private suspend fun AwaitPointerEventScope.trackPreview(
    pointer: PointerId, start: Offset, id: Long, callbacks: ReviewCallbacks, allowRange: Boolean = true,
    selectOnStill: Boolean = true,
    toRoot: (Offset) -> Offset?,
): Offset? {
    val threshold = viewConfiguration.touchSlop.coerceAtLeast(1f)
    val lateralThreshold = maxOf(32.dp.toPx(), viewConfiguration.touchSlop * 2f)
    var stayedStill = true
    var verticalIntent = false
    var committed = HoldReview.Choice.NEUTRAL
    var select = false
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val ch = event.changes.singleOrNull() ?: return null
            // Android dispatches cancel as an already-consumed change. A second pointer cancels too.
            if (ch.id != pointer || ch.isConsumed) return null
            val delta = ch.position - start
            if (delta.getDistance() > viewConfiguration.touchSlop) stayedStill = false
            if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) verticalIntent = true
            val direction = callbacks.hitTarget(toRoot(ch.position), delta, HoldReview.choice(delta.x, delta.y, threshold))
            val released = !ch.pressed && ch.previousPressed
            ch.consume()
            callbacks.onPreviewDirection(direction)
            if (released) {
                // An UP can be the first event that touches the target. Re-evaluate the
                // actual release point instead of requiring a previous MOVE inside it.
                committed = direction
                select = stayedStill && selectOnStill
                return null
            }
            if (!ch.pressed) return null
            if (allowRange && !verticalIntent && abs(delta.x) >= lateralThreshold && abs(delta.y) <= maxOf(viewConfiguration.touchSlop, abs(delta.x) * .20f)) {
                return ch.position // Continue the established range-selection gesture, never trash.
            }
        }
    } finally {
        callbacks.onPreviewFinish(id, committed, select)
    }
}

private suspend fun AwaitPointerEventScope.trackDragSelect(
    pointer: PointerId,
    start: Offset,
    state: LazyGridState,
    callbacks: GridGestureCallbacks,
    frameScope: CoroutineScope,
    edgePx: Float,
    maxSpeed: Float,
) {
    val tracker = DragTracker(start)
    val slopPx = 12.dp.toPx()
    var autoScroll: kotlinx.coroutines.Job? = null
    fun canAutoScroll(): Boolean = when {
        tracker.speed < 0f -> state.canScrollBackward
        tracker.speed > 0f -> state.canScrollForward
        else -> false
    }
    fun updateAutoScroll() {
        // A held but unmoving selection must not pump frame callbacks indefinitely.
        // Start only once the pointer moves into a genuinely scrollable edge.
        if (!canAutoScroll()) {
            autoScroll?.cancel()
            autoScroll = null
            return
        }
        if (autoScroll?.isActive == true) return
        autoScroll = frameScope.launch {
            var lastFrame = 0L
            while (isActive && canAutoScroll()) {
                val now = withFrameNanos { it }
                // Speed in px/s: independent of the display refresh rate.
                val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, .05f)
                lastFrame = now
                if (!canAutoScroll()) break
                if (dt > 0f) {
                    val consumed = state.dispatchRawDelta(tracker.speed * dt)
                    if (consumed != 0f) state.mediaIdAt(state.clampToViewport(tracker.position), slopPx)?.let(callbacks::onDragOver)
                }
            }
        }
    }
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) break
            val change = event.changes.firstOrNull { it.id == pointer } ?: break
            change.consume()
            if (!change.pressed) break
            tracker.position = change.position
            tracker.speed = AutoScroll.velocity(
                y = change.position.y,
                viewportHeight = state.layoutInfo.viewportSize.height.toFloat(),
                edge = edgePx,
                maxSpeed = maxSpeed,
            )
            state.mediaIdAt(state.clampToViewport(change.position), slopPx)?.let(callbacks::onDragOver)
            updateAutoScroll()
        }
    } finally {
        tracker.speed = 0f
        autoScroll?.cancel()
        callbacks.onDragEnd()
    }
}

private suspend fun AwaitPointerEventScope.trackPinch(callbacks: GridGestureCallbacks) {
    var startDistance = 0f
    var fired = false
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) break
        if (pressed.size < 2 || fired) continue
        val distance = (pressed[0].position - pressed[1].position).getDistance()
        if (startDistance == 0f) {
            startDistance = distance.coerceAtLeast(1f)
            continue
        }
        val ratio = distance / startDistance
        if (ratio > 1.25f) {
            callbacks.onPinch(zoomIn = true)
            fired = true
        } else if (ratio < 0.8f) {
            callbacks.onPinch(zoomIn = false)
            fired = true
        }
    }
}

/**
 * Медиаэлемент под точкой (координаты сетки). Заголовки месяцев игнорируются.
 * [tolerancePx] > 0 — при протягивании берётся ближайшая ячейка, если палец попал в промежуток
 * между ячейками (иначе на границе колонок выделение и автопрокрутка «застревают»).
 */
fun LazyGridState.mediaIdAt(position: Offset, tolerancePx: Float = 0f): Long? {
    val x = position.x
    val y = position.y
    var best: Long? = null
    var bestDistance = Float.MAX_VALUE
    for (info in layoutInfo.visibleItemsInfo) {
        val key = info.key as? Long ?: continue
        val left = info.offset.x.toFloat()
        val top = info.offset.y.toFloat()
        val right = left + info.size.width
        val bottom = top + info.size.height
        val dx = if (x < left) left - x else if (x >= right) x - right + 1 else 0f
        val dy = if (y < top) top - y else if (y >= bottom) y - bottom + 1 else 0f
        if (dx == 0f && dy == 0f) return key
        val d = maxOf(dx, dy)
        if (d <= tolerancePx && d < bestDistance) {
            best = key
            bestDistance = d
        }
    }
    return best
}

private fun LazyGridState.clampToViewport(position: Offset): Offset {
    val size = layoutInfo.viewportSize
    return Offset(
        position.x.coerceIn(0f, (size.width - 1).coerceAtLeast(0).toFloat()),
        position.y.coerceIn(0f, (size.height - 1).coerceAtLeast(0).toFloat()),
    )
}
