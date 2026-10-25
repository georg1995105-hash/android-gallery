package io.personal.gallery.ui.nav

import android.os.Parcelable
import io.personal.gallery.core.GridModel
import io.personal.gallery.core.MediaItem
import io.personal.gallery.data.media.Library
import kotlinx.parcelize.Parcelize
import java.time.LocalDate
import java.time.ZoneId

/** Четыре постоянные вкладки нижней панели. */
enum class Tab(val title: String) {
    PHOTOS("Фото"),
    FOLDERS("Папки"),
    FAVORITES("Избранное"),
    TRASH("Корзина"),
}

/** Набор медиа, из которого открыта сетка или просмотр. Логические подборки не создают копий файлов. */
sealed interface MediaSource : Parcelable {
    @Parcelize data object All : MediaSource
    @Parcelize data object AllPhotos : MediaSource
    @Parcelize data object AllVideos : MediaSource
    @Parcelize data class Bucket(val bucketId: Long, val name: String) : MediaSource
    @Parcelize data object Favorites : MediaSource
    @Parcelize data object Trash : MediaSource
}

/** Полноэкранные слои поверх вкладок. */
sealed interface Overlay : Parcelable {
    /** [focusId] — показать этот элемент, когда он появится (например, только что сохранённую копию). */
    @Parcelize data class Viewer(val source: MediaSource, val startId: Long, val focusId: Long? = null) : Overlay
    @Parcelize data class PhotoEditor(val itemId: Long) : Overlay
    @Parcelize data class VideoEditor(val itemId: Long) : Overlay
    @Parcelize data object Settings : Overlay
    @Parcelize data object Diagnostics : Overlay
}

fun itemsFor(source: MediaSource, library: Library, favorites: Set<Long>): List<MediaItem> = when (source) {
    MediaSource.All -> library.items
    MediaSource.AllPhotos -> library.items.filter { !it.isVideo }
    MediaSource.AllVideos -> library.items.filter { it.isVideo }
    is MediaSource.Bucket -> library.items.filter { it.bucketId == source.bucketId }
    MediaSource.Favorites -> if (favorites.isEmpty()) emptyList() else library.items.filter { it.id in favorites }
    MediaSource.Trash -> library.trash
}

fun gridModelFor(source: MediaSource, library: Library, items: List<MediaItem>): GridModel {
    if (source == MediaSource.All) return library.photosModel
    val zone = ZoneId.systemDefault()
    return GridModel.build(items, zone, LocalDate.now(zone).year, withHeaders = source != MediaSource.Trash)
}

fun GridModel.itemById(id: Long): MediaItem? {
    val index = entryIndexOf(id)
    if (index < 0) return null
    return (entries[index] as? io.personal.gallery.core.MediaEntry)?.item
}
