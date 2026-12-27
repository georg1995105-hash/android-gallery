package io.personal.gallery.ui.viewer

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.selection.DismissGesture
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Shared full-viewer gesture. Controls sit outside this frame for video; photos
 * may decline when zoomed. A gesture that gains a second finger can never close. */
@Composable
internal fun ViewerDismissFrame(
    itemId: Long,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    canStart: () -> Boolean = { true },
    onProgress: (Float) -> Unit = {},
    onCommit: () -> Unit = {},
    onDismiss: () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    var offsetY by remember(itemId) { mutableFloatStateOf(0f) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val currentCanStart by rememberUpdatedState(canStart)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val motion = remember(itemId) { arrayOfNulls<Job>(1) }
    // Update translation and backdrop together. A drag passing through its origin
    // remains a gesture until released; do not briefly restore the toolbar there.
    fun move(value: Float, active: Boolean) {
        offsetY = value
        currentOnProgress(if (active) DismissGesture.progress(value, heightPx).coerceAtLeast(.0001f) else 0f)
    }
    LaunchedEffect(itemId, enabled) {
        if (!enabled) {
            motion[0]?.cancel()
            move(0f, false)
        }
    }
    DisposableEffect(itemId, enabled) {
        onDispose {
            motion[0]?.cancel()
            if (enabled) currentOnProgress(0f)
        }
    }

    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { heightPx = it.height.toFloat() }
            .pointerInput(itemId, enabled) {
                if (!enabled) return@pointerInput
                val flingVelocity = 1200.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // Once an accepted close animates out, do not allow a second close.
                    if (motion[0]?.isActive == true || !currentCanStart()) return@awaitEachGesture
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var dx = 0f
                    var dy = 0f
                    var dragging = false
                    var released = false
                    var releaseVelocity = 0f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1 || !currentCanStart()) break
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (dragging) {
                                tracker.addPosition(change.uptimeMillis, change.position)
                                releaseVelocity = tracker.calculateVelocity().y
                                change.consume()
                                released = true
                            }
                            break
                        }
                        val delta = change.position - change.previousPosition
                        dx += delta.x
                        dy += delta.y
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (!dragging) {
                            when (DismissGesture.classify(dx, dy, viewConfiguration.touchSlop)) {
                                true -> dragging = true
                                false -> return@awaitEachGesture
                                null -> Unit
                            }
                        }
                        if (dragging) {
                            change.consume()
                            move(dy, true)
                        }
                    }
                    if (dragging) {
                        val dismiss = DismissGesture.shouldDismiss(offsetY, releaseVelocity, heightPx, flingVelocity, released)
                        if (dismiss) currentOnCommit()
                        val target = if (dismiss) (if (offsetY >= 0f) heightPx else -heightPx) else 0f
                        motion[0] = scope.launch {
                            animate(offsetY, target, initialVelocity = if (released) releaseVelocity else 0f,
                                animationSpec = if (dismiss) tween(180) else spring()) { value, _ -> move(value, true) }
                            if (dismiss) currentOnDismiss() else move(0f, false)
                        }
                    }
                }
            }
            .graphicsLayer {
                translationY = offsetY
                val scale = 1f - 0.12f * DismissGesture.progress(offsetY, heightPx)
                scaleX = scale
                scaleY = scale
            }
            .then(modifier),
        contentAlignment = androidx.compose.ui.Alignment.Center,
        content = content,
    )
}
