package io.personal.gallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Matrix
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.exifinterface.media.ExifInterface
import io.personal.gallery.data.media.MediaStoreSource
import io.personal.gallery.data.smart.OcrCharCoordinates
import io.personal.gallery.ui.viewer.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class LivePhotoTextTest {
    @get:Rule val permissions: GrantPermissionRule = if(Build.VERSION.SDK_INT>=33)
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
        else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)
    private val folder="Pictures/GalleryLiveTextTest/"
    @After fun cleanup(){deleteFolder(folder)}
    private fun image(rotated:Boolean=false) = run {
        val b=Bitmap.createBitmap(1000,700,Bitmap.Config.ARGB_8888)
        val c=Canvas(b);c.drawColor(Color.WHITE)
        val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=54f;typeface=Typeface.DEFAULT;textAlign=Paint.Align.CENTER}
        c.drawText("Паспорт гражданина",500f,369f,p);c.drawText("Hello world",500f,523f,p)
        val bytes:ByteArray
        if(rotated){
            val file=File.createTempFile("photo_text_exif_",".jpg",testContext.cacheDir)
            try {
                val rotatedBitmap=Bitmap.createBitmap(b,0,0,b.width,b.height,Matrix().apply{postRotate(-90f)},true)
                file.outputStream().use{rotatedBitmap.compress(Bitmap.CompressFormat.JPEG,97,it)};rotatedBitmap.recycle()
                ExifInterface(file.absolutePath).apply{setAttribute(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_ROTATE_90.toString());saveAttributes()}
                bytes=file.readBytes()
            }finally{file.delete()}
        }else bytes=ByteArrayOutputStream().also{b.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray()
        b.recycle()
        val ext=if(rotated)"jpg"else"png"
        publishFixture(bytes,"livetext_${System.nanoTime()}.$ext",if(rotated)"image/jpeg"else"image/png",folder,
            if(rotated)700 else 1000,if(rotated)1000 else 700).first
    }

    @Test fun ctcRunsAndBlankStepsPreserveNonUniformPositions(){
        val seq=intArrayOf(0,1,1,0,2,0,0,0,3,3,3,0,3,0)
        val dict=listOf("Ш","i","т")
        val out=FloatArray(seq.size*4){i->if(seq[i/4]==i%4).9f else .03f}
        val cuts=OcrCharCoordinates.cuts(out,seq.size,4,dict,"Шiтт")
        assertEquals(5,cuts.size)
        assertTrue(cuts.zipWithNext().all{(a,b)->b>a})
        assertTrue(kotlin.math.abs((cuts[2]-cuts[1])-(cuts[1]-cuts[0]))>.02f)
    }

    @Test fun pointInLetterboxAndZoomedCrossLineHandleMoves(){
        assertNull(photoFraction(Offset(20f,20f),Rect(0f,100f,200f,300f)))
        assertEquals(Rect(0f,150f,200f,250f),fittedPhotoBounds(200,400,200,100))
        val bounds=Rect(-100f,0f,300f,400f)
        assertEquals(Offset(.5f,.5f),photoFraction(Offset(100f,200f),bounds))
        val boxes=listOf(Rect(.1f,.1f,.9f,.2f),Rect(.1f,.5f,.9f,.6f))
        val doc=LiveDocument(boxes,mapOf(0 to "Мир тут",1 to "Photo"),
            mapOf(0 to listOf(.1f,.2f,.3f,.4f,.45f,.6f,.76f,.9f),1 to listOf(.1f,.25f,.42f,.6f,.75f,.9f)))
        val selected=doc.wordAt(Offset(.25f,.15f))!!
        assertEquals("Мир",doc.text(selected));assertEquals(1,doc.highlights(selected).size)
        val moved=doc.moved(selected,false,Offset(.6f,.55f))
        assertEquals("Мир тут\nPho",doc.text(moved))
        assertEquals(2,doc.highlights(moved).size)
        assertEquals("Мир тут\nPhoto",doc.text(doc.allRange()!!))
        val point=handlePixel(doc,selected.start,bounds)
        assertEquals(HANDLE_START,handleChoice(point+Offset(-4f,11f),doc,selected,bounds,24f))
        assertEquals(selected,doc.moved(selected,true,Offset(.8f,.55f)))
        val actual=doc.highlights(moved)[1].photoRect(bounds)
        assertEquals(140f,actual.right,.001f)
    }

    @Test fun localModelCharacterCutsMatchRussianEnglishAndExifRotation(){
        for(rotated in listOf(false,true)){
            val item=image(rotated);val uri=MediaStoreSource.uriOf(item)
            val doc=runBlocking{recognizePhoto(testContext,uri,null,Offset(.5f,.5f),true)}
            assertEquals(2,doc.boxes.size)
            assertEquals("Паспорт гражданина\nHello world",doc.allText())
            for((id,s)in doc.read){
                val cuts=doc.geometry[id]!!
                assertEquals(s.length+1,cuts.size)
                assertTrue(cuts.zipWithNext().all{(a,b)->a<b})
                assertTrue(cuts.first()>=doc.boxes[id].left-.002f&&cuts.last()<=doc.boxes[id].right+.002f)
            }
            val hit=doc.hit(Offset(.5f,.5f))!!
            val x=(doc.cut(hit,0)+doc.cut(hit,7))/2
            val word=doc.wordAt(Offset(x,doc.boxes[hit].center.y))!!
            assertEquals("Паспорт",doc.text(word))
            val full=doc.moved(word,false,Offset(doc.cut(1,5),doc.boxes[1].center.y))
            assertEquals("Паспорт гражданина\nHello",doc.text(full))
            assertSame(doc,runBlocking{recognizePhoto(testContext,uri,doc,Offset(.5f,.5f),true)})
        }
    }
}
