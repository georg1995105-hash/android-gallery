package io.personal.gallery.ui.common

import android.view.View
import android.view.ViewTreeObserver

/** Observes the next real window frame without withholding pre-draw or changing
 * system transitions. Hardware commit is a submission to the swap chain, not
 * a claim about the launcher's physical presentation. If unavailable, a posted
 * completion after an actual draw traversal prevents the optional work waiting
 * forever for a renderer callback. All observer mutations are on the UI thread. */
internal class StartupFrameObserver(
    private val view: View,
    private val onSubmitted: () -> Unit,
) : View.OnAttachStateChangeListener {
    private var closed = false
    private var epoch = 0
    private var observer: ViewTreeObserver? = null
    private var drawListener: ViewTreeObserver.OnDrawListener? = null
    private var frameCommit: Runnable? = null
    private var postedCommit: Runnable? = null
    private var fallback: Runnable? = null

    fun start() {
        if (closed) return
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) arm()
    }

    private fun arm() {
        if (closed || observer != null) return
        val current = view.viewTreeObserver
        if (!current.isAlive) return
        observer = current
        val ticket = ++epoch
        fun complete() {
            if (closed || ticket != epoch || !view.isAttachedToWindow) return
            close()
            onSubmitted()
        }

        // minSdk 30: this callback is available, but only hardware rendering
        // actually dispatches it. Deliver its completion on the View's UI thread.
        val commitOnMain = Runnable { complete() }
        postedCommit = commitOnMain
        var committedCallbackRegistered = false
        if (view.isHardwareAccelerated) {
            val callback = Runnable { view.post(commitOnMain) }
            try {
                current.registerFrameCommitCallback(callback)
                frameCommit = callback
                committedCallbackRegistered = true
            } catch (_: IllegalStateException) {
                // A stale observer is handled by the actual-draw fallback.
            } catch (_: UnsupportedOperationException) {
                // Renderer cannot report submissions on this device.
            }
        }

        // Fallback is armed ONLY by the first real onDraw, never by a timer
        // started at onResume/onCreate. Give the hardware report first chance
        // when installed; on software rendering a post suffices.
        val fallbackOnMain = Runnable { complete() }
        fallback = fallbackOnMain
        var sawDraw = false
        val listener = ViewTreeObserver.OnDrawListener {
            if (!sawDraw && !closed && ticket == epoch) {
                sawDraw = true
                view.postDelayed(fallbackOnMain, if (committedCallbackRegistered) 180L else 0L)
            }
        }
        drawListener = listener
        current.addOnDrawListener(listener)
        // Warm resume might not otherwise need a render. Request one ordinary
        // invalidation, without changing layout or waiting for the library.
        view.postInvalidateOnAnimation()
    }

    private fun disarm() {
        epoch++
        postedCommit?.let { view.removeCallbacks(it) }
        fallback?.let { view.removeCallbacks(it) }
        observer?.takeIf { it.isAlive }?.let { old ->
            frameCommit?.let { runCatching { old.unregisterFrameCommitCallback(it) } }
            // All callers run outside OnDraw (lifecycle callback or posted completion).
            drawListener?.let { runCatching { old.removeOnDrawListener(it) } }
        }
        observer = null
        frameCommit = null
        postedCommit = null
        fallback = null
        drawListener = null
    }

    fun close() {
        if (closed) return
        closed = true
        view.removeOnAttachStateChangeListener(this)
        disarm()
    }

    override fun onViewAttachedToWindow(v: View) { arm() }
    override fun onViewDetachedFromWindow(v: View) { disarm() }
}
