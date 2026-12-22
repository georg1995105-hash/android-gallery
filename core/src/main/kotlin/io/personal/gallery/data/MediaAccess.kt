package io.personal.gallery.data

/** Actual Android media visibility, not merely whether some media can be queried.
 * Only FULL can reconcile favourite entries absent from the returned snapshot. */
enum class MediaAccess(val limitedMessage: String? = null, val canReselect: Boolean = false) {
    NONE,
    PARTIAL("Открыт доступ только к выбранным фото и видео", true),
    FULL,
    PHOTOS("Открыт доступ только к фото"),
    VIDEOS("Открыт доступ только к видео"),
    PHOTOS_AND_SELECTED("Открыт доступ ко всем фото; доступ к видео ограничен", true),
    VIDEOS_AND_SELECTED("Открыт доступ ко всем видео; доступ к фото ограничен", true);

    companion object {
        fun fromGrants(api: Int, legacy: Boolean, images: Boolean, videos: Boolean, selected: Boolean): MediaAccess {
            if (api < 33) return if (legacy) FULL else NONE
            val subset = api >= 34 && selected
            return when {
                images && videos -> FULL
                images -> if (subset) PHOTOS_AND_SELECTED else PHOTOS
                videos -> if (subset) VIDEOS_AND_SELECTED else VIDEOS
                subset -> PARTIAL
                else -> NONE
            }
        }
    }
}
