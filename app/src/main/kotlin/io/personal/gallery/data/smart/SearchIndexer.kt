package io.personal.gallery.data.smart

import io.personal.gallery.core.search.ContentAlbum
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Process
import android.util.Size
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.search.ConceptScores
import io.personal.gallery.core.search.ConceptVocabulary
import io.personal.gallery.core.search.SearchEntry
import io.personal.gallery.core.search.SearchIndexFormat
import io.personal.gallery.core.search.SmartQuery
import io.personal.gallery.data.media.MediaStoreSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/**
 * Тяжёлая работа на экране (редактор с ластиком, «Улучшить»): пока она идёт, фоновые анализы (индекс поиска,
 * «Разобрать») ждут и не отнимают процессор.
 */
internal object SmartModelLane { val mutex = kotlinx.coroutines.sync.Mutex() }

object HeavyWork {
    private val count = java.util.concurrent.atomic.AtomicInteger()
    val active: Boolean get() = count.get() > 0

    /** Отмечает начало тяжёлой работы; вызвать возвращённую функцию по окончании (один раз). */
    fun begin(): () -> Unit {
        count.incrementAndGet()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        return { if (done.compareAndSet(false, true)) count.decrementAndGet() }
    }

    suspend fun awaitIdle() {
        while (active && coroutineContext.isActive) kotlinx.coroutines.delay(400)
    }
}

data class SearchIndexState(
    val running: Boolean = false, val done: Int = 0, val total: Int = 0, val indexed: Int = 0,
    val available: Boolean = true, val revision: Long = 0,
)

/**
 * Индекс умного поиска. Для каждого фото: вектор CLIP по системной миниатюре и лучшие понятия словаря; текст
 * распознаётся только у снимков, похожих на документ, скриншот, вывеску и т. п. (остальным OCR не нужен).
 * Один поток низкого приоритета, запуск после открытия медиатеки. Кэш учитывает том, версию базы и ревизию
 * каждого снимка. Считаются только новые и изменённые файлы, удалённые забываются. Ничего не уходит в сеть.
 */
class SearchIndexer(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val file = File(app.filesDir, "search_index_v1.bin")
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "search-indexer")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(SearchIndexState(available = SmartAssets.searchAvailable(app)))
    val state: StateFlow<SearchIndexState> = _state
    private val entries = ConcurrentHashMap<Long, SearchEntry>()
    @Volatile private var loaded = false
    private var job: Job? = null
    private var lastItems: List<MediaItem>? = null
    private var completedItems: List<MediaItem>? = null
    @Volatile private var validatedItems: List<MediaItem>? = null
    private val _albums = MutableStateFlow<Map<ContentAlbum, List<MediaItem>>>(emptyMap())
    val albums: StateFlow<Map<ContentAlbum, List<MediaItem>>> = _albums

    /** Поиском уже пользовались: индекс поддерживается при изменениях медиатеки. */
    val enabled: Boolean get() = file.exists() || loaded

    private val meta by lazy { SmartAssets.clipMeta(app) }
    val vocabulary: ConceptVocabulary by lazy { SmartAssets.vocabulary(app) }
    private val bank by lazy { SmartAssets.conceptBank(app) }

    /** Понятия, при которых на снимке ищется текст. */
    private val textual by lazy {
        val names = setOf("document", "passport", "id card", "receipt", "invoice", "contract", "book", "notebook", "handwriting",
            "text", "screenshot", "chat screenshot", "table", "chart", "map", "whiteboard", "sign", "meme", "license plate",
            "logo", "money", "bank card", "medicine", "drawing")
        vocabulary.labels.indices.filter { vocabulary.labels[it] in names }.toSet()
    }

    @Synchronized fun start(items: List<MediaItem>) {
        if (lastItems == items && (job?.isActive == true || completedItems == items)) return
        job?.cancel()
        lastItems = items
        job = scope.launch {
            mutex.withLock {
                // Debounce MediaStore observer bursts. Opening several screens does not make more workers.
                kotlinx.coroutines.delay(240)
                if (_state.value.available) run(items) else publishAlbums(items)
                coroutineContext.ensureActive()
                synchronized(this@SearchIndexer) { completedItems = items }
            }
        }
    }

    private suspend fun publishAlbums(items: List<MediaItem>) {
        val byId = items.asSequence().filterNot { it.ambiguousId }.associateBy { it.id }
        _albums.value = listOf(ContentAlbum.DOCUMENTS, ContentAlbum.SCREENSHOTS).associateWith { kind ->
            contentAlbum(kind, items, items).mapNotNull { byId[it] }
        }
    }

    suspend fun contentAlbum(album: io.personal.gallery.core.search.ContentAlbum, visible: List<MediaItem>, allVisible: List<MediaItem>): List<Long> =
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            val modelAvailable = state.value.available
            if (modelAvailable) ensureLoaded()
            val labels = if (modelAvailable) vocabulary.labels else emptyList()
            val k = if (modelAvailable) meta.topK else 0
            val minimum = if (modelAvailable) meta.minProb else 1f
            val counts = allVisible.groupingBy { it.id }.eachCount()
            visible.asSequence().filter { !it.isVideo && !it.ambiguousId && counts[it.id] == 1 }.filter { item ->
                val row = currentEntry(item)
                io.personal.gallery.core.search.ContentAlbums.matches(album, item.relativePath, row, labels, k, minimum)
            }.map { it.id }.toList()
        }

    fun isIndexed(id: Long) = entries.containsKey(id)

    /** Запись индекса (для проверок). */
    fun debugEntry(id: Long): SearchEntry? = entries[id]

    private fun currentEntry(item: MediaItem): SearchEntry? =
        entries[item.id]?.takeIf { !item.isVideo && !item.ambiguousId && it.revision == item.cacheRevision }

    suspend fun search(query: String, visible: List<MediaItem>? = null): List<SmartQuery.Hit> =
        withContext(kotlinx.coroutines.Dispatchers.Default) {
            if (!_state.value.available) return@withContext emptyList()
            ensureLoaded()
            // The UI can request results before the worker has pruned the disk index.
            val rows = if (visible == null || visible === validatedItems) entries.values
                else visible.mapNotNull(::currentEntry)
            SmartQuery.search(query, rows, vocabulary, meta.topK, meta.minProb, meta.relaxedMinProb)
        }

    private suspend fun run(items: List<MediaItem>) {
        HeavyWork.awaitIdle()
        if (!coroutineContext.isActive) return
        ensureLoaded()
        val photos = items.filter { !it.isVideo && !it.ambiguousId }
        val alive = HashSet<Long>(photos.size)
        val todo = ArrayList<MediaItem>()
        for (photo in photos) {
            if (currentEntry(photo) == null) todo.add(photo) else alive.add(photo.id)
        }
        // Invalidate before opening files. A read failure must not retain old OCR or embeddings.
        validatedItems = null
        val pruned = entries.keys.retainAll(alive)
        validatedItems = items
        publishAlbums(items)
        publish(todo.isNotEmpty(), 0, todo.size)
        if (todo.isEmpty()) {
            if (pruned) save()
            return
        }
        SmartModelLane.mutex.withLock {
        HeavyWork.awaitIdle()
        if (!coroutineContext.isActive) return
        val clip = ClipEncoder(app, meta)
        var ocr: OcrEngine? = null
        try {
            var sinceSave = 0
            todo.forEachIndexed { k, item ->
                HeavyWork.awaitIdle()
                if (!coroutineContext.isActive) return
                runCatching { index(item, clip) { ocr ?: OcrEngine(app).also { ocr = it } } }.getOrNull()?.let { entries[item.id] = it }
                sinceSave++
                if ((k + 1) % 10 == 0) publish(true, k + 1, todo.size)
                if ((k + 1) % 40 == 0) publishAlbums(items)
                // Прогресс не теряется при выходе: индекс сохраняется по ходу.
                if (sinceSave >= (entries.size / 20).coerceIn(32, 256)) { save(); sinceSave = 0 }
            }
        } finally {
            clip.close()
            ocr?.close()
        }
        }
        save()
        publishAlbums(items)
        publish(false, todo.size, todo.size)
    }

    private fun index(item: MediaItem, clip: ClipEncoder, ocr: () -> OcrEngine): SearchEntry {
        val uri = MediaStoreSource.uriOf(item)
        val thumb = resolver.loadThumbnail(uri, Size(384, 384), null)
        val vector = try { clip.embed(thumb) } finally { thumb.recycle() }
        val top = ConceptScores.top(vector, bank, meta.dim, meta.logitScale, 5)
        val screenshot = item.relativePath.orEmpty().contains("Screenshot", ignoreCase = true)
        val wantsText = screenshot || top.take(3).any { (c, p) -> c in textual && p >= 0.05f }
        val text = if (wantsText) readText(item, ocr()) else ""
        val (q, scale) = SearchEntry.quantize(vector)
        return SearchEntry(item.id, item.dateModifiedSec, item.sizeBytes, q, scale,
            IntArray(top.size) { top[it].first }, FloatArray(top.size) { top[it].second }, text, item.cacheRevision)
    }

    private fun readText(item: MediaItem, ocr: OcrEngine): String {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, MediaStoreSource.uriOf(item))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val side = max(info.size.width, info.size.height)
            if (side > 1600) {
                val k = 1600f / side
                decoder.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
            }
        }
        val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false).also { bmp.recycle() }
        try {
            val boxes = ocr.detect(argb)
            return ocr.read(argb, boxes).joinToString("\n").take(4000)
        } finally {
            argb.recycle()
        }
    }

    private fun publish(running: Boolean, done: Int, total: Int) {
        val previous = _state.value
        _state.value = previous.copy(running = running, done = done, total = total,
            indexed = entries.size, revision = previous.revision + 1)
    }

    // Поиск во время индексации не ждёт её: читает уже готовые записи.
    @Synchronized private fun ensureLoaded() {
        if (!loaded) { load(); loaded = true }
    }

    private fun load() {
        if (!file.exists()) return
        val read = runCatching { DataInputStream(file.inputStream().buffered()).use { SearchIndexFormat.read(it) } }.getOrNull() ?: return
        val (key, list) = read
        // Даже при прежнем размере векторы разных моделей несовместимы.
        // Старый индекс заменится постепенно; снимки и пользовательские данные не затрагиваются.
        if (key.substringBeforeLast('/') != meta.key.substringBeforeLast('/')) return
        // При смене только словаря векторы и распознанный текст остаются пригодными.
        val rescore = key != meta.key
        for (e in list) {
            if (e.embedding.size != meta.dim) continue
            entries[e.id] = if (!rescore) e else {
                val top = ConceptScores.top(e.vector(), bank, meta.dim, meta.logitScale, 5)
                SearchEntry(e.id, e.dateModified, e.size, e.embedding, e.scale, IntArray(top.size) { top[it].first },
                    FloatArray(top.size) { top[it].second }, e.text, e.revision)
            }
        }
        _state.value = _state.value.copy(indexed = entries.size)
    }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        runCatching {
            DataOutputStream(tmp.outputStream().buffered()).use { SearchIndexFormat.write(it, meta.key, entries.values.toList()) }
            tmp.renameTo(file)
        }
    }
}
