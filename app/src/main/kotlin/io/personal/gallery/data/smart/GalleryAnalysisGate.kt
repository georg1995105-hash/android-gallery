package io.personal.gallery.data.smart

/** Counts visible MainActivity instances without stopping/restarting index jobs.
 * The returned pause token is consumed exactly once, even on recreation, quick
 * Home/return or multiple activity instances. Initial probe/test access may run
 * before the first activity; only an actual transition to zero pauses. */
internal class GalleryAnalysisGate(private val beginPause: () -> (() -> Unit)) {
    private var visible = 0
    private var release: (() -> Unit)? = null

    @Synchronized fun enter() {
        if (visible++ == 0) {
            val resume = release
            release = null
            resume?.invoke()
        }
    }

    @Synchronized fun leave() {
        if (visible == 0) return
        if (--visible == 0) {
            check(release == null)
            release = beginPause()
        }
    }
}
