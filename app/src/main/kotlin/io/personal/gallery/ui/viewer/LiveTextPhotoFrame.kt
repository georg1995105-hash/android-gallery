@file:OptIn(me.saket.telephoto.ExperimentalTelephotoApi::class)

package io.personal.gallery.ui.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import me.saket.telephoto.zoomable.spatial.isSpecified

private fun ZoomableState.photoBounds(): Rect? = with(coordinateSystem) {
    val spatial = contentBounds(clipToViewport = false)
    if (spatial.isSpecified) spatial.rectIn(CoordinateSpace.Viewport) else null
}

/** No background indexing: only the current photo can start work, and changing pages cancels it. */
@Composable
internal fun LiveTextPhotoFrame(
    uri: Uri, revision: Long, generation: Long, active: Boolean, zoom: ZoomableState,
    displayed: Boolean, bitmapWidth: Int, bitmapHeight: Int,
    onMode: (Boolean) -> Unit,
    render: @Composable (hold: (Offset) -> Unit, clearSelection: () -> Boolean) -> Unit,
) = key(uri, revision, generation) {
    val context = LocalContext.current
    val view = LocalView.current
    val isCurrent by rememberUpdatedState(active)
    val isDisplayed by rememberUpdatedState(displayed)
    var trackingInitial by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    var cache by remember { mutableStateOf<LiveDocument?>(null) }
    var selected by remember { mutableStateOf<Int?>(null) }
    var field by remember { mutableStateOf<TextFieldValue?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lastPoint by remember { mutableStateOf(Offset.Zero) }
    var serial by remember { mutableIntStateOf(0) }
    var work by remember { mutableStateOf<Job?>(null) }
    var showingAll by remember { mutableStateOf(false) }
    val latestMode by rememberUpdatedState(onMode)
    fun toast(message: String) { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    fun copy(s: String) {
        if (s.isBlank() || !view.hasWindowFocus()) return
        val clip = ClipData.newPlainText("Текст с фото", s)
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (android.os.Build.VERSION.SDK_INT <= 32) toast("Текст скопирован")
    }
    fun clear(): Boolean {
        val had = field != null || busy
        serial++
        work?.cancel(); work = null; busy = false; selected = null; field = null; showingAll = false
        if (had) latestMode(false)
        return had
    }
    DisposableEffect(Unit) { onDispose { work?.cancel(); if (field != null || busy) latestMode(false) } }
    fun start(point: Offset, all: Boolean) {
        if (!active || !view.hasWindowFocus()) return
        val ticket = ++serial
        work?.cancel()
        if (!all) { showingAll = false; selected = null; field = null }
        busy = true; lastPoint = point; latestMode(true)
        work = scope.launch {
            try {
                val doc = recognizePhoto(context.applicationContext, uri, cache, point, all)
                if (ticket != serial || !isCurrent) return@launch
                cache = doc
                if (!view.hasWindowFocus()) { clear(); return@launch }
                val hit = doc.hit(point)
                val str = if (all) doc.allText() else hit?.let { doc.read[it] }.orEmpty()
                if (str.isBlank()) {
                    field = null; selected = null; latestMode(false); toast("Под пальцем не найден текст")
                } else {
                    selected = hit; showingAll = all; field = TextFieldValue(str, TextRange(0, str.length))
                    if (!all) copy(str) // an explicit hold on this recognized line is the one-step copy gesture
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (view.hasWindowFocus()) toast("Не удалось распознать текст")
                if (field == null) latestMode(false)
            } finally { if (serial == ticket) busy = false }
        }
    }
    LaunchedEffect(active) { if (!active) { if (busy || field != null) clear(); cache = null } }
    BackHandler(enabled = active && (busy || field != null)) { clear() }
    val holdHere by rememberUpdatedState<(Offset) -> Unit> { pos ->
        val image = zoom.photoBounds()?.takeIf { it.width > 0 && it.height > 0 }
            ?: fittedPhotoBounds(viewport.width, viewport.height, bitmapWidth, bitmapHeight)
        val fraction = image?.let { photoFraction(pos, it) }
        if (fraction != null) start(fraction, false)
    }
    // Before the full image resolves, Telephoto draws a Box without a gesture handler; the
    // transient system thumbnail can disappear mid-hold. Observe that pointer in a stable parent.
    // Once loaded, native Telephoto exclusively handles hold, pan, pinch and double-tap.
    val early = Modifier.pointerInput(uri) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!isCurrent || isDisplayed) return@awaitEachGesture
            trackingInitial = true
            try {
                val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var ended = false
                    while (!ended) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                        ended = change == null || !change.pressed || change.id != down.id ||
                            (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    }
                    true
                }
                if (cancelled == null && isCurrent) {
                    holdHere(down.position)
                    // Prevent only the tap following this completed long press.
                    do {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.changes.size != 1) break
                        val change = e.changes[0]
                        if (!change.pressed) change.consume()
                    } while (change.pressed)
                }
            } finally { trackingInitial = false }
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }.then(early)) {
        render({ pos -> if (!trackingInitial) holdHere(pos) }, ::clear)
        val doc = cache
        if (field != null && doc != null) {
            Canvas(Modifier.fillMaxSize().testTag("photo_text_highlight")) {
                val image = zoom.photoBounds() ?: return@Canvas
                val ids = if (showingAll) doc.read.filterValues(String::isNotBlank).keys else setOfNotNull(selected)
                for (id in ids) {
                    val b = doc.boxes[id]; val origin = Offset(image.left + b.left * image.width, image.top + b.top * image.height)
                    val s = androidx.compose.ui.geometry.Size(b.width * image.width, b.height * image.height)
                    drawRect(Color(0x6666BDFF), origin, s); drawRect(Color(0xff9ED4FF), origin, s, style = Stroke(1.dp.toPx()))
                }
            }
        }
        val text = field
        if (text != null) PhotoTextPanel(text, { field = it }, ::copy, { start(lastPoint, true) }, { clear() }, busy,
            Modifier.align(Alignment.BottomCenter))
        else if (busy) Text("Распознаю текст…", color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }
}
