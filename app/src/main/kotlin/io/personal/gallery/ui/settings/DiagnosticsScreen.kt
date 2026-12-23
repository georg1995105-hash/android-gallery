package io.personal.gallery.ui.settings

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.BuildConfig
import io.personal.gallery.core.GridProfile
import io.personal.gallery.data.Permissions
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.common.SystemRequestLauncher
import io.personal.gallery.ui.common.TitleBar
import io.personal.gallery.ui.common.rememberSystemRequestLauncher
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Краткая диагностика устройства прямо в приложении: версия API, экран, память, кодеки
 * и проверка системной корзины на специально созданном тестовом файле.
 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val view = LocalView.current
    val config = LocalConfiguration.current
    val container = LocalAppContainer.current
    val library by container.media.library.collectAsStateWithLifecycle()
    val favorites by container.favorites.ids.collectAsStateWithLifecycle()
    val orphans by container.favorites.orphans.collectAsStateWithLifecycle()
    val columns by container.settings.columns.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val launcher = rememberSystemRequestLauncher()
    val trashLog = remember { mutableStateListOf<String>() }
    var trashTestRunning by remember { mutableStateOf(false) }
    var codecReport by remember { mutableStateOf("Определяется…") }

    LaunchedEffect(Unit) { codecReport = withContext(Dispatchers.Default) { codecSummary() } }

    val profile = GridProfile.of(config.smallestScreenWidthDp, config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
    val report = buildString {
        appendLine("Галерея ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.APPLICATION_ID}")
        appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, сборка ${Build.DISPLAY}")
        appendLine()
        appendLine("Окно: ${config.screenWidthDp}×${config.screenHeightDp} dp, sw${config.smallestScreenWidthDp}dp, ${config.densityDpi} dpi")
        appendLine("Профиль сетки: ${profile.name}, колонок: ${columns[profile] ?: profile.default}")
        appendLine("Частота экрана: ${refreshRates(view)}")
        appendLine("HDR-экран: ${hdrDisplay(view)}")
        appendLine()
        appendLine(memorySummary(context))
        appendLine()
        appendLine("Доступ к медиа: ${Permissions.current(context)}, координаты: ${if (Permissions.hasLocationAccess(context)) "да" else "нет"}")
        appendLine("Медиатека: ${library.items.count { !it.isVideo }} фото, ${library.items.count { it.isVideo }} видео, папок ${library.folders.size}")
        appendLine("Загрузка метаданных: ${library.loadMs} мс")
        appendLine("Корзина: ${library.trash.size}${library.trashError?.let { ", ошибка: $it" } ?: ""}")
        appendLine("Избранное: ${favorites.size} (без найденного файла: $orphans)")
        appendLine("MediaStore: ${runCatching { MediaStoreSource.stamp(context) }.getOrElse { "ошибка: ${it.message}" }}")
        appendLine()
        appendLine(codecReport)
        if (trashLog.isNotEmpty()) {
            appendLine()
            appendLine("Проверка корзины:")
            trashLog.forEach { appendLine("  $it") }
        }
    }

    Column(Modifier.fillMaxSize().background(GalleryColors.Background).testTag("diagnostics")) {
        TitleBar(title = "Диагностика", onBack = onBack)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Диагностика галереи", report))
                        container.media.requestRefresh()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GalleryColors.Accent, contentColor = GalleryColors.Background),
                    modifier = Modifier.testTag("copy_report"),
                ) { Text("Скопировать отчёт") }
                OutlinedButton(
                    enabled = !trashTestRunning,
                    onClick = {
                        trashTestRunning = true
                        trashLog.clear()
                        scope.launch {
                            runTrashSelfTest(context, launcher) { trashLog += it }
                            trashTestRunning = false
                            container.media.requestRefresh()
                        }
                    },
                    modifier = Modifier.testTag("trash_self_test"),
                ) { Text("Проверить корзину") }
            }
            Text(
                "Проверка корзины создаёт тестовую картинку 64×64 в Pictures/GalleryTest, перемещает её в корзину, " +
                    "восстанавливает и удаляет. Ваши файлы не затрагиваются. Android покажет системные запросы — их нужно подтвердить.",
                color = GalleryColors.SecondaryText,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 12.dp),
            )
            SelectionContainer {
                Text(report, color = GalleryColors.PrimaryText, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun memorySummary(context: Context): String {
    val am = context.getSystemService(ActivityManager::class.java)
    val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val rt = Runtime.getRuntime()
    return "Память: ОЗУ ${info.totalMem / (1024 * 1024)} МБ, доступно ${info.availMem / (1024 * 1024)} МБ, " +
        "memoryClass ${am.memoryClass} МБ, largeMemoryClass ${am.largeMemoryClass} МБ, heap max ${rt.maxMemory() / (1024 * 1024)} МБ"
}

private fun refreshRates(view: View): String {
    val display = view.display ?: return "неизвестно"
    val rates = display.supportedModes.map { it.refreshRate.toInt() }.distinct().sorted()
    return "${display.refreshRate.toInt()} Гц (поддерживается: ${rates.joinToString()})"
}

@Suppress("DEPRECATION")
private fun hdrDisplay(view: View): String {
    val display = view.display ?: return "неизвестно"
    val types = display.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()
    if (types.isEmpty()) return "нет"
    return types.joinToString { t ->
        when (t) {
            android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
            android.view.Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
            else -> "тип $t"
        }
    }
}

private fun codecSummary(): String {
    val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
    val types = listOf(
        "H.264" to "video/avc",
        "HEVC" to "video/hevc",
        "VP9" to "video/x-vnd.on2.vp9",
        "AV1" to "video/av01",
    )
    return buildString {
        appendLine("Кодеки (декодер / кодер; 4K60; HDR10):")
        for ((name, mime) in types) {
            val dec = infos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            val enc = infos.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            appendLine("  $name: декодер ${describe(dec, mime)}; кодер ${describe(enc, mime)}")
        }
        val audioEnc = infos.filter { it.isEncoder && it.supportedTypes.any { t -> t.equals("audio/mp4a-latm", true) } }
        append("  AAC-кодер: ${if (audioEnc.isNotEmpty()) "есть" else "нет"}")
    }
}

private fun describe(list: List<MediaCodecInfo>, mime: String): String {
    if (list.isEmpty()) return "нет"
    val best = list.firstOrNull { it.isHardwareAccelerated } ?: list.first()
    val caps = runCatching { best.getCapabilitiesForType(mime) }.getOrNull() ?: return best.name
    val uhd60 = runCatching { caps.videoCapabilities?.areSizeAndRateSupported(3840, 2160, 60.0) == true }.getOrDefault(false)
    val hdr = when (mime) {
        "video/hevc" -> caps.profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
        }
        "video/x-vnd.on2.vp9" -> caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR }
        "video/av01" -> caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 }
        else -> false
    }
    val hw = if (best.isHardwareAccelerated) "аппаратный" else "программный"
    return "$hw, 4K60 ${if (uhd60) "да" else "нет"}, HDR ${if (hdr) "да" else "нет"}"
}

/**
 * Проверка системной корзины на собственном тестовом файле:
 * создать → в корзину (системный запрос) → убедиться IS_TRASHED → восстановить → удалить файл.
 */
private suspend fun runTrashSelfTest(context: Context, launcher: SystemRequestLauncher, log: (String) -> Unit) {
    val resolver = context.contentResolver
    val uri: Uri = withContext(Dispatchers.IO) { createTestImage(context) } ?: run {
        log("Не удалось создать тестовый файл")
        return
    }
    val id = ContentUris.parseId(uri)
    log("1. Создан тестовый файл, id=$id")
    try {
        val trashed = awaitRequest(launcher, MediaStore.createTrashRequest(resolver, listOf(uri), true).intentSender)
        log("2. Запрос «в корзину»: ${if (trashed) "подтверждён" else "отклонён"}")
        if (!trashed) return
        val (inTrash, expires) = withContext(Dispatchers.IO) { trashState(context, id) }
        log("3. В корзине по данным MediaStore: ${if (inTrash) "да" else "нет"}; DATE_EXPIRES: ${expires ?: "нет"}")
        val restored = awaitRequest(launcher, MediaStore.createTrashRequest(resolver, listOf(uri), false).intentSender)
        log("4. Запрос «восстановить»: ${if (restored) "подтверждён" else "отклонён"}")
        val (stillTrashed, _) = withContext(Dispatchers.IO) { trashState(context, id) }
        log("5. После восстановления в корзине: ${if (stillTrashed) "да (ошибка)" else "нет — восстановлен"}")
    } catch (e: Exception) {
        log("Ошибка: ${e.javaClass.simpleName}: ${e.message}")
    } finally {
        val deleted = withContext(Dispatchers.IO) { runCatching { resolver.delete(uri, null, null) }.getOrDefault(0) }
        log("6. Тестовый файл удалён: ${if (deleted > 0) "да" else "нет (удалите Pictures/GalleryTest вручную)"}")
    }
}

private suspend fun awaitRequest(launcher: SystemRequestLauncher, sender: android.content.IntentSender): Boolean =
    kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        launcher.launch(sender) { ok -> if (cont.isActive) cont.resumeWith(Result.success(ok)) }
    }

private fun trashState(context: Context, id: Long): Pair<Boolean, Long?> {
    val args = Bundle().apply {
        putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} = $id")
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }
    context.contentResolver.query(
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
        arrayOf(MediaStore.MediaColumns.IS_TRASHED, MediaStore.MediaColumns.DATE_EXPIRES),
        args,
        null,
    )?.use { c ->
        if (c.moveToFirst()) {
            val expires = if (c.isNull(1)) null else c.getLong(1)
            return (c.getInt(0) == 1) to expires
        }
    }
    return false to null
}

private fun createTestImage(context: Context): Uri? {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, String.format(Locale.ROOT, "gallery_selftest_%d.png", System.currentTimeMillis()))
        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GalleryTest")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
    return try {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.rgb(138, 180, 248)) }
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        null
    }
}
