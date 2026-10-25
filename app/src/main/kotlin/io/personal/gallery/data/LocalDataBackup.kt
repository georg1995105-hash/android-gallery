package io.personal.gallery.data

import io.personal.gallery.core.GridProfile
import io.personal.gallery.core.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Переносимые ссылки: MediaStore ID после переустановки/переиндексации не считается идентичностью файла. */
data class FavoriteBackupRef(val volume: String?, val path: String?, val name: String?, val size: Long)
data class LocalBackupSnapshot(
    val columns: Map<GridProfile, Int>, val lastTab: String?, val favorites: List<FavoriteBackupRef>,
)
data class LocalBackupResult(val restored: Int, val unresolved: Int)

/** Только избранное и настройки. Фото, видео, кэши и разрешения в резервный файл не входят. */
object LocalDataBackup {
    private const val FORMAT = "io.personal.gallery.local-backup"
    private const val MAX_BYTES = 8 * 1024 * 1024

    suspend fun write(out: OutputStream, favorites: FavoritesStore, settings: SettingsStore) = withContext(Dispatchers.IO) {
        val refs = favorites.backupEntries()
        val columns = JSONObject().apply { settings.columns.value.forEach { (p, n) -> put(p.name, n) } }
        val json = JSONObject().apply {
            put("format", FORMAT)
            put("version", 1)
            put("columns", columns)
            put("lastTab", settings.lastTab ?: JSONObject.NULL)
            put("favorites", JSONArray().apply {
                refs.forEach { ref -> put(JSONObject().apply {
                    put("volume", ref.volume ?: JSONObject.NULL)
                    put("path", ref.path ?: JSONObject.NULL)
                    put("name", ref.name ?: JSONObject.NULL)
                    put("size", ref.size)
                }) }
            })
        }
        val bytes = json.toString(2).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Резервный файл превышает 8 МБ" }
        out.write(bytes)
        out.flush()
    }

    /** Полностью проверяет файл до любых изменений локальных данных. */
    fun read(input: InputStream): LocalBackupSnapshot {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(bytes.size() + n <= MAX_BYTES) { "Резервный файл превышает 8 МБ" }
            bytes.write(buffer, 0, n)
        }
        val json = JSONObject(bytes.toString("UTF-8"))
        require(json.getString("format") == FORMAT && json.get("version") == 1) { "Неизвестный формат резервного файла" }
        val cols = json.getJSONObject("columns")
        val columns = GridProfile.entries.associateWith { p ->
            val n = cols.get(p.name)
            require(n is Int && n in p.min..p.max) { "Некорректное число колонок" }
            n
        }
        val tab = if (json.isNull("lastTab")) null else json.getString("lastTab")
        require(tab == null || tab in setOf("PHOTOS", "FOLDERS", "FAVORITES", "TRASH")) { "Неизвестная вкладка" }
        fun JSONObject.nullable(key: String, max: Int): String? =
            if (isNull(key)) null else getString(key).also { require(it.length <= max) { "Слишком длинное поле $key" } }
        val rows = json.getJSONArray("favorites")
        require(rows.length() <= 100_000) { "Слишком много записей избранного" }
        val refs = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            FavoriteBackupRef(row.nullable("volume", 256), row.nullable("path", 4096), row.nullable("name", 1024),
                row.getLong("size").also { require(it >= 0) { "Некорректный размер файла" } })
        }
        return LocalBackupSnapshot(columns, tab, refs)
    }

    suspend fun restore(
        snapshot: LocalBackupSnapshot, library: Collection<MediaItem>, favorites: FavoritesStore, settings: SettingsStore,
    ): LocalBackupResult {
        val byNameSize = library.groupBy { it.displayName to it.sizeBytes }
        val resolved = linkedMapOf<Long, MediaItem>()
        var unresolved = 0
        for (ref in snapshot.favorites) {
            val candidates = ref.name?.let { byNameSize[it to ref.size] }.orEmpty()
            val exact = candidates.filter { (ref.volume == null || ref.volume == it.volume) && ref.path == it.relativePath }
            val match = exact.singleOrNull() ?: if (exact.isEmpty()) candidates.singleOrNull() else null
            if (match == null) unresolved++ else resolved[match.id] = match
        }
        // add() — транзакция и объединение; существующее избранное не удаляется.
        if (resolved.isNotEmpty()) favorites.add(resolved.values)
        snapshot.columns.forEach { (p, n) -> settings.setColumns(p, n) }
        settings.lastTab = snapshot.lastTab
        return LocalBackupResult(resolved.size, unresolved)
    }
}
