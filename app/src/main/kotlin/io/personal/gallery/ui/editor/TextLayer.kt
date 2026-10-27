package io.personal.gallery.ui.editor

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatAlignLeft
import androidx.compose.material.icons.outlined.FormatAlignRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.core.edit.TextAlignment
import io.personal.gallery.core.edit.TextFill
import io.personal.gallery.core.edit.TextFont
import io.personal.gallery.core.edit.TextItem
import io.personal.gallery.core.edit.TextMath
import io.personal.gallery.ui.theme.GalleryColors

/** Черновик надписи во время жеста (для тестов: виден до отпускания пальцев). */
val TextDraftKey = SemanticsPropertyKey<TextItem?>("TextDraft")
var SemanticsPropertyReceiver.textDraft by TextDraftKey

/**
 * Слой надписей поверх кадра [frame] (координаты слоя, пиксели). Общий для фото и видео.
 * Один палец — перемещение, два — размер и поворот одновременно; изменения видны сразу, в историю попадает
 * одно действие по отпусканию. Короткое касание без движения — редактирование; касание пустого места — новая надпись.
 * При перетаскивании внизу появляется корзина: отпускание над ней удаляет надпись.
 */
@Composable
fun TextLayer(
    texts: List<TextItem>,
    frame: Rect,
    interactive: Boolean,
    onCommit: (List<TextItem>) -> Unit,
    onEdit: (Int) -> Unit,
    onCreate: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier,
    /** Текущее время видео (читается при отрисовке, без перекомпоновки на каждом кадре); null — фото. */
    time: (() -> Long)? = null,
    hiddenIndex: Int? = null,
    onSelect: (Int) -> Unit = {},
) {
    val view = LocalView.current
    val density = LocalDensity.current
    var draft by remember { mutableStateOf<Pair<Int, TextItem>?>(null) }
    var guides by remember { mutableStateOf(false to false) }
    var overTrash by remember { mutableStateOf(false) }
    val currentTexts by rememberUpdatedState(texts)
    val currentFrame by rememberUpdatedState(frame)
    val currentTime by rememberUpdatedState(time)
    val selectText by rememberUpdatedState(onSelect)
    val commit by rememberUpdatedState(onCommit)
    val edit by rememberUpdatedState(onEdit)
    val create by rememberUpdatedState(onCreate)
    val slopPx = with(density) { 14.dp.toPx() }
    val snapPx = with(density) { 6.dp.toPx() }
    val trashRadius = with(density) { 30.dp.toPx() }
    val trashMargin = with(density) { 20.dp.toPx() }

    fun shown(): List<TextItem> {
        val d = draft
        return currentTexts.mapIndexed { i, t -> if (d != null && d.first == i) d.second else t }
    }

    val gestures = if (!interactive) Modifier else Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val f = currentFrame
            val time = currentTime?.invoke()
            val list = currentTexts
            val hit = list.indices.reversed().firstOrNull { i ->
                val t = list[i]
                (time == null || t.visibleAt(time)) && TextRenderer.hit(t, f.width, f.height,
                    down.position.x - f.left, down.position.y - f.top, slopPx)
            }
            down.consume()
            if (hit != null) selectText(hit)
            var moved = 0f
            var slopPan = Offset.Zero
            var pastSlop = false
            var multi = false
            var cancelled = false
            var dx = 0f
            var dy = 0f
            var zoom = 1f
            var rotation = 0f
            var last = down.position
            var snapState = Triple(false, false, false)
            val start = hit?.let { list[it] }
            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2) multi = true
                val pan = event.calculatePan()
                val z = event.calculateZoom()
                val r = event.calculateRotation()
                var step = pan
                if (!pastSlop) {
                    slopPan += pan
                    moved += pan.getDistance()
                    if (moved > viewConfiguration.touchSlop || multi) {
                        pastSlop = true
                        // Надпись догоняет палец целиком, без «потерянного» порога касания.
                        step = slopPan
                    }
                }
                event.changes.firstOrNull { it.pressed }?.let { last = it.position }
                if (pastSlop && start != null && hit != null) {
                    dx += step.x / f.width
                    dy += step.y / f.height
                    zoom *= z
                    rotation += r
                    val raw = TextMath.transform(start, dx, dy, zoom, rotation)
                    val snapped = TextMath.snapCenter(raw, snapPx / f.width, snapPx / f.height)
                    val rot = TextMath.snapRotation(raw.rotationDeg)
                    val next = snapped.item.copy(rotationDeg = rot)
                    val nowSnap = Triple(snapped.centerX, snapped.centerY, rot != raw.rotationDeg)
                    if ((nowSnap.first && !snapState.first) || (nowSnap.second && !snapState.second) ||
                        (nowSnap.third && !snapState.third)) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    snapState = nowSnap
                    guides = snapped.centerX to snapped.centerY
                    draft = hit to next
                    val trash = Offset(size.width / 2f, size.height - trashMargin - trashRadius)
                    val over = (last - trash).getDistance() <= trashRadius * 1.6f
                    if (over && !overTrash) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    overTrash = over
                }
                if (event.changes.any { !it.pressed && it.previousPressed && it.isConsumed }) cancelled = true
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            val d = draft
            when {
                cancelled -> Unit
                hit == null && !pastSlop -> {
                    val x = (down.position.x - f.left) / f.width
                    val y = (down.position.y - f.top) / f.height
                    if (x in 0f..1f && y in 0f..1f) create(x, y)
                }
                hit != null && !pastSlop -> edit(hit)
                hit != null && d != null && overTrash -> commit(currentTexts.filterIndexed { i, _ -> i != hit })
                hit != null && d != null -> commit(currentTexts.toMutableList().also { it[hit] = d.second })
            }
            draft = null
            guides = false to false
            overTrash = false
        }
    }

    val shownDraft = draft?.second
    Box(modifier.fillMaxSize().then(gestures).semantics { textDraft = shownDraft }.testTag("text_layer")) {
        Canvas(Modifier.fillMaxSize()) {
            val all = shown()
            val timeMs = time?.invoke()
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                nc.clipRect(frame.left, frame.top, frame.right, frame.bottom)
                nc.translate(frame.left, frame.top)
                all.forEachIndexed { i, t ->
                    if (i == hiddenIndex) return@forEachIndexed
                    if (timeMs != null && !t.visibleAt(timeMs)) return@forEachIndexed
                    val dimmed = draft?.first == i && overTrash
                    TextRenderer.draw(nc, t, frame.width, frame.height, if (dimmed) 0.4f else 1f)
                }
                nc.restore()
            }
            // Тонкие направляющие центра — только пока надпись притянута.
            val (gx, gy) = guides
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
            if (gx) drawLine(Color(0xCCFFD54F), Offset(frame.center.x, frame.top), Offset(frame.center.x, frame.bottom), 1.dp.toPx(), pathEffect = dash)
            if (gy) drawLine(Color(0xCCFFD54F), Offset(frame.left, frame.center.y), Offset(frame.right, frame.center.y), 1.dp.toPx(), pathEffect = dash)
        }
        if (draft != null) {
            val scale = if (overTrash) 1.25f else 1f
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp)
                    .size((60 * scale).dp)
                    .background(if (overTrash) Color(0xE6D93025) else Color(0x99000000), CircleShape)
                    .border(1.dp, Color(0x66FFFFFF), CircleShape)
                    .testTag("text_trash"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Delete, "Удалить надпись", tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    }
}

/**
 * Ввод и оформление надписи прямо поверх кадра: курсор и клавиатура сразу, без отдельного окна.
 * Поле поднимается над клавиатурой, а само фото/видео под слоем не уменьшается.
 */
@Composable
fun TextEditOverlay(initial: TextItem, onDone: (TextItem) -> Unit) {
    var item by remember { mutableStateOf(initial) }
    // Курсор — в конце существующего текста, как в Instagram.
    var field by remember { mutableStateOf(TextFieldValue(initial.text, TextRange(initial.text.length))) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val done = {
        keyboard?.hide()
        onDone(item)
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    androidx.activity.compose.BackHandler { done() }
    Box(Modifier.fillMaxSize().testTag("text_editor")) {
        // Касание затемнённого фона вне поля и кнопок завершает ввод.
        Box(
            Modifier
                .matchParentSize()
                .background(Color(0x99000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { done() },
        )
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { item = item.copy(align = item.align.next()) }, modifier = Modifier.testTag("text_align")) {
                    Icon(
                        when (item.align) {
                            TextAlignment.LEFT -> Icons.Outlined.FormatAlignLeft
                            TextAlignment.CENTER -> Icons.Outlined.FormatAlignCenter
                            TextAlignment.RIGHT -> Icons.Outlined.FormatAlignRight
                        },
                        "Выравнивание",
                        tint = Color.White,
                    )
                }
                FillButton(item.fill) {
                    val fill = item.fill.next()
                    // Белый текст на белой заливке не виден: при включении белой заливки текст становится чёрным, и наоборот.
                    val color = when {
                        fill == TextFill.WHITE && item.color == 0xFFFFFFFF.toInt() -> 0xFF000000.toInt()
                        fill == TextFill.NONE && item.fill == TextFill.WHITE && item.color == 0xFF000000.toInt() -> 0xFFFFFFFF.toInt()
                        else -> item.color
                    }
                    item = item.copy(fill = fill, color = color)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = done, modifier = Modifier.testTag("text_done")) {
                    Text("Готово", color = Color.White, fontSize = 16.sp, maxLines = 1)
                }
            }
            FontRow(item.font) { item = item.copy(font = it) }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                val fillColor = when (item.fill) {
                    TextFill.NONE -> null
                    TextFill.BLACK -> Color.Black
                    TextFill.WHITE -> Color.White
                }
                BasicTextField(
                    value = field,
                    onValueChange = {
                        field = it
                        item = item.copy(text = it.text)
                    },
                    textStyle = TextStyle(
                        color = Color(item.color),
                        fontSize = 30.sp,
                        fontFamily = FontFamily(TextRenderer.typeface(item.font)),
                        textAlign = when (item.align) {
                            TextAlignment.LEFT -> TextAlign.Left
                            TextAlignment.CENTER -> TextAlign.Center
                            TextAlignment.RIGHT -> TextAlign.Right
                        },
                    ),
                    cursorBrush = SolidColor(GalleryColors.Accent),
                    onTextLayout = { layout = it },
                    modifier = Modifier
                        .widthIn(min = 40.dp)
                        .focusRequester(focus)
                        .drawBehind {
                            val l = layout ?: return@drawBehind
                            val c = fillColor ?: return@drawBehind
                            val padH = 30.sp.toPx() * 0.32f
                            val padV = 30.sp.toPx() * 0.14f
                            val radius = 30.sp.toPx() * 0.22f
                            for (i in 0 until l.lineCount) {
                                val left = l.getLineLeft(i)
                                val right = l.getLineRight(i)
                                if (right - left < 1f) continue
                                val top = l.getLineTop(i) - if (i == 0) padV else 0f
                                val bottom = l.getLineBottom(i) + if (i == l.lineCount - 1) padV else 0f
                                drawRoundRect(c, Offset(left - padH, top), Size(right - left + 2 * padH, bottom - top), CornerRadius(radius))
                            }
                        }
                        .testTag("text_input"),
                )
            }
            ColorSwatches(item.color, { item = item.copy(color = it) }, EditorPalette + extraTextColors)
        }
    }
}

private val extraTextColors = listOf(0xFF9E9E9E.toInt(), 0xFF00BCD4.toInt(), 0xFFFF7043.toInt(), 0xFF795548.toInt())

@Composable
private fun FillButton(fill: TextFill, onClick: () -> Unit) {
    val (bg, fg) = when (fill) {
        TextFill.NONE -> Color.Transparent to Color.White
        TextFill.BLACK -> Color.Black to Color.White
        TextFill.WHITE -> Color.White to Color.Black
    }
    val label = when (fill) {
        TextFill.NONE -> "Заливка: нет"
        TextFill.BLACK -> "Заливка: чёрная"
        TextFill.WHITE -> "Заливка: белая"
    }
    Box(
        Modifier
            .padding(horizontal = 4.dp)
            .size(40.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
            .testTag("text_fill"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .background(bg, RoundedCornerShape(6.dp))
                .border(1.5.dp, Color.White, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("A", color = fg, fontSize = 16.sp, maxLines = 1) }
    }
}

@Composable
private fun FontRow(selected: TextFont, onSelect: (TextFont) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextFont.entries.forEach { font ->
            val isSelected = font == selected
            Box(
                Modifier
                    .background(if (isSelected) Color.White else Color(0x66000000), RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0x88FFFFFF), RoundedCornerShape(16.dp))
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(font) }
                    .padding(PaddingValues(horizontal = 14.dp, vertical = 6.dp))
                    .testTag("text_font_${font.name}"),
            ) {
                Text(
                    font.label,
                    color = if (isSelected) Color.Black else Color.White,
                    fontFamily = FontFamily(TextRenderer.typeface(font)),
                    fontSize = 15.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** Новая надпись: стиль последней, положение — в точке касания или в центре кадра. */
fun newTextItem(previous: TextItem?, x: Float = 0.5f, y: Float = 0.5f, startMs: Long = 0L, endMs: Long = Long.MAX_VALUE) = TextItem(
    text = "",
    x = x,
    y = y,
    size = previous?.size ?: TextItem.DEFAULT_SIZE,
    color = previous?.color ?: 0xFFFFFFFF.toInt(),
    fill = previous?.fill ?: TextFill.NONE,
    align = previous?.align ?: TextAlignment.CENTER,
    font = previous?.font ?: TextFont.BOLD,
    startMs = startMs,
    endMs = endMs,
)
