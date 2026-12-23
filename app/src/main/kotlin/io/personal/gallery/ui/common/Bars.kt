package io.personal.gallery.ui.common

import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.matteBento
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.gallery.ui.nav.Tab
import io.personal.gallery.ui.theme.GalleryColors

data class MenuAction(val title: String, val tag: String, val onClick: () -> Unit)

/** Верхняя строка раздела: заголовок и меню ⋮. Без поиска (ТЗ C). */
@Composable
fun TitleBar(
    title: String,
    icon: ImageVector? = null,
    onBack: (() -> Unit)? = null,
    menu: List<MenuAction> = emptyList(),
    onSettings: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(GalleryColors.Background)
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = GalleryColors.PrimaryText)
            }
        } else {
            Spacer(Modifier.width(12.dp))
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = GalleryColors.Accent, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
            }
        }
        Text(
            text = title,
            color = GalleryColors.PrimaryText,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-.5).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
        if (menu.isNotEmpty()) OverflowMenu(menu)
        onSettings?.let { BarAction(Icons.Outlined.Settings, "Настройки", "open_settings", onClick = it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverflowMenu(items: List<MenuAction>, tint: Color = GalleryColors.PrimaryText) {
    if (items.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.testTag("menu")) {
        Icon(Icons.Filled.MoreVert, contentDescription = "Ещё", tint = tint)
    }
    if (open) {
        GallerySheet(onDismissRequest = { open = false }) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    .testTag("overflow_actions"),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    "Действия",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                )
                items.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.title, style = MaterialTheme.typography.bodyLarge) },
                        leadingIcon = {
                            val icon = when {
                                action.tag == "menu_grid" -> Icons.Outlined.GridView
                                action.tag.startsWith("sort_") || action.tag.startsWith("folder_sort") -> Icons.Outlined.Sort
                                action.tag == "viewer_menu_info" -> Icons.Outlined.Info
                                action.tag == "viewer_menu_tracks" -> Icons.Outlined.QueueMusic
                                else -> Icons.Outlined.MoreHoriz
                            }
                            Icon(icon, contentDescription = null, tint = GalleryColors.SecondaryText)
                        },
                        onClick = {
                            open = false
                            action.onClick()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .matteBento(MatteBento.recessed, RoundedCornerShape(13.dp)).testTag(action.tag),
                    )
                }
            }
        }
    }
}

/** Compact selected count and direct secondary actions; primary share/trash float in the grid. */
@Composable
fun SelectionBar(count: Int, onClose: () -> Unit, secondaryActions: List<SelectionAction> = emptyList()) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(GalleryColors.Background)
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, modifier = Modifier.testTag("selection_close")) {
            Icon(Icons.Filled.Close, contentDescription = "Отменить выбор", tint = GalleryColors.PrimaryText)
        }
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                text = "Выбрано: $count",
                color = GalleryColors.PrimaryText,
                fontSize = 19.sp,
                modifier = Modifier.testTag("selection_count"),
            )
        }
        secondaryActions.forEach { action ->
            BarAction(action.icon, action.label, action.tag, action.enabled, action.onClick)
        }
    }
}

@Composable
fun BarAction(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(icon, contentDescription = label, tint = if (enabled) GalleryColors.PrimaryText else GalleryColors.MutedText)
    }
}

private fun Tab.icon(selected: Boolean): ImageVector = when (this) {
    Tab.PHOTOS -> if (selected) Icons.Filled.PhotoLibrary else Icons.Outlined.PhotoLibrary
    Tab.FOLDERS -> if (selected) Icons.Filled.Folder else Icons.Outlined.Folder
    Tab.FAVORITES -> if (selected) Icons.Filled.Star else Icons.Outlined.StarOutline
    Tab.TRASH -> if (selected) Icons.Filled.Delete else Icons.Outlined.Delete
}

/** Ровно четыре постоянные вкладки — на телефоне и планшете одинаково. */
@Composable
fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center) {
        // Preserve the approved floating geometry and ink, but draw one
        // static plate like the pre-redesign bar. No separate blurred/shadow
        // graphics layer is allocated during the first visible frame.
        // Paint shape/ink/edge directly: no clipping graphics layer either.
        Box(Modifier.widthIn(max = 620.dp).fillMaxWidth()
            .background(MatteBento.floating.base, MatteBento.navigationRadius)
            .background(MatteBento.floating.fill, MatteBento.navigationRadius)
            .border(.75.dp, MatteBento.floating.edge, MatteBento.navigationRadius)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=3.dp).testTag("bottom_bar"),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                Tab.entries.forEach { tab ->
                    val selected = tab == current
                    val color by androidx.compose.animation.animateColorAsState(
                        if (selected) GalleryColors.Accent else GalleryColors.SecondaryText,
                        animationSpec=androidx.compose.animation.core.tween(120),label="navigationColor")
                    val emphasis by androidx.compose.animation.core.animateFloatAsState(
                        if(selected) 1f else 0f, animationSpec=androidx.compose.animation.core.tween(135), label="navigationSelection")
                    Column(
                        Modifier.weight(1f).heightIn(min=53.dp).clip(RoundedCornerShape(20.dp))
                            .background(GalleryColors.Accent.copy(alpha=.09f*emphasis))
                            .selectable(selected=selected, role=Role.Tab,onClick={ onSelect(tab) })
                            .semantics { contentDescription=tab.title }.testTag("tab_${tab.name.lowercase()}")
                            .padding(vertical=4.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.Center,
                    ) {
                        Icon(tab.icon(selected), contentDescription=null,tint=color, modifier=Modifier.size(22.dp))
                        Spacer(Modifier.height(3.dp))
                        Text(tab.title,color=color,fontSize=11.sp,fontWeight=if(selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        Box(Modifier.padding(top=3.dp).size(12.dp,2.dp)
                            .background(GalleryColors.Accent.copy(alpha=emphasis),RoundedCornerShape(1.dp)))
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = GalleryColors.MutedText, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text(title, color = GalleryColors.PrimaryText, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(text, color = GalleryColors.SecondaryText, fontSize = 14.sp, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}
