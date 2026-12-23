package io.personal.gallery.data.media

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import io.personal.gallery.core.FolderInfo
import io.personal.gallery.core.Folders
import io.personal.gallery.core.GridModel
import io.personal.gallery.core.MediaTotals
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.FavoritesStore
import io.personal.gallery.data.MediaAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** Sorted size views prepared from MediaStore metadata on the repository worker. */
data class LargeMediaView(val items: List<MediaItem>, val model: GridModel)

data class LargeMediaViews(val all: LargeMediaView, val photos: LargeMediaView, val videos: LargeMediaView) {
    companion object {
        fun build(items: List<MediaItem>): LargeMediaViews {
            val sorted = io.personal.gallery.core.MediaSorting.apply(items, io.personal.gallery.core.SizeOrder.LARGEST)
            val zone = ZoneId.systemDefault()
            val year = LocalDate.now(zone).year
            fun view(values: List<MediaItem>) =
                LargeMediaView(values, GridModel.build(values, zone, year, withHeaders = false))
            return LargeMediaViews(view(sorted), view(sorted.filterNot { it.isVideo }), view(sorted.filter { it.isVideo }))
        }
    }
}

/** Снимок медиатеки. Пересчитывается целиком при изменении MediaStore (только метаданные). */
data class Library(
    val loaded: Boolean,
    val items: List<MediaItem>,
    val byId: Map<Long, MediaItem>,
    val photosModel: GridModel,
    val folders: List<FolderInfo>,
    val trash: List<MediaItem>,
    val trashError: String?,
    val error: String?,
    val loadMs: Long,
    val photosInfo: MediaTotals = MediaTotals(),
    val videosInfo: MediaTotals = MediaTotals(),
    val largeFiles: LargeMediaViews = LargeMediaViews.build(items),
) {
    companion object {
        val EMPTY = Library(false, emptyList(), emptyMap(), GridModel.EMPTY, emptyList(), emptyList(), null, null, 0)
    }
}

/**
 * Источник истины — MediaStore. Обновления:
 * - ContentObserver, пока приложение на экране (с объединением пачек изменений);
 * - проверка версии/поколения MediaStore при возврате в приложение (без полного запроса, если ничего не менялось);
 * - явный запрос после собственных операций.
 * Фонового опроса нет.
 */
class MediaRepository(
    context: Context,
    private val favorites: FavoritesStore,
) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _library = MutableStateFlow(Library.EMPTY)
    val library: StateFlow<Library> = _library

    private val _access = MutableStateFlow(MediaAccess.NONE)
    val access: StateFlow<MediaAccess> = _access

    private val requests = Channel<Boolean>(Channel.CONFLATED)
    @Volatile private var lastStamp: String? = null
    private var observing = false
    private var accessInitialized = false
    private val observerRequests = Channel<Boolean>(Channel.CONFLATED)

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = requestRefresh(immediate = false)
    }

    init {
        // Vivo/other providers may take time to answer Binder calls. Never register/unregister
        // on the activity thread; serialize lifecycle requests so a quick stop/start cannot race.
        scope.launch(Dispatchers.IO) {
            var registered = false
            for (wanted in observerRequests) {
                if (wanted == registered) continue
                try {
                    if (wanted) {
                        listOf(
                            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                        ).forEach { resolver.registerContentObserver(it, true, observer) }
                    } else resolver.unregisterContentObserver(observer)
                    registered = wanted
                } catch (e: RuntimeException) {
                    // Also remove registrations made before a later URI failed.
                    runCatching { resolver.unregisterContentObserver(observer) }
                    registered = false
                    Log.w("MediaRepository", "Could not update MediaStore observation", e)
                }
                if (wanted) refreshIfChanged()
            }
        }
        scope.launch {
            favorites.load()
            for (immediate in requests) {
                if (!immediate) {
                    // Объединяем пачку уведомлений (импорт сотен файлов) в одну перезагрузку.
                    delay(400)
                    requests.tryReceive()
                }
                load()
            }
        }
    }

    fun setAccess(access: MediaAccess) {
        if (accessInitialized && _access.value == access) return
        accessInitialized = true
        _access.value = access
        lastStamp = null
        requestRefresh(immediate = true)
    }

    fun requestRefresh(immediate: Boolean = true) {
        requests.trySend(immediate)
    }

    /** Вызов при возврате в приложение: перезагрузка только если MediaStore изменился. */
    fun refreshIfChanged() {
        // onCreate already queued the initial load. onStart must not queue it a second time
        // while lastStamp is still null and the first query is running.
        if (!_library.value.loaded) return
        scope.launch {
            val stamp = runCatching { MediaStoreSource.stamp(appContext) }.getOrNull()
            if (stamp == null || stamp != lastStamp) requestRefresh(immediate = true)
        }
    }

    fun startObserving() {
        if (observing) return
        observing = true
        observerRequests.trySend(true)
    }

    fun stopObserving() {
        if (!observing) return
        observing = false
        observerRequests.trySend(false)
    }

    private suspend fun load() {
        val access = _access.value
        if (access == MediaAccess.NONE) {
            _library.value = Library.EMPTY.copy(loaded = true)
            return
        }
        val started = SystemClock.elapsedRealtime()
        val stamp = runCatching { MediaStoreSource.stamp(appContext) }.getOrNull()
        val result = withContext(Dispatchers.IO) {
            runCatching { MediaStoreSource.query(resolver, trashed = false) }
        }
        val rawItems = result.getOrElse { emptyList() }
        val trashResult = withContext(Dispatchers.IO) {
            runCatching { MediaStoreSource.query(resolver, trashed = true) }
        }
        val scoped = io.personal.gallery.core.CatalogIdSafety.build(rawItems, trashResult.getOrElse { emptyList() })
        val items = scoped.live
        val byId = HashMap<Long, MediaItem>(items.size * 2).also { map ->
            items.forEach { if (!it.ambiguousId) map[it.id] = it }
        }
        val zone = ZoneId.systemDefault()
        val model = GridModel.build(items, zone, LocalDate.now(zone).year)
        val folders = Folders.build(items)
        if (result.isSuccess) favorites.reconcile(byId, fullAccess = access == MediaAccess.FULL, ambiguous = scoped.ambiguous)
        _library.value = Library(
            loaded = true,
            items = items,
            byId = byId,
            photosModel = model,
            folders = folders,
            trash = scoped.trashed,
            trashError = trashResult.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            loadMs = SystemClock.elapsedRealtime() - started,
            photosInfo = Folders.totals(items, video = false),
            videosInfo = Folders.totals(items, video = true),
        )
        if (result.isSuccess) lastStamp = stamp
    }
}
