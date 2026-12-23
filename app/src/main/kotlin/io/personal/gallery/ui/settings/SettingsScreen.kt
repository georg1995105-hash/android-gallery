package io.personal.gallery.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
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
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionTitle("Удобство")
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                SettingsTile(Modifier.weight(1f).fillMaxHeight()) {
                    Column(Modifier.fillMaxWidth().toggleable(value=homeHold,role=Role.Switch,
                        onValueChange=container.settings::setHoldPreviewHome).testTag("home_hold_switch")) {
                        Text("Предпросмотр",color=GalleryColors.PrimaryText,fontSize=15.sp)
                        Text(if(homeHold) "Везде: удерживайте левый край. Остальная часть выбирает файлы." else
                            "Удержание выбирает файлы.",color=GalleryColors.SecondaryText,fontSize=12.sp,
                            modifier=Modifier.padding(top=6.dp))
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                            Switch(checked=homeHold,onCheckedChange=null)
                        }
                    }
                }
                SettingsTile(Modifier.weight(1f).fillMaxHeight()) { FaceGroupingControl() }
            }
            SectionTitle("Доступ")
            SettingsTile(Modifier.fillMaxWidth()) { MediaManagementControl() }
            SectionTitle("Данные")
            SettingsTile(Modifier.fillMaxWidth()) { LocalDataBackupControls() }

            SectionTitle("О приложении")
            SettingsTile(Modifier.fillMaxWidth()) {
                GalleryUpdateControl()
                Text("Галерея ${BuildConfig.VERSION_NAME}",color=GalleryColors.SecondaryText,fontSize=13.sp)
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
        modifier = Modifier.padding(top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsTile(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier, shape = RoundedCornerShape(18.dp), color = androidx.compose.ui.graphics.Color.Transparent) {
        Column(Modifier.fillMaxWidth().background(GalleryColors.Glass)
            .border(.5.dp,GalleryColors.GlassEdge,RoundedCornerShape(18.dp)).padding(14.dp),content=content)
    }
}
