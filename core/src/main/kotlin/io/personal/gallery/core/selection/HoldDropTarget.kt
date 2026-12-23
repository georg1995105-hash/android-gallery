package io.personal.gallery.core.selection

import kotlin.math.abs

/** The rendered card edge, not the initial thumbnail, enters a stationary target.
 * Keeping is up; trash is down. Merely crossing a target never executes an action. */
object HoldDropTarget {
    fun choice(dx: Float, dy: Float, minimumTravel: Float, centerX: Float, centerY: Float,
        halfHeight: Float, upperLeft: Float, upperRight: Float, upperY: Float,
        lowerLeft: Float, lowerRight: Float, lowerY: Float): HoldReview.Choice {
        if (listOf(dx,dy,minimumTravel,centerX,centerY,halfHeight,upperLeft,upperRight,upperY,
                lowerLeft,lowerRight,lowerY).any { !it.isFinite() } ||
            minimumTravel <= 0f || halfHeight <= 0f ||
            abs(dy) < minimumTravel || abs(dy) < 1.5f*abs(dx)) return HoldReview.Choice.NEUTRAL
        return when {
            dy > 0f && centerX in lowerLeft..lowerRight && centerY+halfHeight >= lowerY -> HoldReview.Choice.TRASH
            dy < 0f && centerX in upperLeft..upperRight && centerY-halfHeight <= upperY -> HoldReview.Choice.KEEP
            else -> HoldReview.Choice.NEUTRAL
        }
    }
}

/** One preview region in every media grid; the remainder always keeps normal selection. */
object HoldPreviewZone {
    fun allowed(enabled: Boolean, selectionActive: Boolean, trashMode: Boolean): Boolean =
        enabled && !selectionActive && !trashMode

    fun inLeftQuarter(x:Float,width:Float):Boolean =
        x.isFinite() && width.isFinite() && width>0f && x>=0f && x<width*.25f
}
