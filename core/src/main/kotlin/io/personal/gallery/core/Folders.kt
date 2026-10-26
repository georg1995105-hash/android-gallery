package io.personal.gallery.core

data class FolderInfo(
    val bucketId: Long,
    val name: String,
    val relativePath: String?,
    val count: Int,
    val cover: MediaItem,
    val latestMs: Long,
    val sizeBytes: Long = 0,
)

data class MediaTotals(val count: Int = 0, val sizeBytes: Long = 0, val cover: MediaItem? = null)

object Folders {
    /**
     * Реальные папки по BUCKET_ID (родительский каталог файла) — без белого списка.
     * Порядок — по свежести последнего файла. [items] отсортированы от новых к старым.
     */
    fun build(items: List<MediaItem>): List<FolderInfo> {
        class Bucket(val cover: MediaItem, var count: Int = 0, var bytes: Long = 0)
        val byBucket = LinkedHashMap<Long, Bucket>()
        for (item in items) {
            val bucket = byBucket.getOrPut(item.bucketId) { Bucket(item) }
            bucket.count++
            bucket.bytes += item.sizeBytes.coerceAtLeast(0)
        }
        return byBucket.map { (id, bucket) ->
            val cover = bucket.cover
            FolderInfo(id, displayName(cover.bucketName, cover.relativePath), cover.relativePath,
                bucket.count, cover, cover.sortTimeMs, bucket.bytes)
        }.sortedByDescending { it.latestMs }
    }

    /** Virtual totals contain only the supplied accessible snapshot; no physical-file reads. */
    fun totals(items: List<MediaItem>, video: Boolean): MediaTotals {
        var count = 0
        var bytes = 0L
        var cover: MediaItem? = null
        for (item in items) if (item.isVideo == video) {
            count++
            bytes += item.sizeBytes.coerceAtLeast(0)
            if (cover == null) cover = item
        }
        return MediaTotals(count, bytes, cover)
    }

    /** Человекочитаемые названия для типичных папок; остальные — как есть. */
    fun displayName(bucketName: String?, relativePath: String?): String {
        val path = relativePath.orEmpty().trimEnd('/').lowercase()
        val name = bucketName?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/').ifBlank { "Без названия" }
        return when {
            path == "dcim/camera" -> "Камера"
            name.equals("Screenshots", true) || name.equals("Screenshot", true) -> "Скриншоты"
            name.equals("Screen recordings", true) || name.equals("ScreenRecorder", true) ||
                name.equals("Screenrecorder", true) -> "Записи экрана"
            path == "download" || path == "downloads" -> "Загрузки"
            name.equals("WhatsApp Images", true) -> "WhatsApp"
            name.equals("WhatsApp Video", true) -> "WhatsApp видео"
            name.equals("WhatsApp Animated Gifs", true) -> "WhatsApp GIF"
            name.equals("Telegram Images", true) -> "Telegram"
            name.equals("Telegram Video", true) -> "Telegram видео"
            path == "pictures" -> "Изображения"
            path == "movies" -> "Фильмы"
            path == "dcim" -> "DCIM"
            else -> name
        }
    }
}

object TrashInfo {
    /** Дней до окончательного удаления по данным системы или null, если срок неизвестен. */
    fun daysLeft(expiresSec: Long?, nowMs: Long): Int? {
        if (expiresSec == null || expiresSec <= 0) return null
        val leftMs = expiresSec * 1000 - nowMs
        if (leftMs <= 0) return 0
        return ((leftMs + 86_399_999L) / 86_400_000L).toInt()
    }
}
