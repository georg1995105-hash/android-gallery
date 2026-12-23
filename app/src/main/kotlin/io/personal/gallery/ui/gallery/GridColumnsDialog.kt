package io.personal.gallery.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.GridProfile
import io.personal.gallery.ui.theme.GalleryColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GridColumnsDialog(profile: GridProfile, columns: Int, choose: (Int) -> Unit, close: () -> Unit) {
    AlertDialog(
        modifier = Modifier.testTag("grid_columns_dialog"),
        onDismissRequest = close,
        title = { Text("Столбцы сетки", color = GalleryColors.PrimaryText) },
        text = {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (n in profile.min..profile.max) {
                    val active = n == columns
                    Box(
                        Modifier.size(48.dp)
                            .background(if (active) GalleryColors.Accent else GalleryColors.Surface, CircleShape)
                            .selectable(selected = active, role = Role.RadioButton) { choose(n) }
                            .testTag("columns_${profile.name}_$n"),
                        contentAlignment = Alignment.Center,
                    ) { Text("$n", color = if (active) GalleryColors.Background else GalleryColors.PrimaryText) }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } },
        containerColor = GalleryColors.SurfaceElevated,
    )
}
