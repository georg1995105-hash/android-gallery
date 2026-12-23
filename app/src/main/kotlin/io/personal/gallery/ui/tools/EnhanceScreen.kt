package io.personal.gallery.ui.tools

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.smart.Enhancer
import io.personal.gallery.data.smart.OcrEngine
import io.personal.gallery.data.smart.SmartAssets
import io.personal.gallery.ui.editor.photo.PhotoExporter
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

private sealed interface EnhanceStep {
    data class Working(val done: Int, val total: Int) : EnhanceStep
    data class Ready(val before: Bitmap, val after: Bitmap, val seconds: Long, val text: Int) : EnhanceStep
    data class Failed(val message: String) : EnhanceStep
}

/**
 * «Улучшить»: копия фото в [scale] раз (2 или 4) большего разрешения с восстановленными деталями. Сравнение «До / После» —
 * шторкой (одним пальцем), масштаб — двумя пальцами, обе стороны двигаются вместе. Оригинал не меняется.
 */
@Composable
fun EnhanceScreen(
    item: MediaItem,
    onBack: () -> Unit,
    onSaved: (Long) -> Unit,
    /** Фото для улучшения (из редактора — уже с правками); по умолчанию — оригинал файла. */
    load: (suspend () -> Bitmap)? = null,
    scale: Int = 2,
) {
    // Пока открыт этот экран, фоновые индекс поиска и «Разобрать» ждут: ластик и модели получают весь процессор.
    DisposableEffect(Unit) {
        val done = io.personal.gallery.data.smart.HeavyWork.begin()
        onDispose { done() }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember(item.id) { mutableStateOf<EnhanceStep>(EnhanceStep.Working(0, 0)) }
    var saving by remember { mutableStateOf(false) }
    var cancelled by remember { mutableStateOf(false) }
    BackHandler { cancelled = true; onBack() }

    LaunchedEffect(item.id) {
        step = try {
            withContext(Dispatchers.Default) {
                val started = System.currentTimeMillis()
                val limit = Enhancer.maxInput(scale)
                val input = load?.invoke()?.let { fitInput(it, limit) } ?: ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, MediaStoreSource.uriOf(item))) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                    val side = max(info.size.width, info.size.height)
                    if (side > limit) {
                        val k = limit.toFloat() / side
                        decoder.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
                    }
                }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false).also { _ -> it.recycle() } }
                val text = if (SmartAssets.searchAvailable(context)) {
                    runCatching { OcrEngine(context).use { it.detect(input) } }.getOrDefault(emptyList())
                } else emptyList<RectF>()
                val after = Enhancer(context, scale).use { e ->
                    e.enhance(input, text, { done, total -> step = EnhanceStep.Working(done, total) }, { cancelled })
                }
                EnhanceStep.Ready(input, after, (System.currentTimeMillis() - started) / 1000, text.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            EnhanceStep.Failed("Не хватило памяти для этого фото")
        } catch (e: Exception) {
            EnhanceStep.Failed("Не удалось улучшить: ${e.message.orEmpty().take(120)}")
        }
    }
    DisposableEffect(item.id) {
        onDispose {
            cancelled = true
            (step as? EnhanceStep.Ready)?.let { it.before.recycle(); it.after.recycle() }
        }
    }

    Column(Modifier.fillMaxSize().background(GalleryColors.ViewerBackground).statusBarsPadding().navigationBarsPadding().testTag("enhance_screen")) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { cancelled = true; onBack() }, modifier = Modifier.testTag("enhance_back")) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад", tint = Color.White)
            }
            Text("Улучшить · режим ${scale}×", color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (val s = step) {
                is EnhanceStep.Working -> Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (s.total == 0) "Подготовка…" else "Восстановление деталей: ${s.done} из ${s.total}", color = Color.White,
                        modifier = Modifier.testTag("enhance_progress"))
                    LinearProgressIndicator(progress = { if (s.total == 0) 0f else s.done / s.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                    Text("Всё считается на телефоне", color = GalleryColors.SecondaryText, fontSize = 12.sp)
                }
                is EnhanceStep.Failed -> Text(s.message, color = Color.White, modifier = Modifier.padding(32.dp).testTag("enhance_error"))
                is EnhanceStep.Ready -> BeforeAfter(s.before, s.after)
            }
        }
        val ready = step as? EnhanceStep.Ready
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(ready?.let { "Итог ${it.after.width}×${it.after.height} · ${it.seconds} с" } ?: "", color = GalleryColors.SecondaryText,
                fontSize = 12.sp, modifier = Modifier.weight(1f).testTag("enhance_info"))
            Button(
                onClick = {
                    val r = ready ?: return@Button
                    saving = true
                    scope.launch {
                        val id = runCatching {
                            withContext(Dispatchers.IO) { PhotoExporter.saveCopy(context, item, r.after, item.mimeType == "image/png", "enhanced") }
                        }.getOrNull()
                        saving = false
                        if (id != null) onSaved(id) else step = EnhanceStep.Failed("Не удалось сохранить копию")
                    }
                },
                enabled = ready != null && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent, contentColor = GalleryColors.Background),
                modifier = Modifier.testTag("enhance_save"),
            ) { Text(if (saving) "Сохранение…" else "Сохранить копию") }
        }
    }
}

/** Шторка «До / После» поверх общего масштаба; «до» — исходник, растянутый до того же размера. */
@Composable
private fun BeforeAfter(before: Bitmap, after: Bitmap) {
    val beforeImage = remember(before) { before.asImageBitmap() }
    val afterImage = remember(after) { after.asImageBitmap() }
    var split by remember { mutableFloatStateOf(0.5f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize()) {
        Canvas(
            Modifier.fillMaxSize().testTag("enhance_compare").semantics { stateDescription = "split ${(split * 100).toInt()}" }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        split = (down.position.x / size.width).coerceIn(0f, 1f)
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                val c = event.calculateCentroid()
                                val z = event.calculateZoom()
                                val newZoom = (zoom * z).coerceIn(1f, 8f)
                                val k = newZoom / zoom
                                // Точка под пальцами остаётся на месте.
                                val center = Offset(size.width / 2f, size.height / 2f)
                                pan = (pan - (c - center)) * k + (c - center) + event.calculatePan()
                                zoom = newZoom
                            } else {
                                split = (pressed[0].position.x / size.width).coerceIn(0f, 1f)
                            }
                            event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                        }
                    }
                },
        ) {
            val fit = min(size.width / after.width, size.height / after.height)
            val dw = after.width * fit
            val dh = after.height * fit
            val left = (size.width - dw) / 2
            val top = (size.height - dh) / 2
            val dst = IntSize(dw.toInt().coerceAtLeast(1), dh.toInt().coerceAtLeast(1))
            withTransform({
                translate(pan.x, pan.y)
                scale(zoom, zoom, Offset(size.width / 2, size.height / 2))
            }) {
                // Резкие пиксели при увеличении, чтобы было видно реальные детали, а не сглаживание экрана.
                val quality = if (zoom > 2f) FilterQuality.None else FilterQuality.Low
                drawImage(afterImage, dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = dst, filterQuality = quality)
                val cut = ((size.width * split) - pan.x - size.width / 2) / zoom + size.width / 2
                clipRect(right = cut) {
                    drawImage(beforeImage, dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = dst, filterQuality = quality)
                }
            }
            drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), strokeWidth = 2.dp.toPx())
        }
        Text("До", color = Color.White, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
        Text("После", color = Color.White, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
    }
}

/** Вход «Улучшить» — ARGB_8888 не больше [limit] по длинной стороне. */
private fun fitInput(b: Bitmap, limit: Int): Bitmap {
    val side = max(b.width, b.height)
    val scaled = if (side <= limit) b else {
        val k = limit.toFloat() / side
        Bitmap.createScaledBitmap(b, max(1, (b.width * k).toInt()), max(1, (b.height * k).toInt()), true).also { b.recycle() }
    }
    return if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, false).also { scaled.recycle() }
}
