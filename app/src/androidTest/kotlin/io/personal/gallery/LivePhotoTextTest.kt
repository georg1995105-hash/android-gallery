package io.personal.gallery

import android.Manifest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.asAndroidBitmap
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.viewer.recognizePhoto
import kotlinx.coroutines.runBlocking
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.ui.viewer.LiveDocument
import io.personal.gallery.ui.viewer.PhotoPage
import io.personal.gallery.ui.viewer.photoFraction
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class LivePhotoTextTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val folder = "Pictures/GalleryLiveTextTest/"
    @After fun cleanup() { compose.activityRule.scenario.close(); deleteFolder(folder) }

    @Test fun pointInLetterboxIsNotTextAndZoomUsesCompleteBounds() {
        assertNull(photoFraction(Offset(20f,20f), Rect(0f,100f,200f,300f)))
        assertNull(photoFraction(Offset.Zero, Rect.Zero))
        assertEquals(Rect(0f,150f,200f,250f),io.personal.gallery.ui.viewer.fittedPhotoBounds(200,400,200,100))
        assertEquals(Offset(.5f,.5f), photoFraction(Offset(100f,200f), Rect(-100f,0f,300f,400f)))
        val doc = LiveDocument(listOf(Rect(.1f,.1f,.9f,.2f),Rect(.1f,.5f,.9f,.6f)),mapOf(0 to "Москва",1 to "Photo"))
        assertEquals(1, doc.hit(Offset(.3f,.55f))); assertNull(doc.hit(Offset(.3f,.3f)))
        assertEquals("Москва\nPhoto",doc.allText())
    }

    @Test fun actualHoldCopiesHitLineAndSupportsAllSubstringAndBack() {
        val bitmap = Bitmap.createBitmap(1000,700,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap); canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=Color.BLACK; textSize=56f; typeface=Typeface.DEFAULT; textAlign=Paint.Align.CENTER
        }
        canvas.drawText("Паспорт",500f,369f,paint)
        canvas.drawText("Hello world",500f,523f,paint)
        val bytes=ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
        bitmap.recycle()
        val item=publishFixture(bytes, "livetext_${System.nanoTime()}.png","image/png",folder,1000,700).first
        val states=java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val input = java.util.concurrent.CopyOnWriteArrayList<String>()
        compose.setContent { EditorHost {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val change=awaitPointerEvent(PointerEventPass.Initial).changes.first()
                        if (change.pressed != change.previousPressed)
                            input.add("${change.pressed}:${change.position.x.toInt()},${change.position.y.toInt()}:${change.uptimeMillis}")
                    }
                }
            }) { PhotoPage(item, {}, liveTextEnabled = true, onTextModeChange = { states.add(it) }) }
        } }

        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        fun clip() = compose.runOnIdle { clipboard.primaryClip?.getItemAt(0)?.text?.toString() }
        val node=compose.onNodeWithTag("photo_${item.id}")
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("photo_${item.id}").fetchSemanticsNodes().isNotEmpty() }
        // A synthetic pre-copy spawns Android's own ClipboardOverlay and can remove focus
        // before any touch is injected. Use the actual existing clipboard, never a priming write.
        fun waitFocus(stage: String) {
            try {
                compose.waitUntil(20_000) { compose.activity.hasWindowFocus() }
            } catch (e: Throwable) {
                val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
                val foreground=automation.executeShellCommand("dumpsys window").use { fd ->
                    java.io.FileInputStream(fd.fileDescriptor).bufferedReader().useLines { lines ->
                        lines.filter { it.contains("mCurrentFocus=") || it.contains("mFocusedApp=") }.take(3).joinToString()
                    }
                }
                throw AssertionError("Foreground precondition failed at $stage: $foreground",e)
            }
        }
        waitFocus("visible photo")
        compose.waitUntil(20_000) {
            val b = node.captureToImage().asAndroidBitmap()
            val px = b.getPixel(b.width / 4, b.height / 2)
            Color.red(px) > 225 && Color.green(px) > 225 && Color.blue(px) > 225
        }
        fun holdScreen(x: Float, y: Float) {
            waitFocus("before real touch")
            val layout = node.fetchSemanticsNode().layoutInfo
            val screen = compose.runOnIdle {
                val c=layout.coordinates
                val point=c.localToScreen(Offset(c.size.width*x, c.size.height*y))
                assertTrue("Target Activity is not focused",compose.activity.hasWindowFocus())
                point
            }
            val ui=InstrumentationRegistry.getInstrumentation().uiAutomation
            val down=SystemClock.uptimeMillis()
            fun event(action: Int) {
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,screen.x,screen.y,0)
                try { e.source=InputDevice.SOURCE_TOUCHSCREEN; assertTrue(ui.injectInputEvent(e,true)) } finally { e.recycle() }
            }
            event(MotionEvent.ACTION_DOWN)
            try {
                // Both clocks matter: real input timestamps AND Compose time during instrumentation.
                compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout()+160L)
                val left=down+ViewConfiguration.getLongPressTimeout()+180L-SystemClock.uptimeMillis()
                if (left>0) SystemClock.sleep(left)
            } finally { event(MotionEvent.ACTION_UP) }
        }
        holdScreen(.5f,.5f)
        try {
            compose.waitUntil(25_000) { compose.onAllNodesWithTag("photo_text_panel").fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            // Diagnostics do not replace the UI assertion and never touch a real user's photo.
            val fixture=runBlocking { recognizePhoto(testContext,MediaStoreSource.uriOf(item),null,Offset(.5f,.5f),false) }
            throw AssertionError("Real hold failed: mode=$states, input=$input, fixtureBoxes=${fixture.boxes.size}, centerHit=${fixture.hit(Offset(.5f,.5f))}, recognized=${fixture.read.values.map { it.length }}, focus=${compose.activity.hasWindowFocus()}",e)
        }
        assertTrue("Wrong line copied",clip()?.equals("Паспорт",ignoreCase=true)==true)
        waitFocus("select all")
        compose.onNodeWithTag("photo_text_all").performClick()
        compose.waitUntil(60_000) { compose.onAllNodes(hasText("Hello world",substring=true,ignoreCase=true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("Select all must not overwrite clipboard",clip()?.equals("Паспорт",ignoreCase=true)==true)
        val range=compose.onNodeWithTag("photo_text_range")
        range.performSemanticsAction(SemanticsActions.SetSelection) { it(0,3,false) }
        compose.onNodeWithTag("photo_text_copy").performClick()
        assertTrue("Expected precisely three selected characters",clip()?.equals("Пас",ignoreCase=true)==true)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("photo_text_panel").assertDoesNotExist()
        node.assertExists()
        waitFocus("negative-hit case")
        val previous=clip()
        assertTrue(previous?.equals("Пас",ignoreCase=true)==true)
        holdScreen(.5f,.20f)
        assertEquals("An empty area must leave the clipboard alone",previous,clip())
        compose.onNodeWithTag("photo_text_panel").assertDoesNotExist()
    }
}
