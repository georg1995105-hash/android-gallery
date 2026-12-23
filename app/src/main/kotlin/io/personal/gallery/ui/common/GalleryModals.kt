package io.personal.gallery.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.personal.gallery.ui.theme.GalleryColors

// Slightly opaque matte gradient: readable over media without an expensive live blur.
private val ModalBase = Color(0xFF353D48)
private val ModalGlass = Brush.linearGradient(listOf(
    Color(0xFF353D48), Color(0xFF303238), Color(0xFF36333D),
))

/** Shared system-sized Material dialog, retaining native focus/back/semantics and all
 * callers' original confirmation/cancellation handlers. */
@Composable
fun GalleryDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(24.dp)
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        title = title,
        text = text,
        modifier = modifier.clip(shape).background(ModalGlass)
            .border(.5.dp, GalleryColors.GlassEdge, shape),
        shape = shape,
        containerColor = Color.Transparent,
        titleContentColor = GalleryColors.PrimaryText,
        textContentColor = GalleryColors.SecondaryText,
        tonalElevation = 0.dp,
    )
}

/** All app sheets share geometry and material; drag/swipe, accessibility, inset
 * handling and the system animation duration remain those of Material3. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GallerySheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // Material applies sheet positioning after the caller modifier. Clipping
        // that outer layer would hide the translated rows on short sheets.
        shape = shape,
        containerColor = ModalBase,
        contentColor = GalleryColors.PrimaryText,
        tonalElevation = 0.dp,
    ) {
        // Paint inside the moving sheet. Keep Material’s handle, gesture semantics,
        // native content insets and wrap-content measurement intact.
        Column(Modifier.fillMaxWidth().background(ModalGlass), content = content)
    }
}
