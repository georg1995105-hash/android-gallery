package io.personal.gallery.core

/** Откуда взята дата сортировки элемента. Показывается в «Сведениях». */
enum class DateSource { TAKEN, MODIFIED, ADDED }

/**
 * Лёгкая запись о медиафайле из MediaStore. Содержимое файла не хранится.
 * [id] — `_ID` MediaStore, для выделения применяется только при однозначном соответствии URI.
 */
data class MediaItem(
    val id: Long,
    val volume: String,
    val isVideo: Boolean,
    val mimeType: String?,
    val displayName: String,
    val sortTimeMs: Long,
    val dateSource: DateSource,
    val dateModifiedSec: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
    val sizeBytes: Long,
    val bucketId: Long,
    val bucketName: String?,
    val relativePath: String?,
    /** Срок окончательного удаления из системной корзины (секунды), только для элементов корзины. */
    val expiresSec: Long? = null,
    /** Same numeric id resolves to distinct mounted volume/type URIs. Never pass to id-based commands. */
    val ambiguousId: Boolean = false,
    /** MediaStore revision on API 30+, not a file identity outside this volume. */
    val generationModified: Long = 0L,
    /** Generations may restart when Android rebuilds a volume's media database. */
    val volumeVersion: String = "",
) {
    /** Only compare within the same id. The provider version is opaque, so it comes last. */
    val cacheRevision: String get() =
        "$volume:$isVideo:$generationModified:$dateModifiedSec:$sizeBytes:${width}x$height:$orientation:$volumeVersion"

    /** Размеры с учётом поворота из EXIF/метаданных. */
    val displayWidth: Int get() = if (orientation == 90 || orientation == 270) height else width
    val displayHeight: Int get() = if (orientation == 90 || orientation == 270) width else height
}

object MediaDates {
    // Даты раньше 1990 года и сильно в будущем считаются недостоверными (битый EXIF, сброс часов).
    private const val MIN_PLAUSIBLE_MS = 631_152_000_000L // 1990-01-01
    private const val FUTURE_TOLERANCE_MS = 24L * 60 * 60 * 1000

    /**
     * Единое правило даты сортировки: дата съёмки, если достоверна,
     * иначе дата изменения, иначе дата добавления.
     */
    fun resolve(dateTakenMs: Long?, modifiedSec: Long, addedSec: Long, nowMs: Long): Pair<Long, DateSource> {
        val maxMs = nowMs + FUTURE_TOLERANCE_MS
        if (dateTakenMs != null && dateTakenMs in MIN_PLAUSIBLE_MS..maxMs) return dateTakenMs to DateSource.TAKEN
        val modifiedMs = modifiedSec * 1000
        if (modifiedMs in MIN_PLAUSIBLE_MS..maxMs) return modifiedMs to DateSource.MODIFIED
        return addedSec.coerceAtLeast(0) * 1000 to DateSource.ADDED
    }

    /** Обратная хронология; при равных датах — по id, чтобы порядок был стабильным. */
    val newestFirst: Comparator<MediaItem> =
        compareByDescending<MediaItem> { it.sortTimeMs }.thenByDescending { it.id }
}
