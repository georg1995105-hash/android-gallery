package io.personal.gallery.data.smart

/** The UI thread owns the lifecycle epochs. Optional process-wide analysis
 * pauses only while a new frame is awaited; the gate never prevents drawing.
 * A late/cancelled frame callback cannot unlock a later resume. */
enum class StartupContentPhase { LOADING, GALLERY, OTHER }

/** Owns the current resume and applied content phase. A loading frame is never
 * enough to start whole-library work. Permission/error and loaded-empty screens
 * can complete the gate as well; only a loaded gallery can start those jobs. */
internal class StartupFrameGate(
    private val ready: (Boolean) -> Unit,
    private val pauseIndexers: () -> (() -> Unit),
) {
    private var epoch = 0L
    private var active = false
    private var awaiting = false
    private var phase: StartupContentPhase? = null
    private var release: (() -> Unit)? = null

    fun begin(): Long {
        active = true
        phase = null
        return resetEpoch()
    }

    /** Called after Compose has applied its loading/content state. A phase
     * change invalidates any callback from the previous content generation. */
    fun contentApplied(content: StartupContentPhase): Long? {
        if (!active) return null
        if (phase != content) {
            phase = content
            resetEpoch()
        }
        return if (awaiting && content != StartupContentPhase.LOADING) epoch else null
    }

    fun submitted(token: Long): Boolean {
        if (!active || !awaiting || token != epoch || phase == null ||
            phase == StartupContentPhase.LOADING) return false
        awaiting = false
        releasePause()
        ready(true)
        return true
    }

    fun cancel() {
        epoch++
        active = false
        awaiting = false
        phase = null
        ready(false)
        releasePause()
    }

    private fun resetEpoch(): Long {
        epoch++
        awaiting = true
        ready(false)
        if (release == null) release = pauseIndexers()
        return epoch
    }

    private fun releasePause() {
        val done = release
        release = null
        done?.invoke()
    }
}
