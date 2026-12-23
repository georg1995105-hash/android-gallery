package io.personal.gallery.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.personal.gallery.ui.theme.GalleryColors

private val ActionShape = RoundedCornerShape(10.dp)
private val ShareSurface = Brush.linearGradient(listOf(Color(0xFF49596C), Color(0xFF303A49)))
private val TrashSurface = Brush.linearGradient(listOf(Color(0xFF59434C), Color(0xFF382F39)))

data class SelectionAction(
    val icon: ImageVector,
    val label: String,
    val tag: String,
    val enabled: Boolean = true,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

/** One contextual toolbar shared by gallery, folders, search, favourites and cleanup.
 * The safe end inset preserves system back; the rest of the grid remains interactive. */
@Composable
fun BoxScope.SelectionActionRail(actions: List<SelectionAction>) {
    if (actions.isEmpty()) return
    Column(
        Modifier.align(BiasAlignment(horizontalBias = 1f, verticalBias = .10f))
            .windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))
            .padding(end = 32.dp, top = 6.dp, bottom = 6.dp)
            .verticalScroll(rememberScrollState())
            .testTag("selection_action_rail"),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        actions.forEach { action ->
            Box(
                modifier = Modifier.size(54.dp).clip(ActionShape)
                    .clickable(enabled = action.enabled, role = Role.Button, onClick = action.onClick)
                    .testTag(action.tag),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(46.dp).clip(ActionShape)
                        .background(if (action.danger) TrashSurface else ShareSurface)
                        .border(1.dp, Color(0xFF78818E), ActionShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(action.icon, action.label, tint = when {
                        !action.enabled -> GalleryColors.MutedText
                        action.danger -> Color(0xFFFFB1AB)
                        else -> Color.White
                    }, modifier = Modifier.size(28.dp))
                }
            }
        }
    }
}
