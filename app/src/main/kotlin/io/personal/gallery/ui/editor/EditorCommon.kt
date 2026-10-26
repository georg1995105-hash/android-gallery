package io.personal.gallery.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.ui.theme.GalleryColors

/** Палитра для набросков и текста. */
val EditorPalette: List<Int> = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE53935.toInt(), 0xFFFFB300.toInt(),
    0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFFF06292.toInt(),
)

private val paletteNames = listOf("Белый", "Чёрный", "Красный", "Жёлтый", "Зелёный", "Синий", "Фиолетовый", "Розовый")

/** Верхняя строка редактора: «Отмена» слева, «Сохранить» справа. Панель не скрывается автоматически. */
@Composable
fun EditorTopBar(onCancel: () -> Unit, onSave: () -> Unit, saveEnabled: Boolean, actions: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(GalleryColors.Background)
            .statusBarsPadding()
            .height(56.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onCancel, modifier = Modifier.testTag("editor_cancel")) {
            Text("Отмена", color = GalleryColors.PrimaryText)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            actions()
        }
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.AccentStrong, contentColor = Color.White),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.testTag("editor_save"),
        ) { Text("Сохранить") }
    }
}

/** Нижние вкладки инструментов редактора. */
@Composable
fun <T> ToolTabs(items: List<T>, current: T, label: (T) -> String, icon: (T) -> ImageVector, onSelect: (T) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(GalleryColors.Navigation)
            .heightIn(min = 64.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            val selected = item == current
            val color = if (selected) GalleryColors.Accent else GalleryColors.SecondaryText
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = 64.dp)
                    .selectable(selected = selected, role = Role.Tab) { onSelect(item) }
                    .semantics { contentDescription = label(item) }
                    .testTag("tool_${label(item)}"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(icon(item), contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
                Spacer(Modifier.height(4.dp))
                Text(label(item), color = color, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

@Composable
fun <T> ChipRow(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            FilterChip(
                selected = item == selected,
                onClick = { onSelect(item) },
                label = { Text(label(item)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = GalleryColors.Accent,
                    selectedLabelColor = GalleryColors.Background,
                    labelColor = GalleryColors.PrimaryText,
                ),
            )
        }
    }
}

@Composable
fun ColorSwatches(selected: Int, onSelect: (Int) -> Unit, colors: List<Int> = EditorPalette) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        colors.forEachIndexed { i, c ->
            val isSelected = c == selected
            Box(
                Modifier
                    .size(36.dp)
                    .background(Color(c), CircleShape)
                    .border(if (isSelected) 3.dp else 1.dp, if (isSelected) GalleryColors.Accent else GalleryColors.Divider, CircleShape)
                    .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(c) }
                    .semantics { contentDescription = paletteNames.getOrElse(i) { "Цвет" } },
            )
        }
    }
}

/**
 * Ползунок редакторов: круглый маркер и сплошная дорожка — без вертикальной черты, разрыва у маркера
 * и точек-ограничителей стандартного Material 3.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        thumb = { SliderDot() },
        track = { state ->
            val span = (state.valueRange.endInclusive - state.valueRange.start).takeIf { it > 0f } ?: 1f
            SliderLine(0f, ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f))
        },
    )
}

/** Двойной ползунок (обрезка видео) в том же виде, что [EditorSlider]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
) {
    RangeSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = valueRange,
        startThumb = { SliderDot() },
        endThumb = { SliderDot() },
        track = { state ->
            val start = state.valueRange.start
            val span = (state.valueRange.endInclusive - start).takeIf { it > 0f } ?: 1f
            SliderLine(
                ((state.activeRangeStart - start) / span).coerceIn(0f, 1f),
                ((state.activeRangeEnd - start) / span).coerceIn(0f, 1f),
            )
        },
    )
}

@Composable
private fun SliderDot() {
    Box(Modifier.size(20.dp).background(GalleryColors.Accent, CircleShape))
}

/** Дорожка: неактивная часть приглушена, выбранный отрезок [from]..[to] (доли ширины) — акцентный. */
@Composable
private fun SliderLine(from: Float, to: Float) {
    Canvas(Modifier.fillMaxWidth().height(4.dp)) {
        val y = size.height / 2
        val w = size.height
        drawLine(GalleryColors.MutedText.copy(alpha = .45f), Offset(0f, y), Offset(size.width, y), w, StrokeCap.Round)
        if (to > from) drawLine(GalleryColors.Accent, Offset(size.width * from, y), Offset(size.width * to, y), w, StrokeCap.Round)
    }
}
