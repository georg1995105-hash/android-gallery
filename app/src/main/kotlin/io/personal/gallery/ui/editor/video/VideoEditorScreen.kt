package io.personal.gallery.ui.editor.video

import android.graphics.Bitmap
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.edit.AudioMode
import io.personal.gallery.core.edit.KeyframeMath
import io.personal.gallery.core.edit.VideoAspect
import io.personal.gallery.core.edit.VideoEditState
import io.personal.gallery.core.edit.VideoText
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.editor.ChipRow
import io.personal.gallery.ui.editor.ColorSwatches
import io.personal.gallery.ui.editor.EditorRangeSlider
import io.personal.gallery.ui.editor.EditorSlider
import io.personal.gallery.ui.editor.EditorTopBar
import io.personal.gallery.ui.editor.ToolTabs
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private enum class VTool(val label: String) { TRIM("Обрезка"), CROP("Кадрирование"), AUDIO("Звук"), TEXT("Текст"), FRAME("Кадр") }

private val audioLabels = mapOf(
    AudioMode.KEEP to "Оставить", AudioMode.MUTE to "Без звука",
    AudioMode.REPLACE to "Заменить", AudioMode.MIX to "Смешать",
)

/** Время с десятыми: «1:05,3». */
private fun fmt(ms: Long): String {
    val base = RuFormats.duration((ms / 1000) * 1000)
    return "$base,${(ms % 1000) / 100}"
}

private sealed interface SaveMode {
    data class Lossless(val startUs: Long, val endUs: Long) : SaveMode
    data class Transcode(val toneMap: Boolean) : SaveMode
}

/**
 * Видеоредактор: обрезка по времени, кадрирование и поворот, звук, надписи, кадр как фото.
 * Обрезка без перекодирования — по ключевым кадрам с показом фактического диапазона;
 * любые изменения изображения требуют перекодирования, о чём пользователь предупреждается заранее.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoEditorScreen(item: MediaItem, onClose: (savedId: Long?) -> Unit) {
    val context = LocalContext.current
    val ops = LocalMediaOps.current
    val scope = rememberCoroutineScope()
    val uri = remember(item.id) { MediaStoreSource.uriOf(item) }

    val probe by produceState<Result<VideoInfo>?>(null, item.id) {
        value = withContext(Dispatchers.IO) { runCatching { VideoTools.probe(context, uri) } }
    }
    val info = probe?.getOrNull()
    var edit by remember { mutableStateOf<VideoEditState?>(null) }
    LaunchedEffect(info) {
        if (info != null && edit == null) {
            val d = info.durationUs / 1000
            edit = VideoEditState(startMs = 0, endMs = d, durationMs = d)
        }
    }
    var tool by remember { mutableStateOf(VTool.TRIM) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressTitle by remember { mutableStateOf("") }
    var askMode by remember { mutableStateOf(false) }
    var askHdr by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var addedAudioName by remember { mutableStateOf<String?>(null) }

    fun requestExit() {
        if (job != null) return
        val e = edit
        if (e == null || e.isUnchanged) onClose(null) else confirmExit = true
    }
    BackHandler { requestExit() }

    fun runJob(title: String, block: suspend () -> Unit) {
        progress = 0f
        progressTitle = title
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: VideoExportError) {
                if (e.hdrUnsupported) askHdr = true else ops.message("${e.message}. Оригинал не изменён.")
            } catch (e: Exception) {
                ops.message("Ошибка: ${e.message ?: e.javaClass.simpleName}. Оригинал не изменён.")
            } finally {
                job = null
            }
        }
    }

    fun tempDir() = File(context.cacheDir, "export").apply { mkdirs() }

    fun saveVideo(mode: SaveMode) {
        val e = edit ?: return
        val i = info ?: return
        runJob(if (mode is SaveMode.Lossless) "Сохранение без перекодирования…" else "Перекодирование видео…") {
            val out = File(tempDir(), "video_${System.currentTimeMillis()}.mp4")
            try {
                val spanSec = (e.endMs - e.startMs) / 1000.0
                VideoTools.ensureSpace(tempDir(), ((i.bitrate.takeIf { it > 0 } ?: 50_000_000) / 8.0 * spanSec).toLong())
                when (mode) {
                    is SaveMode.Lossless -> VideoTools.trimLossless(context, uri, i, mode.startUs, mode.endUs, out) { progress = it }
                    is SaveMode.Transcode -> VideoTools.exportWithTransformer(context, uri, i, e, out, mode.toneMap, { progress = it })
                }
                withContext(Dispatchers.IO) {
                    VideoTools.verifyNoHiddenContent(out)
                    val check = VideoTools.checkOutput(out)
                    if (!check.hasVideo || check.durationMs <= 0) throw VideoExportError("Видео получилось пустым")
                    val expectAudio = when (e.audioMode) {
                        AudioMode.KEEP -> i.audioMime != null
                        AudioMode.MIX -> i.audioMime != null || e.addedAudio != null
                        AudioMode.REPLACE -> e.addedAudio != null
                        AudioMode.MUTE -> false
                    }
                    if (expectAudio && !check.hasAudio) throw VideoExportError("В сохранённом видео пропал звук")
                    val start = if (mode is SaveMode.Lossless) mode.startUs / 1000 else e.startMs
                    val id = VideoTools.publish(context, out, VideoTools.Kind.VIDEO, item, item.sortTimeMs + start)
                    withContext(Dispatchers.Main) {
                        ops.message("Видео сохранено как копия")
                        onClose(id)
                    }
                }
            } finally {
                out.delete()
            }
        }
    }

    /**
     * Звук отдельным файлом. Сначала копирование AAC без перекодирования; если копирование невозможно,
     * упало или файл получился неполным — перекодирование в AAC. Публикуется только проверенный файл.
     */
    fun extractAudio() {
        val e = edit ?: return
        val i = info ?: return
        if (i.audioMime == null) {
            ops.message("В видео нет звуковой дорожки")
            return
        }
        val expectedMs = e.endMs - e.startMs
        runJob("Извлечение звука…") {
            var file: File? = null
            try {
                var copied: File? = try {
                    VideoTools.extractAudioLossless(context, uri, i, e.startMs * 1000, e.endMs * 1000, tempDir()) { progress = it }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
                if (copied != null) {
                    val check = withContext(Dispatchers.IO) { VideoTools.checkOutput(copied!!) }
                    // Копия должна содержать звук почти всей выбранной длины, иначе — честное перекодирование.
                    if (!check.hasAudio || check.durationMs < expectedMs * 8 / 10) {
                        copied.delete()
                        copied = null
                    }
                }
                file = copied ?: File(tempDir(), "audio_${System.currentTimeMillis()}.m4a").also {
                    progress = 0f
                    progressTitle = "Перекодирование звука в AAC…"
                    VideoTools.exportWithTransformer(context, uri, i, e, it, false, { p -> progress = p }, audioOnly = true)
                }
                val result = file
                val check = withContext(Dispatchers.IO) { VideoTools.checkOutput(result) }
                if (!check.hasAudio || check.durationMs <= 0) throw VideoExportError("Файл звука получился пустым")
                withContext(Dispatchers.IO) { VideoTools.publish(context, result, VideoTools.Kind.AUDIO, item, null) }
                val format = if (copied != null && result.extension != "m4a") result.extension.uppercase() else "M4A (AAC)"
                ops.message(
                    "Звук сохранён: Music/Галерея, $format, ${fmt(check.durationMs)}" +
                        if (copied != null) ", без перекодирования" else ", перекодирован",
                )
            } finally {
                file?.delete()
            }
        }
    }

    fun saveFrame() {
        val i = info ?: return
        runJob("Сохранение кадра…") {
            val file = File(tempDir(), "frame_${System.currentTimeMillis()}.jpg")
            try {
                withContext(Dispatchers.IO) {
                    val bitmap = VideoTools.grabFrame(context, uri, positionMs * 1000)
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    bitmap.recycle()
                    VideoTools.publish(context, file, VideoTools.Kind.FRAME, item, item.sortTimeMs + positionMs)
                }
                ops.message("Кадр ${fmt(positionMs)} сохранён как фото (${i.displayWidth}×${i.displayHeight})")
            } finally {
                file.delete()
            }
        }
    }

    Column(Modifier.fillMaxSize().background(GalleryColors.Background).testTag("video_editor")) {
        EditorTopBar(
            onCancel = ::requestExit,
            onSave = {
                val e = edit
                when {
                    e == null -> Unit
                    e.isUnchanged -> ops.message("Нет изменений")
                    else -> askMode = true
                }
            },
            saveEnabled = edit != null && job == null,
        ) {}

        val e = edit
        when {
            probe == null || (info != null && e == null) -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GalleryColors.Accent)
            }
            info == null || e == null -> Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Не удалось открыть видео для редактирования: ${probe?.exceptionOrNull()?.message ?: "формат не поддерживается"}",
                    color = GalleryColors.PrimaryText,
                    textAlign = TextAlign.Center,
                )
            }
            else -> {
                VideoPreview(
                    uri = uri,
                    info = info,
                    edit = e,
                    onPosition = { positionMs = it },
                    modifier = Modifier.weight(1f),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightInPanel()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 6.dp),
                ) {
                    when (tool) {
                        VTool.TRIM -> TrimPanel(uri, info, e, positionMs) { edit = it }
                        VTool.CROP -> {
                            ChipRow(VideoAspect.entries, e.aspect, { it.label }) { edit = e.copy(aspect = it) }
                            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { edit = e.copy(quarterTurns = (e.quarterTurns + 1) % 4) }) {
                                    Icon(Icons.AutoMirrored.Outlined.RotateRight, "Повернуть на 90°", tint = GalleryColors.PrimaryText)
                                }
                                Text(
                                    "Кадрирование меняет геометрию кадра (например 16:9 → 9:16). Это не обрезка по времени. Требуется перекодирование.",
                                    color = GalleryColors.SecondaryText,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        VTool.AUDIO -> AudioPanel(
                            edit = e,
                            hasAudio = info.audioMime != null,
                            addedName = addedAudioName,
                            onEdit = { edit = it },
                            onPicked = { picked, name ->
                                addedAudioName = name
                                edit = e.copy(addedAudio = picked.toString())
                            },
                            onExtract = ::extractAudio,
                        )
                        VTool.TEXT -> TextPanelVideo(e, positionMs) { edit = it }
                        VTool.FRAME -> Column(Modifier.padding(horizontal = 16.dp)) {
                            Text(
                                "Текущая позиция: ${fmt(positionMs)}. Кадр сохранится как отдельное фото в полном разрешении видео.",
                                color = GalleryColors.SecondaryText,
                                fontSize = 13.sp,
                            )
                            OutlinedButton(onClick = ::saveFrame, modifier = Modifier.padding(top = 8.dp).testTag("save_frame")) {
                                Text("Сохранить кадр как фото")
                            }
                        }
                    }
                }
            }
        }

        ToolTabs(
            items = VTool.entries,
            current = tool,
            label = { it.label },
            icon = {
                when (it) {
                    VTool.TRIM -> Icons.Outlined.ContentCut
                    VTool.CROP -> Icons.Outlined.Crop
                    VTool.AUDIO -> Icons.Outlined.MusicNote
                    VTool.TEXT -> Icons.Outlined.TextFields
                    VTool.FRAME -> Icons.Outlined.PhotoCamera
                }
            },
            onSelect = { tool = it },
        )
        Box(Modifier.navigationBarsPadding())
    }

    if (job != null) {
        var elapsed by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(1000)
                elapsed++
            }
        }
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = { TextButton(onClick = { job?.cancel() }) { Text("Отменить") } },
            title = { Text(progressTitle) },
            text = {
                Column {
                    // Пока кодер не сообщил прогресс, полоса бежит: видно, что работа идёт, а не зависла.
                    if (progress > 0f) {
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = GalleryColors.Accent)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = GalleryColors.Accent)
                    }
                    Text(
                        (if (progress > 0f) "${(progress * 100).roundToInt()}% · " else "Подготовка · ") + "прошло $elapsed с",
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text("Оригинал не изменяется. Незавершённый файл не появится в галерее.", fontSize = 12.sp, color = GalleryColors.SecondaryText)
                }
            },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }

    val e = edit
    val i = info
    if (askMode && e != null && i != null) {
        val lossless = e.isTrimOnly && VideoTools.canCopyLosslessly(i)
        val range = KeyframeMath.losslessRange(i.keyframesUs, e.startMs * 1000, e.endMs * 1000, i.durationUs)
        val encoder = if (VideoTools.hasHevcEncoder()) "H.265" else "H.264"
        val fps = if (i.frameRate > 0) ", ${i.frameRate.roundToInt()} к/с" else ""
        val mbps = if (i.bitrate > 0) ", ~${String.format(Locale.ROOT, "%.0f", i.bitrate / 1_000_000.0)} Мбит/с" else ""
        AlertDialog(
            onDismissRequest = { askMode = false },
            title = { Text("Как сохранить видео") },
            text = {
                Column {
                    if (lossless) {
                        Text(
                            "Без потерь: данные копируются без перекодирования, качество не меняется. " +
                                "Границы сдвигаются к ключевым кадрам: фактически ${fmt(range.first / 1000)} – ${fmt(range.second / 1000)}.",
                        )
                        Text(
                            "Точно: границы ровно ${fmt(e.startMs)} – ${fmt(e.endMs)}, видео перекодируется ($encoder$fps$mbps). " +
                                "Выбирайте «Точно», если вырезаете конфиденциальный фрагмент.",
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        Text(
                            "Потребуется перекодирование: $encoder, ${i.displayWidth}×${i.displayHeight}$fps$mbps. " +
                                "Возможны небольшие изменения качества." +
                                if (i.isHdr) " HDR сохранится, если устройство умеет кодировать HDR; иначе предложим SDR." else "",
                        )
                        if (e.isTrimOnly && !VideoTools.canCopyLosslessly(i)) {
                            Text(
                                "Без перекодирования этот формат (${i.videoMime}/${i.audioMime ?: "без звука"}) в MP4 сохранить нельзя.",
                                color = GalleryColors.SecondaryText,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    if (lossless) {
                        TextButton(onClick = {
                            askMode = false
                            saveVideo(SaveMode.Lossless(range.first, range.second))
                        }) { Text("Без потерь") }
                    }
                    TextButton(onClick = {
                        askMode = false
                        saveVideo(SaveMode.Transcode(toneMap = false))
                    }) { Text(if (lossless) "Точно" else "Сохранить") }
                }
            },
            dismissButton = { TextButton(onClick = { askMode = false }) { Text("Отмена") } },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }
    if (askHdr) {
        AlertDialog(
            onDismissRequest = { askHdr = false },
            title = { Text("HDR не поддерживается кодером") },
            text = { Text("Устройство не может сохранить это видео в HDR. Сохранить копию в SDR? Цвета HDR будут преобразованы, оригинал не изменится.") },
            confirmButton = {
                TextButton(onClick = {
                    askHdr = false
                    saveVideo(SaveMode.Transcode(toneMap = true))
                }) { Text("Сохранить в SDR") }
            },
            dismissButton = { TextButton(onClick = { askHdr = false }) { Text("Отмена") } },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }
    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Выйти без сохранения?") },
            text = { Text("Правки будут потеряны. Оригинал не изменится.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmExit = false
                    onClose(null)
                }) { Text("Выйти", color = GalleryColors.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Остаться") } },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }
}

private fun Modifier.heightInPanel(): Modifier = this.then(Modifier.height(220.dp))

/** Предпросмотр: воспроизведение выбранного диапазона по кругу, поворот, маска кадра, надписи и громкость. */
@Composable
private fun VideoPreview(uri: Uri, info: VideoInfo, edit: VideoEditState, onPosition: (Long) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(ExoMediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_OFF
            prepare()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(edit.audioMode, edit.originalVolume) {
        player.volume = when (edit.audioMode) {
            AudioMode.MUTE, AudioMode.REPLACE -> 0f
            AudioMode.MIX -> edit.originalVolume
            AudioMode.KEEP -> 1f
        }
    }
    LaunchedEffect(player, edit.startMs, edit.endMs) {
        if (player.currentPosition !in edit.startMs..edit.endMs) player.seekTo(edit.startMs)
        while (true) {
            val p = player.currentPosition
            if (p >= edit.endMs || p < edit.startMs - 250) player.seekTo(edit.startMs)
            position = p
            onPosition(p)
            delay(100)
        }
    }

    val turns = Math.floorMod(edit.quarterTurns, 4)
    // На паузе плеер не перерисует кадр в изменённую поверхность (поворот, пропорции): просим кадр заново.
    LaunchedEffect(player, turns, edit.aspect) {
        if (!player.isPlaying) player.seekTo(player.currentPosition)
    }
    val baseRatio = info.displayWidth.toFloat() / info.displayHeight
    val shownRatio = if (turns % 2 == 1) 1f / baseRatio else baseRatio
    val density = LocalDensity.current

    Box(modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.wrapContentSize().aspectRatio(shownRatio)) {
            val boxW = with(density) { maxWidth.toPx() }
            val boxH = with(density) { maxHeight.toPx() }
            // Видео поворачивается целиком; при повороте на 90° ширина и высота меняются местами.
            AndroidView(
                factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val w = if (turns % 2 == 1) constraints.maxHeight else constraints.maxWidth
                        val h = if (turns % 2 == 1) constraints.maxWidth else constraints.maxHeight
                        val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(w, h))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place((constraints.maxWidth - w) / 2, (constraints.maxHeight - h) / 2)
                        }
                    }
                    .graphicsLayer { rotationZ = 90f * turns },
            )
            // Маска кадрирования.
            edit.aspect.ratio?.let { ratio ->
                val fw = if (turns % 2 == 1) info.displayHeight else info.displayWidth
                val fh = if (turns % 2 == 1) info.displayWidth else info.displayHeight
                val r = KeyframeMath.cropRect(fw, fh, ratio)
                Canvas(Modifier.fillMaxSize()) {
                    val sx = size.width / fw
                    val sy = size.height / fh
                    val l = r[0] * sx
                    val t = r[1] * sy
                    val rw = r[2] * sx
                    val rh = r[3] * sy
                    val dim = Color(0xAA000000)
                    drawRect(dim, Offset.Zero, Size(size.width, t))
                    drawRect(dim, Offset(0f, t + rh), Size(size.width, size.height - t - rh))
                    drawRect(dim, Offset(0f, t), Size(l, rh))
                    drawRect(dim, Offset(l + rw, t), Size(size.width - l - rw, rh))
                }
            }
            // Надписи в своём интервале.
            edit.texts.filter { position in it.startMs until it.endMs }.forEach { t ->
                val fontPx = t.size * boxH
                Text(
                    t.text,
                    color = Color(t.color),
                    fontSize = with(density) { fontPx.toSp() },
                    modifier = Modifier.layout { measurable, constraints ->
                        val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            p.place(IntOffset((t.centerX * boxW - p.width / 2f).roundToInt(), (t.centerY * boxH - p.height / 2f).roundToInt()))
                        }
                    },
                )
            }
        }
        IconButton(
            onClick = { if (player.isPlaying) player.pause() else player.play() },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .background(Color(0x99000000), androidx.compose.foundation.shape.CircleShape)
                .testTag("editor_play"),
        ) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Пауза" else "Воспроизвести", tint = Color.White)
        }
        Text(
            fmt(position),
            color = Color.White,
            fontSize = 12.sp,
            modifier = Modifier.align(Alignment.BottomEnd).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrimPanel(uri: Uri, info: VideoInfo, edit: VideoEditState, positionMs: Long, onEdit: (VideoEditState) -> Unit) {
    val context = LocalContext.current
    val heightPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val frames by produceState<List<Bitmap>>(emptyList(), uri) {
        value = withContext(Dispatchers.IO) { runCatching { VideoTools.timelineFrames(context, uri, info.durationUs, 8, heightPx) }.getOrDefault(emptyList()) }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Box(Modifier.fillMaxWidth().height(48.dp)) {
            Row(Modifier.fillMaxSize()) {
                frames.forEach { b ->
                    Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxSize())
                }
            }
            // Затемнение вне выбранного диапазона и указатель воспроизведения.
            Canvas(Modifier.fillMaxSize()) {
                val d = edit.durationMs.coerceAtLeast(1).toFloat()
                val s = size.width * edit.startMs / d
                val en = size.width * edit.endMs / d
                drawRect(Color(0xAA000000), Offset.Zero, Size(s, size.height))
                drawRect(Color(0xAA000000), Offset(en, 0f), Size(size.width - en, size.height))
                drawRect(GalleryColors.Accent, Offset(s, 0f), Size(en - s, size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
                val p = size.width * positionMs / d
                drawLine(Color.White, Offset(p, 0f), Offset(p, size.height), 3f)
            }
        }
        EditorRangeSlider(
            value = edit.startMs.toFloat()..edit.endMs.toFloat(),
            onValueChange = { r ->
                val start = r.start.toLong()
                val end = r.endInclusive.toLong().coerceAtLeast(start + 100)
                onEdit(edit.copy(startMs = start, endMs = end.coerceAtMost(edit.durationMs)))
            },
            valueRange = 0f..edit.durationMs.toFloat(),
            modifier = Modifier.testTag("trim_range"),
        )
        Text(
            "Начало ${fmt(edit.startMs)} · Конец ${fmt(edit.endMs)} · Итог ${fmt(edit.endMs - edit.startMs)}",
            color = GalleryColors.PrimaryText,
            fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            OutlinedButton(onClick = { if (positionMs < edit.endMs - 100) onEdit(edit.copy(startMs = positionMs)) }) { Text("Начало здесь") }
            OutlinedButton(onClick = { if (positionMs > edit.startMs + 100) onEdit(edit.copy(endMs = positionMs)) }) { Text("Конец здесь") }
            TextButton(onClick = { onEdit(edit.copy(startMs = 0, endMs = edit.durationMs)) }) { Text("Сбросить") }
        }
        if (edit.isTrimmed && VideoTools.canCopyLosslessly(info)) {
            val r = KeyframeMath.losslessRange(info.keyframesUs, edit.startMs * 1000, edit.endMs * 1000, info.durationUs)
            Text(
                "Без перекодирования фактически: ${fmt(r.first / 1000)} – ${fmt(r.second / 1000)} (по ключевым кадрам)",
                color = GalleryColors.SecondaryText,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun AudioPanel(
    edit: VideoEditState,
    hasAudio: Boolean,
    addedName: String?,
    onEdit: (VideoEditState) -> Unit,
    onPicked: (Uri, String) -> Unit,
    onExtract: () -> Unit,
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "аудиофайл"
            onPicked(uri, name)
        }
    }
    ChipRow(AudioMode.entries, edit.audioMode, { audioLabels.getValue(it) }) { onEdit(edit.copy(audioMode = it)) }
    if (!hasAudio) Text("В исходном видео нет звука.", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
    if (edit.audioMode == AudioMode.REPLACE || edit.audioMode == AudioMode.MIX) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { picker.launch("audio/*") }) { Text("Выбрать аудио") }
            Text(addedName ?: "не выбрано", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
        }
        if (edit.audioMode == AudioMode.MIX) {
            VolumeSlider("Исходный звук", edit.originalVolume) { onEdit(edit.copy(originalVolume = it)) }
        }
        VolumeSlider("Добавленный звук", edit.addedVolume) { onEdit(edit.copy(addedVolume = it)) }
    }
    OutlinedButton(onClick = onExtract, enabled = hasAudio, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text("Извлечь звук в отдельный файл")
    }
    Text(
        "Сохраняется в Music/Галерея как .m4a (AAC) — открывается на телефонах, компьютерах и в мессенджерах. " +
            "AAC копируется без перекодирования, другие форматы перекодируются; файл проверяется перед сохранением.",
        color = GalleryColors.SecondaryText,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun VolumeSlider(label: String, value: Float, onChange: (Float) -> Unit) {
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ${(value * 100).roundToInt()}%", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
        EditorSlider(value = value, onValueChange = onChange, valueRange = 0f..1f, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextPanelVideo(edit: VideoEditState, positionMs: Long, onEdit: (VideoEditState) -> Unit) {
    var selected by remember { mutableStateOf<Int?>(null) }
    var input by remember { mutableStateOf<String?>(null) }
    Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { input = "" }, modifier = Modifier.testTag("video_text_add")) { Text("Добавить надпись") }
    }
    edit.texts.forEachIndexed { index, t ->
        Text(
            "${index + 1}. «${t.text.take(24)}» ${fmt(t.startMs)}–${fmt(t.endMs)}",
            color = if (selected == index) GalleryColors.Accent else GalleryColors.PrimaryText,
            fontSize = 13.sp,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clickable { selected = index },
        )
    }
    val idx = selected
    val t = idx?.let { edit.texts.getOrNull(it) }
    if (t != null && idx != null) {
        fun update(n: VideoText) = onEdit(edit.copy(texts = edit.texts.toMutableList().also { it[idx] = n }))
        ColorSwatches(t.color, { update(t.copy(color = it)) })
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { update(t.copy(centerY = 0.12f)) }) { Text("Вверху") }
            TextButton(onClick = { update(t.copy(centerY = 0.5f)) }) { Text("В центре") }
            TextButton(onClick = { update(t.copy(centerY = 0.85f)) }) { Text("Внизу") }
        }
        VolumeSliderLike("Размер", t.size, 0.03f..0.2f) { update(t.copy(size = it)) }
        // Кнопки переносятся целиком на следующую строку, а не по буквам.
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { if (positionMs < t.endMs) update(t.copy(startMs = positionMs)) }) { Text("Показ с текущего", maxLines = 1) }
            TextButton(onClick = { if (positionMs > t.startMs) update(t.copy(endMs = positionMs)) }) { Text("До текущего", maxLines = 1) }
            TextButton(onClick = {
                selected = null
                onEdit(edit.copy(texts = edit.texts.toMutableList().also { it.removeAt(idx) }))
            }) { Text("Удалить", color = GalleryColors.Danger, maxLines = 1) }
        }
    } else if (edit.texts.isNotEmpty()) {
        Text("Нажмите на надпись в списке, чтобы настроить её.", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
    }

    input?.let { initial ->
        var text by remember { mutableStateOf(initial) }
        AlertDialog(
            onDismissRequest = { input = null },
            title = { Text("Надпись на видео") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, minLines = 2, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = {
                    input = null
                    if (text.isNotBlank()) {
                        // По умолчанию — на весь выбранный диапазон.
                        onEdit(edit.copy(texts = edit.texts + VideoText(text = text, startMs = edit.startMs, endMs = edit.endMs)))
                        selected = edit.texts.size
                    }
                }) { Text("Готово") }
            },
            dismissButton = { TextButton(onClick = { input = null }) { Text("Отмена") } },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }
}

@Composable
private fun VolumeSliderLike(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
        EditorSlider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}
