package io.personal.gallery.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.selection.HoldReview
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.selection.ReviewCallbacks

internal class HeldSession(
    private val allowed: () -> Boolean,
    private val resolve: (Long) -> MediaItem?,
    private val requestTrash: (MediaItem) -> Unit,
    private val selectOne: (Long) -> Unit,
    private val haptic: () -> Unit,
) : ReviewCallbacks {
    var item by mutableStateOf<MediaItem?>(null)
        private set
    var direction by mutableStateOf(HoldReview.Choice.NEUTRAL)
        private set
    var ready by mutableStateOf(false)
        private set

    override fun onPreviewStart(id: Long): Boolean {
        if (!allowed()) return false
        val current = resolve(id) ?: return false
        ready = false
        direction = HoldReview.Choice.NEUTRAL
        item = current
        haptic()
        return true
    }
    fun markReady(frame: MediaItem) { if (item == frame) ready = true }
    override fun onPreviewDirection(choice: HoldReview.Choice) { direction = choice }
    override fun onPreviewFinish(id: Long, choice: HoldReview.Choice, stationary: Boolean) {
        val held = item
        val visible = ready
        item = null
        ready = false
        if (held == null || held.id != id || resolve(id) != held || !allowed()) return
        if (choice == HoldReview.Choice.TRASH && visible) requestTrash(held)
        else if (stationary) selectOne(id)
    }
}

@Composable
internal fun rememberHeldSession(
    allowed: () -> Boolean, resolve: (Long) -> MediaItem?, requestTrash: (MediaItem) -> Unit, selectOne: (Long) -> Unit,
): HeldSession {
    val a by rememberUpdatedState(allowed)
    val r by rememberUpdatedState(resolve)
    val t by rememberUpdatedState(requestTrash)
    val s by rememberUpdatedState(selectOne)
    val h by rememberUpdatedState(LocalHapticFeedback.current)
    return remember { HeldSession({ a() }, { r(it) }, { t(it) }, { s(it) }, { h.performHapticFeedback(HapticFeedbackType.LongPress) }) }
}

/** Photo or video frame only; never starts playback or intercepts the held pointer. */
@Composable
internal fun HeldReviewOverlay(
    session: HeldSession, thumbPx: Int, designation: String? = null,
) {
    val item = session.item ?: return
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val px = with(density) { maxOf(maxWidth, maxHeight).roundToPx() }.coerceIn(256, 1280)
        val request = remember(item, px) { ThumbRequest(MediaStoreSource.uriOf(item), item.dateModifiedSec, px) }
        val small = remember(item, thumbPx) { ThumbRequest(MediaStoreSource.uriOf(item), item.dateModifiedSec, thumbPx) }
        val frames = remember(small, request) { listOf(small, request).distinct() }
        var failed by remember(item) { mutableStateOf(emptySet<ThumbRequest>()) }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .94f)).testTag("hold_review")) {
            // Reuse the visible cell's cached frame immediately; then replace it with a larger frame.
            for (image in frames) {
                AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Fit,
                    onSuccess = { session.markReady(item) },
                    onError = { failed = failed + image },
                    modifier = Modifier.fillMaxSize().padding(vertical = 44.dp))
            }
            val top = when {
                !session.ready && failed.size == frames.size -> "Предпросмотр недоступен. Файл останется на месте"
                !session.ready -> "Загружается предпросмотр…"
                session.direction == HoldReview.Choice.TRASH -> "Отпустите, чтобы переместить в корзину"
                else -> "↑ В корзину"
            }
            Text(if (designation == null) top else "$designation · $top", color = Color.White, modifier = Modifier.align(Alignment.TopCenter).padding(10.dp))
            Text(if (session.direction == HoldReview.Choice.KEEP) "Отпустите, чтобы оставить" else "↓ Оставить",
                color = Color.White, modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp))
        }
    }
}
