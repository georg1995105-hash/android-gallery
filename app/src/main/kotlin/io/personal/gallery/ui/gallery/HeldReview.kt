package io.personal.gallery.ui.gallery

import androidx.compose.foundation.layout.height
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
    var viewport: Rect? = null
    var cardSize = androidx.compose.ui.geometry.Size.Zero
    var upper: Rect? = null
    var lower: Rect? = null

    /**
     * The preview, not the original point on a thumbnail, is what enters a drop target.
     * Use the same clamped geometry for rendering and hit testing, without waiting for layout
     * callbacks from the moving card. Targets are stationary even when their colors change.
     */
    override fun hitTarget(pointInRoot: Offset?, delta: Offset, inferred: HoldReview.Choice): HoldReview.Choice {
        drag = delta
        val frame = viewport ?: return HoldReview.Choice.NEUTRAL
        if (pointInRoot == null || !ready || item == null || cardSize.width <= 0f || cardSize.height <= 0f ||
            kotlin.math.abs(delta.y) < minimumTravel || kotlin.math.abs(delta.y) < kotlin.math.abs(delta.x)) {
            return HoldReview.Choice.NEUTRAL
        }
        val limitX = ((frame.width - cardSize.width) / 2f).coerceAtLeast(0f)
        val limitY = ((frame.height - cardSize.height) / 2f).coerceAtLeast(0f)
        val center = frame.center + Offset(delta.x.coerceIn(-limitX, limitX), delta.y.coerceIn(-limitY, limitY))
        val top = upper ?: return HoldReview.Choice.NEUTRAL
        val bottom = lower ?: return HoldReview.Choice.NEUTRAL
        return HoldReview.drop(
            delta.x,delta.y,minimumTravel,center.x,center.y,cardSize.width/2f,cardSize.height/2f,
            top.left,top.right,top.bottom,bottom.left,bottom.right,bottom.top,
        )
    }

    override fun onPreviewStart(id: Long): Boolean {
        if (!allowed()) return false
        val current = resolve(id) ?: return false
        ready = false
        direction = HoldReview.Choice.NEUTRAL
        drag = Offset.Zero
        viewport = null
        cardSize = androidx.compose.ui.geometry.Size.Zero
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
        val touchSlop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner, item) {
            val observer = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_STOP) session.onPreviewFinish(item.id, HoldReview.Choice.NEUTRAL, false)
            }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
        BoxWithConstraints(Modifier.fillMaxSize().testTag("hold_review")
            .onGloballyPositioned { session.viewport = it.boundsInRoot() }
            .background(Brush.radialGradient(listOf(Color.Black.copy(alpha = .24f), Color.Black.copy(alpha = .62f))))) {
            var aspect by remember { mutableFloatStateOf(if (item.displayHeight > 0 && item.displayWidth > 0) item.displayWidth.toFloat() / item.displayHeight else .82f) }
            val safeAspect = aspect.coerceIn(.48f, 2.2f)
            val h = minOf(maxHeight * .54f, 440.dp, minOf(maxWidth * .74f, 420.dp) / safeAspect)
            val w = h * safeAspect
            val radius = RoundedCornerShape(22.dp)
            // The card follows the real pointer at 1:1, not a 22dp parallax nudge.
            // Clamp at the viewport, not at an arbitrary gesture distance. Targets
            // are stationary siblings; the card edge determines the visible target state.
            val travelX = with(density) { ((maxWidth - w) / 2f).toPx().coerceAtLeast(0f) }
            val travelY = with(density) { ((maxHeight - h) / 2f).toPx().coerceAtLeast(0f) }
            val px = with(density) { (maxOf(w, h).toPx() * 1.25f).roundToInt() }.coerceIn(256, 2560)
            val context = LocalContext.current
            val uri = remember(item) { MediaStoreSource.uriOf(item) }
            val requests = remember(uri, item.dateModifiedSec, item.sizeBytes, item.orientation, thumbPx, px) {
                buildList<Any> {
                    add(ThumbRequest(uri,item.dateModifiedSec,thumbPx))
                    if (!item.isVideo) add(coil3.request.ImageRequest.Builder(context).data(uri)
                        .size(px,px).scale(coil3.size.Scale.FIT).precision(coil3.size.Precision.EXACT)
                        .memoryCacheKey("held-original:$uri:${item.dateModifiedSec}:${item.sizeBytes}:${item.orientation}:$px")
                        .build())
                }
            }
            var failed by remember { mutableStateOf(emptySet<Any>()) }
            var visible by remember { mutableStateOf(false) }
            LaunchedEffect(item) { visible = true }
            val appearance by animateFloatAsState(if (visible) 1f else 0f,
                animationSpec = androidx.compose.animation.core.tween(75), label = "previewAppear")
            Box(Modifier.align(Alignment.Center)
                .offset { IntOffset(session.drag.x.coerceIn(-travelX, travelX).roundToInt(),
                    session.drag.y.coerceIn(-travelY, travelY).roundToInt()) }
                .size(w,h).graphicsLayer { alpha = appearance }.shadow(16.dp, radius).clip(radius)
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
            SideEffect {
                with(density) {
                    session.minimumTravel = touchSlop.coerceAtLeast(1f)
                    session.cardSize = androidx.compose.ui.geometry.Size(w.toPx(), h.toPx())
                }
            }
            // Preserve exact 1:1 motion. Put the inner edges one short drag from
            // the resting card on both phone and tablet, independent of screen height.
            val targetInset = ((maxHeight - h) / 2f - 48.dp - 16.dp).coerceAtLeast(0.dp)
            HeldTarget(true, session.direction == HoldReview.Choice.TRASH, Modifier.align(Alignment.TopCenter)
                .padding(top = targetInset)) { session.upper = it }
            HeldTarget(false, session.direction == HoldReview.Choice.KEEP, Modifier.align(Alignment.BottomCenter)
                .padding(bottom = targetInset)) { session.lower = it }
        }
    }
}

@Composable
private fun HeldTarget(trash: Boolean, active: Boolean, modifier: Modifier, bounds: (Rect) -> Unit) {
    val ink = Color.White
    val targetColor = when {
        active && trash -> Color(0xffbd253b)
        active -> Color(0xff245da8)
        else -> Color(0xeb303642)
    }
    val badgeColor by androidx.compose.animation.animateColorAsState(targetColor,
        animationSpec=androidx.compose.animation.core.tween(60),label="dropTargetColor")
    val shape = RoundedCornerShape(26.dp)
    val label = if (trash) "В корзину" else "Оставить"
    Box(modifier, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Row(
            Modifier.height(48.dp).onGloballyPositioned { bounds(it.boundsInRoot()) }
                .shadow(if (active) 10.dp else 4.dp, shape)
                .clip(shape).background(Brush.linearGradient(listOf(
                    badgeColor, androidx.compose.ui.graphics.lerp(badgeColor,Color.White,.07f))))
                .border(1.dp, ink.copy(alpha = if (active) .65f else .24f), shape)
                .padding(horizontal = 16.dp)
                .testTag(if (trash) "hold_target_trash" else "hold_target_keep")
                .semantics {
                    contentDescription = when {
                        active && trash -> "Отпустите, чтобы переместить в корзину"
                        active -> "Отпустите, чтобы оставить"
                        trash -> "Корзина предпросмотра"
                        else -> "Оставить файл"
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (trash) Icons.Outlined.Delete else Icons.Filled.Close, null,
                tint = ink, modifier = Modifier.size(20.dp))
            Text(label, color = ink, modifier = Modifier.padding(start = 8.dp))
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
