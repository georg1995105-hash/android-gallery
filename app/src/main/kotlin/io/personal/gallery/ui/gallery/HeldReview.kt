package io.personal.gallery.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.roundToInt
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

    var drag by mutableStateOf(Offset.Zero)
        private set
    var minimumTravel = Float.POSITIVE_INFINITY
    private fun insideBadge(bounds: Rect?, point: Offset): Boolean {
        if (bounds == null || bounds.width <= 0f || bounds.height <= 0f) return false
        val normalized = Offset((point.x-bounds.center.x)/(bounds.width*.5f),
            (point.y-bounds.center.y)/(bounds.height*.5f))
        return normalized.getDistanceSquared() <= 1f
    }
    var upper: Rect? = null
    var lower: Rect? = null
    override fun hitTarget(pointInRoot: Offset?, delta: Offset, inferred: HoldReview.Choice): HoldReview.Choice {
        drag = delta
        if (pointInRoot == null || !ready || item == null || kotlin.math.abs(delta.y) < minimumTravel) return HoldReview.Choice.NEUTRAL
        return when {
            delta.y < 0 && insideBadge(upper, pointInRoot) && inferred != HoldReview.Choice.KEEP ->
                HoldReview.Choice.TRASH
            delta.y > 0 && insideBadge(lower, pointInRoot) -> HoldReview.Choice.KEEP
            else -> HoldReview.Choice.NEUTRAL
        }
    }

    override fun onPreviewStart(id: Long): Boolean {
        if (!allowed()) return false
        val current = resolve(id) ?: return false
        ready = false
        direction = HoldReview.Choice.NEUTRAL
        drag = Offset.Zero
        upper = null
        lower = null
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

/** Temporary noninteractive overlay; the original grid owns the pointer through release. */
@Composable
internal fun HeldReviewOverlay(session: HeldSession, thumbPx: Int, designation: String? = null) {
    val item = session.item ?: return
    key(item.volume, item.id) {
        val density = LocalDensity.current
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner, item) {
            val observer = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_STOP) session.onPreviewFinish(item.id, HoldReview.Choice.NEUTRAL, false)
            }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
        BoxWithConstraints(Modifier.fillMaxSize().testTag("hold_review")
            .background(Brush.radialGradient(listOf(Color.Black.copy(alpha = .24f), Color.Black.copy(alpha = .62f))))) {
            var aspect by remember { mutableFloatStateOf(if (item.displayHeight > 0 && item.displayWidth > 0) item.displayWidth.toFloat() / item.displayHeight else .82f) }
            val safeAspect = aspect.coerceIn(.48f, 2.2f)
            val h = minOf(maxHeight * .54f, 440.dp, minOf(maxWidth * .74f, 420.dp) / safeAspect)
            val w = h * safeAspect
            val radius = RoundedCornerShape(22.dp)
            // The card follows the real pointer at 1:1, not a 22dp parallax nudge.
            // Clamp at the viewport, not at an arbitrary gesture distance. Targets
            // are stationary siblings, hit-tested by the actual finger in root space.
            val travelX = with(density) { ((maxWidth - w) / 2f).toPx().coerceAtLeast(0f) }
            val travelY = with(density) { ((maxHeight - h) / 2f).toPx().coerceAtLeast(0f) }
            val px = with(density) { maxOf(w, h).roundToPx() }.coerceIn(192, 1280)
            val uri = remember(item) { MediaStoreSource.uriOf(item) }
            val requests = remember(uri, thumbPx, px) {
                listOf(thumbPx, px).distinct().map { ThumbRequest(uri, item.dateModifiedSec, it) }
            }
            var failed by remember { mutableStateOf(emptySet<ThumbRequest>()) }
            Box(Modifier.align(Alignment.Center)
                .offset { IntOffset(session.drag.x.coerceIn(-travelX, travelX).roundToInt(),
                    session.drag.y.coerceIn(-travelY, travelY).roundToInt()) }
                .size(w,h).shadow(16.dp, radius).clip(radius)
                .background(Color(0xff17191d)).border(1.dp, Color.White.copy(alpha=.20f),radius)
                .testTag("hold_review_card").semantics { contentDescription = "Предпросмотр медиа" }, contentAlignment = Alignment.Center) {
                for (request in requests) {
                    AsyncImage(model=request, contentDescription=null, contentScale=ContentScale.Fit,
                        onSuccess={ val image = it.result.image
                            if (item.displayWidth <= 0 && image.width > 0 && image.height > 0) aspect = image.width.toFloat()/image.height
                            session.markReady(item) },
                        onError={ failed = failed + request }, modifier=Modifier.fillMaxSize())
                }
                if (item.isVideo) HeldVideo(uri, onFrame = { session.markReady(item) }, onAspect = { aspect = it })
                if (!session.ready) Text(if (failed.size == requests.size) "Нет предпросмотра" else "Загрузка…",
                    color = Color.White, modifier=Modifier.padding(12.dp))
                if (designation != null) Text(designation, color=Color.White, modifier=Modifier
                    .align(Alignment.BottomCenter).background(Color.Black.copy(alpha=.60f), CircleShape)
                    .padding(horizontal=10.dp, vertical=3.dp))
            }
            if (session.ready) Box(Modifier.size(0.dp).testTag("hold_frame_ready"))
            SideEffect { session.minimumTravel = with(density) { 22.dp.toPx() } }
            HeldTarget(true, session.direction == HoldReview.Choice.TRASH, Modifier.align(Alignment.TopCenter)
                .padding(top = 8.dp)) { session.upper = it }
            HeldTarget(false, session.direction == HoldReview.Choice.KEEP, Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding().padding(bottom = 8.dp)) { session.lower = it }
        }
    }
}

@Composable
private fun HeldTarget(trash: Boolean, active: Boolean, modifier: Modifier, bounds: (Rect) -> Unit) {
    val scale by animateFloatAsState(if (active) 1.12f else 1f, label="heldTarget")
    val bg = when { active && trash -> Color(0xffd73545); active -> Color(0xff52647c); else -> Color(0xe52c3038) }
    Box(modifier.size(width=72.dp, height=54.dp).testTag(if (trash) "hold_trash" else "hold_keep"),
        contentAlignment=Alignment.Center) {
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }.size(48.dp).onGloballyPositioned { bounds(it.boundsInRoot()) }
            .background(bg, CircleShape).border(1.dp,Color.White.copy(alpha=.32f),CircleShape), contentAlignment=Alignment.Center) {
            Icon(if (trash) Icons.Outlined.Delete else Icons.Filled.Close,
                contentDescription=when {
                    trash && active -> "Отпустите, чтобы переместить в корзину"
                    !trash && active -> "Отпустите, чтобы оставить"
                    trash -> "Корзина предпросмотра"
                    else -> "Оставить файл"
                }, tint=Color.White, modifier=Modifier.size(24.dp))
        }
    }
}

@Composable
private fun HeldVideo(uri: android.net.Uri, onFrame: () -> Unit, onAspect: (Float) -> Unit) {
    val app = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val frame by rememberUpdatedState(onFrame)
    val ratio by rememberUpdatedState(onAspect)
    val player = remember(uri, owner) { ExoPlayer.Builder(app).build() }
    var playing by remember(uri,owner) { mutableStateOf(false) }
    var hasFrame by remember(uri) { mutableStateOf(false) }
    DisposableEffect(player, owner) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { hasFrame = true; frame() }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) ratio(size.width * size.pixelWidthHeightRatio / size.height)
            }
        }
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.addListener(listener)
        player.setMediaItem(androidx.media3.common.MediaItem.fromUri(uri))
        player.prepare()
        player.playWhenReady = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val obs = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            player.removeListener(listener)
            player.release()
        }
    }
    AndroidView(factory = { c -> TextureView(c).also { player.setVideoTextureView(it) } },
        modifier=Modifier.fillMaxSize().graphicsLayer { alpha = if (hasFrame) 1f else 0f }
            .testTag("hold_video").semantics {
                contentDescription = if (hasFrame && playing) "Видео воспроизводится без звука" else "Загрузка видео"
            })
}
