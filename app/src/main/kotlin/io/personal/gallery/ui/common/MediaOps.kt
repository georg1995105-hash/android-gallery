package io.personal.gallery.ui.common

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import io.personal.gallery.AppContainer
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.RuFormats
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.media.MediaStoreSource.Match
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer не задан") }
val LocalMediaOps = staticCompositionLocalOf<MediaOps> { error("MediaOps не задан") }

/** Запуск системных диалогов MediaStore (корзина, восстановление, удаление) с возвратом результата. */
class SystemRequestLauncher internal constructor() {
    internal var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var pending: ((Boolean) -> Unit)? = null

    fun launch(sender: IntentSender, onResult: (Boolean) -> Unit) {
        pending = onResult
        launcher?.launch(IntentSenderRequest.Builder(sender).build())
    }

    internal fun deliver(ok: Boolean) {
        val callback = pending
        pending = null
        callback?.invoke(ok)
    }
}

@Composable
fun rememberSystemRequestLauncher(): SystemRequestLauncher {
    val holder = remember { SystemRequestLauncher() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        holder.deliver(result.resultCode == Activity.RESULT_OK)
    }
    holder.launcher = launcher
    return holder
}

private fun files(n: Int) = RuFormats.plural(n, "файл", "файла", "файлов")

/**
 * Действия над медиа. Все изменяющие операции идут через системные запросы Android:
 * без согласия пользователя ничего не исчезает, результат проверяется повторным запросом к MediaStore.
 */
class MediaOps(
    private val context: Context,
    private val container: AppContainer,
    private val launcher: SystemRequestLauncher,
    val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    private val resolver = context.contentResolver

    fun message(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (items.size > MAX_SHARE) {
            message("За один раз можно поделиться не больше $MAX_SHARE файлов")
            return
        }
        val uris = items.map(MediaStoreSource::uriOf)
        val type = when {
            items.size == 1 -> items[0].mimeType ?: if (items[0].isVideo) "video/*" else "image/*"
            items.all { !it.isVideo } -> "image/*"
            items.all { it.isVideo } -> "video/*"
            else -> "*/*"
        }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
        }
        send.type = type
        send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, "Поделиться")) }
            .onFailure { message("Нет приложений, чтобы поделиться") }
    }

    fun setFavorite(items: List<MediaItem>, favorite: Boolean) {
        if (items.isEmpty()) return
        scope.launch {
            if (favorite) container.favorites.add(items) else container.favorites.remove(items.map { it.id })
            message(if (favorite) "Добавлено в избранное: ${files(items.size)}" else "Убрано из избранного: ${files(items.size)}")
        }
    }

    fun moveToTrash(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) =
        runRequest(items, onDone, Match.NORMAL, "Перемещено в корзину") {
            MediaStore.createTrashRequest(resolver, it, true).intentSender
        }

    fun restore(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) =
        runRequest(items, onDone, Match.TRASHED, "Восстановлено") {
            MediaStore.createTrashRequest(resolver, it, false).intentSender
        }

    /** Окончательное удаление. Вызывать только после отдельного подтверждения в интерфейсе. */
    fun deleteForever(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) =
        runRequest(items, onDone, Match.ANY, "Удалено навсегда") {
            MediaStore.createDeleteRequest(resolver, it).intentSender
        }

    /**
     * [remainingMatch] — в каком состоянии находятся файлы, которые операция НЕ затронула.
     * После системного диалога проверяем фактический результат и честно сообщаем о частичном успехе.
     */
    private fun runRequest(
        items: List<MediaItem>,
        onDone: (Boolean) -> Unit,
        remainingMatch: Match,
        doneLabel: String,
        createSender: (List<Uri>) -> IntentSender,
    ) {
        if (items.isEmpty()) return
        if (items.size > MAX_BATCH) {
            message("За один раз — не больше $MAX_BATCH файлов. Выберите меньше.")
            return
        }
        val sender = try {
            createSender(items.map(MediaStoreSource::uriOf))
        } catch (e: Exception) {
            message("Android отклонил запрос: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        launcher.launch(sender) { ok ->
            scope.launch {
                if (!ok) {
                    message("Отменено — файлы не изменены")
                    onDone(false)
                    return@launch
                }
                val ids = items.map { it.id }
                val remaining = withContext(Dispatchers.IO) {
                    runCatching { MediaStoreSource.countMatching(resolver, ids, remainingMatch) }.getOrDefault(0)
                }
                val done = items.size - remaining
                message(
                    if (remaining == 0) "$doneLabel: ${files(done)}"
                    else "Выполнено для $done из ${items.size}",
                )
                container.media.requestRefresh()
                onDone(done > 0)
            }
        }
    }

    companion object {
        const val MAX_BATCH = 1000
        const val MAX_SHARE = 500
    }
}
