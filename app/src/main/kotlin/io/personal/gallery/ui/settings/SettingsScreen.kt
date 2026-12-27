package io.personal.gallery.ui.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import io.personal.gallery.ui.theme.MatteBento
import io.personal.gallery.ui.theme.BentoInk
import io.personal.gallery.ui.theme.BentoPair
import io.personal.gallery.ui.theme.matteBento
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import io.personal.gallery.ui.common.GalleryDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.BuildConfig
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.theme.GalleryColors

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val homeHold by container.settings.holdPreviewHome.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(GalleryColors.Background).testTag("settings")) {
        TitleBar(title = "Настройки", onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max=1000.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 11.dp, vertical = 3.dp),
        ) {
            SectionTitle("Удобство")
            BentoPair(280.dp, first = { tile ->
                SettingsTile(tile, MatteBento.frost) {
                    Row(Modifier.fillMaxWidth().toggleable(value = homeHold, role = Role.Switch,
                        onValueChange = container.settings::setHoldPreviewHome).testTag("home_hold_switch"),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Предпросмотр", color = GalleryColors.PrimaryText, fontSize=15.sp, fontWeight=FontWeight.Medium)
                            Text(if(homeHold) "Верхняя половина: выбор. Нижняя: просмотр." else "Удержание выбирает файлы.",
                                color=GalleryColors.SecondaryText,fontSize=12.sp,modifier=Modifier.padding(top=4.dp))
                        }
                        Switch(checked=homeHold,onCheckedChange=null)
                    }
                }
            }, second = { tile ->
                SettingsTile(tile, MatteBento.dusk) { FaceGroupingControl() }
            })
            ViewerOrderSetting()
            SectionTitle("Доступ и данные")
            BentoPair(280.dp, first = { tile ->
                SettingsTile(tile, MatteBento.paper) { MediaManagementControl() }
            }, second = { tile ->
                SettingsTile(tile) {
                    Text("Резервная копия",color=GalleryColors.PrimaryText,fontSize=15.sp,fontWeight=FontWeight.Medium,
                        modifier=Modifier.padding(bottom=4.dp))
                    LocalDataBackupControls()
                }
            })

            SectionTitle("О приложении")
            SettingsTile(Modifier.fillMaxWidth()) {
                GalleryUpdateControl()
                Text("Галерея ${BuildConfig.VERSION_NAME}",color=GalleryColors.SecondaryText,fontSize=13.sp)
            }

        }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = GalleryColors.Accent,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 3.dp, top = 13.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsTile(modifier: Modifier, ink: BentoInk = MatteBento.graphite, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.heightIn(min = 76.dp).matteBento(ink).padding(12.dp), content = content)
}

@Composable
private fun ViewerOrderSetting() {
    val settings = LocalAppContainer.current.settings
    val current by settings.viewerTools.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.testTag("viewer_order_setting")) {
        Text("Порядок кнопок просмотра", color = GalleryColors.PrimaryText)
    }
    if (!open) return
    var draft by remember { mutableStateOf(current) }
    fun move(index: Int, by: Int) {
        val next = index + by
        if (next in draft.indices) draft = draft.toMutableList().apply { add(next, removeAt(index)) }
    }
    GalleryDialog(
        onDismissRequest = { open = false },
        title = { Text("Порядок кнопок") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                draft.forEachIndexed { index, tool ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tool.label, modifier = Modifier.weight(1f))
                        IconButton({ move(index, -1) }, enabled = index > 0) {
                            Icon(Icons.Filled.KeyboardArrowUp, "Переместить левее: \${tool.label}")
                        }
                        IconButton({ move(index, 1) }, enabled = index < draft.lastIndex) {
                            Icon(Icons.Filled.KeyboardArrowDown, "Переместить правее: \${tool.label}")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ settings.setViewerTools(draft); open = false }) { Text("Готово") } },
        dismissButton = { TextButton({ open = false }) { Text("Отмена") } },
    )
}
