package io.personal.gallery.selection

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.selection.AutoScroll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Обработчики жестов сетки. Реализация должна читать актуальное состояние (rememberUpdatedState). */
interface GridGestureCallbacks {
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
): Modifier = pointerInput(state, callbacks) {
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
                if (id != null && !scrollingAtDown && callbacks.onLongPress(id)) {
                    trackDragSelect(down.id, down.position, state, callbacks, frameScope, edgePx, maxSpeedPxPerSec)
                }
            }
        }
        Unit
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
    val autoScroll = frameScope.launch {
        var lastFrame = 0L
        while (isActive) {
            val now = withFrameNanos { it }
            // Скорость в px/с: шаг считается по реальному времени кадра (60/90/120 Гц одинаково).
            val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1_000_000_000f).coerceAtMost(0.05f)
            lastFrame = now
            val speed = tracker.speed
            if (speed != 0f && dt > 0f) {
                // dispatchRawDelta не ждёт блокировку прокрутки: автопрокрутка не отменяется,
                // даже если внутренний обработчик сетки успел занять её на старте касания.
                val consumed = state.dispatchRawDelta(speed * dt)
                if (consumed != 0f) state.mediaIdAt(state.clampToViewport(tracker.position), slopPx)?.let(callbacks::onDragOver)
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
        }
    } finally {
        tracker.speed = 0f
        autoScroll.cancel()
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
