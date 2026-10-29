package io.personal.gallery.ui.viewer

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import io.personal.gallery.core.selection.DismissGesture
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.ThumbRequest
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

/**
 * Фото на весь экран с масштабированием. Изображение декодируется под размер экрана,
 * а при увеличении telephoto подгружает плитки (BitmapRegionDecoder) — 200 МП целиком в память не читаются.
 */
@Composable
fun PhotoPage(
    item: MediaItem,
    onTap: () -> Unit,
    onDismissProgress: (Float) -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    val context = LocalContext.current
    val uri = remember(item.id) { MediaStoreSource.uriOf(item) }
    var decodable by remember(item.id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(item.id, item.dateModifiedSec) {
        decodable = withContext(Dispatchers.IO) { ImageProbe.canDecode(context, uri) }
    }
    val zoomState = rememberZoomableImageState(rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 12f)))

    // Закрытие свайпом вверх/вниз: только без увеличения (иначе вертикальное движение — панорамирование).
    var offsetY by remember(item.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnProgress by rememberUpdatedState(onDismissProgress)
    val notZoomed = { (zoomState.zoomableState.zoomFraction ?: 0f) <= 0.01f }
    var heightPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(item.id) {
        snapshotFlow { DismissGesture.progress(offsetY, heightPx) }.collect { currentOnProgress(it) }
    }
    DisposableEffect(item.id) { onDispose { currentOnProgress(0f) } }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { heightPx = it.height.toFloat() }
            .pointerInput(item.id) {
                val flingVelocity = 1200.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!notZoomed()) return@awaitEachGesture
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var dx = 0f
                    var dy = 0f
                    var dragging = false
                    var releaseVelocity = 0f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        // Второй палец — это масштабирование: жест закрытия отменяется.
                        if (event.changes.count { it.pressed } > 1) break
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (dragging) releaseVelocity = tracker.calculateVelocity().y
                            break
                        }
                        val delta = change.positionChange()
                        dx += delta.x
                        dy += delta.y
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (!dragging) {
                            when (DismissGesture.classify(dx, dy, viewConfiguration.touchSlop)) {
                                true -> if (notZoomed()) dragging = true else return@awaitEachGesture
                                false -> return@awaitEachGesture // горизонтально — листание
                                null -> Unit
                            }
                        }
                        if (dragging) {
                            change.consume()
                            offsetY += delta.y
                        }
                    }
                    if (dragging) {
                        val dismiss = DismissGesture.shouldDismiss(offsetY, releaseVelocity, heightPx, flingVelocity)
                        val target = if (dismiss) (if (offsetY >= 0f) heightPx else -heightPx) else 0f
                        scope.launch {
                            animate(offsetY, target, initialVelocity = releaseVelocity, animationSpec = if (dismiss) tween(180) else spring()) { v, _ ->
                                offsetY = v
                            }
                            if (dismiss) currentOnDismiss()
                        }
                    }
                }
            }
            .graphicsLayer {
                translationY = offsetY
                val scale = 1f - 0.12f * DismissGesture.progress(offsetY, heightPx)
                scaleX = scale
                scaleY = scale
            },
    ) {
        // Миниатюра из системного кэша, пока декодируется полное изображение.
        if (!zoomState.isImageDisplayed) {
            AsyncImage(
                model = remember(item.id) { ThumbRequest(uri, item.dateModifiedSec, 640) },
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (decodable == false) {
            Column(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                Text("Не удалось открыть изображение", color = GalleryColors.PrimaryText, fontSize = 17.sp)
                Text(
                    "Формат не поддерживается этим устройством или файл повреждён. Исходный файл не изменён.",
                    color = GalleryColors.SecondaryText,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        } else if (decodable == true) {
            ZoomableAsyncImage(
                model = remember(item.id, item.dateModifiedSec) {
                    ImageRequest.Builder(context)
                        .data(uri)
                        .memoryCacheKey("full:${item.id}:${item.dateModifiedSec}")
                        .build()
                },
                contentDescription = item.displayName,
                state = zoomState,
                modifier = Modifier.fillMaxSize().testTag("photo_${item.id}"),
                onClick = { onTap() },
            )
        }
    }
}

object ImageProbe {
    private class HeaderOk : RuntimeException()

    /** Проверка по заголовку файла без полного декодирования. */
    fun canDecode(context: Context, uri: Uri): Boolean {
        val resolver = context.contentResolver
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOk = runCatching {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            options.outWidth > 0 && options.outHeight > 0
        }.getOrDefault(false)
        if (boundsOk) return true
        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { _, _, _ -> throw HeaderOk() }
            true
        }.getOrElse { it is HeaderOk }
    }
}
