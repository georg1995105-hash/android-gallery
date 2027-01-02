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
import io.personal.gallery.core.TrashRecovery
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
        check(pending == null) { "Завершите предыдущую операцию" }
        val active = checkNotNull(launcher) { "Окно подтверждения Android недоступно" }
        pending = onResult
        try { active.launch(IntentSenderRequest.Builder(sender).build()) }
        catch (e: Exception) { pending = null; throw e }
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

    fun moveToTrash(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) {
        val original = items.distinctBy { it.volume to it.id }
        scope.launch {
            val snapshot = if (original.size in 1..MAX_BATCH) captureNormal(original) else emptyList()
            runRequest(original, onDone, Match.NORMAL, "Перемещено в корзину", TrashRecovery(snapshot)) {
                MediaStore.createTrashRequest(resolver, it, true).intentSender
            }
        }
    }

    private suspend fun captureNormal(items: List<MediaItem>) = withContext(Dispatchers.IO) {
        try { MediaStoreSource.stillNormal(context, items) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { emptyList() }
    }

    fun restore(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) =
        runRequest(items, onDone, Match.TRASHED, "Восстановлено") {
            MediaStore.createTrashRequest(resolver, it, false).intentSender
        }

    /** Окончательное удаление. Вызывать только после отдельного подтверждения в интерфейсе. */
    fun deleteForever(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) {
        val original = items.toList()
        scope.launch {
            if (original.size in 1..MAX_BATCH) {
                val unchanged = withContext(Dispatchers.IO) {
                    try { MediaStoreSource.stillTrashed(context, original) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { false }
                }
                if (!unchanged) {
                    message("Не удалось подтвердить выбор в корзине. Проверьте файлы ещё раз.")
                    container.media.requestRefresh()
                    onDone(false)
                    return@launch
                }
            }
            runRequest(original, onDone, Match.ANY, "Удалено навсегда") {
                MediaStore.createDeleteRequest(resolver, it).intentSender
            }
        }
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
        recovery: TrashRecovery<MediaStoreSource.RetryTarget>? = null,
        createSender: (List<Uri>) -> IntentSender,
    ) {
        if (items.isEmpty()) { onDone(false); return }
        if (items.size > MAX_BATCH) {
            onDone(false)
            message("За один раз — не больше $MAX_BATCH файлов. Выберите меньше.")
            return
        }
        val targets = items.filterNot { it.ambiguousId }.distinctBy { it.volume to it.id }
        if (targets.isEmpty()) { message("Выбор недоступен: одинаковые номера файлов на разных носителях."); onDone(false); return }
        // The current selection UI keys by media ID. Never mutate two different rows for one tap.
        if (targets.distinctBy { it.id }.size != targets.size) {
            message("У файлов на разных носителях совпали номера. Откройте нужный файл отдельно.")
            onDone(false)
            return
        }
        val sender = try {
            createSender(targets.map(MediaStoreSource::uriOf))
        } catch (e: Exception) {
            onDone(false)
            message("Android отклонил запрос: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        try { launcher.launch(sender) { ok ->
            scope.launch {
                if (!ok) {
                    message("Отменено — файлы не изменены")
                    onDone(false)
                    return@launch
                }
                val verified = confirmed(targets, remainingMatch)
                if (remainingMatch == Match.NORMAL && recovery != null && verified != null && verified < targets.size) {
                    recoverApprovedTrash(targets, recovery, doneLabel, onDone)
                } else finish(targets, verified, doneLabel, onDone)
            }
        } } catch (e: Exception) {
            message(e.message ?: "Не удалось открыть подтверждение Android")
            onDone(false)
        }
    }

    private suspend fun confirmed(targets: List<MediaItem>, previous: Match): Int? =
        withContext(Dispatchers.IO) {
            var found: Int? = null
            for (pause in longArrayOf(0, 100, 250, 500, 1000, 1500)) {
                if (pause != 0L) kotlinx.coroutines.delay(pause)
                found = try { MediaStoreSource.verifiedCount(context, targets, previous) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                if (found == targets.size) break
            }
            found
        }

    private fun finish(targets: List<MediaItem>, verified: Int?, label: String, onDone: (Boolean) -> Unit) {
        val complete = verified == targets.size
        message(when {
            complete -> "$label: ${files(targets.size)}"
            verified == null -> "Не удалось проверить результат в медиатеке Android"
            verified == 0 -> "Android не подтвердил операцию. Файлы не отмечены как удалённые."
            else -> "$label: $verified из ${targets.size}. Остальные файлы не подтверждены."
        })
        container.media.requestRefresh()
        onDone(complete)
    }

    /**
     * Some media providers return OK without setting IS_TRASHED. The user already selected trash:
     * offer Android's native write consent for *only* the original, demonstrably unchanged rows.
     * No transient retry snackbar, no automatic consent, no hard delete, and no retry loop.
     */
    private suspend fun recoverApprovedTrash(
        all: List<MediaItem>, recovery: TrashRecovery<MediaStoreSource.RetryTarget>,
        label: String, onDone: (Boolean) -> Unit,
    ) {
        val unchanged = recovery.request(captureNormal(all))
        if (unchanged.isEmpty()) { finish(all, confirmed(all, Match.NORMAL), label, onDone); return }
        try {
            val request = MediaStore.createWriteRequest(resolver, unchanged.map { MediaStoreSource.uriOf(it.item) })
            launcher.launch(request.intentSender) { approved ->
                scope.launch {
                    if (approved) {
                        val writable = recovery.consume(true, captureNormal(unchanged.map { it.item }))
                        withContext(Dispatchers.IO) {
                            for (item in writable) {
                                try { MediaStoreSource.retryTrash(context, item) }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { /* Read back; never imply success on an OEM exception. */ }
                            }
                        }
                    } else recovery.consume(false, emptyList())
                    finish(all, confirmed(all, Match.NORMAL), label, onDone)
                }
            }
        } catch (e: Exception) {
            recovery.consume(false, emptyList())
            finish(all, confirmed(all, Match.NORMAL), label, onDone)
        }
    }

    companion object {
        const val MAX_BATCH = 1000
        const val MAX_SHARE = 500
    }
}
