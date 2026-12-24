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
        assertEquals("Мир тут\n\nPho",doc.text(moved))
        assertEquals(2,doc.highlights(moved).size)
        assertEquals("Мир тут\n\nPhoto",doc.text(doc.allRange()!!))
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
            assertEquals("Паспорт гражданина\n\nHello world",doc.allText())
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
            assertEquals("Паспорт гражданина\n\nHello",doc.text(full))
            assertSame(doc,runBlocking{recognizePhoto(testContext,uri,doc,Offset(.5f,.5f),true)})
        }
    }
    @Test fun shuffledSpeechBubbleFragmentsCopyInVisibleOrderWithoutSideNoise() {
        // Synthetic layout, not the owner's private screenshot or text.
        data class Item(val text:String,val left:Float,val top:Float,val right:Float,val h:Float=.028f)
        val items=listOf(
            Item("13:57",.76f,.244f,.93f,.014f),
            Item("пример чтения, сегодня",.10f,.410f,.66f),
            Item("понять.",.28f,.242f,.43f),
            Item("какой интересный",.10f,.368f,.49f),
            Item("сегодня тоже.",.31f,.284f,.62f),
            Item("Добрый день, наверное, я",.10f,.200f,.70f),
            Item(":3",.82f,.373f,.86f,.020f),
            Item("y",.45f,.243f,.48f),
            Item("да.",.28f,.326f,.34f),
            Item("не могу",.10f,.242f,.25f),
            Item("Какой удачный,",.36f,.326f,.70f),
            Item("\"",.79f,.414f,.82f,.013f),
            Item("тебя всё",.50f,.242f,.69f),
            Item("хорошо,",.10f,.284f,.28f),
            Item("Вижу,",.10f,.326f,.25f),
        )
        val boxes=items.map{Rect(it.left,it.top,it.right,it.top+it.h)}
        val geometry=items.mapIndexed{i,v->i to List(v.text.length+1){k->when(k){0->v.left;v.text.length->v.right;else->v.left+(v.right-v.left)*k/v.text.length}}}.toMap()
        val doc=LiveDocument(boxes,items.mapIndexed{i,v->i to v.text}.toMap(),geometry,PhotoReadingLayout.build(boxes,.65f))
        val desired=listOf(5,9,2,7,12,13,4,14,8,10,3,1)
        val first=TextPoint(5,0); val last=TextPoint(1,items[1].text.length)
        val selected=PhotoTextRange(first,last)
        assertEquals("Добрый день, наверное, я не могу понять. У тебя всё хорошо, сегодня тоже. Вижу, да. Какой удачный, какой интересный пример чтения, сегодня",doc.text(selected))
        assertEquals(desired.map{boxes[it]},doc.highlights(selected))
        assertTrue(doc.compare(first,last)<0)
        // The end handle lands on the last line even though detector ID 1 precedes ID 5.
        val initial=doc.wordAt(Offset(.20f,.214f))!!
        val extended=doc.moved(initial,false,Offset(.66f,.424f))
        assertEquals(last,extended.end)
        assertEquals(first,initial.start)
        // Adjacent small labels remain selectable intentionally, not silently deleted.
        assertTrue(doc.text(doc.allRange()!!).contains("13:57"))
        assertTrue(doc.text(doc.allRange()!!).contains(":3"))
        val shortened=PhotoTextRange(TextPoint(5,7),TextPoint(1,6))
        assertTrue(doc.text(shortened).startsWith("день,"))
        assertTrue(doc.text(shortened).endsWith("пример"))
        assertTrue(doc.highlights(shortened).first().left>boxes[5].left)
        assertTrue(doc.highlights(shortened).last().right<boxes[1].right)
    }

    @Test fun columnsAndParagraphsStaySeparateAndLatinTokensAreNotRewritten() {
        val boxes=listOf(Rect(.58f,.10f,.92f,.13f),Rect(.08f,.10f,.42f,.13f),
            Rect(.58f,.147f,.93f,.177f),Rect(.08f,.147f,.40f,.177f),
            Rect(.08f,.224f,.41f,.254f),Rect(.08f,.269f,.39f,.299f))
        val words=listOf("Right column","Первый абзац","Another row","мягкий перенос.","Второй абзац","значение y равно x.")
        val doc=LiveDocument(boxes,words.mapIndexed{i,s->i to s}.toMap(),
            words.mapIndexed{i,s->i to List(s.length+1){n->when(n){0->boxes[i].left;s.length->boxes[i].right;else->boxes[i].left+boxes[i].width*n/s.length}}}.toMap())
        val left=PhotoTextRange(TextPoint(1,0),TextPoint(5,words[5].length))
        assertEquals("Первый абзац мягкий перенос.\n\nВторой абзац значение y равно x.",doc.text(left))
        assertEquals(listOf(boxes[1],boxes[3],boxes[4],boxes[5]),doc.highlights(left))
        assertEquals("Right column Another row",doc.text(PhotoTextRange(TextPoint(0,0),TextPoint(2,words[2].length))))
        assertEquals("Проверка. У тебя есть Yandex и переменная y равна x.",naturalPhotoText(listOf(
            "" to "Проверка."," " to "y"," " to "тебя есть Yandex и переменная y равна x.")))
        assertEquals("Alpha y тебя. У меня MixY. Слово y тебя",naturalPhotoText(listOf(
            "" to "Alpha y тебя. У меня MixY. Слово y тебя")))
    }

}
