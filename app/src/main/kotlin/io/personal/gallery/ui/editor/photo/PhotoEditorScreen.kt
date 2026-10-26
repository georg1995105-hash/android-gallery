package io.personal.gallery.ui.editor.photo

import android.graphics.Bitmap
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.Annotation
import io.personal.gallery.core.edit.AspectPreset
import io.personal.gallery.core.edit.CropMath
import io.personal.gallery.core.edit.CropState
import io.personal.gallery.core.edit.EditGeometry
import io.personal.gallery.core.edit.EditHistory
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.NRect
import io.personal.gallery.core.edit.PhotoEditState
import io.personal.gallery.core.edit.PhotoViewport
import io.personal.gallery.core.edit.RedactMode
import io.personal.gallery.core.edit.RotationSnap
import io.personal.gallery.core.edit.StrokeKind
import io.personal.gallery.data.inpaint.InpaintException
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.editor.ChipRow
import io.personal.gallery.ui.editor.ColorSwatches
import io.personal.gallery.ui.editor.EditorSlider
import io.personal.gallery.ui.editor.EditorTopBar
import io.personal.gallery.ui.editor.ToolTabs
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal val PhotoEditorStateKey = SemanticsPropertyKey<PhotoEditState>("PhotoEditorState")
internal var SemanticsPropertyReceiver.photoEditorState by PhotoEditorStateKey
internal val PhotoViewportKey = SemanticsPropertyKey<PhotoViewport>("PhotoViewport")
internal var SemanticsPropertyReceiver.photoViewport by PhotoViewportKey
internal val PhotoRenderedStateKey = SemanticsPropertyKey<PhotoEditState>("PhotoRenderedState")
internal var SemanticsPropertyReceiver.photoRenderedState by PhotoRenderedStateKey

private data class PreviewRequest(val annotations: List<Annotation>, val crop: CropState)
private data class DetailRequest(val preview: PreviewRequest, val viewport: PhotoViewport, val width: Float, val height: Float, val comparing: Boolean)
private data class PhotoDetail(val request: DetailRequest, val image: PhotoDetailPreview)

private data class PhotoPreview(val request: PreviewRequest, val bitmap: Bitmap)

private enum class Tool(val label: String) { CROP("Обрезка"), DRAW("Наброски"), REDACT("Замазать"), TEXT("Текст"), REMOVE("Убрать") }

private enum class DrawMode(val label: String, val kind: StrokeKind?) {
    FREE("Кисть", StrokeKind.FREE), LINE("Линия", StrokeKind.LINE), ARROW("Стрелка", StrokeKind.ARROW),
    OVAL("Овал", StrokeKind.OVAL), RECT("Прямоугольник", StrokeKind.RECT), ERASER("Ластик", null),
}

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

/**
 * Фоторедактор: обрезка (пропорции, поворот, горизонт, размер), наброски, замазывание, текст.
 * Работает на уменьшенной копии; при сохранении правки применяются к полному разрешению.
 * Оригинал не меняется — сохраняется копия.
 */
@Composable
fun PhotoEditorScreen(item: MediaItem, onClose: (savedId: Long?) -> Unit) {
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
    var tool by remember { mutableStateOf(Tool.CROP) }
    var confirmExit by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<Job?>(null) }
    var saveState by remember { mutableStateOf<PhotoEditState?>(null) }
    var exportFormat by remember(item.id) { mutableStateOf(if (item.mimeType == "image/png") PhotoExportFormat.PNG else PhotoExportFormat.JPEG) }
    var reducedPlan by remember { mutableStateOf<ExportPlan?>(null) }
    var reducedState by remember { mutableStateOf<PhotoEditState?>(null) }
    var removing by remember { mutableStateOf<Job?>(null) }
    val inpainter = remember { LamaInpainter(context.applicationContext) }
    DisposableEffect(inpainter) { onDispose { inpainter.close() } }

    fun requestExit() {
        if (saving != null || removing != null) return
        if (controller.state.hasUnsavedWork) confirmExit = true else onClose(null)
    }
    BackHandler { requestExit() }

    val source = loaded?.getOrNull()
    val activeJobs by rememberUpdatedState(listOfNotNull(saving, removing))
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

    /** Умный ластик: запуск модели по маске; по успеху — одна запись в истории отмены. */
    fun removeObject(strokes: List<MaskStroke>) {
        val src = source ?: return
        if (removing != null) return
        LamaInpainter.unsupportedReason(context)?.let {
            ops.message(it)
            return
        }
        removing = scope.launch {
            var uncommitted: ObjectRemover.Result? = null
            try {
                val before = controller.state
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
                ops.message("Готово за $seconds с. Удерживайте «Сравнить», чтобы увидеть оригинал")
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
        val src = source ?: return
        if (controller.state.isUnchanged) {
            ops.message("Нет изменений")
            return
        }
        saveState = controller.state
    }

    saveState?.let { frozen ->
        AlertDialog(
            onDismissRequest = { saveState = null },
            title = { Text("Сохранить копию") },
            text = {
                Column {
                    Text("Исходное разрешение по умолчанию. JPEG повторно кодируется; PNG сохраняет пиксели без потерь, но файл больше.")
                    ChipRow(PhotoExportFormat.entries, exportFormat,
                        { if (it == PhotoExportFormat.PNG) "PNG без потерь" else "JPEG максимум" },
                        { exportFormat = it })
                    if (source?.hasGainmap == true) {
                        Text("HDR / Ultra HDR: правки сохранятся в SDR без HDR-слоя. Оригинал с HDR останется нетронутым.",
                            color = GalleryColors.SecondaryText)
                    }
                    if (source?.mimeType !in listOf("image/jpeg", "image/png")) {
                        Text("Исходный формат ${source?.mimeType ?: "неизвестен"} будет преобразован в выбранный формат.")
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
            containerColor = GalleryColors.SurfaceElevated,
        )
    }

    Column(Modifier.fillMaxSize().background(GalleryColors.Background).testTag("photo_editor").semantics { photoEditorState = controller.state }) {
        var comparing by remember { mutableStateOf(false) }
        EditorTopBar(onCancel = ::requestExit, onSave = ::save, saveEnabled = source != null && saving == null && removing == null) {
            IconButton(onClick = controller::undo, enabled = controller.canUndo && saving == null && removing == null,
                modifier = Modifier.testTag("editor_undo")) {
                Icon(Icons.AutoMirrored.Outlined.Undo, "Отменить", tint = if (controller.canUndo) GalleryColors.PrimaryText else GalleryColors.MutedText)
            }
            IconButton(onClick = controller::redo, enabled = controller.canRedo && saving == null && removing == null,
                modifier = Modifier.testTag("editor_redo")) {
                Icon(Icons.AutoMirrored.Outlined.Redo, "Повторить", tint = if (controller.canRedo) GalleryColors.PrimaryText else GalleryColors.MutedText)
            }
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

        when {
            loaded == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GalleryColors.Accent)
            }
            source == null -> Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Не удалось открыть фото для редактирования: формат не поддерживается или файл повреждён.",
                    color = GalleryColors.PrimaryText,
                )
            }
            else -> EditorBody(
                uri = uri,
                source = source,
                controller = controller,
                tool = tool,
                comparing = comparing,
                onRemove = ::removeObject,
                modifier = Modifier.weight(1f),
            )
        }

        if (source?.hasGainmap == true) {
            Text(
                "HDR-снимок: копия сохранится без HDR-слоя (обычный динамический диапазон).",
                color = GalleryColors.SecondaryText,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        ToolTabs(
            items = Tool.entries,
            current = tool,
            label = { it.label },
            icon = {
                when (it) {
                    Tool.CROP -> Icons.Outlined.Crop
                    Tool.DRAW -> Icons.Outlined.Draw
                    Tool.REDACT -> Icons.Outlined.BlurOn
                    Tool.TEXT -> Icons.Outlined.TextFields
                    Tool.REMOVE -> Icons.Outlined.AutoFixHigh
                }
            },
            onSelect = { tool = it },
        )
        Box(Modifier.navigationBarsPadding())
    }

    if (saving != null) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { saving?.cancel() }) { Text("Отменить") }
            },
            title = { Text("Сохранение копии…") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = GalleryColors.Accent)
                    Text("Применяем правки к полному разрешению", modifier = Modifier.padding(start = 16.dp))
                }
            },
            containerColor = GalleryColors.SurfaceElevated,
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
        AlertDialog(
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
                    Text(
                        "Восстанавливаем фон на устройстве. Прошло $elapsed с",
                        modifier = Modifier.padding(start = 16.dp).testTag("remove_progress"),
                    )
                }
            },
            containerColor = GalleryColors.SurfaceElevated,
        )
    }
    reducedPlan?.let { plan ->
        AlertDialog(
            onDismissRequest = { reducedPlan = null },
            title = { Text("Не хватает памяти для полного размера") },
            text = {
                Text(
                    "Полное разрешение ${plan.fullWidth}×${plan.fullHeight} требует около ${plan.neededMb} МБ памяти, " +
                        "доступно около ${plan.budgetMb} МБ. Можно сохранить уменьшенную копию ${plan.width}×${plan.height}. " +
                        "Оригинал в любом случае не изменится.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    reducedPlan = null
                    startExport(plan.memoryScale, reducedState ?: controller.state)
                }) { Text("Сохранить уменьшенную") }
            },
            dismissButton = { TextButton(onClick = { reducedPlan = null }) { Text("Отмена") } },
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

@Composable
private fun EditorBody(
    uri: android.net.Uri,
    source: EditorSource,
    controller: EditorController,
    tool: Tool,
    comparing: Boolean,
    onRemove: (List<MaskStroke>) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val state = controller.state
    // Черновик геометрии во время жеста кадрирования или ползунка горизонта.
    var draftCrop by remember { mutableStateOf<CropState?>(null) }
    val crop = draftCrop ?: state.crop
    val displayCrop = if (tool == Tool.CROP) crop.copy(crop = NRect.FULL) else crop

    // Черновик надписи во время перетаскивания или ползунка: виден сразу, в историю попадает по отпусканию.
    var textDraft by remember { mutableStateOf<Pair<Int, Annotation.Text>?>(null) }
    LaunchedEffect(state.annotations) { textDraft = null }
    val annotations = textDraft?.takeIf { (i, _) -> state.annotations.getOrNull(i) is Annotation.Text }
        ?.let { (i, t) -> state.annotations.toMutableList().also { it[i] = t } } ?: state.annotations
    // Один запрос → один готовый кадр; подпись semantics всегда описывает показанный кадр.
    val request = remember(source, annotations, displayCrop) { PreviewRequest(annotations, displayCrop) }
    val rendered by produceState<PhotoPreview?>(null, source, request) {
        var pending: Bitmap? = null
        try {
            val ready = withContext(Dispatchers.Default) {
                synchronized(source) {
                    PhotoRenderer.renderPreview(source,
                        PhotoEditState(crop = request.crop, annotations = request.annotations), patches = controller.patches)
                        .also { pending = it }
                }
            }
            value = PhotoPreview(request, ready)
            pending = null
        } finally { pending?.recycle() }
    }
    DisposableEffect(rendered) {
        val bitmap = rendered?.bitmap
        onDispose { bitmap?.recycle() }
    }
    LaunchedEffect(state.crop) { draftCrop = null }
    var viewport by remember(source, state.crop) { mutableStateOf(PhotoViewport()) }
    val activeViewport = if (tool == Tool.REMOVE) viewport else PhotoViewport()

    var drawMode by remember { mutableStateOf(DrawMode.FREE) }
    var drawColor by remember { mutableIntStateOf(0xFFE53935.toInt()) }
    var drawWidth by remember { mutableFloatStateOf(0.006f) }
    var redactMode by remember { mutableStateOf(RedactMode.PIXELATE) }
    var fillColor by remember { mutableIntStateOf(0xFF000000.toInt()) }
    val aspect = state.crop.aspect
    var selectedText by remember { mutableStateOf<Int?>(null) }
    var editText by remember { mutableStateOf<Pair<Int?, String>?>(null) }
    var showResize by remember { mutableStateOf(false) }
    // Черновик маски умного ластика (до нажатия «Удалить»).
    val maskStrokes = state.maskStrokes
    var maskErase by remember { mutableStateOf(false) }
    var maskWidth by remember { mutableFloatStateOf(0.03f) }

    Column(modifier.fillMaxWidth()) {
        // Края холста — вне боковых зон системного жеста «Назад»: мазок от края фото остаётся мазком.
        // При кнопочной навигации таких зон нет, и отступ прежний — 12 dp.
        val canvasInsets = WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal)
            .union(WindowInsets(left = 12.dp, right = 12.dp))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(canvasInsets).padding(vertical = 12.dp)
            .clipToBounds().testTag("editor_viewport").semantics { photoViewport = activeViewport }, contentAlignment = Alignment.Center) {
            val density = LocalDensity.current
            val boxW = with(density) { maxWidth.toPx() }
            val boxH = with(density) { maxHeight.toPx() }
            // Пока готовится новый кадр, остаётся предыдущий (со своей геометрией) — без мигания и индикатора.
            val shown = if (comparing) null else rendered
            val bitmap = if (comparing) source.preview else shown?.bitmap
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = if (comparing) "Оригинал" else "Результат правки",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().testTag("editor_preview").semantics {
                        photoRenderedState = if (comparing) PhotoEditState() else
                            PhotoEditState(crop = request.crop, annotations = request.annotations)
                    }.graphicsLayer {
                        scaleX = activeViewport.zoom
                        scaleY = activeViewport.zoom
                        translationX = activeViewport.panX
                        translationY = activeViewport.panY
                    },
                )
            } else {
                CircularProgressIndicator(color = GalleryColors.Accent)
            }
            val detailRequest = remember(request, activeViewport, boxW, boxH, comparing) {
                DetailRequest(if (comparing) PreviewRequest(emptyList(), CropState()) else request,
                    activeViewport, boxW, boxH, comparing)
            }
            val detail by produceState<PhotoDetail?>(null, source, detailRequest, tool) {
                if (tool != Tool.REMOVE) return@produceState
                // Coalesce pinch frames: decode only after the viewport settles briefly.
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
                val bitmap = detail?.image?.bitmap
                onDispose { bitmap?.recycle() }
            }
            detail?.takeIf { tool == Tool.REMOVE && it.request == detailRequest && bitmap != null }?.let { high ->
                Canvas(Modifier.fillMaxSize().testTag("editor_detail")) {
                    drawIntoCanvas {
                        high.image.draw(it.nativeCanvas, source,
                            PhotoEditState(crop = high.request.preview.crop, annotations = high.request.preview.annotations),
                            activeViewport, size.width, size.height)
                    }
                }
            }
            val shownCrop = shown?.request?.crop
            if (!comparing && bitmap != null && shownCrop != null) {
                val geometry = remember(shownCrop, source) { EditGeometry.of(source.srcWidth, source.srcHeight, shownCrop) }
                val fit = min(boxW / bitmap.width, boxH / bitmap.height)
                val offset = Offset((boxW - bitmap.width * fit) / 2, (boxH - bitmap.height * fit) / 2)
                val mapping = remember(geometry, fit, offset, source, activeViewport, boxW, boxH) {
                    ViewMapping(geometry, source.previewScale, fit, offset, source.srcWidth, source.srcHeight,
                        activeViewport, boxW, boxH)
                }
                ToolOverlay(
                    tool = tool,
                    mapping = mapping,
                    source = source,
                    controller = controller,
                    crop = crop,
                    aspect = aspect,
                    onDraftCrop = { draftCrop = it },
                    drawMode = drawMode,
                    drawColor = drawColor,
                    drawWidth = drawWidth,
                    redactMode = redactMode,
                    fillColor = fillColor,
                    selectedText = selectedText,
                    onSelectText = { selectedText = it },
                    onDraftText = { idx, t -> textDraft = t?.let { idx to it } },
                    maskStrokes = maskStrokes,
                    maskErase = maskErase,
                    maskWidth = maskWidth,
                    onViewTransform = { centroid, pan, zoom ->
                        viewport = viewport.transform(NPoint(centroid.x, centroid.y), NPoint(pan.x, pan.y), zoom,
                            boxW, boxH, bitmap.width * fit, bitmap.height * fit)
                    },
                )
            }
        }

        // Панель параметров инструмента.
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            when (tool) {
                Tool.CROP -> CropPanel(
                    source = source,
                    state = state,
                    aspect = aspect,
                    straighten = crop.straightenDeg,
                    onAspect = { preset ->
                        val (fw, fh) = EditGeometry.rotatedSize(source.srcWidth, source.srcHeight, state.crop.quarterTurns)
                        val ratio = when (preset.ratio) {
                            null -> null
                            -1f -> source.srcWidth.toFloat() / source.srcHeight
                            else -> preset.ratio
                        }
                        val rect = if (ratio == null) NRect.FULL else CropMath.fitAspect(fw, fh, ratio)
                        controller.commit(state.copy(crop = state.crop.copy(crop = rect, aspect = preset)))
                    },
                    onRotate = {
                        val turns = (state.crop.quarterTurns + 1) % 4
                        controller.commit(state.copy(crop = CropState(NRect.FULL, turns, state.crop.straightenDeg)))
                    },
                    onStraighten = { deg -> draftCrop = state.crop.copy(straightenDeg = deg) },
                    onStraightenDone = {
                        draftCrop?.let { controller.commit(state.copy(crop = it)) }
                        draftCrop = null
                    },
                    onReset = {
                        controller.commit(state.copy(crop = CropState(), outputScale = 1f))
                    },
                    onResize = { showResize = true },
                )
                Tool.DRAW -> {
                    ChipRow(DrawMode.entries, drawMode, { it.label }) { drawMode = it }
                    if (drawMode != DrawMode.ERASER) {
                        ColorSwatches(drawColor, { drawColor = it })
                        LabeledSlider("Толщина", drawWidth, 0.002f..0.03f, { drawWidth = it })
                    } else {
                        Hint("Проведите по наброску, чтобы удалить его. Фото под ним не затрагивается.")
                    }
                }
                Tool.REDACT -> {
                    ChipRow(RedactMode.entries, redactMode, { redactLabels.getValue(it) }) { redactMode = it }
                    if (redactMode == RedactMode.FILL) {
                        ColorSwatches(fillColor, { fillColor = it }, listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF5F6368.toInt()))
                    }
                    Hint(
                        "Выделите прямоугольник пальцем. Для паролей, номеров и документов надёжнее «Заливка»: " +
                            "она полностью закрывает область. В сохранённой копии всё сводится в один слой.",
                    )
                }
                Tool.REMOVE -> RemovePanel(
                    unsupported = remember { LamaInpainter.unsupportedReason(context) },
                    erase = maskErase,
                    onErase = { maskErase = it },
                    width = maskWidth,
                    onWidth = { maskWidth = it },
                    hasMask = maskStrokes.any { !it.erase },
                    onRemove = { onRemove(maskStrokes) },
                    onUndoStroke = controller::undo,
                    onClear = { controller.commit(controller.state.copy(maskStrokes = emptyList())) },
                )
                Tool.TEXT -> TextPanel(
                    texts = state.annotations,
                    selectedIndex = selectedText,
                    onAdd = { editText = null to "" },
                    onEdit = { idx -> editText = idx to ((state.annotations.getOrNull(idx) as? Annotation.Text)?.text ?: "") },
                    onUpdate = { idx, updated ->
                        val list = state.annotations.toMutableList()
                        list[idx] = updated
                        controller.commit(state.copy(annotations = list))
                        textDraft = null
                    },
                    onPreview = { idx, draft -> textDraft = draft?.let { idx to it } },
                    onDelete = { idx ->
                        val list = state.annotations.toMutableList()
                        list.removeAt(idx)
                        selectedText = null
                        controller.commit(state.copy(annotations = list))
                    },
                )
            }
        }
    }

    editText?.let { (index, initial) ->
        TextInputDialog(
            initial = initial,
            onDismiss = { editText = null },
            onConfirm = { text ->
                editText = null
                if (text.isBlank()) return@TextInputDialog
                val list = state.annotations.toMutableList()
                if (index != null && list.getOrNull(index) is Annotation.Text) {
                    list[index] = (list[index] as Annotation.Text).copy(text = text)
                    controller.commit(state.copy(annotations = list))
                } else {
                    // Новая надпись — в центре видимого кадра.
                    val geometry = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
                    val (cx, cy) = geometry.transform.inverse().map(geometry.outWidth / 2f, geometry.outHeight / 2f)
                    list += Annotation.Text(
                        text = text,
                        center = NPoint(cx / source.srcWidth, cy / source.srcHeight),
                        size = 0.05f,
                        color = 0xFFFFFFFF.toInt(),
                        rotationDeg = 0f,
                        background = true,
                    )
                    selectedText = list.lastIndex
                    controller.commit(state.copy(annotations = list))
                }
            },
        )
    }

    if (showResize) {
        ResizeDialog(
            source = source,
            state = state,
            onDismiss = { showResize = false },
            onApply = { scale ->
                showResize = false
                controller.commit(state.copy(outputScale = scale))
            },
        )
    }
}

@Composable
private fun ToolOverlay(
    tool: Tool,
    mapping: ViewMapping,
    source: EditorSource,
    controller: EditorController,
    crop: CropState,
    aspect: AspectPreset,
    onDraftCrop: (CropState?) -> Unit,
    drawMode: DrawMode,
    drawColor: Int,
    drawWidth: Float,
    redactMode: RedactMode,
    fillColor: Int,
    selectedText: Int?,
    onSelectText: (Int?) -> Unit,
    onDraftText: (Int, Annotation.Text?) -> Unit,
    maskStrokes: List<MaskStroke>,
    maskErase: Boolean,
    maskWidth: Float,
    onViewTransform: (Offset, Offset, Float) -> Unit,
) {
    val livePoints = remember { mutableStateListOf<NPoint>() }
    var liveRect by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val maxSide = max(source.srcWidth, source.srcHeight).toFloat()
    val handleTouch = with(LocalDensity.current) { 32.dp.toPx() }
    val state = controller.state
    // Актуальные значения для обработчиков жестов без перезапуска жеста при каждом изменении.
    val currentCrop by rememberUpdatedState(crop)
    val currentSelectedText by rememberUpdatedState(selectedText)
    val currentMapping by rememberUpdatedState(mapping)
    val currentViewTransform by rememberUpdatedState(onViewTransform)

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
        Tool.REDACT -> Modifier.pointerInput(mapping, redactMode, fillColor, state) {
            detectDragGestures(
                onDragStart = { p -> liveRect = p to p },
                onDragEnd = {
                    liveRect?.let { (a, b) ->
                        val na = mapping.screenToNorm(a)
                        val nb = mapping.screenToNorm(b)
                        val rect = NRect(na.x, na.y, nb.x, nb.y).normalized()
                        if (rect.width > 0.005f && rect.height > 0.005f) {
                            controller.commit(state.copy(annotations = state.annotations + Annotation.Redaction(rect, redactMode, fillColor)))
                        }
                    }
                    liveRect = null
                },
                onDragCancel = { liveRect = null },
                onDrag = { change, _ -> liveRect = liveRect?.let { it.first to change.position } },
            )
        }
        Tool.REMOVE -> Modifier.pointerInput(source, maskErase, maskWidth, state) {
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
                    }
                } finally {
                    livePoints.clear()
                }
            }
        }
        Tool.TEXT -> Modifier
            .pointerInput(mapping, state) {
                detectTapGestures { p -> onSelectText(hitText(state.annotations, p, mapping, source, maxSide)) }
            }
            .pointerInput(mapping, state) {
                var moving: Int? = null
                var center = NPoint(0f, 0f)
                detectDragGestures(
                    onDragStart = { p ->
                        moving = hitText(state.annotations, p, mapping, source, maxSide)
                            ?: currentSelectedText?.takeIf { state.annotations.getOrNull(it) is Annotation.Text }
                        moving?.let { idx ->
                            onSelectText(idx)
                            center = (state.annotations[idx] as Annotation.Text).center
                        }
                    },
                    onDragEnd = {
                        moving?.let { idx ->
                            val list = state.annotations.toMutableList()
                            list[idx] = (list[idx] as Annotation.Text).copy(center = center)
                            controller.commit(state.copy(annotations = list))
                            onDraftText(idx, null)
                        }
                        moving = null
                    },
                    onDragCancel = {
                        moving?.let { onDraftText(it, null) }
                        moving = null
                    },
                    onDrag = { change, _ ->
                        moving?.let { idx ->
                            center = mapping.screenToNorm(change.position)
                            onDraftText(idx, (state.annotations[idx] as Annotation.Text).copy(center = center))
                        }
                    },
                )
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
                    onDraftCrop(null)
                    mode = 0
                },
                onDragCancel = {
                    onDraftCrop(null)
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
                    onDraftCrop(currentCrop.copy(crop = next))
                },
            )
        }
    }

    if (tool == Tool.REMOVE) {
        // Маска — непрозрачная красная во внеэкранном слое, слой полупрозрачен: перекрытия не темнеют,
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
            fun draw(points: List<NPoint>, width: Float, erase: Boolean) {
                if (points.isEmpty()) return
                val pts = points.map { mapping.normToScreen(it) }
                val w = width * maxSide * k
                val blend = if (erase) BlendMode.Clear else BlendMode.SrcOver
                if (pts.size == 1) {
                    drawCircle(Color(0xFFFF3B30), w / 2, pts[0], blendMode = blend)
                } else {
                    drawPath(
                        Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                        },
                        Color(0xFFFF3B30),
                        style = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        blendMode = blend,
                    )
                }
            }
            maskStrokes.forEach { draw(it.points, it.width, it.erase) }
            draw(livePoints, maskWidth, maskErase)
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
            Tool.REMOVE -> Unit
            // Выбранная надпись не обводится рамкой: её параметры видны на панели под фото.
            Tool.TEXT -> Unit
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

private fun hitText(annotations: List<Annotation>, p: Offset, mapping: ViewMapping, source: EditorSource, maxSide: Float): Int? {
    val k = mapping.screenPerSource
    for (i in annotations.indices.reversed()) {
        val t = annotations[i] as? Annotation.Text ?: continue
        val b = PhotoRenderer.textBounds(t, maxSide)
        val c = mapping.normToScreen(t.center)
        val reach = max(b.width(), b.height()) * k / 2 + 16f
        if ((p - c).getDistance() <= reach) return i
    }
    return null
}

@Composable
private fun CropPanel(
    source: EditorSource,
    state: PhotoEditState,
    aspect: AspectPreset,
    straighten: Float,
    onAspect: (AspectPreset) -> Unit,
    onRotate: () -> Unit,
    onStraighten: (Float) -> Unit,
    onStraightenDone: () -> Unit,
    onReset: () -> Unit,
    onResize: () -> Unit,
) {
    val full = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
    val out = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop, state.outputScale)
    ChipRow(AspectPreset.entries, aspect, { it.label }, onAspect)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onRotate, modifier = Modifier.testTag("crop_rotate")) {
            Icon(Icons.AutoMirrored.Outlined.RotateRight, "Повернуть на 90°", tint = GalleryColors.PrimaryText)
        }
        Column(Modifier.weight(1f)) {
            Text(
                "Горизонт: ${String.format(Locale.ROOT, "%.1f", straighten).replace('.', ',')}°",
                color = GalleryColors.SecondaryText,
                fontSize = 12.sp,
            )
            EditorSlider(
                value = straighten,
                onValueChange = onStraighten,
                onValueChangeFinished = onStraightenDone,
                valueRange = -45f..45f,
                modifier = Modifier.testTag("crop_straighten"),
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(onClick = onResize) { Text("Размер…") }
        OutlinedButton(onClick = onReset) { Text("Сбросить") }
        Text(
            "${out.outWidth}×${out.outHeight}" + if (out.outWidth < full.outWidth) " (уменьшено)" else "",
            color = if (out.outWidth < full.outWidth) GalleryColors.Danger else GalleryColors.SecondaryText,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun TextPanel(
    texts: List<Annotation>,
    selectedIndex: Int?,
    onAdd: () -> Unit,
    onEdit: (Int) -> Unit,
    onUpdate: (Int, Annotation.Text) -> Unit,
    onPreview: (Int, Annotation.Text?) -> Unit,
    onDelete: (Int) -> Unit,
) {
    val selected = selectedIndex?.let { texts.getOrNull(it) as? Annotation.Text }
    // Кнопки делят строку поровну и не переносят подпись по буквам ни при каком размере шрифта.
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelButton(if (selected == null) "Добавить надпись" else "Добавить", onAdd, Modifier.weight(1f).testTag("text_add"))
        if (selected != null && selectedIndex != null) {
            PanelButton("Изменить", { onEdit(selectedIndex) }, Modifier.weight(1f).testTag("text_edit"))
            PanelButton("Удалить", { onDelete(selectedIndex) }, Modifier.weight(1f).testTag("text_delete"), GalleryColors.Danger)
        }
    }
    if (selected == null || selectedIndex == null) {
        Hint("Нажмите на надпись, чтобы выбрать её; перетащите, чтобы переместить.")
        return
    }
    ColorSwatches(selected.color, { onUpdate(selectedIndex, selected.copy(color = it)) })
    LabeledSlider(
        "Размер", selected.size, 0.015f..0.2f, { onUpdate(selectedIndex, selected.copy(size = it)) },
        onDraft = { onPreview(selectedIndex, selected.copy(size = it)) },
        tag = "text_size",
    )
    LabeledSlider(
        "Поворот", selected.rotationDeg, -180f..180f, { onUpdate(selectedIndex, selected.copy(rotationDeg = it)) },
        onDraft = { onPreview(selectedIndex, selected.copy(rotationDeg = it)) },
        valueText = { "${it.roundToInt()}°" },
        snap = RotationSnap::snap,
        resetTo = 0f,
        tag = "text_rotation",
    )
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Подложка для читаемости", color = GalleryColors.PrimaryText, modifier = Modifier.weight(1f))
        Switch(checked = selected.background, onCheckedChange = { onUpdate(selectedIndex, selected.copy(background = it)) })
    }
}

@Composable
private fun PanelButton(text: String, onClick: () -> Unit, modifier: Modifier, color: Color = GalleryColors.Accent) {
    OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Text(text, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RemovePanel(
    unsupported: String?,
    erase: Boolean,
    onErase: (Boolean) -> Unit,
    width: Float,
    onWidth: (Float) -> Unit,
    hasMask: Boolean,
    onRemove: () -> Unit,
    onUndoStroke: () -> Unit,
    onClear: () -> Unit,
) {
    if (unsupported != null) {
        Hint("$unsupported. Остальные инструменты работают как обычно.")
        return
    }
    ChipRow(listOf(false, true), erase, { if (it) "Стереть маску" else "Кисть" }, onErase)
    LabeledSlider("Кисть", width, 0.005f..0.12f, onWidth)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = onRemove,
            enabled = hasMask,
            colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent),
            modifier = Modifier.testTag("remove_apply"),
        ) { Text("Удалить") }
        OutlinedButton(onClick = onUndoStroke) { Text("Шаг назад") }
        OutlinedButton(onClick = onClear, modifier = Modifier.testTag("remove_clear")) { Text("Очистить") }
    }
    Hint(
        "Один палец — маска, два — масштаб и перемещение. Закрасьте объект вместе с тенью и нажмите «Удалить». Обработка идёт на устройстве и занимает " +
            "несколько секунд. Результат можно отменить или сравнить с оригиналом; оригинал не меняется.",
    )
}

/**
 * Ползунок, который применяет значение один раз — по отпусканию (одна запись в истории отмены).
 * [onDraft] показывает промежуточное значение сразу; [resetTo] добавляет кнопку возврата.
 */
@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Float) -> Unit,
    onDraft: (Float) -> Unit = {},
    valueText: ((Float) -> String)? = null,
    snap: (Float) -> Float = { it },
    resetTo: Float? = null,
    tag: String? = null,
) {
    var draft by remember(value) { mutableFloatStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (valueText == null) label else "$label ${valueText(draft)}",
            color = GalleryColors.SecondaryText,
            fontSize = 12.sp,
            maxLines = 1,
            modifier = Modifier.padding(end = 8.dp).then(if (valueText != null) Modifier.widthIn(min = 92.dp) else Modifier)
                .then(if (tag != null) Modifier.testTag("${tag}_value") else Modifier),
        )
        EditorSlider(
            value = draft,
            onValueChange = {
                draft = snap(it)
                onDraft(draft)
            },
            onValueChangeFinished = { onCommit(draft) },
            valueRange = range,
            modifier = Modifier.weight(1f).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        )
        if (resetTo != null) {
            TextButton(
                onClick = {
                    draft = resetTo
                    onCommit(resetTo)
                },
                enabled = draft != resetTo,
                modifier = if (tag != null) Modifier.testTag("${tag}_reset") else Modifier,
            ) { Text("Сброс", maxLines = 1) }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun TextInputDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Надпись") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("text_input"),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text("Готово") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
        containerColor = GalleryColors.SurfaceElevated,
    )
}

/** Изменение размера в пикселях. Уменьшение явно подсвечивается; увеличение сверх исходника не допускается. */
@Composable
private fun ResizeDialog(source: EditorSource, state: PhotoEditState, onDismiss: () -> Unit, onApply: (Float) -> Unit) {
    val full = EditGeometry.of(source.srcWidth, source.srcHeight, state.crop)
    var widthText by remember { mutableStateOf((full.outWidth * state.outputScale).roundToInt().toString()) }
    val width = widthText.toIntOrNull()
    val scale = width?.let { (it.toFloat() / full.outWidth).coerceIn(0.01f, 1f) }
    val height = scale?.let { (full.outHeight * it).roundToInt() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Размер копии") },
        text = {
            Column {
                Text("Полный размер кадра: ${full.outWidth}×${full.outHeight}", color = GalleryColors.SecondaryText)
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
                        Text(
                            "Копия будет меньше оригинала: ${(scale * 100).roundToInt()}% по ширине.",
                            color = GalleryColors.Danger,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if ((width ?: 0) > full.outWidth) {
                        Text("Увеличение сверх исходного размера не выполняется.", color = GalleryColors.SecondaryText)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = scale != null, onClick = { scale?.let(onApply) }) { Text("Применить") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(1f) }) { Text("Полный размер") }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
        containerColor = GalleryColors.SurfaceElevated,
    )
}
