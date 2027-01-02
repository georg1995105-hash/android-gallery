package io.personal.gallery.data.cleanup

import kotlinx.coroutines.ensureActive
import io.personal.gallery.data.smart.HeavyWork
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.FaceDetector
import android.media.MediaMetadataRetriever
import android.os.Process
import android.util.Size
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.cleanup.Candidate
import io.personal.gallery.core.cleanup.CleanupGroup
import io.personal.gallery.core.cleanup.CleanupGroups
import io.personal.gallery.core.cleanup.Fingerprint
import io.personal.gallery.core.cleanup.ShotQuality
import io.personal.gallery.core.cleanup.ShotScore
import io.personal.gallery.core.cleanup.Similarity
import io.personal.gallery.data.media.MediaStoreSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

/** Состояние «Разобрать»: прогресс анализа и найденные группы (ничего не удаляется автоматически). */
data class CleanupState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val stage: String = "",
    val groups: List<CleanupGroup> = emptyList(),
    /** Почему предложен кадр [CleanupGroup.keep] (резче, лица…), по id. */
    val reasons: Map<Long, List<String>> = emptyMap(),
    val analyzed: Boolean = false,
    /** Rows used to classify the groups. A reused numeric id must never inherit an old suggestion. */
    val members: Map<Long, MediaItem> = emptyMap(),
)

/**
 * Анализ медиатеки для «Разобрать». Запускается централизованно после открытия галереи,
 * на двух потоках низкого приоритета. Кэш учитывает том, версию базы и ревизию каждого файла.
 * Повторный запуск считает только новые и изменённые файлы. Читаются системные миниатюры и
 * кадры видео; файлы целиком читаются только для сравнения содержимого файлов одинакового размера.
 */
class MediaAnalyzer(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val file = File(app.filesDir, "cleanup_index_v1.bin")
    private val dispatcher = Executors.newFixedThreadPool(2) { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "cleanup-analyzer")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(CleanupState())
    val state: StateFlow<CleanupState> = _state
    private var job: Job? = null
    private var lastItems: List<MediaItem>? = null

    private class Record(
        val revision: String,
        var photo: Fingerprint? = null,
        var video: List<Fingerprint>? = null,
        var hash: String? = null,
        var quality: ShotQuality? = null,
    )

    private val cache = HashMap<Long, Record>()
    private var loaded = false

    /** Анализ текущего списка [items]; повторный вызов с тем же списком ничего не делает. */
    @Synchronized fun start(items: List<MediaItem>) {
        if (job?.isActive == true && lastItems == items) return
        if (lastItems == items && _state.value.analyzed) return
        job?.cancel()
        lastItems = items
        job = scope.launch { mutex.withLock { run(items) } }
    }

    // Отменённый расчёт доходит до точки проверки раньше, чем новый трогает кэш.
    private val mutex = Mutex()

    private suspend fun run(items: List<MediaItem>) {
        HeavyWork.awaitIdle()
        coroutineContext.ensureActive()
        if (!loaded) { load(); loaded = true }
        val byId = items.associateBy { it.id }
        val photos = items.filter { !it.isVideo }
        val videos = items.filter { it.isVideo }
        cache.keys.retainAll(byId.keys)
        for (item in items) {
            val revision = item.cacheRevision
            if (cache[item.id]?.revision != revision) cache[item.id] = Record(revision)
        }
        fun record(item: MediaItem): Record = cache.getValue(item.id)
        // 1. Отпечатки фото по системным миниатюрам.
        val needPhoto = photos.filter { record(it).photo == null }
        publish(true, 0, needPhoto.size, "Сравнение фото")
        needPhoto.forEachIndexed { k, item ->
            HeavyWork.awaitIdle()
            if (!coroutineContext.isActive) return
            record(item).photo = runCatching { thumbnailGray(item, 96)?.let { (g, w, h) -> Similarity.fingerprint(g, w, h) } }.getOrNull()
            if (k % 25 == 0) publish(true, k, needPhoto.size, "Сравнение фото")
        }
        HeavyWork.awaitIdle()
        coroutineContext.ensureActive()
        // 2. Содержимое файлов одинакового размера (точные копии).
        val sameSize = CleanupGroups.sameSize(items.map { Candidate(it.id, it.isVideo, it.sizeBytes, it.sortTimeMs) }).flatten()
            .mapNotNull { c -> byId[c.id] }.filter { record(it).hash == null }
        sameSize.forEachIndexed { k, item ->
            HeavyWork.awaitIdle()
            if (!coroutineContext.isActive) return
            record(item).hash = runCatching { sha256(item) }.getOrNull()
            publish(true, k, sameSize.size, "Поиск копий")
        }
        HeavyWork.awaitIdle()
        coroutineContext.ensureActive()
        // 3. Видео: кадры только у тех, у кого есть видео близкой длительности.
        val byDuration = videos.filter { it.durationMs > 0 }.sortedBy { it.durationMs }
        val paired = HashSet<Long>()
        for (i in byDuration.indices) {
            var j = i + 1
            while (j < byDuration.size && byDuration[j].durationMs - byDuration[i].durationMs <= maxOf(1000L, byDuration[i].durationMs / 50)) {
                paired += byDuration[i].id; paired += byDuration[j].id; j++
            }
        }
        val needVideo = byDuration.filter { it.id in paired && record(it).video == null }
        needVideo.forEachIndexed { k, item ->
            HeavyWork.awaitIdle()
            if (!coroutineContext.isActive) return
            record(item).video = runCatching { videoFrames(item) }.getOrNull()
            publish(true, k, needVideo.size, "Сравнение видео")
        }
        HeavyWork.awaitIdle()
        coroutineContext.ensureActive()
        // 4. Группы.
        val cands = items.map { item ->
            val r = record(item)
            Candidate(item.id, item.isVideo, item.sizeBytes, item.sortTimeMs, item.durationMs, r.photo, r.video, r.hash)
        }
        val duplicates = CleanupGroups.duplicates(cands)
        val extraCopies = duplicates.flatMap { g -> g.ids.filter { it != g.keep } }.toSet()
        val similar = CleanupGroups.similarPhotos(cands, exclude = extraCopies) { it.first() }
        // 5. Качество кадров только в группах похожих: резкость, экспозиция, лица.
        val members = similar.flatMap { it.ids }.mapNotNull { byId[it] }.filter { record(it).quality == null }
        members.forEachIndexed { k, item ->
            HeavyWork.awaitIdle()
            if (!coroutineContext.isActive) return
            record(item).quality = runCatching { quality(item) }.getOrNull()
            publish(true, k, members.size, "Выбор лучших кадров")
        }
        val reasons = HashMap<Long, List<String>>()
        val ranked = similar.map { g ->
            val q = g.ids.map { cache[it]?.quality ?: ShotQuality(0.0, .5, 0.0) }
            val s = ShotScore.scores(q)
            val bestIndex = s.indices.maxBy { s[it] }
            reasons[g.ids[bestIndex]] = ShotScore.reasons(q[bestIndex], q.filterIndexed { i, _ -> i != bestIndex })
            g.copy(keep = g.ids[bestIndex])
        }
        HeavyWork.awaitIdle()
        coroutineContext.ensureActive()
        val videoGroups = CleanupGroups.similarVideos(cands, exclude = extraCopies)
        if (!coroutineContext.isActive) return
        runCatching { save() }
        val groups = duplicates + ranked + videoGroups
        val groupedItems = groups.asSequence().flatMap { it.ids }.associateWith { byId.getValue(it) }
        coroutineContext.ensureActive()
        _state.value = CleanupState(groups = groups, reasons = reasons, analyzed = true, members = groupedItems)
    }

    private fun publish(running: Boolean, done: Int, total: Int, stage: String) {
        _state.value = _state.value.copy(running = running, done = done, total = total, stage = stage)
    }

    /** Серая системная миниатюра ~[side] px: (значения, ширина, высота). */
    private fun thumbnailGray(item: MediaItem, side: Int): Triple<IntArray, Int, Int>? {
        val bmp = resolver.loadThumbnail(MediaStoreSource.uriOf(item), Size(side, side), null)
        return try { gray(bmp) } finally { bmp.recycle() }
    }

    private fun gray(bmp: Bitmap): Triple<IntArray, Int, Int> {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]
            px[i] = (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
        }
        return Triple(px, w, h)
    }

    private suspend fun sha256(item: MediaItem): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(MediaStoreSource.uriOf(item))?.use { input ->
            val buf = ByteArray(1 shl 16)
            var bytes = 0L
            while (true) {
                // A warm entrance can happen during a large-file hash, not
                // just between files. Retain the digest and resume after frame.
                HeavyWork.awaitIdle()
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) return null
                bytes += n
                if (bytes > item.sizeBytes) return null
                digest.update(buf, 0, n)
            }
            // An incomplete provider stream is never evidence that two originals are identical.
            if (bytes != item.sizeBytes) return null
            Unit
        } ?: return null
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun videoFrames(item: MediaItem): List<Fingerprint>? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(app, MediaStoreSource.uriOf(item))
            return listOf(0.1, 0.5, 0.9).map { f ->
                val bmp = r.getScaledFrameAtTime((item.durationMs * 1000 * f).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 96)
                    ?: return null
                try { val (g, w, h) = gray(bmp); Similarity.fingerprint(g, w, h) } finally { bmp.recycle() }
            }
        } finally {
            r.release()
        }
    }

    private fun quality(item: MediaItem): ShotQuality {
        val bmp = resolver.loadThumbnail(MediaStoreSource.uriOf(item), Size(512, 512), null)
        try {
            val (g, w, h) = gray(bmp)
            val (mean, clipped) = ShotScore.exposure(g)
            val sharp = ShotScore.sharpness(g, w, h)
            // Лица — встроенным детектором Android (без моделей и сети): число, уверенность, резкость в их области.
            val ew = w and 1.inv()
            val face565 = Bitmap.createBitmap(bmp, 0, 0, ew, h).copy(Bitmap.Config.RGB_565, false)
            val faces = arrayOfNulls<FaceDetector.Face>(5)
            val found = runCatching { FaceDetector(ew, h, faces.size).findFaces(face565, faces) }.getOrDefault(0)
            face565.recycle()
            var conf = 0.0
            var faceSharp = 0.0
            val mid = android.graphics.PointF()
            for (k in 0 until found) {
                val f = faces[k] ?: continue
                if (f.confidence() < 0.3f) continue
                conf += f.confidence()
                f.getMidPoint(mid)
                val r = f.eyesDistance() * 1.5f
                faceSharp = maxOf(faceSharp, ShotScore.sharpness(g, w, h, (mid.x - r).toInt(), (mid.y - r).toInt(), (mid.x + r).toInt(), (mid.y + r * 1.4f).toInt()))
            }
            val counted = (0 until found).count { (faces[it]?.confidence() ?: 0f) >= 0.3f }
            return ShotQuality(sharp, mean, clipped, counted, conf, faceSharp)
        } finally {
            bmp.recycle()
        }
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != VERSION) return
                val n = input.readInt()
                repeat(n) {
                    val id = input.readLong()
                    val r = Record(input.readUTF())
                    val flags = input.readInt()
                    if (flags and 1 != 0) r.photo = readFp(input)
                    if (flags and 2 != 0) r.video = List(3) { readFp(input) }
                    if (flags and 4 != 0) r.hash = input.readUTF()
                    if (flags and 8 != 0) r.quality = ShotQuality(input.readDouble(), input.readDouble(), input.readDouble(),
                        input.readInt(), input.readDouble(), input.readDouble())
                    cache[id] = r
                }
            }
        }.onFailure { cache.clear() }
    }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeInt(VERSION)
            out.writeInt(cache.size)
            for ((id, r) in cache) {
                out.writeLong(id); out.writeUTF(r.revision)
                val q = r.quality
                out.writeInt((if (r.photo != null) 1 else 0) or (if (r.video != null) 2 else 0) or (if (r.hash != null) 4 else 0) or (if (q != null) 8 else 0))
                r.photo?.let { writeFp(out, it) }
                r.video?.forEach { writeFp(out, it) }
                r.hash?.let { out.writeUTF(it) }
                if (q != null) {
                    out.writeDouble(q.sharpness); out.writeDouble(q.meanLuma); out.writeDouble(q.clipped)
                    out.writeInt(q.faces); out.writeDouble(q.faceConfidence); out.writeDouble(q.faceSharpness)
                }
            }
        }
        tmp.renameTo(file)
    }

    private fun readFp(input: DataInputStream): Fingerprint {
        val d = input.readLong()
        val g = ByteArray(256).also { input.readFully(it) }
        return Fingerprint(d, g)
    }

    private fun writeFp(out: DataOutputStream, fp: Fingerprint) {
        out.writeLong(fp.dHash)
        out.write(fp.gray16)
    }

    private companion object { const val VERSION = 2 }
}
