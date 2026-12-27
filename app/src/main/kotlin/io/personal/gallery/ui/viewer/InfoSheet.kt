package io.personal.gallery.ui.viewer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.personal.gallery.ui.common.GalleryDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import io.personal.gallery.ui.common.GallerySheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import io.personal.gallery.core.DateSource
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.data.Permissions
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalMediaOps
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

private data class ExifSummary(
    val camera: String?,
    val shot: String?,
    val latLon: DoubleArray?,
    val locationRestricted: Boolean,
)

/** «Сведения»: имя, точная дата и время ЧЧ:ММ, размеры, формат, вес, путь, камера и координаты (если разрешено). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InfoSheet(item: MediaItem, onTracks: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val ops = LocalMediaOps.current
    val zone = remember { ZoneId.systemDefault() }
    var exif by remember(item.id) { mutableStateOf<ExifSummary?>(null) }
    LaunchedEffect(item.id) {
        if (!item.isVideo) exif = withContext(Dispatchers.IO) { readExif(context, item) }
    }

    GallerySheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("info_sheet"),
        ) {
            Text("Сведения", color = GalleryColors.PrimaryText, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (onTracks != null) {
                TextButton(onClick = onTracks, modifier = Modifier.testTag("viewer_menu_tracks")) {
                    Text("Звуковые дорожки и субтитры")
                }
            }
            InfoRow("Имя", item.displayName)
            InfoRow("Дата", "${RuFormats.longDate(item.sortTimeMs, zone)}, ${RuFormats.time(item.sortTimeMs, zone)}")
            when (item.dateSource) {
                DateSource.TAKEN -> Unit
                DateSource.MODIFIED -> Note("Дата съёмки неизвестна — показана дата изменения файла.")
                DateSource.ADDED -> Note("Дата съёмки неизвестна — показана дата добавления файла.")
            }
            val w = item.displayWidth
            val h = item.displayHeight
            if (w > 0 && h > 0) {
                val mp = w.toLong() * h / 1_000_000.0
                val mpText = if (mp >= 1) " · ${String.format(Locale.ROOT, "%.1f", mp).replace('.', ',')} МП" else ""
                InfoRow("Разрешение", "$w × $h$mpText")
            }
            InfoRow("Размер", RuFormats.size(item.sizeBytes))
            InfoRow("Формат", item.mimeType ?: "неизвестен")
            if (item.isVideo && item.durationMs > 0) InfoRow("Длительность", RuFormats.duration(item.durationMs))
            item.relativePath?.let { InfoRow("Папка", "/" + it.trimEnd('/')) }
            exif?.camera?.let { InfoRow("Камера", it) }
            exif?.shot?.let { InfoRow("Съёмка", it) }
            exif?.latLon?.let { latLon ->
                val lat = String.format(Locale.ROOT, "%.5f", latLon[0])
                val lon = String.format(Locale.ROOT, "%.5f", latLon[1])
                InfoRow("Координаты", "$lat, $lon")
                TextButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")))
                    } catch (_: ActivityNotFoundException) {
                        ops.message("Нет приложения карт")
                    }
                }) { Text("Открыть в картах") }
            }
            if (exif?.locationRestricted == true) {
                Note("Координаты скрыты: нет разрешения на доступ к местоположению в медиафайлах.")
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(label, color = GalleryColors.MutedText, fontSize = 12.sp)
        Text(value, color = GalleryColors.PrimaryText, fontSize = 15.sp)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
}

private fun readExif(context: Context, item: MediaItem): ExifSummary? {
    val uri = MediaStoreSource.uriOf(item)
    val resolver = context.contentResolver
    val hasLocation = Permissions.hasLocationAccess(context)
    val stream = (if (hasLocation) runCatching { resolver.openInputStream(MediaStore.setRequireOriginal(uri)) }.getOrNull() else null)
        ?: runCatching { resolver.openInputStream(uri) }.getOrNull()
        ?: return null
    return stream.use { input ->
        val exif = runCatching { ExifInterface(input) }.getOrNull() ?: return@use null
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        val camera = when {
            model.isNullOrEmpty() -> make?.takeIf { it.isNotEmpty() }
            make.isNullOrEmpty() || model.startsWith(make, ignoreCase = true) -> model
            else -> "$make $model"
        }
        val parts = mutableListOf<String>()
        exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { parts += "${it.roundToInt()} мм" }
        exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let {
            parts += "f/" + String.format(Locale.ROOT, "%.1f", it).removeSuffix(".0")
        }
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let {
            parts += if (it < 1) "1/${(1 / it).roundToInt()} с" else "${String.format(Locale.ROOT, "%.1f", it).removeSuffix(".0")} с"
        }
        exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }?.let { parts += "ISO $it" }
        ExifSummary(
            camera = camera,
            shot = parts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            latLon = exif.latLong,
            locationRestricted = !hasLocation,
        )
    }
}

/** Выбор звуковой дорожки и субтитров, если в файле их несколько. */
@Composable
fun TracksDialog(player: Player, onDismiss: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    val tracks = remember(version) { player.currentTracks }
    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

    GalleryDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } },
        title = { Text("Дорожки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Звук", color = GalleryColors.MutedText, fontSize = 12.sp)
                if (audio.isEmpty()) Text("Нет звуковых дорожек", color = GalleryColors.SecondaryText)
                var audioIndex = 0
                audio.forEach { group ->
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        audioIndex++
                        val f = group.getTrackFormat(i)
                        TrackRow(f.label ?: f.language ?: "Дорожка $audioIndex", group.isTrackSelected(i)) {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                .build()
                            version++
                        }
                    }
                }
                Text("Субтитры", color = GalleryColors.MutedText, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                if (text.isEmpty()) {
                    Text("Нет субтитров", color = GalleryColors.SecondaryText)
                } else {
                    TrackRow("Выключены", textDisabled) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        version++
                    }
                    var textIndex = 0
                    text.forEach { group ->
                        for (i in 0 until group.length) {
                            if (!group.isTrackSupported(i)) continue
                            textIndex++
                            val f = group.getTrackFormat(i)
                            TrackRow(f.label ?: f.language ?: "Субтитры $textIndex", !textDisabled && group.isTrackSelected(i)) {
                                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                    .build()
                                version++
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun TrackRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = GalleryColors.Accent),
        )
        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
        Text(label, color = GalleryColors.PrimaryText)
    }
}
