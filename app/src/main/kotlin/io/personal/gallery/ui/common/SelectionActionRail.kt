package io.personal.gallery.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.personal.gallery.ui.theme.GalleryColors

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
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .verticalScroll(rememberScrollState())
            .testTag("selection_action_rail"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        actions.forEach { action ->
            IconButton(
                onClick = action.onClick,
                enabled = action.enabled,
                modifier = Modifier.size(48.dp).testTag(action.tag),
            ) {
                Box(
                    Modifier.size(42.dp).clip(CircleShape)
                        .background(GalleryColors.Glass)
                        .border(.5.dp, GalleryColors.GlassEdge, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(action.icon, action.label, tint = when {
                        !action.enabled -> GalleryColors.MutedText
                        action.danger -> GalleryColors.Danger
                        else -> GalleryColors.PrimaryText
                    }, modifier = Modifier.size(23.dp))
                }
            }
        }
    }
}
