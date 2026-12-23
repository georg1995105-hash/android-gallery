package io.personal.gallery.ui.editor.photo

import io.personal.gallery.ui.common.PhotoOpeningPreview
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalConfiguration
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FormatColorReset
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import io.personal.gallery.ui.common.GalleryDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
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
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.MainActivity
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.AdjustMath
import io.personal.gallery.core.edit.Adjustments
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.AspectPreset
import io.personal.gallery.core.edit.CanvasAspect
import io.personal.gallery.core.edit.CanvasMath
import io.personal.gallery.core.edit.BoxBlur
import io.personal.gallery.core.edit.CanvasState
import io.personal.gallery.core.edit.CropMath
import io.personal.gallery.core.edit.CropState
import io.personal.gallery.core.edit.EditGeometry
import io.personal.gallery.core.edit.EditHistory
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.core.edit.Recolor
import io.personal.gallery.core.edit.RedactMode
import io.personal.gallery.core.edit.StrokeKind
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.inpaint.ObjectSegmenter
import io.personal.gallery.data.inpaint.RegionReader
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.editor.BlurBackground
import io.personal.gallery.ui.editor.ChipRow
import io.personal.gallery.ui.editor.ColorSwatches
import io.personal.gallery.ui.editor.EditorScaffold
import io.personal.gallery.ui.editor.EditorSlider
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal val PhotoEditorStateKey = SemanticsPropertyKey<PhotoEditState>("PhotoEditorState")
internal var SemanticsPropertyReceiver.photoEditorState by PhotoEditorStateKey
internal val PhotoDetectingKey = SemanticsPropertyKey<Boolean>("PhotoDetecting")
internal var SemanticsPropertyReceiver.photoDetecting by PhotoDetectingKey
internal val PhotoViewportKey = SemanticsPropertyKey<PhotoViewport>("PhotoViewport")
internal var SemanticsPropertyReceiver.photoViewport by PhotoViewportKey
internal val PhotoRenderedStateKey = SemanticsPropertyKey<PhotoEditState>("PhotoRenderedState")
internal var SemanticsPropertyReceiver.photoRenderedState by PhotoRenderedStateKey
/** Холст, который сейчас показан (с черновиком жеста). */
internal val PhotoCanvasKey = SemanticsPropertyKey<CanvasState>("PhotoCanvas")
internal var SemanticsPropertyReceiver.photoCanvas by PhotoCanvasKey
/** Кадр холста на экране (координаты корня) — для проверки соответствия экспорту. */
internal val PhotoFrameKey = SemanticsPropertyKey<Rect>("PhotoFrame")
internal var SemanticsPropertyReceiver.photoFrame by PhotoFrameKey

private data class PreviewRequest(val annotations: List<Annotation>, val crop: CropState)
private data class DetailRequest(val preview: PreviewRequest, val viewport: PhotoViewport, val width: Float, val height: Float, val comparing: Boolean)
private data class PhotoDetail(val request: DetailRequest, val image: PhotoDetailPreview)

/** Готовый кадр предпросмотра (без надписей) и основа размытого фона холста из него же. */
private class PhotoPreview(val request: PreviewRequest, val bitmap: Bitmap, val blurBase: BlurBackground.Base) {
    fun recycle() {
        bitmap.recycle()
    }
}

private enum class Tool(val label: String) {
    CROP("Обрезка"), ADJUST("Коррекция"), ENHANCE("Улучшить"), CANVAS("Холст"), TEXT("Текст"), REDACT("Замазать"), REMOVE("Убрать"), DRAW("Наброски"), GRAIN("Зерно"),
}

private enum class DrawMode(val label: String, val kind: StrokeKind?) {
    FREE("Кисть", StrokeKind.FREE), LINE("Линия", StrokeKind.LINE), ARROW("Стрелка", StrokeKind.ARROW),
    OVAL("Овал", StrokeKind.OVAL), RECT("Прямоугольник", StrokeKind.RECT), ERASER("Ластик", null),
}

private enum class RedactShape(val label: String) { RECT("Прямоугольник"), BRUSH("Кисть") }

private val redactLabels = mapOf(RedactMode.BLUR to "Размытие", RedactMode.PIXELATE to "Мозаика", RedactMode.FILL to "Заливка")

/** Состояние редактора: текущая правка, история отмены и черновики жестов. */
private class EditorController {
    val history = EditHistory()
    var state by mutableStateOf(PhotoEditState())
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** Результаты умного ластика по ключу [Annotation.Inpaint.patchKey]; живут, пока открыт редактор. */
    val patches = ConcurrentHashMap<String, Bitmap>()

    fun commit(next: PhotoEditState) {
        history.push(next)
        sync()
    }

    fun undo() {
        history.undo()
        sync()
    }

    fun redo() {
        history.redo()
        sync()
    }

    private fun sync() {
        state = history.current
        canUndo = history.canUndo
        canRedo = history.canRedo
    }
}

/** Параметры инструментов и черновики жестов, общие для сцены и панели. */
@Stable
private class ToolSettings(autoAvailable: Boolean) {
    var drawMode by mutableStateOf(DrawMode.FREE)
    var drawColor by mutableIntStateOf(0xFFE53935.toInt())
    var drawWidth by mutableFloatStateOf(0.006f)
    var redactMode by mutableStateOf(RedactMode.PIXELATE)
    var redactShape by mutableStateOf(RedactShape.RECT)
    var redactStrength by mutableFloatStateOf(0.5f)
    var redactWidth by mutableFloatStateOf(0.04f)
    var fillColor by mutableIntStateOf(0xFF000000.toInt())
    var maskErase by mutableStateOf(false)
    var maskWidth by mutableFloatStateOf(0.03f)
    /** Плёночное зерно всего фото во время перетаскивания ползунка (ещё не в истории). */
    var draftFilmGrain by mutableStateOf<Float?>(null)
    /** Касание по умолчанию выделяет объект; ручная кисть остаётся отдельным явным режимом. */
    var autoDetect by mutableStateOf(autoAvailable)
    var detecting by mutableStateOf(false)
    /** Черновик геометрии во время жеста кадрирования или ползунка горизонта. */
    var draftCrop by mutableStateOf<CropState?>(null)
    /** Черновик холста во время жеста или ползунка. */
    var draftCanvas by mutableStateOf<CanvasState?>(null)
    var showResize by mutableStateOf(false)
    /**
     * Видимая при увеличении часть фото (доли исходника) или null: автовыделение ищет объект на ней в высоком
     * разрешении — мелкая надпись на целом кадре 1024 px занимает несколько пикселей, и модель брала соседний крупный объект.
     */
    var detectRegion by mutableStateOf<NRect?>(null)
    /** «Коррекция»: выбранный параметр, черновик значений во время ползунка, режим «Цвет» и его черновик. */
    var adjustParam by mutableStateOf(AdjustParam.EXPOSURE)
    var draftAdjust by mutableStateOf<Adjustments?>(null)
    /** «Авто»: подобранные значения и сила (0..1). */
    var autoValues by mutableStateOf<Adjustments?>(null)
    var autoStrength by mutableFloatStateOf(1f)
    var draftAutoStrength by mutableStateOf<Float?>(null)
    var recolor by mutableStateOf(false)
    var recolorColor by mutableIntStateOf(0xFF1E88E5.toInt())
    var recoloring by mutableStateOf(false)
}

/** Отображение: пиксели экрана ↔ пиксели исходника для показанного кадра. */
private class ViewMapping(
    val geometry: EditGeometry,
    val previewScale: Float,
    val fit: Float,
    val offset: Offset,
    val srcW: Int,
    val srcH: Int,
    val viewport: PhotoViewport = PhotoViewport(),
    val viewWidth: Float = 0f,
    val viewHeight: Float = 0f,
) {
    private val inverse = geometry.transform.inverse()
    private val k get() = fit * previewScale

    fun screenToNorm(p: Offset): NPoint {
        val base = viewport.toBase(NPoint(p.x, p.y), viewWidth, viewHeight)
        val (sx, sy) = inverse.map((base.x - offset.x) / k, (base.y - offset.y) / k)
        return NPoint(sx / srcW, sy / srcH)
    }

    fun normToScreen(n: NPoint): Offset {
        val (ox, oy) = geometry.transform.map(n.x * srcW, n.y * srcH)
        val p = viewport.toView(NPoint(offset.x + ox * k, offset.y + oy * k), viewWidth, viewHeight)
        return Offset(p.x, p.y)
    }

    /** Экран → нормализованные координаты рамки результата (для кадрирования). */
    fun screenToFrame(p: Offset): Offset =
        Offset((p.x - offset.x) / k / geometry.outWidth, (p.y - offset.y) / k / geometry.outHeight)

    fun frameToScreen(x: Float, y: Float): Offset =
        Offset(offset.x + x * geometry.outWidth * k, offset.y + y * geometry.outHeight * k)

    /** Экранных пикселей на пиксель исходника (с учётом масштаба выравнивания — приблизительно). */
    val screenPerSource: Float get() = viewport.zoom * k * hypot(geometry.transform.a, geometry.transform.d)
}

/** Правка надписи поверх кадра: индекс существующей (null — новая) и её текущий вид. */
private data class TextEditing(val index: Int?, val item: TextItem)

/**
 * Фоторедактор: обрезка, холст с размытым фоном, надписи, замазывание, удаление объектов, наброски.
 * Работает на уменьшенной копии; при сохранении правки применяются к полному разрешению.
 * Оригинал не меняется — сохраняется копия.
 */
@Composable
fun PhotoEditorScreen(item: MediaItem, onClose: (savedId: Long?) -> Unit) {
    // Пока открыт этот экран, фоновые индекс поиска и «Разобрать» ждут: ластик и модели получают весь процессор.
    DisposableEffect(Unit) {
        val done = io.personal.gallery.data.smart.HeavyWork.begin()
        onDispose { done() }
    }
    val context = LocalContext.current
    val ops = LocalMediaOps.current
    val scope = rememberCoroutineScope()
    val uri = remember(item.id) { MediaStoreSource.uriOf(item) }

    val loaded by produceState<Result<EditorSource>?>(null, item.id) {
        var pending: EditorSource? = null
        try {
            val ready = withContext(Dispatchers.IO) {
                runCatching { PhotoRenderer.loadPreview(context, uri, item.mimeType).also { pending = it } }
            }
            value = ready
            pending = null
        } finally { pending?.preview?.recycle() }
    }
    val controller = remember(item.id) { EditorController() }
    val settings = remember(item.id) { ToolSettings(ObjectSegmenter.isAvailable(context)) }
    var tool by remember { mutableStateOf<Tool?>(null) }
    var textEditing by remember { mutableStateOf<TextEditing?>(null) }
    var confirmExit by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<Job?>(null) }
    var saveState by remember { mutableStateOf<PhotoEditState?>(null) }
    /** Масштаб открытого «Улучшить» (2 или 4), 0 — закрыто. */
    var enhancing by remember { mutableStateOf(0) }
    var exportFormat by remember(item.id) { mutableStateOf(if (item.mimeType == "image/png") PhotoExportFormat.PNG else PhotoExportFormat.JPEG) }
    var reducedPlan by remember { mutableStateOf<ExportPlan?>(null) }
    var reducedState by remember { mutableStateOf<PhotoEditState?>(null) }
    var removing by remember { mutableStateOf<Job?>(null) }
    var comparing by remember { mutableStateOf(false) }
    val inpainter = remember { LamaInpainter(context.applicationContext) }
    DisposableEffect(inpainter) { onDispose { inpainter.close() } }
    val segmenter = remember { ObjectSegmenter(context.applicationContext, recycleImages = true) }
    DisposableEffect(segmenter) { onDispose { segmenter.close() } }
    var detecting by remember { mutableStateOf<Job?>(null) }
    val pendingDetections = remember(item.id) { ArrayDeque<MaskStroke>() }
    var preparing by remember { mutableStateOf<Job?>(null) }
    /** Подсказка о повторном касании показывается один раз за сеанс редактора. */
    var expandHintShown by remember { mutableStateOf(false) }
    val config = LocalConfiguration.current
    val reachSupported = config.smallestScreenWidthDp < 600 &&
        config.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT &&
        config.screenHeightDp >= 560
    var reachControls by remember(item.id) { mutableStateOf(false) }
    val reached = reachSupported && reachControls
    LaunchedEffect(reachSupported) { if (!reachSupported) reachControls = false }

    fun requestExit() {
        if (saving != null || removing != null) return
        if (controller.state.hasUnsavedWork) confirmExit = true else onClose(null)
    }
    BackHandler(enabled = textEditing == null) {
        if (reached && saving == null && removing == null && enhancing == 0) reachControls = false
        else requestExit()
    }

    val source = loaded?.getOrNull()
    val activeJobs by rememberUpdatedState(listOfNotNull(saving, removing, detecting, preparing))
    DisposableEffect(source, controller) {
        onDispose {
            val jobs = activeJobs
            val src = source
            CoroutineScope(Dispatchers.Default).launch {
                jobs.forEach { it.join() }
                if (src != null) synchronized(src) {
                    src.preview.recycle()
                    controller.patches.values.forEach { it.recycle() }
                    controller.patches.clear()
                }
            }
        }
    }

    fun startExport(scale: Float, exportState: PhotoEditState = controller.state) {
        val src = source ?: return
        saving = scope.launch {
            try {
                val id = withContext(Dispatchers.Default) {
                    PhotoExporter.export(context, item, src, exportState, scale, controller.patches, exportFormat)
                }
                ops.message("Копия сохранена")
                saving = null
                onClose(id)
            } catch (e: CancellationException) {
                saving = null
                throw e
            } catch (e: Exception) {
                saving = null
                ops.message("Не удалось сохранить: ${e.message ?: e.javaClass.simpleName}. Оригинал не изменён.")
            } catch (e: OutOfMemoryError) {
                saving = null
                ops.message("Недостаточно памяти для сохранения. Оригинал не изменён.")
            }
        }
    }

    /**
     * Кадр, который видит пользователь: превью с уже сделанными удалениями [inpaints]; при увеличении — только
     * видимая часть [region], прочитанная из оригинала (до 2048 px), с теми же удалениями.
     */
    fun detectionFrame(src: EditorSource, inpaints: List<Annotation.Inpaint>, region: NRect? = null): Bitmap {
        if (region == null) return synchronized(src) {
            PhotoRenderer.composite(src.preview, inpaints, src.srcWidth, src.srcHeight, scale = src.previewScale, patches = controller.patches)
        }
        val rect = android.graphics.Rect(
            (region.left * src.srcWidth).toInt(), (region.top * src.srcHeight).toInt(),
            ceil(region.right * src.srcWidth).toInt().coerceAtMost(src.srcWidth), ceil(region.bottom * src.srcHeight).toInt().coerceAtMost(src.srcHeight),
        )
        val fragment = RegionReader.read(context, uri, rect, src.srcWidth, src.srcHeight, 1024, src.preview.colorSpace, maxSide = 2048)
        return PhotoRenderer.composite(fragment, inpaints, src.srcWidth, src.srcHeight, regionLeft = rect.left.toFloat(), regionTop = rect.top.toFloat(),
            scale = fragment.width.toFloat() / rect.width(), inPlace = true, patches = controller.patches)
    }

    /**
     * Автоопределение: объект под мазком [stroke] добавляется в маску закрашенным контуром — отдельной записью
     * в истории (отмена убирает только найденный контур, мазок остаётся). Быстрые мазки обрабатываются по очереди;
     * найденный контур вставляется перед более поздними ручными исправлениями маски.
     */
    fun detectObject(stroke: MaskStroke) {
        val src = source ?: return
        if (!settings.autoDetect || !ObjectSegmenter.isAvailable(context)) return
        pendingDetections.addLast(stroke)
        if (detecting?.isActive == true) return
        detecting = scope.launch {
            settings.detecting = true
            try {
                while (pendingDetections.isNotEmpty()) {
                    val prompt = pendingDetections.removeFirst()
                    val snapshot = controller.state
                    val promptIndex = snapshot.maskStrokes.indexOfFirst { it === prompt }
                    if (promptIndex < 0) continue // Уже отменён пользователем.
                    val inpaints = snapshot.annotations.filterIsInstance<Annotation.Inpaint>()
                    val region = settings.detectRegion
                    val frameKey = inpaints to region
                    segmenter.cancelStale(frameKey)
                    val tapped = if (ObjectMask.isTap(prompt, src.srcWidth, src.srcHeight)) prompt.points[prompt.points.size / 2] else null
                    val previous = tapped?.let { p -> snapshot.maskStrokes.take(promptIndex)
                        .filter { it.fill && ObjectMask.contains(it.points, p) } }?.takeIf { it.isNotEmpty() }
                    try {
                        val found = withContext(Dispatchers.Default) {
                            val operation = currentCoroutineContext()
                            if (region == null) {
                                segmenter.detect(frameKey, { detectionFrame(src, inpaints) }, prompt, previous) { !operation.isActive }
                            } else {
                                val local = segmenter.detect(frameKey, { detectionFrame(src, inpaints, region) },
                                    ObjectMask.toRegion(prompt, region, src.srcWidth, src.srcHeight),
                                    previous?.map { ObjectMask.toRegion(it, region, src.srcWidth, src.srcHeight) },
                                    maxFraction = ObjectMask.maxFraction(region)) { !operation.isActive }
                                // A zoomed object can occupy most of the fragment: SAM's background
                                // rejection then drops it, or the fragment cuts off its contour.
                                // Retry with the full photo's context before falling back to the brush.
                                if (ObjectMask.needsFullFrame(local)) {
                                    segmenter.detect(inpaints to null, { detectionFrame(src, inpaints) }, prompt, previous) { !operation.isActive }
                                } else local.map { ObjectMask.fromRegion(it, region, src.srcWidth, src.srcHeight) }
                            }
                        }
                        val now = controller.state
                        if (!settings.autoDetect || now.annotations.filterIsInstance<Annotation.Inpaint>() != inpaints || now.maskStrokes.none { it === prompt }) continue
                        val updated = ObjectMask.withSelection(now.maskStrokes, prompt, found, previous)
                        if (updated != now.maskStrokes) controller.commit(now.copy(maskStrokes = updated))
                        when {
                            previous != null && found.isEmpty() -> ops.message("Другого размера выделения нет")
                            found.isEmpty() -> ops.message("Объект не выделен — уберётся только закрашенное")
                            previous == null && tapped != null && !expandHintShown -> {
                                expandHintShown = true
                                ops.message("Коснитесь выделенного ещё раз — выделение станет крупнее или меньше")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: InpaintException) {
                        if (e.message != "Отменено") ops.message(e.message ?: "Не удалось выделить объект")
                    } catch (e: Exception) {
                        ops.message("Не удалось выделить объект: ${e.message ?: e.javaClass.simpleName}")
                    } catch (e: OutOfMemoryError) {
                        ops.message("Недостаточно памяти для выделения объекта")
                    }
                }
            } finally {
                if (detecting === currentCoroutineContext().job) {
                    pendingDetections.clear()
                    detecting = null
                    settings.detecting = false
                }
            }
        }
    }

    LaunchedEffect(settings.autoDetect) {
        if (!settings.autoDetect) {
            pendingDetections.clear()
            detecting?.cancel()
            segmenter.cancel()
        }
    }

    // Кодировщик выделения считается заранее — при открытии «Убрать» и после каждого удаления, — чтобы касание
    // занимало только декодер (доли секунды), а не ещё и разбор кадра (секунды). Во время удаления не считается:
    // LaMa и SAM не делят процессор.
    val shownInpaints = controller.state.annotations.filterIsInstance<Annotation.Inpaint>()
    LaunchedEffect(source, tool, settings.recolor, settings.autoDetect, shownInpaints, removing == null, settings.detectRegion) {
        preparing?.cancel()
        preparing = null
        val src = source ?: return@LaunchedEffect
        if (!masking(tool, settings) || !settings.autoDetect || removing != null || !ObjectSegmenter.isAvailable(context)) return@LaunchedEffect
        preparing = scope.launch(Dispatchers.Default) {
            val operation = currentCoroutineContext()
            try {
                val region = settings.detectRegion
                segmenter.prepare(shownInpaints to region, { detectionFrame(src, shownInpaints, region) }) { !operation.isActive }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Заранее — молча: при касании detect повторит и покажет ошибку.
            } catch (e: OutOfMemoryError) {
            }
        }
    }

    /**
     * Удаление в стороннем ластике (Google Фото, галерея телефона): бесплатные генеративные ластики крупных
     * компаний. Передаётся исходное фото только на чтение — чужой редактор сохраняет копию, оригинал не меняется.
     */
    fun removeElsewhere() {
        val edit = Intent(Intent.ACTION_EDIT).setDataAndType(uri, item.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(edit, "Убрать объект в…")
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
        runCatching { context.startActivity(chooser) }
            .onSuccess {
                if (controller.state != PhotoEditState()) ops.message("Откроется исходное фото: правки этого редактора туда не передаются")
            }
            .onFailure { ops.message("Нет приложений для редактирования фото") }
    }

    /** Умный ластик: запуск модели по маске; по успеху — одна запись в истории отмены. */
    fun removeObject() {
        val src = source ?: return
        if (removing != null || detecting?.isActive == true) return
        LamaInpainter.unsupportedReason(context)?.let {
            ops.message(it)
            return
        }
        // Заранее начатый разбор кадра больше не нужен (после удаления кадр другой) — процессор отдаётся LaMa.
        if (preparing?.isActive == true && detecting == null) {
            preparing?.cancel()
            segmenter.cancel()
        }
        val before = controller.state
        removing = scope.launch {
            var uncommitted: ObjectRemover.Result? = null
            try {
                // Apply the visible, reviewed selection. Never wait for an invisible replacement contour.
                val strokes = before.maskStrokes
                if (strokes.none { !it.erase }) return@launch
                val result = withContext(Dispatchers.Default) {
                    val operation = currentCoroutineContext()
                    ObjectRemover.remove(context, uri, src, before.annotations, controller.patches, strokes, inpainter) {
                        !operation.isActive
                    }.also { uncommitted = it }
                }
                controller.patches[result.annotation.patchKey] = result.patch
                controller.commit(before.copy(annotations = before.annotations + result.annotation, maskStrokes = emptyList()))
                uncommitted = null
                val seconds = String.format(Locale.ROOT, "%.1f", result.totalMs / 1000f).replace('.', ',')
                ops.message("Готово за $seconds с")
            } catch (e: CancellationException) {
                throw e
            } catch (e: InpaintException) {
                ops.message(e.message ?: "Не удалось удалить объект")
            } catch (e: Exception) {
                ops.message("Не удалось удалить объект: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: OutOfMemoryError) {
                ops.message("Недостаточно памяти для удаления объекта")
            } finally {
                uncommitted?.patch?.recycle()
                removing = null
            }
        }
    }

    fun save() {
        source ?: return
        if (controller.state.isUnchanged) {
            ops.message("Нет изменений")
            return
        }
        saveState = controller.state
    }

    fun startText(index: Int?, x: Float = 0.5f, y: Float = 0.5f) {
        val texts = controller.state.texts
        textEditing = if (index != null) texts.getOrNull(index)?.let { TextEditing(index, it) }
        else TextEditing(null, newTextItem(texts.lastOrNull(), x, y))
    }

    fun finishText(edit: TextEditing, result: TextItem) {
        textEditing = null
        val state = controller.state
        val list = state.texts.toMutableList()
        val index = edit.index
        when {
            result.text.isBlank() && index != null && index < list.size -> list.removeAt(index)
            result.text.isBlank() -> return
            index != null && index < list.size -> list[index] = result
            else -> list += result
        }
        if (list != state.texts) controller.commit(state.copy(texts = list))
    }

    saveState?.let { frozen ->
        GalleryDialog(
            onDismissRequest = { saveState = null },
            title = { Text("Сохранить копию") },
            text = {
                Column {
                    ChipRow(PhotoExportFormat.entries, exportFormat,
                        { if (it == PhotoExportFormat.PNG) "PNG без потерь" else "JPEG максимум" },
                        { exportFormat = it })
                    if (source?.hasGainmap == true) {
                        Text("HDR-слой не сохраняется: копия будет в SDR. Оригинал не меняется.",
                            color = GalleryColors.SecondaryText, fontSize = 13.sp)
                    }
                    if (source?.mimeType !in listOf("image/jpeg", "image/png")) {
                        Text("Формат ${source?.mimeType ?: "неизвестен"} будет преобразован.", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("export_confirm"), onClick = {
                    saveState = null
                    val src = source ?: return@TextButton
                    scope.launch {
                        val plan = withContext(Dispatchers.Default) { PhotoExporter.plan(context, src, frozen) }
                        if (plan.reduced) {
                            reducedState = frozen
                            reducedPlan = plan
                        } else startExport(1f, frozen)
                    }
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { saveState = null }) { Text("Отмена") } },
        )
    }

    Box(Modifier.fillMaxSize().testTag("photo_editor").semantics {
        photoEditorState = controller.state
        photoDetecting = settings.detecting
    }) {
        EditorScaffold(
            reachControls = reached,
            topBar = {
                EditorTopBar(onCancel = ::requestExit, onSave = ::save, saveEnabled = source != null && saving == null && removing == null, topInset = !reached) {
                    UndoRedoButtons(controller.canUndo, controller.canRedo, saving == null && removing == null,
                        controller::undo, controller::redo)
                    Box(
                        Modifier
                            .padding(8.dp)
                            .pointerInput(Unit) {
                                detectTapGestures(onPress = {
                                    comparing = true
                                    tryAwaitRelease()
                                    comparing = false
                                })
                            }
                            .testTag("editor_compare"),
                    ) {
                        Icon(Icons.Outlined.Compare, "Удерживайте, чтобы сравнить с оригиналом", tint = GalleryColors.PrimaryText)
                    }
                }
            },
            stage = { modifier ->
                when {
                    // On entry retain the already decoded media, not an empty
                    // black/graphite frame with a spinner. Loader stays async.
                    loaded == null -> PhotoOpeningPreview(item, modifier.fillMaxSize())
                    source == null -> Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("Не удалось открыть фото: формат не поддерживается или файл повреждён.", color = GalleryColors.PrimaryText)
                    }
                    else -> PhotoStage(
                        uri = uri,
                        source = source,
                        controller = controller,
                        settings = settings,
                        tool = tool,
                        comparing = comparing,
                        editingIndex = textEditing?.index,
                        onEditText = { startText(it) },
                        onCreateText = { x, y -> startText(null, x, y) },
                        onMaskStroke = { if (settings.autoDetect && !it.erase) detectObject(it) },
                        onBlankTap = if (reachSupported && tool == null && !comparing &&
                            textEditing == null && saving == null && removing == null && detecting == null &&
                            preparing == null && !settings.recoloring && !settings.detecting &&
                            enhancing == 0 && !confirmExit && saveState == null && reducedPlan == null)
                            { { reachControls = !reachControls } } else null,
                        modifier = modifier,
                    )
                }
            },
            panel = {
                if (source != null) {
                    PhotoPanel(tool, source, controller, settings, onRemove = ::removeObject, onRemoveElsewhere = ::removeElsewhere, onAddText = { startText(null) },
                        onEnhance = { enhancing = it })
                }
            },
            tools = {
                ToolTabs(
                    items = Tool.entries,
                    current = tool,
                    label = { it.label },
                    icon = {
                        when (it) {
                            Tool.CROP -> Icons.Outlined.Crop
                            Tool.ADJUST -> Icons.Outlined.Tune
                            Tool.ENHANCE -> Icons.Outlined.AutoAwesome
                            Tool.CANVAS -> Icons.Outlined.AspectRatio
                            Tool.TEXT -> Icons.Outlined.TextFields
                            Tool.REDACT -> Icons.Outlined.BlurOn
                            Tool.REMOVE -> Icons.Outlined.AutoFixHigh
                            Tool.DRAW -> Icons.Outlined.Draw
                            Tool.GRAIN -> Icons.Outlined.Grain
                        }
                    },
                    onSelect = {
                        when {
                            it == Tool.TEXT -> {
                                // «Текст» сразу открывает ввод поверх фото.
                                tool = Tool.TEXT
                                if (source != null) startText(null)
                            }
                            it == tool -> tool = null
                            else -> tool = it
                        }
                    },
                )
            },
        )
        textEditing?.let { edit ->
            TextEditOverlay(edit.item) { finishText(edit, it) }
        }
        val enhanceSource = source
        if (enhancing > 0 && enhanceSource != null) {
            // «Улучшить» — поверх редактора, с уже сделанными правками; копия сохраняется рядом с оригиналом.
            val edited = controller.state
            val hasEdits = edited.annotations.isNotEmpty() || edited.texts.isNotEmpty() || !edited.crop.isIdentity || !edited.canvas.isIdentity ||
                edited.outputScale != 1f
            io.personal.gallery.ui.tools.EnhanceScreen(
                item,
                onBack = { enhancing = 0 },
                onSaved = { id -> enhancing = 0; onClose(id) },
                load = if (!hasEdits) null else ({
                    val g = EditGeometry.of(enhanceSource.srcWidth, enhanceSource.srcHeight, edited.crop, edited.outputScale)
                    val k = minOf(1f, io.personal.gallery.data.smart.Enhancer.maxInput(enhancing).toFloat() / maxOf(g.outWidth, g.outHeight))
                    PhotoExporter.render(context, item, enhanceSource, edited, k, controller.patches)
                }),
                scale = enhancing,
            )
        }
    }

    if (saving != null) {
        GalleryDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = { TextButton(onClick = { saving?.cancel() }) { Text("Отменить") } },
            title = { Text("Сохранение копии…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = GalleryColors.Accent)
                    Text("Полное разрешение", modifier = Modifier.padding(start = 16.dp))
                }
            },
        )
    }
    if (removing != null) {
        var elapsed by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(1000)
                elapsed++
            }
        }
        GalleryDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = {
                    inpainter.cancel()
                    removing?.cancel()
                }) { Text("Отменить") }
            },
            title = { Text("Удаление объекта…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = GalleryColors.Accent)
                    Text("Прошло $elapsed с", modifier = Modifier.padding(start = 16.dp).testTag("remove_progress"))
                }
            },
        )
    }
    reducedPlan?.let { plan ->
        GalleryDialog(
            onDismissRequest = { reducedPlan = null },
            title = { Text("Не хватает памяти для полного размера") },
            text = {
                Text(
                    "Полный размер ${plan.fullWidth}×${plan.fullHeight} требует около ${plan.neededMb} МБ, " +
                        "доступно около ${plan.budgetMb} МБ. Можно сохранить копию ${plan.width}×${plan.height}.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    reducedPlan = null
                    startExport(plan.memoryScale, reducedState ?: controller.state)
                }) { Text("Сохранить уменьшенную") }
            },
            dismissButton = { TextButton(onClick = { reducedPlan = null }) { Text("Отмена") } },
        )
    }
    if (confirmExit) {
        GalleryDialog(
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
        )
    }
    if (settings.showResize && source != null) {
        val state = controller.state
        ResizeDialog(
            source = source,
            state = state,
            onDismiss = { settings.showResize = false },
            onApply = { scale ->
                settings.showResize = false
                controller.commit(state.copy(outputScale = scale))
            },
        )
    }
}

/** Сцена: фото на всю доступную площадь. Итоговый кадр (холст и надписи) или само фото для пиксельных инструментов. */
@Composable
private fun PhotoStage(
    uri: android.net.Uri,
    source: EditorSource,
    controller: EditorController,
    settings: ToolSettings,
    tool: Tool?,
    comparing: Boolean,
    editingIndex: Int?,
    onEditText: (Int) -> Unit,
    onCreateText: (Float, Float) -> Unit,
    onMaskStroke: (MaskStroke) -> Unit,
    onBlankTap: (() -> Unit)?,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val state = controller.state
    val crop = settings.draftCrop ?: state.crop
    val displayCrop = if (tool == Tool.CROP) crop.copy(crop = NRect.FULL) else crop
    LaunchedEffect(state.crop) { settings.draftCrop = null }
    LaunchedEffect(state.canvas) { settings.draftCanvas = null }

    // Один запрос → один готовый кадр; подпись semantics всегда описывает показанный кадр.
    val displayedAnnotations = remember(state.annotations, settings.draftFilmGrain, settings.draftAdjust) {
        val shown = settings.draftFilmGrain?.let { withFilmGrain(state.annotations, it) } ?: state.annotations
        settings.draftAdjust?.let { withAdjust(shown, it) } ?: shown
    }
    val request = remember(source, displayedAnnotations, displayCrop) { PreviewRequest(displayedAnnotations, displayCrop) }
    // Пока палец на ползунке «Коррекции» или «Зерна», кадр считается по копии вдвое меньше — ползунок плавный;
    // после отпускания — полный кадр.
    val dragging = settings.draftAdjust != null || settings.draftFilmGrain != null
    val draftSource = remember(source) { DraftSource(source) }
    DisposableEffect(draftSource) { onDispose { draftSource.release() } }
    val rendered by produceState<PhotoPreview?>(null, source, request, dragging) {
        var pending: PhotoPreview? = null
        try {
            val ready = withContext(Dispatchers.Default) {
                val target = if (dragging) draftSource.get() else source
                synchronized(target) {
                    val bitmap = PhotoRenderer.renderPreview(target, PhotoEditState(crop = request.crop, annotations = request.annotations),
                        patches = controller.patches)
                    PhotoPreview(request, bitmap, BlurBackground.base(bitmap)).also { pending = it }
                }
            }
            value = ready
            pending = null
        } finally { pending?.recycle() }
    }
    DisposableEffect(rendered) {
        val shown = rendered
        onDispose { shown?.recycle() }
    }
    var viewport by remember(source, state.crop) { mutableStateOf(PhotoViewport()) }
    val activeViewport = if (masking(tool, settings)) viewport else PhotoViewport()
    val composition = tool == null || tool == Tool.CANVAS || tool == Tool.TEXT
    // Prepare the unedited pixels in the displayed crop before a press. Comparison changes only
    // annotations: the crop, fit, zoom and pan are shared with the edited image.
    val originalRequest = remember(rendered?.request?.crop, displayCrop) {
        PreviewRequest(emptyList(), rendered?.request?.crop ?: displayCrop)
    }
    val needsOriginal = !composition && rendered?.request?.annotations?.isNotEmpty() == true
    val original by produceState<PhotoPreview?>(null, source, originalRequest, needsOriginal) {
        value = null
        if (!needsOriginal) return@produceState
        var pending: PhotoPreview? = null
        try {
            val ready = withContext(Dispatchers.Default) {
                synchronized(source) {
                    val bitmap = PhotoRenderer.renderPreview(source, PhotoEditState(crop = originalRequest.crop))
                    PhotoPreview(originalRequest, bitmap, BlurBackground.base(bitmap)).also { pending = it }
                }
            }
            value = ready
            pending = null
        } finally { pending?.recycle() }
    }
    DisposableEffect(original) {
        val shown = original
        onDispose { shown?.recycle() }
    }

    // Края сцены — вне боковых зон системного жеста «Назад»: мазок от края фото остаётся мазком.
    val canvasInsets = WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal)
        .union(WindowInsets(left = 8.dp, right = 8.dp))
    BoxWithConstraints(
        modifier
            .windowInsetsPadding(canvasInsets)
            .padding(vertical = 8.dp)
            .clipToBounds()
            .testTag("editor_viewport")
            .semantics { photoViewport = activeViewport },
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        // Автовыделение при увеличении ищет объект на видимой части (с полями), когда масштаб ненадолго замер.
        LaunchedEffect(tool, settings.recolor, activeViewport, boxW, boxH, displayCrop) {
            if (!masking(tool, settings)) { settings.detectRegion = null; return@LaunchedEffect }
            delay(200)
            settings.detectRegion = PhotoDetailPreview.visibleRect(source, PhotoEditState(crop = displayCrop), activeViewport, boxW, boxH,
                margin = .15f)?.let { r ->
                NRect(r.left.toFloat() / source.srcWidth, r.top.toFloat() / source.srcHeight,
                    r.right.toFloat() / source.srcWidth, r.bottom.toFloat() / source.srcHeight)
            }
        }
        val shown = if (comparing && !composition && needsOriginal) {
            original?.takeIf { it.request == originalRequest } ?: rendered
        } else rendered
        if (comparing && composition) {
            Image(
                bitmap = remember(source.preview) { source.preview.asImageBitmap() },
                contentDescription = "Оригинал",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().testTag("editor_preview").semantics { photoRenderedState = PhotoEditState() },
            )
            return@BoxWithConstraints
        }
        if (shown == null) {
            // The real oriented editor source is already decoded. Show it
            // while the first composited edit frame is being prepared; no
            // editing overlay is enabled until that frame exists.
            Image(bitmap = remember(source.preview) { source.preview.asImageBitmap() },
                contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize())
            return@BoxWithConstraints
        }
        if (composition) {
            CompositionView(shown, source, controller, settings, tool, boxW, boxH, editingIndex, onEditText, onCreateText, onBlankTap)
            return@BoxWithConstraints
        }
        val bitmap = shown.bitmap
        Image(
            bitmap = remember(bitmap) { bitmap.asImageBitmap() },
            contentDescription = if (comparing && shown.request.annotations.isEmpty()) "Оригинал" else "Результат правки",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().testTag("editor_preview").semantics {
                photoRenderedState = PhotoEditState(crop = shown.request.crop, annotations = shown.request.annotations)
            }.graphicsLayer {
                scaleX = activeViewport.zoom
                scaleY = activeViewport.zoom
                translationX = activeViewport.panX
                translationY = activeViewport.panY
            },
        )
        val detailRequest = remember(shown.request, activeViewport, boxW, boxH, comparing) {
            DetailRequest(shown.request, activeViewport, boxW, boxH, comparing)
        }
        val detail by produceState<PhotoDetail?>(null, source, detailRequest, tool) {
            if (!masking(tool, settings)) return@produceState
            // Кадры щипка объединяются: фрагмент оригинала читается, когда масштаб ненадолго замер.
            delay(90)
            var pending: PhotoDetailPreview? = null
            try {
                val ready = withContext(Dispatchers.Default) {
                    runCatching {
                        synchronized(source) {
                            PhotoDetailPreview.read(context, uri, source,
                                PhotoEditState(crop = detailRequest.preview.crop, annotations = detailRequest.preview.annotations),
                                detailRequest.viewport, boxW, boxH, controller.patches)
                        }
                    }.getOrNull().also { pending = it }
                }
                value = ready?.let { PhotoDetail(detailRequest, it) }
                pending = null
            } finally { pending?.bitmap?.recycle() }
        }
        DisposableEffect(detail) {
            val b = detail?.image?.bitmap
            onDispose { b?.recycle() }
        }
        detail?.takeIf { masking(tool, settings) && it.request == detailRequest }?.let { high ->
            Canvas(Modifier.fillMaxSize().testTag("editor_detail")) {
                drawIntoCanvas {
                    high.image.draw(it.nativeCanvas, source,
                        PhotoEditState(crop = high.request.preview.crop, annotations = high.request.preview.annotations),
                        activeViewport, size.width, size.height)
                }
            }
        }
        val geometry = remember(shown.request.crop, source) { EditGeometry.of(source.srcWidth, source.srcHeight, shown.request.crop) }
        val fit = min(boxW / bitmap.width, boxH / bitmap.height)
        val offset = Offset((boxW - bitmap.width * fit) / 2, (boxH - bitmap.height * fit) / 2)
        val mapping = remember(geometry, fit, offset, source, activeViewport, boxW, boxH) {
            ViewMapping(geometry, source.previewScale, fit, offset, source.srcWidth, source.srcHeight, activeViewport, boxW, boxH)
        }
        if (tool != null && !comparing) {
            ToolOverlay(
                tool = tool,
                mapping = mapping,
                source = source,
                controller = controller,
                settings = settings,
                crop = crop,
                onViewTransform = { centroid, pan, zoom ->
                    viewport = viewport.transform(NPoint(centroid.x, centroid.y), NPoint(pan.x, pan.y), zoom,
                        boxW, boxH, bitmap.width * fit, bitmap.height * fit)
                },
                onMaskStroke = onMaskStroke,
            )
        }
    }
}

/**
 * Итоговый кадр: размытый фон, фото в выбранном положении и надписи. Всё рисуется сразу во время жеста —
 * без перерасчёта bitmap; в историю попадает одно действие по отпусканию.
 */
@Composable
private fun CompositionView(
    shown: PhotoPreview,
    source: EditorSource,
    controller: EditorController,
    settings: ToolSettings,
    tool: Tool?,
    boxW: Float,
    boxH: Float,
    editingIndex: Int?,
    onEditText: (Int) -> Unit,
    onCreateText: (Float, Float) -> Unit,
    onBlankTap: (() -> Unit)?,
) {
    val view = LocalView.current
    val state = controller.state
    val canvasState = settings.draftCanvas ?: state.canvas
    val geometry = remember(shown.request.crop, source) { EditGeometry.of(source.srcWidth, source.srcHeight, shown.request.crop) }
    val imgW = geometry.outWidth.toFloat()
    val imgH = geometry.outHeight.toFloat()
    val (fwInt, fhInt) = CanvasMath.frameSize(geometry.outWidth, geometry.outHeight, canvasState.aspect)
    val fw = fwInt.toFloat()
    val fh = fhInt.toFloat()
    val fit = min(boxW / fw, boxH / fh)
    val frame = Rect(Offset((boxW - fw * fit) / 2, (boxH - fh * fit) / 2), Size(fw * fit, fh * fit))
    val placement = CanvasMath.placement(imgW, imgH, fw, fh, canvasState)
    val image = remember(shown.bitmap) { shown.bitmap.asImageBitmap() }
    // Фон из уже уменьшенной основы — пересчёт без отрисовки кадра, ползунок «Размытие» отзывается сразу.
    // Сила 0 — сам кадр без размытия, как в экспорте (PhotoRenderer.canvasBlur).
    val blurBitmap = remember(shown, canvasState.blur) {
        if (BoxBlur.isSharp(canvasState.blur)) shown.bitmap else BlurBackground.fromBase(shown.blurBase, canvasState.blur)
    }
    val blur = remember(blurBitmap) { blurBitmap.asImageBitmap() }
    val currentCanvas by rememberUpdatedState(canvasState)
    val currentFrame by rememberUpdatedState(frame)
    val currentDims by rememberUpdatedState(floatArrayOf(imgW, imgH, fw, fh))
    var rootOffset by remember { mutableStateOf(Offset.Zero) }

    // One observer at the common viewport parent sees every pointer (including a
    // second finger over the photo). In-frame gestures are never consumed here.
    val blankTapModifier = if (tool == null && state.texts.isEmpty() && onBlankTap != null)
        Modifier.idleReachTap(frame, onBlankTap) else Modifier
    Box(Modifier.fillMaxSize().then(blankTapModifier)) {
    Canvas(
        Modifier
            .fillMaxSize()
            .testTag("editor_preview")
            .semantics {
                photoRenderedState = PhotoEditState(crop = shown.request.crop, annotations = shown.request.annotations)
                photoCanvas = canvasState
                photoFrame = frame.translate(rootOffset)
            }
            .onGloballyPositioned { rootOffset = it.positionInRoot() },
    ) {
        clipRect(frame.left, frame.top, frame.right, frame.bottom) {
            if (!placement.covers(fw, fh)) {
                val src = BlurBackground.coverSource(blurBitmap.width, blurBitmap.height, fw, fh)
                val so = IntOffset(src.left.roundToInt(), src.top.roundToInt())
                drawImage(
                    blur,
                    srcOffset = so,
                    srcSize = IntSize(max(1, src.right.roundToInt() - so.x), max(1, src.bottom.roundToInt() - so.y)),
                    dstOffset = IntOffset(frame.left.roundToInt(), frame.top.roundToInt()),
                    dstSize = IntSize(frame.width.roundToInt(), frame.height.roundToInt()),
                    filterQuality = FilterQuality.Low,
                )
            }
            val left = frame.left + placement.left * fit
            val top = frame.top + placement.top * fit
            drawImage(
                image,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize(max(1, (placement.width * fit).roundToInt()), max(1, (placement.height * fit).roundToInt())),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
    TextLayer(
        texts = state.texts,
        frame = frame,
        interactive = (tool == null && state.texts.isNotEmpty()) || tool == Tool.TEXT,
        onCommit = { controller.commit(controller.state.copy(texts = it)) },
        onEdit = onEditText,
        onCreate = { x, y -> if (tool == Tool.TEXT) onCreateText(x, y) },
        hiddenIndex = editingIndex,
    )
    if (tool == Tool.CANVAS) {
        val snapThreshold = 0.012f
        Box(
            Modifier
                .fillMaxSize()
                .testTag("canvas_gesture")
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        val start = currentCanvas
                        var raw = start
                        var engaged = true
                        var moved = false
                        do {
                            val event = awaitPointerEvent()
                            val f = currentFrame
                            val dims = currentDims
                            val iw = dims[0]
                            val ih = dims[1]
                            val frw = dims[2]
                            val frh = dims[3]
                            val pan = event.calculatePan()
                            val zoom = event.calculateZoom()
                            val c = event.calculateCentroid(useCurrent = false)
                            if (pan != Offset.Zero || zoom != 1f) {
                                moved = true
                                raw = CanvasMath.gesture(raw, iw, ih, frw, frh,
                                    (c.x - f.left) / f.width, (c.y - f.top) / f.height, pan.x / f.width, pan.y / f.height, zoom)
                                val (snapped, nowEngaged) = CanvasMath.snap(raw, iw, ih, frw, frh, snapThreshold)
                                if (nowEngaged && !engaged) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                engaged = nowEngaged
                                settings.draftCanvas = snapped
                            }
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        val result = settings.draftCanvas
                        if (moved && result != null && result != controller.state.canvas) {
                            controller.commit(controller.state.copy(canvas = result))
                        } else settings.draftCanvas = null
                    }
                },
        )
    }
    }
}
/** Observe the common viewport, never an overlapping interception layer.
 * Only one short tap wholly outside the exact drawn frame + safety rim toggles
 * reach mode. Long press, pan, cancellation or another pointer do not. */
@Composable
private fun Modifier.idleReachTap(frame: Rect, onTap: () -> Unit): Modifier {
    val latestTap by rememberUpdatedState(onTap)
    val guard = with(LocalDensity.current) { 24.dp.toPx() }
    return pointerInput(frame, guard) {
        fun outside(p: Offset): Boolean =
            p.x >= 0f && p.y >= 0f && p.x < size.width && p.y < size.height &&
                (p.x < frame.left - guard || p.x > frame.right + guard ||
                    p.y < frame.top - guard || p.y > frame.bottom + guard)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
            if (!outside(down.position)) return@awaitEachGesture
            down.consume()
            var valid = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val ch = event.changes.singleOrNull()
                if (ch == null || ch.id != down.id || ch.isConsumed) break
                val p = ch.position
                if ((p-down.position).getDistance() > viewConfiguration.touchSlop ||
                    !outside(p) || ch.uptimeMillis-down.uptimeMillis > 280L) valid = false
                if (!ch.pressed) {
                    if (ch.previousPressed && valid) { ch.consume(); latestTap() }
                    break
                }
            }
        }
    }
}

@Composable
private fun ToolOverlay(
    tool: Tool,
    mapping: ViewMapping,
    source: EditorSource,
    controller: EditorController,
    settings: ToolSettings,
    crop: CropState,
    onViewTransform: (Offset, Offset, Float) -> Unit,
    onMaskStroke: (MaskStroke) -> Unit,
) {
    val livePoints = remember { mutableStateListOf<NPoint>() }
    var liveRect by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val maxSide = max(source.srcWidth, source.srcHeight).toFloat()
    val handleTouch = with(LocalDensity.current) { 32.dp.toPx() }
    val state = controller.state
    val aspect = state.crop.aspect
    val drawMode = settings.drawMode
    val drawColor = settings.drawColor
    val drawWidth = settings.drawWidth
    val maskErase = settings.maskErase
    val maskWidth = settings.maskWidth
    // Актуальные значения для обработчиков жестов без перезапуска жеста при каждом изменении.
    val currentCrop by rememberUpdatedState(crop)
    val currentMapping by rememberUpdatedState(mapping)
    val currentViewTransform by rememberUpdatedState(onViewTransform)
    val currentOnMaskStroke by rememberUpdatedState(onMaskStroke)

    val gestureModifier = when (tool) {
        Tool.DRAW -> Modifier.pointerInput(mapping, drawMode, drawColor, drawWidth, state) {
            val removed = mutableSetOf<Int>()
            fun eraseAt(p: Offset) {
                val n = mapping.screenToNorm(p)
                val thresholdSrc = handleTouch / mapping.screenPerSource
                state.annotations.forEachIndexed { i, a ->
                    if (a is Annotation.Stroke && i !in removed && strokeNear(a, n, source, thresholdSrc + a.width * maxSide)) removed += i
                }
            }
            detectDragGestures(
                onDragStart = { p ->
                    removed.clear()
                    livePoints.clear()
                    if (drawMode == DrawMode.ERASER) eraseAt(p) else livePoints += mapping.screenToNorm(p)
                },
                onDragEnd = {
                    if (drawMode == DrawMode.ERASER) {
                        if (removed.isNotEmpty()) {
                            controller.commit(state.copy(annotations = state.annotations.filterIndexed { i, _ -> i !in removed }))
                        }
                    } else if (livePoints.isNotEmpty()) {
                        val kind = drawMode.kind ?: StrokeKind.FREE
                        val points = if (kind == StrokeKind.FREE) livePoints.toList() else listOf(livePoints.first(), livePoints.last())
                        controller.commit(state.copy(annotations = state.annotations + Annotation.Stroke(kind, points, drawColor, drawWidth)))
                    }
                    livePoints.clear()
                    removed.clear()
                },
                onDragCancel = {
                    livePoints.clear()
                    removed.clear()
                },
                onDrag = { change, _ ->
                    if (drawMode == DrawMode.ERASER) eraseAt(change.position) else livePoints += mapping.screenToNorm(change.position)
                },
            )
        }
        Tool.REDACT -> Modifier.pointerInput(mapping, settings.redactMode, settings.redactShape, settings.fillColor,
            settings.redactStrength, settings.redactWidth, state) {
            val mode = settings.redactMode
            val brush = settings.redactShape == RedactShape.BRUSH
            detectDragGestures(
                onDragStart = { p ->
                    if (brush) {
                        livePoints.clear()
                        livePoints += mapping.screenToNorm(p)
                    } else liveRect = p to p
                },
                onDragEnd = {
                    if (brush) {
                        if (livePoints.isNotEmpty()) {
                            controller.commit(state.copy(annotations = state.annotations + Annotation.RedactStroke(
                                livePoints.toList(), settings.redactWidth, mode, settings.fillColor, settings.redactStrength)))
                        }
                        livePoints.clear()
                    } else {
                        liveRect?.let { (a, b) ->
                            val na = mapping.screenToNorm(a)
                            val nb = mapping.screenToNorm(b)
                            val rect = NRect(na.x, na.y, nb.x, nb.y).normalized()
                            if (rect.width > 0.005f && rect.height > 0.005f) {
                                controller.commit(state.copy(annotations = state.annotations +
                                    Annotation.Redaction(rect, mode, settings.fillColor, settings.redactStrength)))
                            }
                        }
                        liveRect = null
                    }
                },
                onDragCancel = {
                    liveRect = null
                    livePoints.clear()
                },
                onDrag = { change, _ ->
                    if (brush) livePoints += mapping.screenToNorm(change.position)
                    else liveRect = liveRect?.let { it.first to change.position }
                },
            )
        }
        // A completed background selection changes state while the next stroke can still be held down.
        // Keep that gesture alive; its final commit already reads controller.state and the latest mapping.
        Tool.REMOVE, Tool.ADJUST -> if (!masking(tool, settings)) Modifier else Modifier.pointerInput(source, maskErase, maskWidth) {
            // Один детектор владеет жестом целиком: второй палец отменяет черновой мазок.
            // После мультитача рисование возобновляется только после отпускания всех пальцев.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                var multiTouch = false
                // Система отобрала касание (например, распознала жест «Назад»): Compose присылает
                // отпускание, уже помеченное потреблённым. Такой мазок не записывается.
                var cancelled = false
                val first = currentMapping.screenToNorm(down.position)
                val startedOnImage = first.x in 0f..1f && first.y in 0f..1f
                livePoints.clear()
                if (startedOnImage) livePoints += first
                try {
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed || it.previousPressed } >= 2) {
                            multiTouch = true
                            livePoints.clear()
                        }
                        if (multiTouch) {
                            if (event.changes.count { it.pressed && it.previousPressed } >= 2) {
                                currentViewTransform(event.calculateCentroid(useCurrent = false), event.calculatePan(), event.calculateZoom())
                            }
                        } else if (startedOnImage) {
                            event.changes.firstOrNull { it.id == down.id }?.let {
                                val p = currentMapping.screenToNorm(it.position)
                                val point = NPoint(p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f))
                                if (livePoints.lastOrNull() != point) livePoints += point
                            }
                        }
                        if (event.changes.any { it.changedToUpIgnoreConsumed() && it.isConsumed }) cancelled = true
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (!multiTouch && !cancelled && livePoints.isNotEmpty()) {
                        val stroke = MaskStroke(livePoints.toList(), maskWidth, maskErase)
                        controller.commit(controller.state.copy(maskStrokes = controller.state.maskStrokes + stroke))
                        currentOnMaskStroke(stroke)
                    }
                } finally {
                    livePoints.clear()
                }
            }
        }
        Tool.CROP -> Modifier.pointerInput(mapping, aspect) {
            var mode = 0 // 0 нет, 1 перемещение, 2..5 углы (ЛВ, ПВ, ЛН, ПН)
            var startRect = currentCrop.crop
            var startPoint = Offset.Zero
            val (fw, fh) = EditGeometry.rotatedSize(source.srcWidth, source.srcHeight, currentCrop.quarterTurns)
            val pixelRatio = when (aspect.ratio) {
                null -> null
                -1f -> source.srcWidth.toFloat() / source.srcHeight
                else -> aspect.ratio
            }
            // Пропорция в нормализованных координатах рамки.
            val normRatio = pixelRatio?.let { it * fh / fw }
            detectDragGestures(
                onDragStart = { p ->
                    startRect = currentCrop.crop
                    startPoint = mapping.screenToFrame(p)
                    val corners = listOf(
                        mapping.frameToScreen(startRect.left, startRect.top),
                        mapping.frameToScreen(startRect.right, startRect.top),
                        mapping.frameToScreen(startRect.left, startRect.bottom),
                        mapping.frameToScreen(startRect.right, startRect.bottom),
                    )
                    val nearest = corners.withIndex().minBy { (it.value - p).getDistance() }
                    mode = when {
                        (nearest.value - p).getDistance() < handleTouch * 1.5f -> 2 + nearest.index
                        startPoint.x in startRect.left..startRect.right && startPoint.y in startRect.top..startRect.bottom -> 1
                        else -> 0
                    }
                },
                onDragEnd = {
                    controller.commit(controller.state.copy(crop = currentCrop))
                    settings.draftCrop = null
                    mode = 0
                },
                onDragCancel = {
                    settings.draftCrop = null
                    mode = 0
                },
                onDrag = { change, _ ->
                    if (mode == 0) return@detectDragGestures
                    val p = mapping.screenToFrame(change.position)
                    val dx = p.x - startPoint.x
                    val dy = p.y - startPoint.y
                    val r = startRect
                    val next = if (mode == 1) {
                        CropMath.clamp(NRect(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy), minSize = 0f)
                            .let { moved -> NRect(moved.left, moved.top, moved.left + r.width, moved.top + r.height) }
                    } else {
                        // Противоположный угол неподвижен.
                        val fixedX = if (mode == 2 || mode == 4) r.right else r.left
                        val fixedY = if (mode == 2 || mode == 3) r.bottom else r.top
                        val movingX = (if (mode == 2 || mode == 4) r.left else r.right) + dx
                        val movingY = (if (mode == 2 || mode == 3) r.top else r.bottom) + dy
                        var w = abs(movingX - fixedX).coerceIn(0.05f, 1f)
                        var h = abs(movingY - fixedY).coerceIn(0.05f, 1f)
                        if (normRatio != null) {
                            if (w / h > normRatio) w = h * normRatio else h = w / normRatio
                        }
                        val left = if (movingX < fixedX) fixedX - w else fixedX
                        val top = if (movingY < fixedY) fixedY - h else fixedY
                        CropMath.clamp(NRect(left, top, left + w, top + h))
                    }
                    settings.draftCrop = currentCrop.copy(crop = next)
                },
            )
        }
        else -> Modifier
    }

    if (masking(tool, settings) || (tool == Tool.REDACT && settings.redactShape == RedactShape.BRUSH)) {
        // Маска — непрозрачная во внеэкранном слое, слой полупрозрачен: перекрытия не темнеют,
        // стирание вырезает маску (BlendMode.Clear).
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = 0.5f
                    compositingStrategy = CompositingStrategy.Offscreen
                },
        ) {
            val k = mapping.screenPerSource
            val color = if (tool == Tool.REMOVE) Color(0xFFFF3B30) else if (masking(tool, settings)) Color(0xFF2EC4FF) else GalleryColors.Accent
            fun draw(points: List<NPoint>, width: Float, erase: Boolean, fill: Boolean = false) {
                if (points.isEmpty()) return
                val pts = points.map { mapping.normToScreen(it) }
                val w = width * maxSide * k
                val blend = if (erase) BlendMode.Clear else BlendMode.SrcOver
                if (fill && pts.size >= 3) {
                    // Найденный объект: закрашенный контур с обводкой, как в маске для модели.
                    val outline = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        pts.drop(1).forEach { lineTo(it.x, it.y) }
                        close()
                    }
                    drawPath(outline, color, blendMode = blend)
                    drawPath(outline, color, style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
                } else if (pts.size == 1) {
                    drawCircle(color, w / 2, pts[0], blendMode = blend)
                } else {
                    drawPath(
                        Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                        },
                        color,
                        style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        blendMode = blend,
                    )
                }
            }
            if (masking(tool, settings)) {
                state.maskStrokes.forEach { draw(it.points, it.width, it.erase, it.fill) }
                draw(livePoints, maskWidth, maskErase)
            } else {
                draw(livePoints, settings.redactWidth, false)
            }
        }
    }

    Canvas(Modifier.fillMaxSize().then(gestureModifier).testTag("editor_canvas")) {
        val k = mapping.screenPerSource
        when (tool) {
            Tool.DRAW -> if (livePoints.isNotEmpty()) {
                val color = Color(drawColor)
                val width = drawWidth * maxSide * k
                val pts = livePoints.map { mapping.normToScreen(it) }
                val stroke = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                when (drawMode.kind) {
                    StrokeKind.FREE -> drawPath(Path().apply {
                        moveTo(pts.first().x, pts.first().y)
                        pts.drop(1).forEach { lineTo(it.x, it.y) }
                    }, color, style = stroke)
                    StrokeKind.LINE, StrokeKind.ARROW -> drawLine(color, pts.first(), pts.last(), width, StrokeCap.Round)
                    StrokeKind.OVAL -> drawOval(color, topLeftOf(pts.first(), pts.last()), sizeOf(pts.first(), pts.last()), style = stroke)
                    StrokeKind.RECT -> drawRect(color, topLeftOf(pts.first(), pts.last()), sizeOf(pts.first(), pts.last()), style = stroke)
                    null -> Unit
                }
            }
            Tool.REDACT -> liveRect?.let { (a, b) ->
                drawRect(Color(0x552B66B5), topLeftOf(a, b), sizeOf(a, b))
                drawRect(GalleryColors.Accent, topLeftOf(a, b), sizeOf(a, b), style = Stroke(2.dp.toPx()))
            }
            Tool.CROP -> {
                val r = crop.crop
                val tl = mapping.frameToScreen(r.left, r.top)
                val br = mapping.frameToScreen(r.right, r.bottom)
                val full0 = mapping.frameToScreen(0f, 0f)
                val full1 = mapping.frameToScreen(1f, 1f)
                val dim = Color(0x99000000)
                drawRect(dim, full0, Size(full1.x - full0.x, tl.y - full0.y))
                drawRect(dim, Offset(full0.x, br.y), Size(full1.x - full0.x, full1.y - br.y))
                drawRect(dim, Offset(full0.x, tl.y), Size(tl.x - full0.x, br.y - tl.y))
                drawRect(dim, Offset(br.x, tl.y), Size(full1.x - br.x, br.y - tl.y))
                drawRect(Color.White, tl, Size(br.x - tl.x, br.y - tl.y), style = Stroke(2.dp.toPx()))
                for (i in 1..2) {
                    val x = tl.x + (br.x - tl.x) * i / 3
                    val y = tl.y + (br.y - tl.y) * i / 3
                    drawLine(Color(0x88FFFFFF), Offset(x, tl.y), Offset(x, br.y), 1.dp.toPx())
                    drawLine(Color(0x88FFFFFF), Offset(tl.x, y), Offset(br.x, y), 1.dp.toPx())
                }
                listOf(tl, Offset(br.x, tl.y), Offset(tl.x, br.y), br).forEach { drawCircle(Color.White, 7.dp.toPx(), it) }
            }
            else -> Unit
        }
    }
}

private fun topLeftOf(a: Offset, b: Offset) = Offset(min(a.x, b.x), min(a.y, b.y))
private fun sizeOf(a: Offset, b: Offset) = Size(abs(a.x - b.x), abs(a.y - b.y))

/** Попадание точки (норм.) в штрих с допуском [threshold] в пикселях исходника. */
private fun strokeNear(s: Annotation.Stroke, n: NPoint, source: EditorSource, threshold: Float): Boolean {
    val px = n.x * source.srcWidth
    val py = n.y * source.srcHeight
    val pts = s.points.map { it.x * source.srcWidth to it.y * source.srcHeight }
    if (pts.isEmpty()) return false
    if (s.kind == StrokeKind.OVAL || s.kind == StrokeKind.RECT) {
        val (x0, y0) = pts.first()
        val (x1, y1) = pts.last()
        return px in (min(x0, x1) - threshold)..(max(x0, x1) + threshold) &&
            py in (min(y0, y1) - threshold)..(max(y0, y1) + threshold)
    }
    if (pts.size == 1) return hypot(px - pts[0].first, py - pts[0].second) <= threshold
    for (i in 1 until pts.size) {
        val (ax, ay) = pts[i - 1]
        val (bx, by) = pts[i]
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        if (hypot(px - (ax + t * dx), py - (ay + t * dy)) <= threshold) return true
    }
    return false
}

/** Компактные параметры выбранного инструмента. Без постоянных пояснений. */
@Composable
private fun PhotoPanel(
    tool: Tool?,
    source: EditorSource,
    controller: EditorController,
    settings: ToolSettings,
    onRemove: () -> Unit,
    onRemoveElsewhere: () -> Unit,
    onAddText: () -> Unit,
    onEnhance: (scale: Int) -> Unit = {},
) {
    val context = LocalContext.current
    val state = controller.state
    Column(Modifier.fillMaxWidth().padding(vertical = if (tool == null) 0.dp else 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (tool) {
            null -> Unit
            Tool.CROP -> CropPanel(source, controller, settings)
            Tool.CANVAS -> {
                val canvas = settings.draftCanvas ?: state.canvas
                ChipRow(CanvasAspect.entries, canvas.aspect, { it.label }) {
                    if (it != state.canvas.aspect) controller.commit(state.copy(canvas = CanvasState(aspect = it, blur = state.canvas.blur)))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ParamSlider("Масштаб", canvas.scale, CanvasMath.MIN_SCALE..3f,
                            onChange = { settings.draftCanvas = canvas.copy(scale = it) },
                            onDone = { settings.draftCanvas?.let { controller.commit(state.copy(canvas = it)) } },
                            tag = "canvas_scale")
                    }
                    IconButton(onClick = { controller.commit(state.copy(canvas = CanvasState(aspect = state.canvas.aspect, blur = state.canvas.blur))) },
                        enabled = !state.canvas.copy(aspect = CanvasAspect.ORIGINAL).isIdentity,
                        modifier = Modifier.testTag("canvas_reset")) {
                        Icon(Icons.Outlined.RestartAlt, "Вписать целиком", tint = GalleryColors.PrimaryText)
                    }
                }
                Box(Modifier.fillMaxWidth().padding(end = 48.dp)) {
                    ParamSlider("Размытие", canvas.blur, 0f..1f,
                        onChange = { settings.draftCanvas = canvas.copy(blur = it) },
                        onDone = { settings.draftCanvas?.let { controller.commit(state.copy(canvas = it)) } },
                        tag = "canvas_blur")
                }
            }
            Tool.TEXT -> Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.Center) {
                OutlinedButton(onClick = onAddText, modifier = Modifier.testTag("text_add")) {
                    Icon(Icons.Outlined.Add, null, modifier = Modifier.padding(end = 6.dp))
                    Text("Новая надпись", maxLines = 1, softWrap = false)
                }
            }
            Tool.ADJUST -> AdjustPanel(source, controller, settings)
            Tool.ENHANCE -> {
                val available = remember { io.personal.gallery.data.smart.SmartAssets.enhanceAvailable(context) }
                val available4 = remember { io.personal.gallery.data.smart.SmartAssets.enhance4Available(context) }
                val g = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop, state.outputScale)
                val long = maxOf(g.outWidth, g.outHeight)
                // Итоговый размер: вход уменьшается до предела масштаба, затем ×2 или ×4.
                fun result(scale: Int): String {
                    val k = minOf(1f, io.personal.gallery.data.smart.Enhancer.maxInput(scale).toFloat() / long)
                    return "${(g.outWidth * k).roundToInt() * scale}×${(g.outHeight * k).roundToInt() * scale}"
                }
                // Маленькому фото (скриншот кадра, пересланное) — 4×, большому — 2×: 4× большого фото сначала уменьшает его.
                var scale by remember(available4) { mutableStateOf(if (available4 && long <= 1100) 4 else 2) }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 4).filter { it == 2 || available4 }.forEach { k ->
                        FilterChip(
                            selected = scale == k,
                            onClick = { scale = k },
                            enabled = available,
                            label = { Text("${k}× · ${result(k)}", maxLines = 1, softWrap = false) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = GalleryColors.Accent,
                                selectedLabelColor = GalleryColors.Background,
                            ),
                            modifier = Modifier.testTag("enhance_x$k"),
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        !available -> "«Улучшить» недоступно на этом устройстве"
                        long > io.personal.gallery.data.smart.Enhancer.maxInput(scale) -> "Режим модели $scale×. Размер ограничен: ${result(scale)}"
                        scale == 4 -> "Режим модели 4× · для маленьких и сжатых фото"
                        else -> "Режим модели 2× · локальная обработка"
                    }, color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp))
                    Button(onClick = { onEnhance(scale) }, enabled = available,
                        colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent, contentColor = GalleryColors.Background),
                        modifier = Modifier.testTag("enhance_start")) { Text("Улучшить", maxLines = 1, softWrap = false) }
                }
            }
            Tool.GRAIN -> {
                val committed = state.annotations.filterIsInstance<Annotation.FilmGrain>().lastOrNull()?.amount ?: 0f
                val amount = settings.draftFilmGrain ?: committed
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (amount <= 0f) "Зерно · выкл." else "Зерно · ${(amount * 100).roundToInt()}%",
                        color = GalleryColors.SecondaryText, fontSize = 12.sp, maxLines = 1, softWrap = false,
                        modifier = Modifier.width(112.dp))
                    EditorSlider(value = amount, valueRange = 0f..1f,
                        onValueChange = { settings.draftFilmGrain = it },
                        onValueChangeFinished = {
                            val chosen = settings.draftFilmGrain ?: amount
                            if (chosen != committed) controller.commit(state.copy(annotations = withFilmGrain(state.annotations, chosen)))
                            settings.draftFilmGrain = null
                        },
                        modifier = Modifier.weight(1f).height(36.dp).testTag("film_grain"))
                }
                Text("Зерно на всём фото, как у плёнки; сохраняется в копию", color = GalleryColors.SecondaryText,
                    fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            Tool.DRAW -> {
                ChipRow(DrawMode.entries, settings.drawMode, { it.label }) { settings.drawMode = it }
                if (settings.drawMode != DrawMode.ERASER) {
                    ColorSwatches(settings.drawColor, { settings.drawColor = it })
                    ParamSlider("Толщина", settings.drawWidth, 0.002f..0.03f, { settings.drawWidth = it })
                }
            }
            Tool.REDACT -> {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconToggle(RedactShape.entries, settings.redactShape,
                        { if (it == RedactShape.RECT) Icons.Outlined.CropSquare else Icons.Outlined.Brush }, { it.label }) {
                        settings.redactShape = it
                    }
                    Box(Modifier.weight(1f)) {
                        ChipRow(RedactMode.entries, settings.redactMode, { redactLabels.getValue(it) }) { settings.redactMode = it }
                    }
                }
                if (settings.redactMode == RedactMode.FILL) {
                    ColorSwatches(settings.fillColor, { settings.fillColor = it }, listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF5F6368.toInt()))
                } else {
                    ParamSlider("Сила", settings.redactStrength, 0f..1f, { settings.redactStrength = it }, tag = "redact_strength")
                }
                if (settings.redactShape == RedactShape.BRUSH) {
                    ParamSlider("Кисть", settings.redactWidth, 0.01f..0.15f, { settings.redactWidth = it }, tag = "redact_width")
                }
            }
            Tool.REMOVE -> {
                val unsupported = remember { LamaInpainter.unsupportedReason(context) }
                val autoAvailable = remember { ObjectSegmenter.isAvailable(context) }
                if (unsupported != null) {
                    Text(unsupported, color = GalleryColors.SecondaryText, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (autoAvailable) {
                            TextButton(onClick = { settings.autoDetect = true; settings.maskErase = false },
                                modifier = Modifier.testTag("remove_auto")
                                    .semantics { selected = settings.autoDetect }) {
                                Text(if (settings.detecting) "Поиск…" else "ИИ: объект", fontSize = 12.sp,
                                    color = if (settings.autoDetect) GalleryColors.Accent else GalleryColors.PrimaryText)
                            }
                            TextButton(onClick = { settings.autoDetect = false; settings.maskErase = false },
                                modifier = Modifier.testTag("remove_manual")
                                    .semantics { selected = !settings.autoDetect }) {
                                Text("Кисть", fontSize = 12.sp,
                                    color = if (!settings.autoDetect) GalleryColors.Accent else GalleryColors.PrimaryText)
                            }
                        }
                        Box(Modifier.weight(1f))
                        // Сторонний ластик (Google Фото, галерея телефона) — для людей и крупных объектов.
                        IconButton(onClick = onRemoveElsewhere, modifier = Modifier.testTag("remove_elsewhere")) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Убрать в другом приложении", tint = GalleryColors.PrimaryText)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(when {
                            settings.autoDetect -> "Коснитесь объекта или проведите по нему"
                            else -> "Закрасьте только то, что нужно убрать"
                        }, color = GalleryColors.SecondaryText, fontSize = 12.sp,
                            modifier = Modifier.weight(1f).testTag("remove_mode_hint"))
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconToggle(listOf(false, true), settings.maskErase,
                            { if (it) Icons.Outlined.FormatColorReset else Icons.Outlined.Brush },
                            { if (it) "Ластик" else "Кисть" }) { settings.maskErase = it }
                        Box(Modifier.weight(1f)) {
                            EditorSlider(
                                value = settings.maskWidth,
                                onValueChange = { settings.maskWidth = it },
                                valueRange = 0.005f..0.12f,
                                modifier = Modifier.padding(horizontal = 12.dp).testTag("remove_width"),
                            )
                        }
                        Button(
                            onClick = onRemove,
                            enabled = !settings.detecting && state.maskStrokes.any { !it.erase },
                            colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent, contentColor = GalleryColors.Background),
                            modifier = Modifier.testTag("remove_apply"),
                        ) { Text("Убрать", maxLines = 1, softWrap = false) }
                    }
                    // Фактура заливки подбирается автоматически под зерно фото вокруг; зерно всего фото — инструмент «Зерно».
                }
            }
        }
    }
}

/**
 * «Коррекция»: параметры всего фото (один ползунок на выбранный параметр, одна правка на жест), «Авто» и «Цвет» —
 * замена цвета объекта по маске (автовыделение касанием, кисть/ластик маски), с сохранением светотени и фактуры.
 */
@Composable
private fun AdjustPanel(source: EditorSource, controller: EditorController, settings: ToolSettings) {
    val state = controller.state
    val scope = rememberCoroutineScope()
    val committed = state.annotations.filterIsInstance<Annotation.Adjust>().lastOrNull()?.values ?: Adjustments()
    val values = settings.draftAdjust ?: committed
    val param = if (settings.recolor) AdjustParam.COLOR else settings.adjustParam
    ChipRow(AdjustParam.entries, param, { it.label }) { chosen ->
        when (chosen) {
            AdjustParam.AUTO -> {
                settings.recolor = false
                settings.adjustParam = AdjustParam.AUTO
                if (settings.autoValues == null) scope.launch {
                    val auto = withContext(Dispatchers.Default) {
                        val small = Bitmap.createScaledBitmap(source.preview, 256, max(1, 256 * source.preview.height / source.preview.width), true)
                        val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
                        if (small !== source.preview) small.recycle()
                        AdjustMath.auto(px)
                    }
                    settings.autoValues = auto
                    val now = controller.state
                    controller.commit(now.copy(annotations = withAdjust(now.annotations, auto)))
                }
            }
            AdjustParam.COLOR -> settings.recolor = true
            else -> { settings.recolor = false; settings.adjustParam = chosen }
        }
    }
    if (!settings.recolor) {
        val auto = settings.autoValues
        if (settings.adjustParam == AdjustParam.AUTO && auto != null) {
            // «Авто» — одна кнопка: сила от 0 до 100 % (100 % — подобранные значения), отдельные параметры — дальше.
            val strength = settings.draftAutoStrength ?: settings.autoStrength
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Авто · ${(strength * 100).roundToInt()}%", color = GalleryColors.SecondaryText,
                    fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(128.dp).testTag("adjust_value"))
                EditorSlider(value = strength, valueRange = 0f..1f,
                    onValueChange = { settings.draftAutoStrength = it; settings.draftAdjust = auto.scaled(it) },
                    onValueChangeFinished = {
                        val chosen = settings.draftAutoStrength ?: strength
                        settings.autoStrength = chosen
                        controller.commit(state.copy(annotations = withAdjust(state.annotations, auto.scaled(chosen))))
                        settings.draftAutoStrength = null
                        settings.draftAdjust = null
                    },
                    modifier = Modifier.weight(1f).height(36.dp).testTag("adjust_slider"))
                IconButton(onClick = {
                    settings.autoValues = null
                    settings.autoStrength = 1f
                    settings.adjustParam = AdjustParam.EXPOSURE
                    controller.commit(state.copy(annotations = withAdjust(state.annotations, Adjustments())))
                }, enabled = !committed.isIdentity, modifier = Modifier.testTag("adjust_reset")) {
                    Icon(Icons.Outlined.RestartAlt, "Сбросить коррекцию", tint = GalleryColors.PrimaryText)
                }
            }
            return
        }
        val p = settings.adjustParam.takeIf { it != AdjustParam.AUTO && it != AdjustParam.COLOR } ?: AdjustParam.EXPOSURE
        val v = p.get(values)
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${p.label} · ${if (v > 0.005f && p.signed) "+" else ""}${(v * 100).roundToInt()}", color = GalleryColors.SecondaryText,
                fontSize = 12.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(128.dp).testTag("adjust_value"))
            EditorSlider(value = v, valueRange = if (p.signed) -1f..1f else 0f..1f,
                onValueChange = { settings.draftAdjust = p.set(settings.draftAdjust ?: committed, it) },
                onValueChangeFinished = {
                    settings.draftAdjust?.let { if (it != committed) controller.commit(state.copy(annotations = withAdjust(state.annotations, it))) }
                    settings.draftAdjust = null
                },
                modifier = Modifier.weight(1f).height(36.dp).testTag("adjust_slider"))
            IconButton(onClick = {
                settings.autoValues = null
                controller.commit(state.copy(annotations = withAdjust(state.annotations, Adjustments())))
            }, enabled = !committed.isIdentity, modifier = Modifier.testTag("adjust_reset")) {
                Icon(Icons.Outlined.RestartAlt, "Сбросить коррекцию", tint = GalleryColors.PrimaryText)
            }
        }
        return
    }
    val lastRecolor = state.annotations.lastOrNull() as? Annotation.Recolor
    ColorSwatches(settings.recolorColor, { color ->
        settings.recolorColor = color
        // Сразу после замены цвет можно перебрать: последняя замена перекрашивается без новой маски.
        if (state.maskStrokes.isEmpty() && lastRecolor != null && lastRecolor.color != color) {
            controller.commit(state.copy(annotations = state.annotations.dropLast(1) + lastRecolor.copy(color = color)))
        }
    }, RecolorPalette)
    val context = LocalContext.current
    val autoAvailable = remember { ObjectSegmenter.isAvailable(context) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (autoAvailable) {
            TextButton(onClick = { settings.autoDetect = true; settings.maskErase = false },
                modifier = Modifier.testTag("recolor_auto").semantics { selected = settings.autoDetect }) {
                Text(if (settings.detecting) "Поиск…" else "ИИ: объект", fontSize = 12.sp,
                    color = if (settings.autoDetect) GalleryColors.Accent else GalleryColors.PrimaryText)
            }
            TextButton(onClick = { settings.autoDetect = false; settings.maskErase = false },
                modifier = Modifier.testTag("recolor_manual").semantics { selected = !settings.autoDetect }) {
                Text("Кисть", fontSize = 12.sp, color = if (!settings.autoDetect) GalleryColors.Accent else GalleryColors.PrimaryText)
            }
        }
        Text(if (settings.autoDetect && autoAvailable) "Коснитесь объекта; лишнее — ластиком" else "Закрасьте объект",
            color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconToggle(listOf(false, true), settings.maskErase,
            { if (it) Icons.Outlined.FormatColorReset else Icons.Outlined.Brush },
            { if (it) "Ластик" else "Кисть" }) { settings.maskErase = it }
        Box(Modifier.weight(1f)) {
            EditorSlider(value = settings.maskWidth, onValueChange = { settings.maskWidth = it }, valueRange = 0.005f..0.12f,
                modifier = Modifier.padding(horizontal = 12.dp).testTag("recolor_width"))
        }
        Button(
            onClick = {
                val strokes = state.maskStrokes
                settings.recoloring = true
                scope.launch {
                    val (meanL, meanC) = withContext(Dispatchers.Default) { maskStats(source, strokes) }
                    val now = controller.state
                    if (now.maskStrokes == strokes && meanL >= 0f) {
                        controller.commit(now.copy(annotations = now.annotations + Annotation.Recolor(strokes, settings.recolorColor, meanL, meanC),
                            maskStrokes = emptyList()))
                    }
                    settings.recoloring = false
                }
            },
            enabled = !settings.detecting && !settings.recoloring && state.maskStrokes.any { !it.erase },
            colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent, contentColor = GalleryColors.Background),
            modifier = Modifier.testTag("recolor_apply"),
        ) { Text("Перекрасить", maxLines = 1, softWrap = false) }
    }
}

/** Светлота и насыщенность объекта под маской (по превью исходника); −1, если маска пуста. */
private fun maskStats(source: EditorSource, strokes: List<MaskStroke>): Pair<Float, Float> {
    val preview = source.preview
    val mask = PhotoRenderer.maskBitmap(strokes, NRect(0f, 0f, 1f, 1f), source.srcWidth, source.srcHeight, preview.width, preview.height, 0f)
    try {
        val bytes = java.nio.ByteBuffer.allocate(mask.rowBytes * mask.height).also { mask.copyPixelsToBuffer(it) }
        val px = IntArray(preview.width * preview.height).also { preview.getPixels(it, 0, preview.width, 0, 0, preview.width, preview.height) }
        val w = preview.width
        var any = false
        val stats = Recolor.stats(px) { i -> ((bytes.get((i / w) * mask.rowBytes + i % w).toInt() and 255) > 127).also { if (it) any = true } }
        return if (any) stats else -1f to 0f
    } finally {
        mask.recycle()
    }
}

/** Цвета для замены: насыщенные и нейтральные, без чисто чёрного и белого (у них нет оттенка для светотени). */
private val RecolorPalette = listOf(
    0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF00897B.toInt(),
    0xFF1E88E5.toInt(), 0xFF3949AB.toInt(), 0xFF8E24AA.toInt(), 0xFFD81B60.toInt(), 0xFF6D4C41.toInt(),
    0xFF757575.toInt(), 0xFF212121.toInt(), 0xFFF5F5F5.toInt(),
)

@Composable
private fun CropPanel(source: EditorSource, controller: EditorController, settings: ToolSettings) {
    val state = controller.state
    val crop = settings.draftCrop ?: state.crop
    val out = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop, state.outputScale)
    val full = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
    ChipRow(AspectPreset.entries, state.crop.aspect, { it.label }) { preset ->
        val (fw, fh) = EditGeometry.rotatedSize(source.srcWidth, source.srcHeight, state.crop.quarterTurns)
        val ratio = when (preset.ratio) {
            null -> null
            -1f -> source.srcWidth.toFloat() / source.srcHeight
            else -> preset.ratio
        }
        val rect = if (ratio == null) NRect.FULL else CropMath.fitAspect(fw, fh, ratio)
        controller.commit(state.copy(crop = state.crop.copy(crop = rect, aspect = preset)))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            val turns = (state.crop.quarterTurns + 1) % 4
            controller.commit(state.copy(crop = CropState(NRect.FULL, turns, state.crop.straightenDeg)))
        }, modifier = Modifier.testTag("crop_rotate")) {
            Icon(Icons.AutoMirrored.Outlined.RotateRight, "Повернуть на 90°", tint = GalleryColors.PrimaryText)
        }
        Text(
            "${String.format(Locale.ROOT, "%.1f", crop.straightenDeg).replace('.', ',')}°",
            color = GalleryColors.SecondaryText,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        EditorSlider(
            value = crop.straightenDeg,
            onValueChange = { deg -> settings.draftCrop = state.crop.copy(straightenDeg = deg) },
            onValueChangeFinished = {
                settings.draftCrop?.let { controller.commit(state.copy(crop = it)) }
                settings.draftCrop = null
            },
            valueRange = -45f..45f,
            modifier = Modifier.weight(1f).testTag("crop_straighten"),
        )
        IconButton(onClick = { settings.showResize = true }, modifier = Modifier.testTag("crop_resize")) {
            Icon(Icons.Outlined.PhotoSizeSelectLarge, "Размер копии: ${out.outWidth}×${out.outHeight}",
                tint = if (out.outWidth < full.outWidth) GalleryColors.Danger else GalleryColors.PrimaryText)
        }
        IconButton(onClick = { controller.commit(state.copy(crop = CropState(), outputScale = 1f)) }, modifier = Modifier.testTag("crop_reset")) {
            Icon(Icons.Outlined.RestartAlt, "Сбросить обрезку", tint = GalleryColors.PrimaryText)
        }
    }
}

/** Изменение размера в пикселях. Уменьшение явно подсвечивается; увеличение сверх исходника не допускается. */
@Composable
private fun ResizeDialog(source: EditorSource, state: PhotoEditState, onDismiss: () -> Unit, onApply: (Float) -> Unit) {
    val full = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
    var widthText by remember { mutableStateOf((full.outWidth * state.outputScale).roundToInt().toString()) }
    val width = widthText.toIntOrNull()
    val scale = width?.let { (it.toFloat() / full.outWidth).coerceIn(0.01f, 1f) }
    val height = scale?.let { (full.outHeight * it).roundToInt() }
    GalleryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Размер копии") },
        text = {
            Column {
                Text("Полный размер: ${full.outWidth}×${full.outHeight}", color = GalleryColors.SecondaryText)
                OutlinedTextField(
                    value = widthText,
                    onValueChange = { v -> widthText = v.filter { it.isDigit() }.take(6) },
                    label = { Text("Ширина, px") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (height != null && scale != null) {
                    Text("Высота: $height px", color = GalleryColors.SecondaryText, modifier = Modifier.padding(top = 4.dp))
                    if (scale < 1f) {
                        Text("Копия меньше оригинала: ${(scale * 100).roundToInt()}% по ширине.", color = GalleryColors.Danger,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = scale != null, onClick = { scale?.let(onApply) }) { Text("Применить") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(1f) }) { Text("Полный") }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
    )
}

/** Правки с плёночным зерном [amount] на всём фото (0 — без зерна); прежнее значение заменяется. */
private fun withFilmGrain(annotations: List<Annotation>, amount: Float): List<Annotation> =
    annotations.filterNot { it is Annotation.FilmGrain } + if (amount > 0.005f) listOf(Annotation.FilmGrain(amount)) else emptyList()

/** Инструмент рисует маску объекта: «Убрать» и «Коррекция → Цвет» (то же автовыделение, кисть и ластик маски). */
private fun masking(tool: Tool?, settings: ToolSettings) = tool == Tool.REMOVE || (tool == Tool.ADJUST && settings.recolor)

private enum class AdjustParam(val label: String, val signed: Boolean = true) {
    AUTO("Авто"), EXPOSURE("Яркость"), CONTRAST("Контраст"), HIGHLIGHTS("Света"), SHADOWS("Тени"),
    SATURATION("Насыщенность"), TEMPERATURE("Температура"), SHARPNESS("Резкость", signed = false), COLOR("Цвет");

    fun get(a: Adjustments): Float = when (this) {
        EXPOSURE -> a.exposure; CONTRAST -> a.contrast; HIGHLIGHTS -> a.highlights; SHADOWS -> a.shadows
        SATURATION -> a.saturation; TEMPERATURE -> a.temperature; SHARPNESS -> a.sharpness; else -> 0f
    }

    fun set(a: Adjustments, v: Float): Adjustments = when (this) {
        EXPOSURE -> a.copy(exposure = v); CONTRAST -> a.copy(contrast = v); HIGHLIGHTS -> a.copy(highlights = v)
        SHADOWS -> a.copy(shadows = v); SATURATION -> a.copy(saturation = v); TEMPERATURE -> a.copy(temperature = v)
        SHARPNESS -> a.copy(sharpness = v); else -> a
    }
}

/** Правки с коррекцией [values] (тождественная — убирается); прежняя заменяется. */
private fun withAdjust(annotations: List<Annotation>, values: Adjustments): List<Annotation> =
    annotations.filterNot { it is Annotation.Adjust } + if (values.isIdentity) emptyList() else listOf(Annotation.Adjust(values))

/** Значения «Авто» с силой [k] (0 — без изменений, 1 — подобранные). */
private fun Adjustments.scaled(k: Float) = Adjustments(exposure * k, contrast * k, highlights * k, shadows * k, saturation * k,
    temperature * k, sharpness * k)

/** Уменьшенная вдвое копия превью для черновой отрисовки во время движения ползунка (создаётся по первому запросу). */
private class DraftSource(private val full: EditorSource) {
    private var small: EditorSource? = null

    @Synchronized fun get(): EditorSource = small ?: run {
        val p = full.preview
        if (max(p.width, p.height) <= 1024) return full
        val k = 1024f / max(p.width, p.height)
        val scaled = Bitmap.createScaledBitmap(p, max(1, (p.width * k).roundToInt()), max(1, (p.height * k).roundToInt()), true)
        EditorSource(full.srcWidth, full.srcHeight, scaled, full.mimeType, full.hasGainmap, full.hdrTransfer).also { small = it }
    }

    @Synchronized fun release() {
        // Отрисовка держит замок на источнике: картинка освобождается только после неё.
        small?.let { synchronized(it) { it.preview.recycle() } }
        small = null
    }
}
