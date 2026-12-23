package io.personal.gallery.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import io.personal.gallery.ui.theme.MatteBento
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.personal.gallery.ui.theme.GalleryColors

// Slightly opaque matte gradient: readable over media without an expensive live blur.
private val ModalBase = MatteBento.graphite.base
private val ModalGlass = MatteBento.graphite.fill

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
            .border(1.dp, MatteBento.graphite.edge, shape),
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
        modifier = Modifier.semantics { dismiss { onDismissRequest(); true } },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // Material applies sheet positioning after the caller modifier. Clipping
        // that outer layer would hide the translated rows on short sheets.
        shape = shape,
        containerColor = ModalBase,
        contentColor = GalleryColors.PrimaryText,
        tonalElevation = 0.dp,
        // One surface, no redundant frame or handle band. The existing Material
        // inset and swipe/back/outside dismissal behaviour is retained.
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = content)
    }
}
