package io.personal.gallery.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.BuildConfig
import io.personal.gallery.core.GridProfile
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.gallery.currentGridProfile
import io.personal.gallery.ui.theme.GalleryColors

private fun GridProfile.title(): String = when (this) {
    GridProfile.PHONE_PORTRAIT -> "Телефон, вертикально"
    GridProfile.PHONE_LANDSCAPE -> "Телефон, горизонтально"
    GridProfile.TABLET_PORTRAIT -> "Планшет, вертикально"
    GridProfile.TABLET_LANDSCAPE -> "Планшет, горизонтально"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenDiagnostics: () -> Unit) {
    val container = LocalAppContainer.current
    val homeHold by container.settings.holdPreviewHome.collectAsStateWithLifecycle()
    val columns by container.settings.columns.collectAsStateWithLifecycle()
    val currentProfile = currentGridProfile()
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(GalleryColors.Background).testTag("settings")) {
        TitleBar(title = "Настройки", onBack = onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionTitle("Жесты")
            SettingsTile(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().toggleable(value = homeHold, role = Role.Switch,
                    onValueChange = container.settings::setHoldPreviewHome)
                    .testTag("home_hold_switch"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text("Предпросмотр на главной", color = GalleryColors.PrimaryText, fontSize = 16.sp)
                        Text(if (homeHold) "Удерживайте миниатюру. Сдвиг в сторону включает выбор." else
                            "Удерживайте миниатюру, чтобы выбрать файлы.", color = GalleryColors.SecondaryText, fontSize = 13.sp)
                    }
                    Switch(checked = homeHold, onCheckedChange = null)
                }
            }
            SectionTitle("Сетка фотографий")
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val two = maxWidth >= 304.dp && LocalDensity.current.fontScale <= 1.3f
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GridProfile.entries.chunked(if (two) 2 else 1).forEach { profiles ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            profiles.forEach { profile ->
                                val value = columns[profile] ?: profile.default
                                SettingsTile(Modifier.weight(1f)) {
                                    val phone = profile == GridProfile.PHONE_PORTRAIT || profile == GridProfile.PHONE_LANDSCAPE
                                    Text(if (phone) "Телефон" else "Планшет", color=GalleryColors.PrimaryText,
                                        fontSize=15.sp, fontWeight=FontWeight.Medium)
                                    Text(if (profile == GridProfile.PHONE_PORTRAIT || profile == GridProfile.TABLET_PORTRAIT)
                                        "Вертикально" else "Горизонтально",
                                        color=if (profile == currentProfile) GalleryColors.Accent else GalleryColors.SecondaryText,
                                        fontSize=13.sp)
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                                        (profile.min..profile.max).forEach { n ->
                                            val checked = n == value
                                            Box(Modifier.size(48.dp)
                                                .selectable(selected=checked, role=Role.RadioButton) { container.settings.setColumns(profile,n) }
                                                .testTag("columns_${profile.name}_$n"), contentAlignment=Alignment.Center) {
                                                Box(Modifier.size(34.dp).background(if (checked) GalleryColors.Accent else GalleryColors.Surface, CircleShape),
                                                    contentAlignment=Alignment.Center) {
                                                    Text("$n", color=if (checked) GalleryColors.Background else GalleryColors.PrimaryText,
                                                        fontWeight=if (checked) FontWeight.Bold else FontWeight.Normal)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SectionTitle("Ластик")
            SettingsTile(Modifier.fillMaxWidth()) { CloudEraserSettings() }

            SectionTitle("Резервная копия локальных данных")
            SettingsTile(Modifier.fillMaxWidth()) { LocalDataBackupControls() }

            SectionTitle("Дополнительно")
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenDiagnostics)
                    .padding(vertical = 14.dp)
                    .testTag("open_diagnostics"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Диагностика", color = GalleryColors.PrimaryText, fontSize = 15.sp)
                    Text(
                        "Версия Android, экран, память, кодеки, проверка системной корзины",
                        color = GalleryColors.SecondaryText,
                        fontSize = 13.sp,
                    )
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = GalleryColors.MutedText)
            }

            SectionTitle("О приложении")
            GalleryUpdateControl()
            Text("Галерея ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = GalleryColors.PrimaryText, fontSize = 15.sp)
            Text(
                (if (BuildConfig.PERSONAL_SIGNING) "Личная подпись владельца. " else "Тестовая сборка с тестовой подписью. ") +
                    "Работает без интернета: фото и видео не покидают устройство.",
                color = GalleryColors.SecondaryText,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 24.dp),
            )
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
        modifier = Modifier.padding(top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsTile(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = GalleryColors.SurfaceElevated) {
        Column(Modifier.fillMaxWidth().padding(12.dp), content = content)
    }
}
