package io.personal.gallery.data.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import io.personal.gallery.core.MediaDates
import io.personal.gallery.core.MediaItem

/** Чтение медиатеки из MediaStore. Только метаданные — файлы не открываются. */
object MediaStoreSource {
    private val collection: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private val mediaSelection =
        "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

    private val projection = arrayOf(
        MediaStore.Files.FileColumns._ID,
        MediaStore.Files.FileColumns.MEDIA_TYPE,
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.DATE_TAKEN,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.GENERATION_MODIFIED,
        MediaStore.MediaColumns.DATE_ADDED,
        MediaStore.MediaColumns.DURATION,
        MediaStore.MediaColumns.WIDTH,
        MediaStore.MediaColumns.HEIGHT,
        MediaStore.MediaColumns.ORIENTATION,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.BUCKET_ID,
        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.VOLUME_NAME,
        MediaStore.MediaColumns.DATE_EXPIRES,
    )

    /** Фото и видео: обычные ([trashed] = false) или находящиеся в системной корзине. */
    fun query(
        resolver: ContentResolver, trashed: Boolean, nowMs: Long = System.currentTimeMillis(),
        versions: Map<String, String>? = null,
    ): List<MediaItem> {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "($mediaSelection) AND ${MediaStore.MediaColumns.IS_TRASHED} = ${if (trashed) 1 else 0}")
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
        }
        val out = ArrayList<MediaItem>()
        // A newly mounted volume or a provider error cannot authorize reusing old fingerprints.
        val unknownVersion = "unverified-" + android.os.SystemClock.elapsedRealtimeNanos()
        checkNotNull(resolver.query(collection, projection, args, null)) { "Медиатека не ответила" }.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val iModified = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val iGeneration = c.getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_MODIFIED)
            val iAdded = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iDuration = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
            val iWidth = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val iHeight = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            val iOrientation = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
            val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
            val iBucketName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val iVolume = c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)
            val iExpires = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
            val expectedRows = c.count
            out.ensureCapacity(expectedRows)
            while (c.moveToNext()) {
                val taken = if (c.isNull(iTaken)) null else c.getLong(iTaken)
                val modified = c.getLong(iModified)
                val (sortTime, source) = MediaDates.resolve(taken, modified, c.getLong(iAdded), nowMs)
                val volume = c.getString(iVolume) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                out += MediaItem(
                    id = c.getLong(iId),
                    volume = volume,
                    volumeVersion = if (versions == null) "" else versions[volume] ?: unknownVersion,
                    isVideo = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                    mimeType = c.getString(iMime),
                    displayName = c.getString(iName) ?: "",
                    sortTimeMs = sortTime,
                    dateSource = source,
                    dateModifiedSec = modified,
                    durationMs = c.getLong(iDuration),
                    width = c.getInt(iWidth),
                    height = c.getInt(iHeight),
                    orientation = c.getInt(iOrientation),
                    generationModified = c.getLong(iGeneration),
                    sizeBytes = c.getLong(iSize),
                    bucketId = c.getLong(iBucket),
                    bucketName = c.getString(iBucketName),
                    relativePath = c.getString(iPath),
                    expiresSec = if (trashed && !c.isNull(iExpires)) c.getLong(iExpires) else null,
                )
            }
            check(out.size == expectedRows) { "Медиатека вернула неполный список" }
        }
        out.sortWith(MediaDates.newestFirst)
        return out
    }

    fun uriOf(item: MediaItem): Uri {
        val base = if (item.isVideo) MediaStore.Video.Media.getContentUri(item.volume)
        else MediaStore.Images.Media.getContentUri(item.volume)
        return ContentUris.withAppendedId(base, item.id)
    }

    enum class Match { NORMAL, TRASHED, ANY }

    /** Сколько из [ids] сейчас находится в указанном состоянии. Используется для честного отчёта об операции. */
    fun countMatching(resolver: ContentResolver, ids: Collection<Long>, match: Match): Int {
        var total = 0
        ids.chunked(500).forEach { chunk ->
            val args = Bundle().apply {
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.Files.FileColumns._ID} IN (${chunk.joinToString(",")})",
                )
                when (match) {
                    Match.NORMAL -> Unit
                    Match.TRASHED -> putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
                    Match.ANY -> putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }
            }
            checkNotNull(resolver.query(collection, arrayOf(MediaStore.Files.FileColumns._ID), args, null)) { "Медиатека не ответила" }.use { total += it.count }
        }
        return total
    }

    /** Read actual provider flags on each original physical volume, never subtract global IDs. */
    fun verifiedCount(context: Context, items: List<MediaItem>, previous: Match): Int {
        val volumes = MediaStore.getExternalVolumeNames(context)
        var confirmed = 0
        for ((volume, group) in items.groupBy { it.volume }) {
            check(volume in volumes) { "Том недоступен" }
            for (chunk in group.map { it.id }.distinct().chunked(300)) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Files.FileColumns._ID} IN (${chunk.joinToString(",") { "?" }})")
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.map { it.toString() }.toTypedArray())
                }
                val rows = mutableMapOf<Long, Boolean>()
                val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.IS_TRASHED)
                val cursor = context.contentResolver.query(MediaStore.Files.getContentUri(volume), projection, args, null)
                    ?: error("Медиатека не ответила")
                cursor.use { c ->
                    val id = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val trash = c.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)
                    val expectedRows = c.count
                    var read = 0
                    while (c.moveToNext()) {
                        read++
                        val key = c.getLong(id)
                        if (key in chunk && !c.isNull(trash)) rows[key] = c.getInt(trash) != 0
                        else if (key in chunk) error("Неизвестный статус файла")
                    }
                    check(read == expectedRows) { "Медиатека вернула неполный ответ" }
                }
                confirmed += when (previous) {
                    Match.NORMAL -> chunk.count { rows[it] == true }
                    Match.TRASHED -> chunk.count { rows[it] == false }
                    Match.ANY -> {
                        check(io.personal.gallery.data.Permissions.current(context) == io.personal.gallery.data.MediaAccess.FULL) {
                            "Ограниченный доступ к медиатеке"
                        }
                        chunk.count { it !in rows }
                    }
                }
            }
        }
        check(items.map { it.volume }.distinct().all(MediaStore.getExternalVolumeNames(context)::contains)) { "Том недоступен" }
        return confirmed
    }

    /** The app's confirmation may have been open while another gallery restored or changed a row.
     * Require an exact match for every item immediately before requesting Android's own confirmation. */
    internal fun stillTrashed(context: Context, items: List<MediaItem>): Boolean {
        if (items.isEmpty() || items.any { it.ambiguousId || it.volumeVersion.isEmpty() } ||
            items.distinctBy { it.id }.size != items.size) return false
        val volumes = MediaStore.getExternalVolumeNames(context)
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
        )
        for ((volume, group) in items.groupBy { it.volume }) {
            if (volume !in volumes) return false
            val version = MediaStore.getVersion(context, volume)
            if (group.any { it.volumeVersion != version }) return false
            for (chunk in group.chunked(300)) {
                val expected = chunk.associateBy { it.id }.toMutableMap()
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Files.FileColumns._ID} IN (${chunk.joinToString(",") { "?" }})")
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.map { it.id.toString() }.toTypedArray())
                }
                val rows = context.contentResolver.query(MediaStore.Files.getContentUri(volume), columns, args, null)
                    ?: return false
                rows.use { c ->
                    if (c.count != expected.size) return false
                    while (c.moveToNext()) {
                        val item = expected.remove(c.getLong(0)) ?: return false
                        val type = if (item.isVideo) MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                            else MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                        if (c.getInt(1) != 1 || c.isNull(2) || c.getLong(2) != item.generationModified ||
                            c.getInt(3) != type || c.getString(4) != volume || c.isNull(5) ||
                            c.getLong(5) != item.sizeBytes || c.getString(6) != item.displayName ||
                            c.getString(7) != item.relativePath) return false
                    }
                }
                if (expected.isNotEmpty()) return false
            }
        }
        return true
    }

    data class RetryTarget(val item: MediaItem, val generationAdded: Long)

    /** Confirm exact URI, real row identity and original metadata on its mounted volume.
     * Missing or replaced rows, unknown state and query errors never grant a retry. */
    fun stillNormal(context: Context, items: List<MediaItem>): List<RetryTarget> {
        val volumes = MediaStore.getExternalVolumeNames(context)
        val out = ArrayList<RetryTarget>()
        for ((volume, group) in items.groupBy { it.volume }) {
            if (volume !in volumes) continue
            for (chunk in group.chunked(300)) {
                val byId = chunk.associateBy { it.id }
                val cols = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.IS_TRASHED,
                    MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.GENERATION_ADDED)
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Files.FileColumns._ID} IN (${byId.keys.joinToString(",") { "?" }})")
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, byId.keys.map { it.toString() }.toTypedArray())
                }
                val cursor = context.contentResolver.query(MediaStore.Files.getContentUri(volume), cols, args, null)
                    ?: error("Медиатека не ответила")
                cursor.use { c ->
                    while(c.moveToNext()) {
                        val item = byId[c.getLong(0)] ?: continue
                        if (!c.isNull(1) && c.getInt(1) == 0 && item.displayName.isNotEmpty() &&
                            c.getString(2) == item.displayName && !c.isNull(3) && c.getLong(3) == item.sizeBytes &&
                            item.relativePath != null && c.getString(4) == item.relativePath && !c.isNull(5))
                            out.add(RetryTarget(item, c.getLong(5)))
                    }
                }
            }
        }
        return out
    }

    /** Must be called after a new successful system write grant for this exact URI;
     * guarded against replacement, concurrent updates, and permanent deletion. */
    fun retryTrash(context: Context, target: RetryTarget) {
        val item = target.item
        val path = item.relativePath ?: return
        val uri = uriOf(item)
        if (context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val values = android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }
        val selection = "${MediaStore.MediaColumns.IS_TRASHED}=0 AND ${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
            "${MediaStore.MediaColumns.SIZE}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.GENERATION_ADDED}=?"
        context.contentResolver.update(uri, values, selection, arrayOf(item.displayName, item.sizeBytes.toString(), path, target.generationAdded.toString()))
    }

    internal data class VolumeStamp(val version: String, val generation: Long)

    /** Read once per mounted volume, never per file. A database reset invalidates that volume only. */
    internal fun snapshot(context: Context): Map<String, VolumeStamp> =
        MediaStore.getExternalVolumeNames(context).sorted().associateWith { volume ->
            VolumeStamp(checkNotNull(MediaStore.getVersion(context, volume)), MediaStore.getGeneration(context, volume))
        }

    fun stamp(context: Context): String = snapshot(context).entries.joinToString("|") { (volume, state) ->
        "$volume:${state.version}:${state.generation}"
    }
}
