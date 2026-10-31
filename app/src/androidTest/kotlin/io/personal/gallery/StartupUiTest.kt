package io.personal.gallery

import android.Manifest
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.data.FavoritesStore
import io.personal.gallery.data.Permissions
import io.personal.gallery.data.media.Library
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Slow storage must never prevent the activity from drawing or responding to tabs/Back. */
@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class StartupUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val folder = "Pictures/StartupUiTest/"
    @After fun cleanup() = deleteFolder(folder)

    @Test fun slowLibraryDoesNotBlockFirstFrameRecreationTabsOrBack() {
        val app = testContext.applicationContext as GalleryApp
        val container = app.container
        val oldTab = container.settings.lastTab
        container.settings.lastTab = "PHOTOS"
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val (item, _) = publishFixture(bytes, "startup_${System.nanoTime()}.png", "image/png", folder, 64, 64)

        // Hold the real background load at its favourites reconciliation. This changes no files and
        // adds no test switches to production: loading cannot finish until we release this mutex.
        val gate = FavoritesStore::class.java.getDeclaredField("mutex").apply { isAccessible = true }
            .get(container.favorites) as Mutex
        val owner = Any()
        runBlocking { withTimeout(10_000) { gate.lock(owner) } }
        var gateHeld = true
        (container.media.library as MutableStateFlow<Library>).value = Library.EMPTY
        container.media.setAccess(Permissions.current(testContext))
        container.media.requestRefresh()

        val firstDraw = CountDownLatch(1)
        val bothDraws = CountDownLatch(2)
        val allDrewBeforeLibrary = AtomicBoolean(true)
        val firstDrawMs = AtomicLong()
        val started = SystemClock.elapsedRealtime()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !is MainActivity) return
                val view = activity.window.decorView
                var first = true
                view.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                    override fun onDraw() {
                        if (!first) return
                        first = false
                        if (container.media.library.value.loaded) allDrewBeforeLibrary.set(false)
                        firstDrawMs.compareAndSet(0L, SystemClock.elapsedRealtime() - started)
                        firstDraw.countDown(); bothDraws.countDown()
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
                assertTrue("First frame is waiting for the blocked library", firstDraw.await(5, TimeUnit.SECONDS))
                scenario.onActivity { assertEquals("No extra gallery window slide", 0, it.window.attributes.windowAnimations) }
                assertFalse(container.media.library.value.loaded)
                compose.onNodeWithTag("library_loading").assertIsDisplayed()
                compose.onNodeWithTag("tab_folders").performClick().assertIsSelected()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithTag("tab_photos").assertIsSelected()
                scenario.recreate()
                assertTrue("Recreation is waiting for the blocked library", bothDraws.await(5, TimeUnit.SECONDS))
                assertTrue("Test must draw while loading is still blocked", allDrewBeforeLibrary.get())
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.onNodeWithTag("library_loading").assertIsDisplayed()
                compose.onNodeWithTag("tab_favorites").performClick().assertIsSelected()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithTag("tab_photos").assertIsSelected()

                gate.unlock(owner); gateHeld = false
                compose.waitUntil(30_000) { container.media.library.value.loaded && item.id in container.media.library.value.byId }
                compose.onNodeWithTag("library_loading").assertDoesNotExist()
                compose.onAllNodesWithTag("media_${item.id}").onFirst().assertIsDisplayed()
                Log.i("StartupUiTest", "first draw ${firstDrawMs.get()} ms while library blocked; recreation, resume, tabs, Back and eventual photo PASS")
            }
        } finally {
            if (gateHeld) gate.unlock(owner)
            app.unregisterActivityLifecycleCallbacks(callbacks)
            container.settings.lastTab = oldTab
        }
    }
}
