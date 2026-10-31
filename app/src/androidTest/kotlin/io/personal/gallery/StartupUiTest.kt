package io.personal.gallery

import android.Manifest
import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The launch window must hand over to a loaded screen, including after Activity recreation. */
@RunWith(AndroidJUnit4::class)
class StartupUiTest {
    @get:Rule
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @Test fun firstDrawHasLoadedLibraryAndReturnStillDraws() {
        val app = testContext.applicationContext as GalleryApp
        val drawn = CountDownLatch(2)
        val everyFirstFrameReady = AtomicBoolean(true)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !is MainActivity) return
                val view = activity.window.decorView
                var first = true
                view.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                    override fun onDraw() {
                        if (!first) return
                        first = false
                        if (!app.container.media.library.value.loaded) everyFirstFrameReady.set(false)
                        drawn.countDown()
                        view.post { view.viewTreeObserver.removeOnDrawListener(this) }
                    }
                })
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(callbacks)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // waitForIdleSync alone can precede the first frame; wait for the actual draw.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                while (drawn.count == 2L && System.nanoTime() < deadline) Thread.sleep(20)
                assertTrue("Initial screen did not draw", drawn.count < 2L)
                scenario.recreate()
                assertTrue("Recreated screen did not draw", drawn.await(30, TimeUnit.SECONDS))
                assertTrue("A blank/loading frame was drawn before the library was ready", everyFirstFrameReady.get())
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { assertTrue(app.container.media.library.value.loaded) }
            }
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }
}
