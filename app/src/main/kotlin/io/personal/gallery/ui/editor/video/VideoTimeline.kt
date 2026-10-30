package io.personal.gallery.ui.editor.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.edit.TimelineMath
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Масштаб шкалы (пикселей на мс) — для тестов. */
val TimelineZoomKey = SemanticsPropertyKey<Float>("TimelineZoom")
var SemanticsPropertyReceiver.timelineZoom by TimelineZoomKey
/** Точка привязки шкалы: x (px) времени [TimelineOriginTimeKey]; x(t) = originX + (t − originTime) × zoom. */
val TimelineOriginXKey = SemanticsPropertyKey<Float>("TimelineOriginX")
var SemanticsPropertyReceiver.timelineOriginX by TimelineOriginXKey
val TimelineOriginTimeKey = SemanticsPropertyKey<Long>("TimelineOriginTime")
var SemanticsPropertyReceiver.timelineOriginTime by TimelineOriginTimeKey

/**
 * Миниатюры для шкалы времени: декодирование в фоне, по одной, только для видимых ячеек.
 * Новый запрос отменяет устаревший; пока нужной миниатюры нет, показывается ближайшая готовая.
 */
class ThumbnailCache(private val context: Context, private val uri: Uri, scope: CoroutineScope, private val heightPx: Int, aspect: Float) {
    private val widthPx = max(16, (heightPx * aspect).roundToInt())
    private val cache = object : LinkedHashMap<Long, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ImageBitmap>?): Boolean = size > 400
    }
    private val wanted = MutableStateFlow<Pair<List<Long>, Boolean>>(emptyList<Long>() to false)
    var version by mutableIntStateOf(0)
        private set
    private val job: Job = scope.launch(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            wanted.collectLatest { (times, exact) ->
                for (t in times) {
                    if (synchronized(cache) { cache.containsKey(t) }) continue
                    val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    val bitmap: Bitmap = runCatching { retriever.getScaledFrameAtTime(t * 1000, option, widthPx, heightPx) }.getOrNull()
                        ?: continue
                    val image = bitmap.asImageBitmap()
                    withContext(Dispatchers.Main) {
                        synchronized(cache) { cache[t] = image }
                        version++
                    }
                }
            }
        } finally {
            retriever.release()
        }
    }

    fun request(times: List<Long>, exact: Boolean) {
        if (wanted.value.first != times) wanted.value = times to exact
    }

    /** Миниатюра для момента [t] или ближайшая из готовых. */
    fun nearest(t: Long): ImageBitmap? = synchronized(cache) {
        cache[t] ?: cache.entries.minByOrNull { kotlin.math.abs(it.key - t) }?.value
    }

    fun cancel() = job.cancel()
}

/** Отрезок на шкале (надпись или мозаика): границы и контрольные точки. */
data class TimelineSegment(val startMs: Long, val endMs: Long, val keysMs: List<Long> = emptyList())

private enum class Drag { NONE, SCRUB, TRIM_START, TRIM_END, SEG_START, SEG_END, SEG_MOVE, ZOOM }

/**
 * Шкала времени. Обычный масштаб: лента миниатюр целиком по ширине экрана и стоит на месте, по ней движется
 * контрастная линия текущего кадра; касание или перетаскивание ставит линию под палец (кадр обновляется и на
 * паузе). Два пальца увеличивают шкалу — тогда линия неподвижна в центре, а лента прокручивается под ней.
 * Маркеры обрезки и края отрезка берутся отдельно и не мешают перемотке.
 */
@Composable
fun VideoTimeline(
    durationMs: Long,
    positionMs: Long,
    zoom: Float,
    onZoom: (Float) -> Unit,
    thumbs: ThumbnailCache?,
    onScrub: (Long, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    trim: Pair<Long, Long>? = null,
    onTrim: (Long, Long, Boolean) -> Unit = { _, _, _ -> },
    segment: TimelineSegment? = null,
    onSegment: (Long, Long, Boolean) -> Unit = { _, _, _ -> },
    stripHeight: Dp = 48.dp,
) {
    val density = LocalDensity.current
    val stripPx = with(density) { stripHeight.toPx() }
    val segPx = with(density) { 16.dp.toPx() }
    val handlePx = with(density) { 14.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val framePx = with(density) { 18.dp.toPx() }
    val totalHeight = stripHeight + if (segment != null) 22.dp else 0.dp
    BoxWithConstraints(modifier.fillMaxWidth().height(totalHeight)) {
        val widthPx = with(density) { maxWidth.toPx() }
        val minPx = TimelineMath.minPxPerMs(widthPx * 0.9f, durationMs)
        // Обычный масштаб — вся длительность между полями под маркеры обрезки; лента не прокручивается.
        val padPx = handlePx + with(density) { 6.dp.toPx() }
        val fit = zoom <= 1.001f
        val pxPerMs = if (fit) max(1e-6f, (widthPx - 2 * padPx) / max(1L, durationMs))
            else TimelineMath.clampZoom(minPx * zoom, widthPx * 0.9f, durationMs, framePx)
        val originTime = if (fit) 0L else positionMs
        val originX = if (fit) padPx else widthPx / 2
        val currentPos by rememberUpdatedState(positionMs)
        val currentFit by rememberUpdatedState(fit)
        val currentPad by rememberUpdatedState(padPx)
        val currentPx by rememberUpdatedState(pxPerMs)
        val currentTrim by rememberUpdatedState(trim)
        val currentSeg by rememberUpdatedState(segment)
        val currentZoom by rememberUpdatedState(zoom)
        val scrub by rememberUpdatedState(onScrub)
        val trimChange by rememberUpdatedState(onTrim)
        val segChange by rememberUpdatedState(onSegment)
        val zoomChange by rememberUpdatedState(onZoom)

        // Миниатюры видимых ячеек: шаг — степень двойки миллисекунд, чтобы при масштабировании ячейки переиспользовались.
        val tileW = stripPx * 16f / 9f
        val stepMs = max(33L, 2.0.pow(ceil(ln((tileW / pxPerMs).toDouble()) / ln(2.0))).toLong())
        fun timeAt(x: Float): Double = originTime + (x - originX) / pxPerMs.toDouble()
        val firstTile = max(0L, floor(timeAt(0f) / stepMs).toLong())
        val lastTile = min(durationMs / stepMs, ceil(timeAt(widthPx) / stepMs).toLong())
        val tiles = (firstTile..lastTile).map { it * stepMs }
        SideEffect { thumbs?.request(tiles, stepMs < 1500) }
        // Готовая миниатюра перерисовывает ленту.
        thumbs?.version
        val maxZoom by rememberUpdatedState(max(1f, TimelineMath.maxPxPerMs(framePx) / minPx))

        Canvas(
            Modifier
                .fillMaxSize()
                .testTag("timeline")
                .semantics { timelineZoom = pxPerMs; timelineOriginX = originX; timelineOriginTime = originTime }
                .pointerInput(durationMs) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val px = currentPx
                        val pos = currentPos
                        val w = size.width.toFloat()
                        val fitted = currentFit
                        val oT = if (fitted) 0L else pos
                        val oX = if (fitted) currentPad else w / 2
                        fun x(t: Long) = oX + (t - oT) * px
                        fun timeOf(x: Float) = (oT + (x - oX) / px).toLong().coerceIn(0L, durationMs)
                        val y = down.position.y
                        val dx = down.position.x
                        val tr = currentTrim
                        val sg = currentSeg
                        var drag = when {
                            sg != null && y > stripPx && kotlin.math.abs(dx - x(sg.startMs)) < touchPx -> Drag.SEG_START
                            sg != null && y > stripPx && kotlin.math.abs(dx - x(sg.endMs)) < touchPx -> Drag.SEG_END
                            sg != null && y > stripPx && dx in x(sg.startMs)..x(sg.endMs) -> Drag.SEG_MOVE
                            tr != null && y <= stripPx && kotlin.math.abs(dx - (x(tr.first) - handlePx / 2)) < touchPx -> Drag.TRIM_START
                            tr != null && y <= stripPx && kotlin.math.abs(dx - (x(tr.second) + handlePx / 2)) < touchPx -> Drag.TRIM_END
                            else -> Drag.SCRUB
                        }
                        val startPos = pos
                        val startTrim = tr
                        val startSeg = sg
                        var accumulated = 0f
                        var lastTime = pos
                        // Последние значения жеста: по отпусканию в историю попадают именно они,
                        // даже если экран не успел перерисоваться между событиями.
                        var lastRange: Pair<Long, Long>? = null
                        var moved = false
                        var startZoom = currentZoom
                        var zoomAcc = 1f
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed >= 2 && drag == Drag.SCRUB) {
                                drag = Drag.ZOOM
                                startZoom = currentZoom
                                zoomAcc = 1f
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                            val delta = change.position.x - change.previousPosition.x
                            when (drag) {
                                Drag.ZOOM -> {
                                    zoomAcc *= event.calculateZoom()
                                    zoomChange((startZoom * zoomAcc).coerceIn(1f, maxZoom))
                                }
                                Drag.SCRUB -> if (delta != 0f) {
                                    moved = true
                                    accumulated += delta
                                    // Обычный масштаб: линия кадра идёт за пальцем. Увеличенный: лента едет под линией.
                                    val t = if (fitted) timeOf(change.position.x)
                                        else (startPos - accumulated / px).toLong().coerceIn(0L, durationMs)
                                    if (t != lastTime) {
                                        lastTime = t
                                        scrub(t, false)
                                    }
                                }
                                Drag.TRIM_START, Drag.TRIM_END -> if (delta != 0f && startTrim != null) {
                                    moved = true
                                    accumulated += delta
                                    val shift = (accumulated / px).toLong()
                                    val (s, e) = if (drag == Drag.TRIM_START) TimelineMath.clampRange(startTrim.first + shift, startTrim.second, durationMs)
                                    else TimelineMath.clampRange(startTrim.first, startTrim.second + shift, durationMs)
                                    lastRange = s to e
                                    trimChange(s, e, false)
                                }
                                Drag.SEG_START, Drag.SEG_END, Drag.SEG_MOVE -> if (delta != 0f && startSeg != null) {
                                    moved = true
                                    accumulated += delta
                                    val shift = (accumulated / px).toLong()
                                    val (s, e) = when (drag) {
                                        Drag.SEG_START -> TimelineMath.clampRange(startSeg.startMs + shift, startSeg.endMs, durationMs)
                                        Drag.SEG_END -> TimelineMath.clampRange(startSeg.startMs, startSeg.endMs + shift, durationMs)
                                        else -> TimelineMath.moveRange(startSeg.startMs, startSeg.endMs, shift, durationMs)
                                    }
                                    lastRange = s to e
                                    segChange(s, e, false)
                                }
                                Drag.NONE -> Unit
                            }
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        when (drag) {
                            Drag.SCRUB -> if (moved) scrub(lastTime, true) else {
                                // Касание без движения — переход к этому месту шкалы.
                                scrub(timeOf(dx), true)
                            }
                            Drag.TRIM_START, Drag.TRIM_END -> lastRange?.let { trimChange(it.first, it.second, true) }
                            Drag.SEG_START, Drag.SEG_END, Drag.SEG_MOVE -> if (moved) {
                                lastRange?.let { segChange(it.first, it.second, true) }
                            } else {
                                // Касание отрезка — переход к ближайшей контрольной точке или к этому месту.
                                val t = timeOf(dx)
                                val key = startSeg?.keysMs?.minByOrNull { kotlin.math.abs(x(it) - dx) }?.takeIf { kotlin.math.abs(x(it) - dx) < touchPx }
                                scrub(key ?: t, true)
                            }
                            else -> Unit
                        }
                    }
                },
        ) {
            val w = size.width
            fun x(t: Long) = originX + (t - originTime) * pxPerMs
            val stripTop = 0f
            // Лента миниатюр.
            clipRect(0f, stripTop, w, stripPx) {
                drawRect(Color(0xFF111214), Offset(x(0), stripTop), Size(durationMs * pxPerMs, stripPx))
                for (t in tiles) {
                    val left = x(t)
                    val right = min(x(t + stepMs), x(durationMs))
                    if (right <= left) continue
                    val image = thumbs?.nearest(t) ?: continue
                    // Обрезка миниатюры по ширине ячейки — по центру.
                    val cellW = right - left
                    val srcW = min(image.width.toFloat(), image.height * cellW / stripPx)
                    drawImage(
                        image,
                        srcOffset = IntOffset(((image.width - srcW) / 2).roundToInt(), 0),
                        srcSize = IntSize(max(1, srcW.roundToInt()), image.height),
                        dstOffset = IntOffset(left.roundToInt(), stripTop.roundToInt()),
                        dstSize = IntSize(max(1, ceil(cellW).toInt()), stripPx.roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
            // Обрезка: затемнение снаружи, рамка и отдельные маркеры начала и конца.
            trim?.let { (s, e) ->
                val xs = x(s)
                val xe = x(e)
                val dim = Color(0xB3000000)
                drawRect(dim, Offset(x(0), stripTop), Size(max(0f, xs - x(0)), stripPx))
                drawRect(dim, Offset(xe, stripTop), Size(max(0f, x(durationMs) - xe), stripPx))
                drawRect(GalleryColors.Accent, Offset(xs, stripTop), Size(xe - xs, stripPx), style = Stroke(2.dp.toPx()))
                for (hx in listOf(xs - handlePx, xe)) {
                    drawRoundRect(GalleryColors.Accent, Offset(hx, stripTop), Size(handlePx, stripPx), CornerRadius(4.dp.toPx()))
                    val gx = hx + handlePx / 2
                    drawLine(Color(0xFF1B1C1F), Offset(gx, stripPx * 0.35f), Offset(gx, stripPx * 0.65f), 2.dp.toPx())
                }
            }
            // Отрезок надписи или мозаики с контрольными точками.
            segment?.let { sg ->
                val top = stripPx + 4.dp.toPx()
                val xs = x(sg.startMs)
                val xe = x(sg.endMs)
                drawRoundRect(Color(0xFFFFB300), Offset(xs, top), Size(max(2f, xe - xs), segPx), CornerRadius(segPx / 2))
                drawCircle(Color.White, segPx * 0.45f, Offset(xs, top + segPx / 2))
                drawCircle(Color.White, segPx * 0.45f, Offset(xe, top + segPx / 2))
                for (k in sg.keysMs) {
                    val kx = x(k)
                    val r = segPx * 0.35f
                    val c = Offset(kx, top + segPx / 2)
                    drawPath(Path().apply {
                        moveTo(c.x, c.y - r); lineTo(c.x + r, c.y); lineTo(c.x, c.y + r); lineTo(c.x - r, c.y); close()
                    }, Color(0xFF1B1C1F))
                }
            }
            // Текущий кадр: белая линия с тёмной обводкой — видна на любом кадре.
            val cx = x(positionMs)
            val bottom = size.height
            drawLine(Color(0xCC000000), Offset(cx, 0f), Offset(cx, bottom), 5.dp.toPx())
            drawLine(Color.White, Offset(cx, 0f), Offset(cx, bottom), 2.5.dp.toPx())
            drawPath(Path().apply {
                val r = 6.dp.toPx()
                moveTo(cx - r, 0f); lineTo(cx + r, 0f); lineTo(cx, r * 1.2f); close()
            }, Color.White)
        }
    }
}

