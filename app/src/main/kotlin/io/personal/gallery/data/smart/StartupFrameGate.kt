package io.personal.gallery.data.smart

/** The UI thread owns the lifecycle epochs. Optional process-wide analysis
 * pauses only while a new frame is awaited; the gate never prevents drawing.
 * A late/cancelled frame callback cannot unlock a later resume. */
internal class StartupFrameGate(
    private val ready: (Boolean) -> Unit,
    private val pauseIndexers: () -> (() -> Unit),
) {
    private var epoch = 0L
    private var awaiting = false
    private var release: (() -> Unit)? = null

    fun begin(): Long {
        epoch++
        awaiting = true
        ready(false)
        if (release == null) release = pauseIndexers()
        return epoch
    }

    fun submitted(token: Long): Boolean {
        if (!awaiting || token != epoch) return false
        awaiting = false
        releasePause()
        ready(true)
        return true
    }

    fun cancel() {
        epoch++
        awaiting = false
        ready(false)
        releasePause()
    }

    private fun releasePause() {
        val done = release
        release = null
        done?.invoke()
    }
}
