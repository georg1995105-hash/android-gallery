package io.personal.gallery.core.selection

/** The top half selects, the bottom previews; this guard also excludes Trash. */
object HoldPreviewZone {
    fun allowed(enabled: Boolean, selectionActive: Boolean, trashMode: Boolean): Boolean =
        enabled && !selectionActive && !trashMode
}
