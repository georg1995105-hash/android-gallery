package io.personal.gallery.ui.editor.video

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FirstPage
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.LastPage
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.core.edit.AudioMode
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.CanvasMath
import io.personal.gallery.core.edit.CanvasState
import io.personal.gallery.core.edit.KeyframeMath
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.MosaicKey
import io.personal.gallery.core.edit.MosaicMath
import io.personal.gallery.core.edit.MosaicRegion
import io.personal.gallery.core.edit.MosaicShape
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.core.edit.TimelineMath
import io.personal.gallery.core.edit.UndoStack
import io.personal.gallery.core.edit.VideoEditState
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.editor.BlurBackground
import io.personal.gallery.ui.editor.ChipRow
import io.personal.gallery.ui.editor.EditorScaffold
import io.personal.gallery.ui.editor.EditorTopBar
import io.personal.gallery.ui.editor.IconToggle
import io.personal.gallery.ui.editor.ParamSlider
import io.personal.gallery.ui.editor.TextEditOverlay
import io.personal.gallery.ui.editor.TextLayer
import io.personal.gallery.ui.editor.ToolTabs
import io.personal.gallery.ui.editor.UndoRedoButtons
import io.personal.gallery.ui.editor.newTextItem
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Текущая правка видео (с черновиком жеста) — для тестов. */
internal val VideoEditKey = SemanticsPropertyKey<VideoEditState>("VideoEdit")
internal var SemanticsPropertyReceiver.videoEdit by VideoEditKey
internal val VideoDisplayedRectKey = SemanticsPropertyKey<Rect>("VideoDisplayedRect")
internal var SemanticsPropertyReceiver.videoDisplayedRect by VideoDisplayedRectKey
internal val VideoPositionKey = SemanticsPropertyKey<Long>("VideoPosition")
internal var SemanticsPropertyReceiver.videoPosition by VideoPositionKey
/** Сколько кадров показал проигрыватель (для тестов: предпросмотр не пустой). */
internal val VideoFramesKey = SemanticsPropertyKey<Int>("VideoFrames")
internal var SemanticsPropertyReceiver.videoFrames by VideoFramesKey

private enum class VTool(val label: String) {
    TRIM("Обрезка"), CANVAS("Холст"), TEXT("Текст"), MOSAIC("Мозаика"), AUDIO("Звук"), FRAME("Кадр"),
}

private val audioLabels = mapOf(
    AudioMode.KEEP to "Оригинал", AudioMode.MUTE to "Без звука",
    AudioMode.REPLACE to "Заменить", AudioMode.MIX to "Смешать",
)

/** Время с сотыми: «1:05,32». */
private fun fmt(ms: Long): String {
    val base = RuFormats.duration((ms / 1000) * 1000)
    return "$base,${((ms % 1000) / 10).toString().padStart(2, '0')}"
}

private sealed interface SaveMode {
    data class Lossless(val startUs: Long, val endUs: Long) : SaveMode
    data class Transcode(val toneMap: Boolean) : SaveMode
}

/** История правок видео: черновик жеста виден сразу, в историю попадает одно действие по отпусканию. */
@Stable
private class VideoController(initial: VideoEditState) {
    private val history = UndoStack(initial)
    var state by mutableStateOf(initial)
        private set
    var draft by mutableStateOf<VideoEditState?>(null)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    val shown: VideoEditState get() = draft ?: state

    fun preview(next: VideoEditState) { draft = next }
    fun cancelDraft() { draft = null }

    fun commit(next: VideoEditState) {
        draft = null
        history.push(next)
        sync()
    }

    fun undo() { draft = null; history.undo(); sync() }
    fun redo() { draft = null; history.redo(); sync() }

    private fun sync() {
        state = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
    }
}

/** Воспроизведение и перемотка. Позиция — состояние Compose, обновляется каждый кадр во время показа. */
@Stable
private class Playback(val player: ExoPlayer) {
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    /** Новый показанный кадр (для чтения кадра под размытый фон и мозаику). */
    var frameVersion by mutableIntStateOf(0)
    private var scrubbing = false

    fun toggle(startMs: Long, endMs: Long) {
        if (player.isPlaying) player.pause() else {
            if (positionMs !in startMs until endMs - 30) seek(startMs)
            player.play()
        }
    }

    fun pause() { if (player.isPlaying) player.pause() }

    /** Точный переход (на паузе кадр тоже обновляется). */
    fun seek(ms: Long) {
        positionMs = ms
        player.seekTo(ms)
    }

    /** Частые переходы во время перетаскивания; по отпусканию — точный кадр. */
    fun scrub(ms: Long, done: Boolean) {
        if (!scrubbing && !done) {
            scrubbing = true
            player.pause()
            runCatching { player.setScrubbingModeEnabled(true) }
        }
        positionMs = ms
        if (done) {
            if (scrubbing) runCatching { player.setScrubbingModeEnabled(false) }
            scrubbing = false
        }
        player.seekTo(ms)
    }

    val isScrubbing: Boolean get() = scrubbing
}

/**
 * Чтение показанного кадра в маленький bitmap: размытый фон холста и мозаика в предпросмотре считаются
 * из него — без повторного декодирования видео и без задержки жестов.
 */
private class FrameSampler {
    var view: TextureView? = null
    private var raw: Bitmap? = null
    var pixels = IntArray(0)
        private set
    var width = 0
        private set
    var height = 0
        private set
    var blur: Bitmap? = null
        private set
    var version by mutableIntStateOf(0)
        private set

    /**
     * [dw]×[dh] — размер кадра видео до поворота пользователя; [turns] — поворот по часовой;
     * [blur] — сила размытия фона 0..1, null — фон не нужен.
     */
    fun sample(dw: Int, dh: Int, turns: Int, blur: Float?): Boolean {
        val tv = view ?: return false
        if (!tv.isAvailable) return false
        // Фон холста — из копии не меньше BoxBlur.MAX_SIZE: слабое размытие и сила 0 остаются чёткими.
        val k = (if (blur != null) io.personal.gallery.core.edit.BoxBlur.MAX_SIZE else 320).toFloat() / max(dw, dh)
        val rw = max(8, (dw * k).roundToInt())
        val rh = max(8, (dh * k).roundToInt())
        val b = raw?.takeIf { it.width == rw && it.height == rh } ?: Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888).also {
            raw?.recycle()
            raw = it
        }
        tv.getBitmap(b)
        val src = IntArray(rw * rh)
        b.getPixels(src, 0, rw, 0, 0, rw, rh)
        val t = Math.floorMod(turns, 4)
        val (w, h) = if (t % 2 == 1) rh to rw else rw to rh
        val dst = if (t == 0) src else IntArray(w * h).also { out ->
            for (y in 0 until h) for (x in 0 until w) {
                out[y * w + x] = when (t) {
                    1 -> src[(rh - 1 - x) * rw + y]
                    2 -> src[(rh - 1 - y) * rw + (rw - 1 - x)]
                    else -> src[x * rw + (rw - 1 - y)]
                }
            }
        }
        pixels = dst
        width = w
        height = h
        if (blur != null) {
            val small = BlurBackground.fromPixels(dst, w, h, blur)
            val (sw, sh) = io.personal.gallery.core.edit.BoxBlur.smallSize(w, h, blur)
            val target = this.blur?.takeIf { it.width == sw && it.height == sh } ?: Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888).also { this.blur = it }
            target.setPixels(small, 0, sw, 0, 0, sw, sh)
        }
        version++
        return true
    }

    /**
     * Блоки мозаики для прямоугольника [x0]..[x1] × [y0]..[y1] (пиксели видео [vw]×[vh]):
     * цвет блока — среднее пикселей кадра в нём. Сетка — от левого верхнего угла кадра, как в экспорте.
     */
    fun cells(x0: Float, y0: Float, x1: Float, y1: Float, block: Float, vw: Float, vh: Float): Pair<Bitmap, IntOffset>? {
        if (width == 0 || pixels.isEmpty()) return null
        val cx0 = max(0, floor(x0 / block).toInt())
        val cy0 = max(0, floor(y0 / block).toInt())
        val cx1 = min(floor((vw - 0.01f) / block).toInt(), floor(x1 / block).toInt())
        val cy1 = min(floor((vh - 0.01f) / block).toInt(), floor(y1 / block).toInt())
        if (cx1 < cx0 || cy1 < cy0) return null
        val nx = cx1 - cx0 + 1
        val ny = cy1 - cy0 + 1
        val sx = width / vw
        val sy = height / vh
        val out = IntArray(nx * ny)
        for (j in 0 until ny) for (i in 0 until nx) {
            val px0 = ((cx0 + i) * block * sx).toInt().coerceIn(0, width - 1)
            val py0 = ((cy0 + j) * block * sy).toInt().coerceIn(0, height - 1)
            val px1 = max(px0 + 1, ((cx0 + i + 1) * block * sx).toInt().coerceAtMost(width))
            val py1 = max(py0 + 1, ((cy0 + j + 1) * block * sy).toInt().coerceAtMost(height))
            var r = 0L; var g = 0L; var bl = 0L; var n = 0L
            for (yy in py0 until py1) for (xx in px0 until px1) {
                val c = pixels[yy * width + xx]
                r += (c shr 16) and 255; g += (c shr 8) and 255; bl += c and 255; n++
            }
            out[j * nx + i] = (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (bl / n).toInt()
        }
        return Bitmap.createBitmap(out, nx, ny, Bitmap.Config.ARGB_8888) to IntOffset(cx0, cy0)
    }

    fun release() {
        raw?.recycle()
        raw = null
        blur = null
    }
}

/** Правка надписи поверх кадра: индекс существующей (null — новая). */
private data class VideoTextEditing(val index: Int?, val item: TextItem)

private enum class MosaicTool(val label: String) { RECT("Прямоугольник"), BRUSH("Кисть") }

/**
 * Видеоредактор: обрезка по времени, холст с размытым фоном, надписи с интервалом на шкале, мозаика,
 * звук, кадр как фото. Без перекодирования — только обрезка по ключевым кадрам; остальное перекодируется.
 */
@Composable
fun VideoEditorScreen(item: MediaItem, onClose: (savedId: Long?) -> Unit) {
    // Экспорт видео тяжёлый: фоновые индекс поиска и «Разобрать» ждут, пока открыт редактор.
    DisposableEffect(Unit) {
        val done = io.personal.gallery.data.smart.HeavyWork.begin()
        onDispose { done() }
    }
    val context = LocalContext.current
    val ops = LocalMediaOps.current
    val scope = rememberCoroutineScope()
    val uri = remember(item.id) { MediaStoreSource.uriOf(item) }

    val probe by produceState<Result<VideoInfo>?>(null, item.id) {
        value = withContext(Dispatchers.IO) { runCatching { VideoTools.probe(context, uri) } }
    }
    val info = probe?.getOrNull()
    val controller = remember(info) {
        info?.let {
            val d = it.durationUs / 1000
            VideoController(VideoEditState(startMs = 0, endMs = d, durationMs = d))
        }
    }
    var tool by remember { mutableStateOf<VTool?>(VTool.TRIM) }
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressTitle by remember { mutableStateOf("") }
    var askMode by remember { mutableStateOf(false) }
    var askHdr by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var addedAudioName by remember { mutableStateOf<String?>(null) }
    var textEditing by remember { mutableStateOf<VideoTextEditing?>(null) }
    var selectedText by remember { mutableStateOf<Int?>(null) }
    var selectedMosaic by remember { mutableStateOf<Long?>(null) }
    var mosaicTool by remember { mutableStateOf(MosaicTool.RECT) }
    var mosaicBlock by remember { mutableFloatStateOf(MosaicRegion.DEFAULT_BLOCK) }
    var mosaicBrush by remember { mutableFloatStateOf(0.05f) }
    var automaticFollow by remember { mutableStateOf(true) }
    val canFollow = remember { MosaicFollower.isAvailable(context) }
    var zoom by remember { mutableFloatStateOf(1f) }

    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(ExoMediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    val playback = remember(player) { Playback(player) }
    val thumbs = remember(info) {
        info?.let { ThumbnailCache(context, uri, scope, 96, it.displayWidth.toFloat() / it.displayHeight) }
    }
    DisposableEffect(thumbs) { onDispose { thumbs?.cancel() } }

    fun requestExit() {
        if (job != null) return
        val c = controller
        if (c == null || c.state.isUnchanged) onClose(null) else confirmExit = true
    }
    BackHandler(enabled = textEditing == null) { requestExit() }

    fun runJob(title: String, block: suspend () -> Unit) {
        progress = 0f
        progressTitle = title
        playback.pause()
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

    val follower = remember { MosaicFollower(context.applicationContext) }
    DisposableEffect(follower) { onDispose { follower.close() } }

    /** Мозаика [id] следует за объектом под ней: от текущего кадра вперёд и назад до концов области. */
    fun followMosaic(id: Long, timeMs: Long = playback.positionMs) {
        if (job != null) return
        val c = controller ?: return
        val i = info ?: return
        val region = c.state.mosaics.firstOrNull { it.id == id } ?: return
        val t = timeMs
        if (MosaicMath.pose(region, t) == null) {
            ops.message("Перейдите к кадру, где мозаика стоит на объекте")
            return
        }
        runJob("Мозаика следует за объектом…") {
            val turns = c.state.quarterTurns
            val res = withContext(Dispatchers.Default) { follower.follow(uri, i, region, t, turns) { progress = it } }
            val s = c.state
            c.commit(s.copy(mosaics = s.mosaics.map { if (it.id == id) res.applyTo(it) else it }))
            ops.message(
                if (res.keys.all { it.visible }) "Движение рассчитано: ${fmt(res.fromMs)}–${fmt(res.toMs)}. Проверьте просмотр"
                else "Есть кадры с потерянным слежением" +
                    res.lost.takeIf { it.isNotEmpty() }?.take(3)?.joinToString(prefix = ": ") { "${fmt(it.first)}–${fmt(it.last)}" }.orEmpty() +
                    ". Проверьте и уточните область",
            )
        }
    }

    fun saveVideo(mode: SaveMode) {
        val e = controller?.state ?: return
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
        val e = controller?.state ?: return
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
        val positionMs = playback.positionMs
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

    fun startText(index: Int?, x: Float = 0.5f, y: Float = 0.5f) {
        val c = controller ?: return
        playback.pause()
        val state = c.state
        textEditing = if (index != null) state.texts.getOrNull(index)?.let { VideoTextEditing(index, it) }
        else VideoTextEditing(null, newTextItem(state.texts.lastOrNull(), x, y, state.startMs, state.endMs))
    }

    fun finishText(edit: VideoTextEditing, result: TextItem) {
        textEditing = null
        val c = controller ?: return
        val state = c.state
        val list = state.texts.toMutableList()
        val index = edit.index
        when {
            result.text.isBlank() && index != null && index < list.size -> {
                list.removeAt(index)
                selectedText = null
            }
            result.text.isBlank() -> return
            index != null && index < list.size -> {
                list[index] = result
                selectedText = index
            }
            else -> {
                list += result
                selectedText = list.lastIndex
            }
        }
        if (list != state.texts) c.commit(state.copy(texts = list))
    }

    val shownEdit = controller?.shown
    Box(Modifier.fillMaxSize().testTag("video_editor").semantics { shownEdit?.let { videoEdit = it } }) {
        EditorScaffold(
            topBar = {
                EditorTopBar(
                    onCancel = ::requestExit,
                    onSave = {
                        val c = controller
                        when {
                            c == null -> Unit
                            c.state.isUnchanged -> ops.message("Нет изменений")
                            else -> {
                                playback.pause()
                                askMode = true
                            }
                        }
                    },
                    saveEnabled = controller != null && job == null,
                ) {
                    val c = controller
                    if (c != null) UndoRedoButtons(c.canUndo, c.canRedo, job == null, c::undo, c::redo)
                }
            },
            stage = { modifier ->
                val c = controller
                when {
                    probe == null || (info != null && c == null) -> Box(modifier, contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = GalleryColors.Accent)
                    }
                    info == null || c == null -> Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Не удалось открыть видео: ${probe?.exceptionOrNull()?.message ?: "формат не поддерживается"}",
                            color = GalleryColors.PrimaryText,
                            textAlign = TextAlign.Center,
                        )
                    }
                    else -> VideoStage(
                        info = info,
                        controller = c,
                        playback = playback,
                        tool = tool,
                        editingIndex = textEditing?.index,
                        onEditText = {
                            selectedText = it
                            startText(it)
                        },
                        onSelectText = { selectedText = it },
                        onCreateText = { x, y -> startText(null, x, y) },
                        mosaicTool = mosaicTool,
                        mosaicBlock = mosaicBlock,
                        mosaicBrush = mosaicBrush,
                        selectedMosaic = selectedMosaic,
                        onSelectMosaic = { selectedMosaic = it },
                        onMosaicPlaced = { id, time -> if (automaticFollow && canFollow) followMosaic(id, time) },
                        modifier = modifier,
                    )
                }
            },
            panel = {
                val c = controller
                if (info != null && c != null) {
                    val e = c.shown
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val selectedTextItem = selectedText?.let { e.texts.getOrNull(it) }
                        val selectedRegion = selectedMosaic?.let { id -> e.mosaics.firstOrNull { it.id == id } }
                        VideoTimeline(
                            durationMs = e.durationMs,
                            positionMs = playback.positionMs,
                            zoom = zoom,
                            onZoom = { zoom = it },
                            thumbs = thumbs,
                            onScrub = { ms, done -> playback.scrub(ms, done) },
                            trim = if (tool == VTool.TRIM) e.startMs to e.endMs else null,
                            onTrim = { s, en, done ->
                                val next = c.state.copy(startMs = s, endMs = en)
                                // Кадр под перетаскиваемым маркером.
                                if (done) playback.scrub(playback.positionMs, true)
                                else playback.scrub(if (s != c.shown.startMs) s else en, false)
                                if (done) c.commit(next) else c.preview(next)
                            },
                            segment = when (tool) {
                                VTool.TEXT -> selectedTextItem?.let { TimelineSegment(it.startMs, min(it.endMs, e.durationMs)) }
                                VTool.MOSAIC -> selectedRegion?.let { r -> TimelineSegment(r.startMs, min(r.endMs, e.durationMs), r.keys.map { it.timeMs }) }
                                else -> null
                            },
                            onSegment = { s, en, done ->
                                val base = c.state
                                val next = when (tool) {
                                    VTool.TEXT -> selectedText?.let { i ->
                                        base.texts.getOrNull(i)?.let { t -> base.copy(texts = base.texts.toMutableList().also { it[i] = t.copy(startMs = s, endMs = en) }) }
                                    }
                                    VTool.MOSAIC -> selectedMosaic?.let { id ->
                                        base.copy(mosaics = base.mosaics.map { if (it.id == id) it.copy(startMs = s, endMs = en) else it })
                                    }
                                    else -> null
                                } ?: return@VideoTimeline
                                if (done) c.commit(next) else c.preview(next)
                            },
                            modifier = Modifier.padding(horizontal = 0.dp),
                        )
                        when (tool) {
                            VTool.TRIM -> TrimRow(info, c, playback)
                            VTool.CANVAS -> CanvasPanel(c)
                            VTool.TEXT -> Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.Center) {
                                OutlinedButton(onClick = { startText(null) }, modifier = Modifier.testTag("video_text_add")) {
                                    Icon(Icons.Outlined.Add, null, modifier = Modifier.padding(end = 6.dp))
                                    Text("Новая надпись", maxLines = 1, softWrap = false)
                                }
                            }
                            VTool.MOSAIC -> MosaicPanel(
                                controller = c,
                                playback = playback,
                                selected = selectedRegion,
                                onDeselect = { selectedMosaic = null },
                                mode = mosaicTool,
                                onMode = {
                                    mosaicTool = it
                                    // Новая кисть — новая область; дальнейшие мазки дополняют её.
                                    if (it == MosaicTool.BRUSH) selectedMosaic = null
                                },
                                block = selectedRegion?.block ?: mosaicBlock,
                                onBlock = { b, done ->
                                    mosaicBlock = b
                                    val r = selectedRegion ?: return@MosaicPanel
                                    val next = c.state.copy(mosaics = c.state.mosaics.map { if (it.id == r.id) it.copy(block = b) else it })
                                    if (done) c.commit(next) else c.preview(next)
                                },
                                brush = mosaicBrush,
                                onBrush = { mosaicBrush = it },
                                canFollow = canFollow,
                                automaticFollow = automaticFollow,
                                onAutomaticFollow = { enabled ->
                                    automaticFollow = enabled
                                    if (enabled) selectedMosaic?.let { followMosaic(it) }
                                },
                                onFollow = { selectedMosaic?.let { followMosaic(it) } },
                            )
                            VTool.AUDIO -> AudioPanel(
                                edit = c.state,
                                hasAudio = info.audioMime != null,
                                addedName = addedAudioName,
                                onEdit = { c.commit(it) },
                                onPreview = { c.preview(it) },
                                onPicked = { picked, name ->
                                    addedAudioName = name
                                    c.commit(c.state.copy(addedAudio = picked.toString()))
                                },
                                onExtract = ::extractAudio,
                            )
                            VTool.FRAME -> Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(onClick = ::saveFrame, modifier = Modifier.testTag("save_frame")) {
                                    Icon(Icons.Outlined.PhotoCamera, null, modifier = Modifier.padding(end = 6.dp))
                                    Text("Сохранить кадр ${fmt(playback.positionMs)}", maxLines = 1, softWrap = false)
                                }
                            }
                            null -> Unit
                        }
                    }
                }
            },
            tools = {
                ToolTabs(
                    items = VTool.entries,
                    current = tool,
                    label = { it.label },
                    icon = {
                        when (it) {
                            VTool.TRIM -> Icons.Outlined.ContentCut
                            VTool.CANVAS -> Icons.Outlined.AspectRatio
                            VTool.TEXT -> Icons.Outlined.TextFields
                            VTool.MOSAIC -> Icons.Outlined.GridOn
                            VTool.AUDIO -> Icons.Outlined.MusicNote
                            VTool.FRAME -> Icons.Outlined.PhotoCamera
                        }
                    },
                    onSelect = {
                        when {
                            it == VTool.TEXT -> {
                                tool = VTool.TEXT
                                startText(null)
                            }
                            it == tool -> tool = null
                            else -> tool = it
                        }
                    },
                )
            },
        )
        textEditing?.let { edit -> TextEditOverlay(edit.item) { finishText(edit, it) } }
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
                }
            },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }

    val e = controller?.state
    val i = info
    if (askMode && e != null && i != null) {
        val lossless = e.isTrimOnly && VideoTools.canCopyLosslessly(i)
        val range = KeyframeMath.losslessRange(i.keyframesUs, e.startMs * 1000, e.endMs * 1000, i.durationUs)
        val encoder = if (VideoTools.hasHevcEncoder()) "H.265" else "H.264"
        val fps = if (i.frameRate > 0) ", ${i.frameRate.roundToInt()} к/с" else ""
        AlertDialog(
            onDismissRequest = { askMode = false },
            title = { Text("Сохранить видео") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lossless) {
                        Text("Без потерь: ${fmt(range.first / 1000)} – ${fmt(range.second / 1000)} (границы по ключевым кадрам).")
                        Text("Точно: ${fmt(e.startMs)} – ${fmt(e.endMs)}, перекодирование $encoder$fps.")
                    } else {
                        Text("Перекодирование: $encoder$fps.")
                        if (i.isHdr && e.needsComposer) Text("HDR будет сохранено в SDR.", color = GalleryColors.SecondaryText)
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
                    }, modifier = Modifier.testTag("video_save_confirm")) { Text(if (lossless) "Точно" else "Сохранить") }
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
            text = { Text("Сохранить копию в SDR? Оригинал не изменится.") },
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

/**
 * Сцена видео: кадр холста на всю доступную площадь, размытый фон из текущего кадра (меняется при показе),
 * видео в выбранном положении, мозаика и надписи. Жесты меняют вид сразу.
 */
@Composable
private fun VideoStage(
    info: VideoInfo,
    controller: VideoController,
    playback: Playback,
    tool: VTool?,
    editingIndex: Int?,
    onEditText: (Int) -> Unit,
    onSelectText: (Int) -> Unit,
    onCreateText: (Float, Float) -> Unit,
    mosaicTool: MosaicTool,
    mosaicBlock: Float,
    mosaicBrush: Float,
    selectedMosaic: Long?,
    onSelectMosaic: (Long?) -> Unit,
    onMosaicPlaced: (Long, Long) -> Unit,
    modifier: Modifier,
) {
    val view = LocalView.current
    val player = playback.player
    val edit = controller.shown
    val sampler = remember { FrameSampler() }
    DisposableEffect(sampler) { onDispose { sampler.release() } }

    // Preparing before the TextureView has a surface can consume the paused first frame on the
    // player's dummy surface. Wait for the actual output; the editor must show a frame before Play.
    LaunchedEffect(player, sampler) {
        while (sampler.view?.isAvailable != true) withFrameNanos { }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    // Позиция каждый кадр — только во время показа (на паузе кадры экрана не запрашиваются);
    // конец выбранного диапазона возвращает к началу.
    LaunchedEffect(player, playback.playing) {
        while (playback.playing) {
            withFrameNanos { }
            if (player.isPlaying && !playback.isScrubbing) {
                val p = player.currentPosition
                val s = controller.shown
                if (p >= s.endMs || p < s.startMs - 250) {
                    player.seekTo(s.startMs)
                    playback.positionMs = s.startMs
                } else playback.positionMs = p
            }
        }
    }
    DisposableEffect(player) {
        val handler = Handler(Looper.getMainLooper())
        val listener = VideoFrameMetadataListener { _, _, _, _ -> handler.post { playback.frameVersion++ } }
        player.setVideoFrameMetadataListener(listener)
        val playerListener = object : Player.Listener {
            override fun onRenderedFirstFrame() { playback.frameVersion++ }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w("VideoEditor", "Ошибка предпросмотра: ${error.errorCodeName}", error)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playback.playing = isPlaying
                if (!isPlaying) playback.positionMs = player.currentPosition
            }
        }
        player.addListener(playerListener)
        onDispose {
            player.clearVideoFrameMetadataListener(listener)
            player.removeListener(playerListener)
            handler.removeCallbacksAndMessages(null)
        }
    }
    LaunchedEffect(edit.audioMode, edit.originalVolume) {
        player.volume = when (edit.audioMode) {
            AudioMode.MUTE, AudioMode.REPLACE -> 0f
            AudioMode.MIX -> edit.originalVolume
            AudioMode.KEEP -> 1f
        }
    }
    LaunchedEffect(player, controller.state.startMs) {
        if (playback.positionMs < controller.state.startMs) playback.seek(controller.state.startMs)
    }

    val turns = Math.floorMod(edit.quarterTurns, 4)
    // На паузе плеер не перерисует кадр в изменённую поверхность (поворот): просим кадр заново.
    LaunchedEffect(player, turns) { if (!player.isPlaying) player.seekTo(player.currentPosition) }
    val vw = if (turns % 2 == 1) info.displayHeight else info.displayWidth
    val vh = if (turns % 2 == 1) info.displayWidth else info.displayHeight
    val canvas = edit.canvas
    val (fwInt, fhInt) = CanvasMath.frameSize(vw, vh, canvas.aspect, even = true)
    val fw = fwInt.toFloat()
    val fh = fhInt.toFloat()
    val placement = CanvasMath.placement(vw.toFloat(), vh.toFloat(), fw, fh, canvas)
    val needBlur = !canvas.isIdentity && !placement.covers(fw, fh)
    val mosaics by rememberUpdatedState(edit.mosaics)
    val activeMosaic by remember(tool) {
        derivedStateOf { tool == VTool.MOSAIC || mosaics.any { it.visibleAt(playback.positionMs) } }
    }
    val needSample = needBlur || activeMosaic
    val currentNeeds by rememberUpdatedState(Triple(needSample, canvas.blur.takeIf { needBlur }, turns))

    // Новый кадр → чтение кадра для фона и мозаики (на следующем кадре экрана текстура уже обновлена).
    LaunchedEffect(sampler) {
        snapshotFlow { Triple(playback.frameVersion, currentNeeds, playback.positionMs) }.collect { (_, needs, _) ->
            if (needs.first) {
                withFrameNanos { }
                sampler.sample(info.displayWidth, info.displayHeight, needs.third, needs.second)
            }
        }
    }

    BoxWithConstraints(modifier.padding(8.dp).clipToBounds().testTag("video_stage"), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val fit = min(boxW / fw, boxH / fh)
        val frame = Rect(Offset((boxW - fw * fit) / 2, (boxH - fh * fit) / 2), Size(fw * fit, fh * fit))
        val videoRect = Rect(
            Offset(frame.left + placement.left * fit, frame.top + placement.top * fit),
            Size(placement.width * fit, placement.height * fit),
        )
        // Размытый фон.
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.Black, frame.topLeft, frame.size)
            if (needBlur) {
                sampler.version.let { }
                sampler.blur?.let { b ->
                    val src = BlurBackground.coverSource(b.width, b.height, fw, fh)
                    val so = IntOffset(src.left.roundToInt(), src.top.roundToInt())
                    drawImage(
                        b.asImageBitmap(),
                        srcOffset = so,
                        srcSize = IntSize(max(1, src.right.roundToInt() - so.x), max(1, src.bottom.roundToInt() - so.y)),
                        dstOffset = IntOffset(frame.left.roundToInt(), frame.top.roundToInt()),
                        dstSize = IntSize(frame.width.roundToInt(), frame.height.roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
        }
        // Видео: поворачивается целиком; при повороте на 90° ширина и высота меняются местами. Обрезано кадром холста.
        Box(
            Modifier
                .layout { measurable, _ ->
                    val p = measurable.measure(Constraints.fixed(frame.width.roundToInt().coerceAtLeast(1), frame.height.roundToInt().coerceAtLeast(1)))
                    layout(boxW.roundToInt(), boxH.roundToInt()) { p.place(frame.left.roundToInt(), frame.top.roundToInt()) }
                }
                .clipToBounds(),
        ) {
            AndroidView(
                factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it); sampler.view = it } },
                modifier = Modifier
                    .layout { measurable, _ ->
                        val w = (if (turns % 2 == 1) videoRect.height else videoRect.width).roundToInt().coerceAtLeast(1)
                        val h = (if (turns % 2 == 1) videoRect.width else videoRect.height).roundToInt().coerceAtLeast(1)
                        val p = measurable.measure(Constraints.fixed(w, h))
                        layout(frame.width.roundToInt().coerceAtLeast(1), frame.height.roundToInt().coerceAtLeast(1)) {
                            val cx = videoRect.center.x - frame.left
                            val cy = videoRect.center.y - frame.top
                            p.place((cx - w / 2f).roundToInt(), (cy - h / 2f).roundToInt())
                        }
                    }
                    .graphicsLayer { rotationZ = 90f * turns }
                    .testTag("video_surface"),
            )
        }
        // Мозаика поверх видео — из прочитанного кадра, той же сеткой блоков, что в экспорте.
        Canvas(Modifier.fillMaxSize().testTag("video_mosaic")) {
            sampler.version.let { }
            val position = playback.positionMs
            clipRect(frame.left, frame.top, frame.right, frame.bottom) {
                drawIntoCanvas { c ->
                    val nc = c.nativeCanvas
                    val s = videoRect.width / vw
                    for (r in edit.mosaics) {
                        val pose = MosaicMath.pose(r, position) ?: continue
                        val b = MosaicMath.bounds(r, pose, vw.toFloat(), vh.toFloat())
                        val block = MosaicMath.blockPx(r.block, vw.toFloat(), vh.toFloat())
                        val (cells, origin) = sampler.cells(b.left * vw, b.top * vh, b.right * vw, b.bottom * vh, block, vw.toFloat(), vh.toFloat())
                            ?: continue
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            isFilterBitmap = false
                            shader = BitmapShader(cells, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                                setLocalMatrix(Matrix().apply {
                                    setScale(block * s, block * s)
                                    postTranslate(videoRect.left + origin.x * block * s, videoRect.top + origin.y * block * s)
                                })
                            }
                        }
                        if (r.shape == MosaicShape.RECT) {
                            nc.drawRect(videoRect.left + b.left * vw * s, videoRect.top + b.top * vh * s,
                                videoRect.left + b.right * vw * s, videoRect.top + b.bottom * vh * s, paint)
                        } else {
                            paint.style = Paint.Style.STROKE
                            paint.strokeCap = Paint.Cap.ROUND
                            paint.strokeJoin = Paint.Join.ROUND
                            val long = max(vw, vh).toFloat()
                            for (st in r.strokes) {
                                if (st.points.isEmpty()) continue
                                paint.strokeWidth = st.width * pose.scale * long * s
                                val path = android.graphics.Path()
                                fun sx(p: NPoint) = videoRect.left + (pose.cx + p.x * pose.scale) * vw * s
                                fun sy(p: NPoint) = videoRect.top + (pose.cy + p.y * pose.scale) * vh * s
                                path.moveTo(sx(st.points[0]), sy(st.points[0]))
                                if (st.points.size == 1) path.lineTo(sx(st.points[0]) + 0.01f, sy(st.points[0]))
                                for (k in 1 until st.points.size) path.lineTo(sx(st.points[k]), sy(st.points[k]))
                                nc.drawPath(path, paint)
                            }
                        }
                        cells.recycle()
                    }
                }
            }
        }
        // Надписи — одни и те же функции отрисовки с экспортом.
        TextLayer(
            texts = edit.texts,
            frame = frame,
            interactive = tool == null || tool == VTool.TEXT,
            onCommit = { controller.commit(controller.state.copy(texts = it)) },
            onEdit = onEditText,
            onCreate = { x, y ->
                if (tool == VTool.TEXT) onCreateText(x, y) else playback.toggle(controller.state.startMs, controller.state.endMs)
            },
            time = { playback.positionMs },
            hiddenIndex = editingIndex,
            onSelect = onSelectText,
        )
        when (tool) {
            VTool.CANVAS -> CanvasGestures(controller, frame, vw.toFloat(), vh.toFloat(), fw, fh, view)
            VTool.MOSAIC -> MosaicGestures(controller, playback, videoRect, vw.toFloat(), vh.toFloat(), mosaicTool, mosaicBlock,
                mosaicBrush, selectedMosaic, onSelectMosaic, onMosaicPlaced)
            VTool.TRIM, VTool.AUDIO, VTool.FRAME -> Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    var moved = false
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.any { (it.position - it.previousPosition).getDistance() > 2f }) moved = true
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    if (!moved) playback.toggle(controller.state.startMs, controller.state.endMs)
                }
            })
            else -> Unit
        }
        IconButton(
            onClick = { playback.toggle(controller.state.startMs, controller.state.endMs) },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .size(44.dp)
                .background(Color(0x99000000), CircleShape)
                .testTag("editor_play"),
        ) {
            Icon(if (playback.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playback.playing) "Пауза" else "Воспроизвести", tint = Color.White)
        }
        TimeLabel(playback, Modifier.align(Alignment.BottomEnd))
    }
}

/** Текущее время поверх видео; перекомпоновывается только сама подпись. */
@Composable
private fun TimeLabel(playback: Playback, modifier: Modifier) {
    val position = playback.positionMs
    val frames = playback.frameVersion
    Text(
        fmt(position),
        color = Color.White,
        fontSize = 12.sp,
        maxLines = 1,
        modifier = modifier
            .padding(6.dp)
            .background(Color(0x99000000))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("video_time")
            .semantics {
                videoPosition = position
                videoFrames = frames
            },
    )
}

/** Холст: один палец двигает видео, два — масштабируют; притяжение к центру и «вписать/заполнить» с виброоткликом. */
@Composable
private fun CanvasGestures(controller: VideoController, frame: Rect, vw: Float, vh: Float, fw: Float, fh: Float, view: android.view.View) {
    val currentFrame by rememberUpdatedState(frame)
    val dims by rememberUpdatedState(floatArrayOf(vw, vh, fw, fh))
    Box(Modifier.fillMaxSize().testTag("canvas_gesture").pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false).consume()
            var raw = controller.state.canvas
            var engaged = true
            var moved = false
            do {
                val event = awaitPointerEvent()
                val f = currentFrame
                val d = dims
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                val c = event.calculateCentroid(useCurrent = false)
                if (pan != Offset.Zero || zoom != 1f) {
                    moved = true
                    raw = CanvasMath.gesture(raw, d[0], d[1], d[2], d[3],
                        (c.x - f.left) / f.width, (c.y - f.top) / f.height, pan.x / f.width, pan.y / f.height, zoom)
                    val (snapped, nowEngaged) = CanvasMath.snap(raw, d[0], d[1], d[2], d[3], 0.012f)
                    if (nowEngaged && !engaged) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    engaged = nowEngaged
                    controller.preview(controller.state.copy(canvas = snapped))
                }
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            val result = controller.draft
            if (moved && result != null) controller.commit(result) else controller.cancelDraft()
        }
    })
}

/**
 * Мозаика на сцене: касание области — выбор и перемещение (два пальца — размер), касание вне — новая
 * область прямоугольником или кистью. Перемещение в момент без контрольной точки у движущейся области добавляет точку.
 */
@Composable
private fun MosaicGestures(
    controller: VideoController,
    playback: Playback,
    videoRect: Rect,
    vw: Float,
    vh: Float,
    mode: MosaicTool,
    block: Float,
    brushWidth: Float,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    onPlaced: (Long, Long) -> Unit,
) {
    val currentRect by rememberUpdatedState(videoRect)
    val currentMode by rememberUpdatedState(mode)
    val currentBlock by rememberUpdatedState(block)
    val currentBrush by rememberUpdatedState(brushWidth)
    val currentSelected by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val placed by rememberUpdatedState(onPlaced)
    val dimensions by rememberUpdatedState(vw to vh)
    val livePoints = remember { mutableStateListOf<NPoint>() }
    var liveRect by remember { mutableStateOf<Pair<NPoint, NPoint>?>(null) }
    fun norm(p: Offset): NPoint {
        val r = currentRect
        return NPoint((p.x - r.left) / r.width, (p.y - r.top) / r.height)
    }
    Box(Modifier.fillMaxSize().testTag("mosaic_gesture").semantics { videoDisplayedRect = videoRect }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            playback.pause()
            val t = playback.positionMs
            val state = controller.state
            val n0 = norm(down.position)
            val brush = currentMode == MosaicTool.BRUSH
            val hit = if (brush) null else state.mosaics.lastOrNull { r ->
                val pose = MosaicMath.pose(r, t) ?: return@lastOrNull false
                val b = MosaicMath.bounds(r, pose, dimensions.first, dimensions.second)
                n0.x in b.left..b.right && n0.y in b.top..b.bottom
            }
            if (hit != null) select(hit.id)
            val startPose = hit?.let { MosaicMath.pose(it, t) }
            var dx = 0f
            var dy = 0f
            var zoom = 1f
            var moved = false
            livePoints.clear()
            if (brush) livePoints += n0 else if (hit == null) liveRect = n0 to n0
            do {
                val event = awaitPointerEvent()
                val pan = event.calculatePan()
                val z = event.calculateZoom()
                if (pan != Offset.Zero || z != 1f) moved = true
                val r = currentRect
                if (hit != null && startPose != null) {
                    dx += pan.x / r.width
                    dy += pan.y / r.height
                    zoom *= z
                    val pose = MosaicKey(t, startPose.cx + dx, startPose.cy + dy, (startPose.scale * zoom).coerceIn(0.1f, 10f))
                    val placed = MosaicMath.place(hit, pose)
                    controller.preview(state.copy(mosaics = state.mosaics.map { if (it.id == hit.id) placed else it }))
                } else if (brush) {
                    event.changes.firstOrNull { it.id == down.id }?.let { livePoints += norm(it.position) }
                } else {
                    event.changes.firstOrNull { it.id == down.id }?.let { liveRect = n0 to norm(it.position) }
                }
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            val s = controller.state
            when {
                hit != null -> {
                    val result = controller.draft
                    if (moved && result != null) {
                        controller.commit(result)
                        placed(hit.id, t)
                    } else controller.cancelDraft()
                }
                brush && livePoints.isNotEmpty() -> {
                    val stroke = MaskStroke(livePoints.toList(), currentBrush, false)
                    val existing = currentSelected?.let { id -> s.mosaics.firstOrNull { it.id == id && it.shape == MosaicShape.BRUSH } }
                    val pose = existing?.let { MosaicMath.pose(it, t) }
                    if (existing != null && pose != null) {
                        val grown = MosaicMath.appendStrokes(existing, listOf(stroke), pose)
                        controller.commit(s.copy(mosaics = s.mosaics.map { if (it.id == existing.id) grown else it }))
                        placed(existing.id, t)
                    } else {
                        val id = (s.mosaics.maxOfOrNull { it.id } ?: 0L) + 1
                        MosaicMath.brushRegion(id, listOf(stroke), t, s.startMs, s.endMs, currentBlock)?.let {
                            controller.commit(s.copy(mosaics = s.mosaics + it))
                            select(id)
                            placed(id, t)
                        }
                    }
                }
                !brush -> liveRect?.let { (a, b) ->
                    val id = (s.mosaics.maxOfOrNull { it.id } ?: 0L) + 1
                    val region = MosaicMath.rectRegion(id, a, b, t, s.startMs, s.endMs, currentBlock)
                    if (region != null) {
                        controller.commit(s.copy(mosaics = s.mosaics + region))
                        select(id)
                        placed(id, t)
                    } else select(null)
                }
            }
            livePoints.clear()
            liveRect = null
        }
    }) {
        Canvas(Modifier.fillMaxSize()) {
            val r = videoRect
            val e = controller.shown
            // Выбранная область — тонкая рамка; черновик — полупрозрачный.
            e.mosaics.firstOrNull { it.id == selected }?.let { reg ->
                MosaicMath.pose(reg, playback.positionMs)?.let { pose ->
                    val b = MosaicMath.bounds(reg, pose, vw, vh)
                    drawRect(Color.White, Offset(r.left + b.left * r.width, r.top + b.top * r.height),
                        Size(b.width * r.width, b.height * r.height), style = Stroke(1.5.dp.toPx()))
                }
            }
            liveRect?.let { (a, b) ->
                val tl = Offset(r.left + min(a.x, b.x) * r.width, r.top + min(a.y, b.y) * r.height)
                val sz = Size(abs(a.x - b.x) * r.width, abs(a.y - b.y) * r.height)
                drawRect(Color(0x552B66B5), tl, sz)
                drawRect(GalleryColors.Accent, tl, sz, style = Stroke(2.dp.toPx()))
            }
            if (livePoints.isNotEmpty()) {
                val w = brushWidth * max(r.width, r.height)
                val pts = livePoints.map { Offset(r.left + it.x * r.width, r.top + it.y * r.height) }
                if (pts.size == 1) drawCircle(GalleryColors.Accent.copy(alpha = 0.5f), w / 2, pts[0])
                else drawPath(Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    pts.drop(1).forEach { lineTo(it.x, it.y) }
                }, GalleryColors.Accent.copy(alpha = 0.5f), style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** Под шкалой обрезки: покадровый переход по реальным меткам времени, границы по текущему кадру, сброс. */
@Composable
private fun TrimRow(info: VideoInfo, controller: VideoController, playback: Playback) {
    val e = controller.shown
    // Итог обрезки — отдельной короткой строкой, чтобы кнопки всегда помещались целиком.
    Text(
        "${fmt(e.startMs)} – ${fmt(e.endMs)} · ${fmt(e.endMs - e.startMs)}",
        color = GalleryColors.SecondaryText,
        fontSize = 12.sp,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().testTag("trim_range_text"),
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            playback.pause()
            TimelineMath.previousFrameUs(info.framesUs, playback.positionMs * 1000 + 999)?.let { playback.seek(TimelineMath.seekMsForFrame(it)) }
        }, modifier = Modifier.testTag("frame_prev")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Предыдущий кадр", tint = GalleryColors.PrimaryText)
        }
        Text(
            fmt(playback.positionMs),
            color = GalleryColors.PrimaryText,
            fontSize = 13.sp,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 64.dp).testTag("trim_position"),
        )
        IconButton(onClick = {
            playback.pause()
            TimelineMath.nextFrameUs(info.framesUs, playback.positionMs * 1000 + 999)?.let { playback.seek(TimelineMath.seekMsForFrame(it)) }
        }, modifier = Modifier.testTag("frame_next")) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Следующий кадр", tint = GalleryColors.PrimaryText)
        }
        Box(Modifier.weight(1f))
        IconButton(onClick = {
            val p = playback.positionMs
            if (p < e.endMs - 100) controller.commit(controller.state.copy(startMs = p))
        }, modifier = Modifier.testTag("trim_start_here")) {
            Icon(Icons.Outlined.FirstPage, "Начало здесь", tint = GalleryColors.PrimaryText)
        }
        IconButton(onClick = {
            val p = playback.positionMs
            if (p > e.startMs + 100) controller.commit(controller.state.copy(endMs = p))
        }, modifier = Modifier.testTag("trim_end_here")) {
            Icon(Icons.Outlined.LastPage, "Конец здесь", tint = GalleryColors.PrimaryText)
        }
        IconButton(onClick = { controller.commit(controller.state.copy(startMs = 0, endMs = e.durationMs)) },
            enabled = controller.state.isTrimmed, modifier = Modifier.testTag("trim_reset")) {
            Icon(Icons.Outlined.RestartAlt, "Сбросить обрезку", tint = if (controller.state.isTrimmed) GalleryColors.PrimaryText else GalleryColors.MutedText)
        }
    }
}

@Composable
private fun CanvasPanel(controller: VideoController) {
    val state = controller.state
    val canvas = controller.shown.canvas
    ChipRow(CanvasAspect.entries, canvas.aspect, { it.label }) {
        if (it != state.canvas.aspect) controller.commit(state.copy(canvas = CanvasState(aspect = it, blur = state.canvas.blur)))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { controller.commit(state.copy(
            quarterTurns = (state.quarterTurns + 1) % 4,
            canvas = state.canvas.copy(offsetX = 0f, offsetY = 0f),
            mosaics = state.mosaics.map { MosaicMath.rotated(it, 1) },
        )) },
            modifier = Modifier.testTag("video_rotate")) {
            Icon(Icons.AutoMirrored.Outlined.RotateRight, "Повернуть на 90°", tint = GalleryColors.PrimaryText)
        }
        Box(Modifier.weight(1f)) {
            ParamSlider("Масштаб", canvas.scale, CanvasMath.MIN_SCALE..3f,
                onChange = { controller.preview(state.copy(canvas = state.canvas.copy(scale = it))) },
                onDone = { controller.draft?.let { controller.commit(it) } },
                tag = "canvas_scale")
        }
        IconButton(onClick = { controller.commit(state.copy(canvas = CanvasState(aspect = state.canvas.aspect, blur = state.canvas.blur))) },
            modifier = Modifier.testTag("canvas_reset")) {
            Icon(Icons.Outlined.RestartAlt, "Вписать целиком", tint = GalleryColors.PrimaryText)
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 52.dp)) {
        ParamSlider("Размытие", canvas.blur, 0f..1f,
            onChange = { controller.preview(state.copy(canvas = state.canvas.copy(blur = it))) },
            onDone = { controller.draft?.let { controller.commit(it) } },
            tag = "canvas_blur")
    }
}

@Composable
private fun MosaicPanel(
    controller: VideoController,
    playback: Playback,
    selected: MosaicRegion?,
    onDeselect: () -> Unit,
    mode: MosaicTool,
    onMode: (MosaicTool) -> Unit,
    block: Float,
    onBlock: (Float, Boolean) -> Unit,
    brush: Float,
    onBrush: (Float) -> Unit,
    canFollow: Boolean,
    automaticFollow: Boolean,
    onAutomaticFollow: (Boolean) -> Unit,
    onFollow: () -> Unit,
) {
    var draftBlock by remember(block) { mutableFloatStateOf(block) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = automaticFollow, onCheckedChange = onAutomaticFollow, enabled = canFollow,
            modifier = Modifier.testTag("mosaic_auto_follow"))
        Text(if (automaticFollow) "Следить за объектом" else "Неподвижная область",
            color = GalleryColors.PrimaryText, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (selected != null) Text(when {
            selected.keys.any { !it.visible } -> "Есть пропуски"
            selected.keys.size <= 1 -> "Без движения"
            else -> "Точек: ${selected.keys.size}"
        }, color = if (selected.keys.any { !it.visible }) GalleryColors.Danger else GalleryColors.SecondaryText,
            fontSize = 11.sp, modifier = Modifier.testTag("mosaic_motion_status"))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconToggle(MosaicTool.entries, mode, { if (it == MosaicTool.RECT) Icons.Outlined.CropSquare else Icons.Outlined.Brush }, { it.label }, onMode)
        Box(Modifier.weight(1f)) {
            ParamSlider("Блок", draftBlock, MosaicRegion.MIN_BLOCK..MosaicRegion.MAX_BLOCK,
                onChange = {
                    draftBlock = it
                    onBlock(it, false)
                },
                onDone = { onBlock(draftBlock, true) },
                tag = "mosaic_block")
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val t = playback.positionMs
        val atKey = selected?.let { MosaicMath.keyNear(it, t) } != null
        IconButton(
            onClick = {
                val r = selected ?: return@IconButton
                val s = controller.state
                // Точка там, где мозаика скрыта (объект вне кадра), снова показывает её с этого момента.
                val next = if (atKey) MosaicMath.withoutKey(r, t)
                else MosaicMath.withKey(r, MosaicMath.interpolate(r.keys, t).copy(visible = true))
                controller.commit(s.copy(mosaics = s.mosaics.map { if (it.id == r.id) next else it }))
            },
            enabled = selected != null && (!atKey || selected.keys.size > 1) && selected.visibleAt(t),
            modifier = Modifier.testTag("mosaic_key"),
        ) {
            Icon(if (atKey) Icons.Outlined.RemoveCircleOutline else Icons.Outlined.AddCircleOutline,
                if (atKey) "Убрать точку движения" else "Точка движения здесь", tint = GalleryColors.PrimaryText)
        }
        if (canFollow) {
            val can = selected != null && selected.visibleAt(t)
            IconButton(onClick = onFollow, enabled = can, modifier = Modifier.testTag("mosaic_follow")) {
                Icon(Icons.Outlined.TrackChanges, "Пересчитать слежение",
                    tint = if (can) GalleryColors.PrimaryText else GalleryColors.MutedText)
            }
        }
        if (mode == MosaicTool.BRUSH) {
            Box(Modifier.weight(1f)) { ParamSlider("Кисть", brush, 0.01f..0.15f, onBrush, tag = "mosaic_brush") }
        } else {
            Box(Modifier.weight(1f))
        }
        IconButton(
            onClick = {
                val r = selected ?: return@IconButton
                val s = controller.state
                controller.commit(s.copy(mosaics = s.mosaics.filterNot { it.id == r.id }))
                onDeselect()
            },
            enabled = selected != null,
            modifier = Modifier.testTag("mosaic_delete"),
        ) {
            Icon(Icons.Outlined.Delete, "Удалить область", tint = if (selected != null) GalleryColors.Danger else GalleryColors.MutedText)
        }
    }
}

@Composable
private fun AudioPanel(
    edit: VideoEditState,
    hasAudio: Boolean,
    addedName: String?,
    onEdit: (VideoEditState) -> Unit,
    onPreview: (VideoEditState) -> Unit,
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
    if (edit.audioMode == AudioMode.REPLACE || edit.audioMode == AudioMode.MIX) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { picker.launch("audio/*") }) { Text("Выбрать аудио", maxLines = 1, softWrap = false) }
            Text(addedName ?: "не выбрано", color = GalleryColors.SecondaryText, fontSize = 12.sp, maxLines = 1,
                modifier = Modifier.padding(start = 8.dp).weight(1f))
        }
        if (edit.audioMode == AudioMode.MIX) {
            var original by remember(edit.originalVolume) { mutableFloatStateOf(edit.originalVolume) }
            ParamSlider("Видео ${(original * 100).roundToInt()}%", original, 0f..1f,
                onChange = { original = it; onPreview(edit.copy(originalVolume = it)) },
                onDone = { onEdit(edit.copy(originalVolume = original)) })
        }
        var added by remember(edit.addedVolume) { mutableFloatStateOf(edit.addedVolume) }
        ParamSlider("Музыка ${(added * 100).roundToInt()}%", added, 0f..1f,
            onChange = { added = it; onPreview(edit.copy(addedVolume = it)) },
            onDone = { onEdit(edit.copy(addedVolume = added)) })
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onExtract, enabled = hasAudio, modifier = Modifier.testTag("audio_extract")) {
            Text("Извлечь звук (M4A)", maxLines = 1, softWrap = false)
        }
        if (!hasAudio) Text("В видео нет звука", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
    }
}
