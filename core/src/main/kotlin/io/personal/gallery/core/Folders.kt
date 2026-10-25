package io.personal.gallery.core

data class FolderInfo(
    val bucketId: Long,
    val name: String,
    val relativePath: String?,
    val count: Int,
    val cover: MediaItem,
    val latestMs: Long,
)

object Folders {
    /**
     * Реальные папки по BUCKET_ID (родительский каталог файла) — без белого списка.
     * Порядок — по свежести последнего файла. [items] отсортированы от новых к старым.
     */
    fun build(items: List<MediaItem>): List<FolderInfo> {
        val byBucket = LinkedHashMap<Long, MutableList<MediaItem>>()
        for (item in items) byBucket.getOrPut(item.bucketId) { ArrayList() }.add(item)
        return byBucket.map { (bucketId, list) ->
            val cover = list.first()
            FolderInfo(
                bucketId = bucketId,
                name = displayName(cover.bucketName, cover.relativePath),
                relativePath = cover.relativePath,
                count = list.size,
                cover = cover,
                latestMs = cover.sortTimeMs,
            )
        }.sortedByDescending { it.latestMs }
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
