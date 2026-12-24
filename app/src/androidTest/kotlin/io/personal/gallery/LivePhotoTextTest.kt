package io.personal.gallery

import android.Manifest
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.ui.viewer.LiveDocument
import io.personal.gallery.ui.viewer.fittedPhotoBounds
import io.personal.gallery.ui.viewer.photoFraction
import io.personal.gallery.ui.viewer.recognizePhoto
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import android.os.ParcelFileDescriptor
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class LivePhotoTextTest {
    @get:Rule(order=0) val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT>=33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
    else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    @get:Rule(order=1) val compose=createAndroidComposeRule<MainActivity>()
    private val folder="Pictures/GalleryLiveTextTest/"
    @After fun cleanup() { compose.activityRule.scenario.close(); deleteFolder(folder) }
    private fun image() = run {
        val b=Bitmap.createBitmap(1000,700,Bitmap.Config.ARGB_8888)
        val c=Canvas(b);c.drawColor(Color.WHITE)
        val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Color.BLACK;textSize=56f;typeface=Typeface.DEFAULT;textAlign=Paint.Align.CENTER}
        c.drawText("Паспорт",500f,369f,p);c.drawText("Hello world",500f,523f,p)
        val bytes=ByteArrayOutputStream().also{b.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray();b.recycle()
        publishFixture(bytes,"livetext_${System.nanoTime()}.png","image/png",folder,1000,700).first
    }

    @Test fun pointInLetterboxIsNotTextAndZoomUsesCompleteBounds() {
        assertNull(photoFraction(Offset(20f,20f), Rect(0f,100f,200f,300f)))
        assertNull(photoFraction(Offset.Zero,Rect.Zero))
        assertEquals(Rect(0f,150f,200f,250f),fittedPhotoBounds(200,400,200,100))
        assertEquals(Offset(.5f,.5f),photoFraction(Offset(100f,200f),Rect(-100f,0f,300f,400f)))
        val doc=LiveDocument(listOf(Rect(.1f,.1f,.9f,.2f),Rect(.1f,.5f,.9f,.6f)),mapOf(0 to "Москва",1 to "Photo"))
        assertEquals(1,doc.hit(Offset(.3f,.55f)));assertNull(doc.hit(Offset(.3f,.3f)));assertEquals("Москва\nPhoto",doc.allText())
    }

    @Test fun localModelReadsActualRussianAndEnglishFixture() {
        val item=image();val uri=MediaStoreSource.uriOf(item);val mid=Offset(.5f,.5f)
        val target=runBlocking { recognizePhoto(testContext,uri,null,mid,false) }
        assertEquals(2,target.boxes.size)
        assertTrue(target.hit(mid)?.let { target.read[it] }.equals("Паспорт",true))
        val full=runBlocking { recognizePhoto(testContext,uri,target,mid,true) }
        assertTrue(full.allText().contains("Hello world",ignoreCase=true))
        assertTrue(full.complete())
        assertSame(full,runBlocking {recognizePhoto(testContext,uri,full,mid,true)})
    }

    private fun shell(command:String):String=InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { fd ->
        ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use {it.readText()}
    }
    private fun exists(tag:String)=compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    @Test fun actualHoldCopiesHitLineAndSupportsAllSubstringAndBack() {
        val item=image();(testContext.applicationContext as GalleryApp).container.media.requestRefresh()
        compose.waitUntil(30_000){exists("media_${item.id}")}
        compose.onNodeWithTag("media_${item.id}").performClick()
        compose.waitUntil(15_000){exists("viewer") && exists("photo_${item.id}")}
        val photo=compose.onNodeWithTag("photo_${item.id}")
        val clipboard=compose.activity.getSystemService(ClipboardManager::class.java)
        fun clip()=compose.runOnIdle {clipboard.primaryClip?.getItemAt(0)?.text?.toString()}
        fun foreground()=shell("dumpsys window").lineSequence().firstOrNull{it.contains("mCurrentFocus=")}.orEmpty()
        fun hold(x:Float,y:Float) {
            var f=""
            for (attempt in 0 until 8) {
                f=foreground()
                if(f.contains(testContext.packageName) && f.contains("MainActivity")) break
                android.os.SystemClock.sleep(120)
            }
            assertTrue("Real Gallery is not frontmost: $f",f.contains(testContext.packageName) && f.contains("MainActivity"))
            val c=photo.fetchSemanticsNode().layoutInfo.coordinates
            val point=compose.runOnIdle {c.localToScreen(Offset(c.size.width*x,c.size.height*y))}
            val px=point.x.roundToInt();val py=point.y.roundToInt()
            require(px>=0 && py>=0)
            // This is the device input stack, not a Compose semantics long-click.
            shell("input touchscreen swipe $px $py $px $py 850")
        }
        hold(.5f,.5f)
        try {compose.waitUntil(25_000){exists("photo_text_panel")}}
        catch(e:Throwable){throw AssertionError("Real MainActivity viewer hold: ${foreground()} localFocus=${compose.activity.hasWindowFocus()} viewer=${exists("viewer")} photo=${exists("photo_${item.id}")}",e)}
        assertTrue("Only the touched line may copy",clip().equals("Паспорт",true))
        compose.onNodeWithTag("photo_text_all").performClick()
        compose.waitUntil(30_000){compose.onAllNodes(hasText("Hello world",substring=true,ignoreCase=true)).fetchSemanticsNodes().isNotEmpty()}
        assertTrue("Select all must not overwrite clipboard",clip().equals("Паспорт",true))
        val range=compose.onNodeWithTag("photo_text_range")
        range.performSemanticsAction(SemanticsActions.SetSelection){it(0,3,false)}
        compose.onNodeWithTag("photo_text_copy").performClick();assertTrue(clip().equals("Пас",true))
        shell("input keyevent 4");compose.waitUntil(7_000){!exists("photo_text_panel")}
        photo.assertExists()
        val previous=clip();hold(.5f,.20f)
        assertEquals(previous,clip());compose.onNodeWithTag("photo_text_panel").assertDoesNotExist()
    }
}
