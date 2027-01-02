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
    val checkingAccess: Boolean = false,
) {
    // Never use ids or the database generation alone. Visibility, metadata and
    // volume revisions must match in order before reusing the derived indexes.
    internal fun unchangedCatalog(next: List<MediaItem>): Library? = takeIf { items == next }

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
    @Volatile private var lastStamp: Map<String, MediaStoreSource.VolumeStamp>? = null
    @Volatile private var accessEpoch = 0L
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

    @Synchronized fun setAccess(access: MediaAccess) {
        // Android can replace a selected set without changing the grants or database generation.
        if (accessInitialized && _access.value == access && !access.canReselect) return
        accessInitialized = true
        accessEpoch++
        lastStamp = null
        val current = _library.value
        if (access == MediaAccess.NONE) {
            _library.value = Library.EMPTY.copy(loaded = true)
        } else if (_access.value == MediaAccess.NONE) {
            _library.value = Library.EMPTY
        } else if (current.items.isNotEmpty() || current.trash.isNotEmpty()) {
            // Keep the viewer/editor state alive, but hide unverified content until the new query.
            _library.value = current.copy(checkingAccess = true)
        }
        _access.value = access
        if (access != MediaAccess.NONE) requestRefresh(immediate = true)
    }

    fun requestRefresh(immediate: Boolean = true) {
        requests.trySend(immediate)
    }

    /** Вызов при возврате в приложение: перезагрузка только если MediaStore изменился. */
    fun refreshIfChanged() {
        // The first load and re-selectable grants are refreshed by onResume itself.
        if (!_library.value.loaded || _access.value == MediaAccess.NONE || _access.value.canReselect) return
        scope.launch(Dispatchers.IO) {
            val stamp = runCatching { MediaStoreSource.snapshot(appContext) }.getOrNull()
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
        val (access, epoch) = synchronized(this) { _access.value to accessEpoch }
        if (access == MediaAccess.NONE) return
        val started = SystemClock.elapsedRealtime()
        val stamp = withContext(Dispatchers.IO) {
            runCatching { MediaStoreSource.snapshot(appContext) }.getOrNull()
        }
        val versions = stamp.orEmpty().mapValues { it.value.version }
        suspend fun read(trashed: Boolean) = withContext(Dispatchers.IO) {
            runCatching { MediaStoreSource.query(resolver, trashed, versions = versions) }
        }
        val result = read(trashed = false)
        if (accessEpoch != epoch) return
        val rawItems = result.getOrElse { emptyList() }
        val trashResult = read(trashed = true)
        if (accessEpoch != epoch) return
        val scoped = io.personal.gallery.core.CatalogIdSafety.build(rawItems, trashResult.getOrElse { emptyList() })
        val unchanged = _library.value.unchangedCatalog(scoped.live)
        val items = unchanged?.items ?: scoped.live
        val byId = unchanged?.byId ?: HashMap<Long, MediaItem>(items.size * 2).also { map ->
            items.forEach { if (!it.ambiguousId) map[it.id] = it }
        }
        val zone = ZoneId.systemDefault()
        val model = GridModel.build(items, zone, LocalDate.now(zone).year)
        val folders = unchanged?.folders ?: Folders.build(items)
        if (accessEpoch != epoch) return
        if (result.isSuccess) favorites.reconcile(byId, fullAccess = access == MediaAccess.FULL, ambiguous = scoped.ambiguous)
        if (accessEpoch != epoch) return
        val next = Library(
            loaded = true,
            items = items,
            byId = byId,
            photosModel = model,
            folders = folders,
            trash = scoped.trashed,
            trashError = trashResult.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            photosInfo = unchanged?.photosInfo ?: Folders.totals(items, video = false),
            videosInfo = unchanged?.videosInfo ?: Folders.totals(items, video = true),
            largeFiles = unchanged?.largeFiles ?: LargeMediaViews.build(items),
            loadMs = SystemClock.elapsedRealtime() - started,
        )
        synchronized(this) {
            // A second selection, including A → B → A, invalidates a delayed provider result.
            if (accessEpoch != epoch) return
            _library.value = next
            // Retry an unavailable source on return even when its generation has not changed.
            lastStamp = if (result.isSuccess && trashResult.isSuccess) stamp else null
        }
    }
}
