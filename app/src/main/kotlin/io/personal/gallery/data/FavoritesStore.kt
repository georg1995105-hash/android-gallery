package io.personal.gallery.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.personal.gallery.core.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Избранное — локальная отметка пользователя. Файл не изменяется и не копируется.
 * Хранится id и опознавательные метаданные, чтобы найти файл после переиндексации MediaStore.
 */
class FavoritesStore(context: Context) {
    private val helper = Helper(context.applicationContext)
    private val mutex = Mutex()
    private val _ids = MutableStateFlow<Set<Long>>(emptySet())
    val ids: StateFlow<Set<Long>> = _ids

    /** Записи, для которых файл сейчас не найден (удалён, на извлечённой карте, нет доступа). */
    private val _orphans = MutableStateFlow(0)
    val orphans: StateFlow<Int> = _orphans

    private data class Row(val id: Long, val name: String?, val size: Long, val path: String?)

    suspend fun load() = io {
        _ids.value = readRows().mapTo(HashSet()) { it.id }
    }

    /** Экспортирует и временно недоступные файлы; исходные медиа не открываются. */
    suspend fun backupEntries(): List<FavoriteBackupRef> = io {
        val rows = mutableListOf<FavoriteBackupRef>()
        helper.readableDatabase.query(TABLE, arrayOf(COL_VOLUME, COL_PATH, COL_NAME, COL_SIZE), null, null, null, null, null).use { c ->
            while (c.moveToNext()) rows += FavoriteBackupRef(c.getString(0), c.getString(1), c.getString(2), c.getLong(3))
        }
        rows
    }

    suspend fun add(items: Collection<MediaItem>) = io {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            for (item in items) {
                val values = ContentValues().apply {
                    put(COL_ID, item.id)
                    put(COL_VOLUME, item.volume)
                    put(COL_NAME, item.displayName)
                    put(COL_SIZE, item.sizeBytes)
                    put(COL_MODIFIED, item.dateModifiedSec)
                    put(COL_PATH, item.relativePath)
                    put(COL_ADDED, now)
                }
                db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _ids.value = _ids.value + items.map { it.id }
    }

    suspend fun remove(ids: Collection<Long>) = io {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            ids.forEach { db.delete(TABLE, "$COL_ID = ?", arrayOf(it.toString())) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _ids.value = _ids.value - ids.toSet()
    }

    /**
     * Сверка с медиатекой после загрузки. Если id исчез, но есть файл с тем же именем и размером
     * (перемещение/переиндексация) — отметка переносится на него. Записи без файла не удаляются:
     * файл может быть на временно недоступном носителе.
     */
    suspend fun reconcile(library: Map<Long, MediaItem>, fullAccess: Boolean) = io {
        val rows = readRows()
        if (!fullAccess || library.isEmpty()) {
            _ids.value = rows.mapTo(HashSet()) { it.id }
            return@io
        }
        val missing = rows.filter { it.id !in library }
        if (missing.isNotEmpty()) {
            val taken = rows.mapTo(HashSet()) { it.id }
            val byNameSize = HashMap<String, MediaItem>()
            library.values.forEach { item -> byNameSize.putIfAbsent("${item.displayName}|${item.sizeBytes}", item) }
            val db = helper.writableDatabase
            for (row in missing) {
                val candidate = byNameSize["${row.name}|${row.size}"] ?: continue
                if (candidate.id in taken) continue
                val values = ContentValues().apply {
                    put(COL_ID, candidate.id)
                    put(COL_VOLUME, candidate.volume)
                    put(COL_PATH, candidate.relativePath)
                    put(COL_MODIFIED, candidate.dateModifiedSec)
                }
                db.update(TABLE, values, "$COL_ID = ?", arrayOf(row.id.toString()))
                taken -= row.id
                taken += candidate.id
            }
        }
        val after = readRows()
        _ids.value = after.mapTo(HashSet()) { it.id }
        _orphans.value = after.count { it.id !in library }
    }

    private fun readRows(): List<Row> {
        val rows = ArrayList<Row>()
        helper.readableDatabase.query(TABLE, arrayOf(COL_ID, COL_NAME, COL_SIZE, COL_PATH), null, null, null, null, null)
            .use { c ->
                while (c.moveToNext()) {
                    rows += Row(c.getLong(0), c.getString(1), c.getLong(2), c.getString(3))
                }
            }
        return rows
    }

    private suspend fun <T> io(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "gallery.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $TABLE (" +
                    "$COL_ID INTEGER PRIMARY KEY, $COL_VOLUME TEXT, $COL_NAME TEXT, $COL_SIZE INTEGER, " +
                    "$COL_MODIFIED INTEGER, $COL_PATH TEXT, $COL_ADDED INTEGER)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private companion object {
        const val TABLE = "favorites"
        const val COL_ID = "media_id"
        const val COL_VOLUME = "volume"
        const val COL_NAME = "display_name"
        const val COL_SIZE = "size"
        const val COL_MODIFIED = "date_modified"
        const val COL_PATH = "relative_path"
        const val COL_ADDED = "added_at"
    }
}
