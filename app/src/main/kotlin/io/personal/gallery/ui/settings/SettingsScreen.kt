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

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenDiagnostics: () -> Unit) {
    val container = LocalAppContainer.current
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
            SectionTitle("Размер сетки (колонок)")
            Text(
                "Также меняется щипком двумя пальцами в сетке. Для каждой ориентации и типа устройства — своё значение.",
                color = GalleryColors.SecondaryText,
                fontSize = 13.sp,
            )
            GridProfile.entries.forEach { profile ->
                val value = columns[profile] ?: profile.default
                Text(
                    profile.title() + if (profile == currentProfile) " — сейчас" else "",
                    color = GalleryColors.PrimaryText,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (profile.min..profile.max).forEach { n ->
                        val selected = n == value
                        Box(
                            Modifier
                                .size(48.dp)
                                .background(if (selected) GalleryColors.Accent else GalleryColors.SurfaceElevated, CircleShape)
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    container.settings.setColumns(profile, n)
                                }
                                .testTag("columns_${profile.name}_$n"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "$n",
                                color = if (selected) GalleryColors.Background else GalleryColors.PrimaryText,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }

            SectionTitle("Устройство")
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

            SectionTitle("Ластик")
            CloudEraserSettings()

            SectionTitle("Резервная копия локальных данных")
            LocalDataBackupControls()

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
