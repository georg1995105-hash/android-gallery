package io.personal.gallery.data.face

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import android.content.Context
import android.graphics.ImageDecoder
import android.util.LruCache
import io.personal.gallery.core.FaceGrouping
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.MediaStoreSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

internal data class FaceCover(val item: MediaItem, val bounds: io.personal.gallery.core.FaceBounds)
internal data class FaceScan(
    val groups: List<List<Long>>, val missing: Int,
    val covers: List<List<FaceCover>> = emptyList(),
)
internal fun eligibleFaceItems(items: List<MediaItem>): List<MediaItem> {
    val counts = items.groupingBy { it.id }.eachCount()
    return items.filter { !it.isVideo && !it.ambiguousId && counts[it.id] == 1 }
        .sortedWith(compareBy<MediaItem> { it.volume }.thenBy { it.id })
}
/** Bounded hot cache; the optional encrypted no-backup index is guarded by persisted local consent. */
internal class FaceAlbums {
    private data class Key(val volume: String, val id: Long, val modified: Long, val bytes: Long, val orientation: Int, val generation: Long)
    private fun MediaItem.key() = Key(volume,id,dateModifiedSec,sizeBytes,orientation,generationModified)
    private val cache = object : LruCache<Key,List<OfflineFaces.Observation>>(2*1024*1024) {
        override fun sizeOf(key: Key, value: List<OfflineFaces.Observation>) = 128+value.sumOf { it.descriptor.size*4+64 }
    }
    fun clear() { cache.evictAll() }
    suspend fun scan(context: Context, items: List<MediaItem>, cached: suspend (FaceScan)->Unit = {}, progress: suspend (Int)->Unit): FaceScan =
        withContext(Dispatchers.Default) {
            val disk = FaceIndexDisk(context.applicationContext)
            try {
            disk.prune(items.mapTo(HashSet()){FaceIndexDisk.stamp(it)})
            val saved=disk.previous(items)
            if(saved!=null) {
                currentCoroutineContext().ensureActive()
                if(saved.complete)return@withContext saved.scan
                cached(saved.scan)
            }
            io.personal.gallery.data.smart.SmartModelLane.mutex.withLock {
            val permitted = items.mapTo(HashSet()){it.key()}
            for (key in cache.snapshot().keys) if (key !in permitted) cache.remove(key)
            val vectors = ArrayList<FaceGrouping.Tag>()
            val covers = ArrayList<FaceCover>()
            var missing = 0
            var model: OfflineFaces? = null
            try {
                for ((i,item) in items.withIndex()) {
                    io.personal.gallery.data.smart.HeavyWork.awaitIdle()
                    currentCoroutineContext().ensureActive()
                    val k=item.key()
                    val hit=cache.get(k) ?: disk.observations(item)?.also { cache.put(k,it) }
                    val found = if (hit != null) hit else {
                        val bitmap = try {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,MediaStoreSource.uriOf(item))) { decoder,info,_->
                                decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                                val factor=960.0/max(info.size.width,info.size.height)
                                if(factor<1) decoder.setTargetSize(max(1,(factor*info.size.width).roundToInt()),max(1,(factor*info.size.height).roundToInt()))
                            }
                        } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
                        if (bitmap == null) { missing++; emptyList() } else try {
                            val m=model ?: OfflineFaces.open(context).also { model=it }
                            val v=m.observations(bitmap)
                            currentCoroutineContext().ensureActive()
                            cache.put(k,v)
                            disk.store(item,v)
                            v
                        } finally { bitmap.recycle() }
                    }
                    for (v in found) {
                        val token = covers.size
                        covers.add(FaceCover(item,v.bounds))
                        vectors.add(FaceGrouping.Tag(i,v.descriptor,token))
                    }
                    if (i%10==0 || i==items.lastIndex) progress(i+1)
                    // Give first-time users actual groups while later photos are still being processed.
                    if(saved==null && (i==11 || i==39 || i==119) && i<items.lastIndex && vectors.size>=2) {
                        val partial=FaceGrouping.clusters(vectors.asSequence())
                        if(partial.isNotEmpty())cached(FaceScan(partial.map{g->g.items.map{items[it].id}},missing,
                            partial.map{g->g.tokens.map{covers[it]}}))
                    }
                }
                currentCoroutineContext().ensureActive()
                val clusters=FaceGrouping.clusters(vectors.asSequence())
                FaceScan(
                    clusters.map { g -> g.items.map { items[it].id } }, missing,
                    clusters.map { g -> g.tokens.map { covers[it] } },
                ).also { result -> currentCoroutineContext().ensureActive(); disk.storeSummary(items, result) }
            } finally { model?.close() }
            }
            } finally { disk.close() }
        }
}

/** UI state shared by all folder views. Only approved encrypted analysis goes to the no-backup cache. */
internal data class FaceAlbumState(
    val result: FaceScan? = null,
    val scanned: List<MediaItem> = emptyList(),
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val failed: Boolean = false,
)

/** Main-thread commands, one serialized analysis worker; switching screens never invalidates its cache. */
internal class FaceAlbumSession(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scannerLock = Mutex()
    private var scanner = FaceAlbums()
    private var requested: List<MediaItem>? = null
    private var job: Job? = null
    private val _state = MutableStateFlow(FaceAlbumState())
    val state: StateFlow<FaceAlbumState> = _state

    fun start(items: List<MediaItem>) {
        if (FaceConsent.forApp(app).paused.value) return
        val old = _state.value
        if (requested == items && (job?.isActive == true || old.scanned == items && old.result != null)) return
        job?.cancel()
        requested = items
        val engine = scanner
        _state.value = old.copy(running = true, done = 0, total = items.size, failed = false)
        job = scope.launch {
            try {
                val result = scannerLock.withLock {
                    engine.scan(app, items, cached = { previous ->
                        withContext(Dispatchers.Main.immediate) {
                            _state.value = _state.value.copy(result = previous, scanned = items)
                        }
                    }) { n ->
                        withContext(Dispatchers.Main.immediate) { _state.value = _state.value.copy(done = n) }
                    }
                }
                _state.value = FaceAlbumState(result, items, done = items.size, total = items.size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = _state.value.copy(running = false, failed = true)
            }
        }
    }

    fun pause() {
        job?.cancel()
        job = null
        _state.value = _state.value.copy(running = false)
    }

    fun clear() {
        if (_state.value.result != null) {
            val images = coil3.SingletonImageLoader.get(app).memoryCache
            images?.let { cache ->
                cache.keys.filter { it.key.startsWith("face-crop:") }.forEach { cache.remove(it) }
            }
        }
        pause()
        requested = null
        scanner.clear()
        scanner = FaceAlbums()
        _state.value = FaceAlbumState()
    }
}
