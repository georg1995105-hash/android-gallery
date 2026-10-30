package io.personal.gallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.personal.gallery.core.edit.MaskStroke
import io.personal.gallery.core.edit.NPoint
import io.personal.gallery.core.edit.ObjectMask
import io.personal.gallery.data.inpaint.LamaInpainter
import io.personal.gallery.ui.editor.photo.ObjectRemover
import io.personal.gallery.ui.editor.photo.PhotoRenderer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Generic dark UI card, matching the reported failure without including the owner's screenshots. */
@RunWith(AndroidJUnit4::class)
class FlatEraserTest {
    private val folder = "Pictures/FlatEraserTest/"
    @After fun cleanup() = deleteFolder(folder)

    @Test fun twoLineUrlInNarrowColourCapsuleHasNoDarkGhostAndKeepsItsBorder() {
        for ((name,colour) in listOf("blue" to 0xff2f3945.toInt(), "green" to 0xff1e5037.toInt(), "warm" to 0xffe0d8cd.toInt())) {
            val original = Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val r = (colour ushr 16) and 255; val g = (colour ushr 8) and 255; val b = colour and 255
            Canvas(original).apply {
                drawColor(android.graphics.Color.rgb(r-18,g-18,b-18))
                p.color = if (r > 200) 0xff20252b.toInt() else 0xffe0e4e9.toInt()
                p.textSize = 28f
                drawText("Open link",40f,80f,p)
                p.color = colour
                drawRoundRect(RectF(20f,130f,580f,230f),50f,50f,p)
                p.color = if (r > 200) 0xff20252b.toInt() else 0xffe0e4e9.toInt()
                p.textSize = 22f
                drawText("https://example.test/my/page",85f,164f,p)
                drawText("/id123456789",205f,202f,p)
                p.textSize = 25f
                drawText("Copy          Cancel          Open",40f,310f,p)
            }
            val bytes = ByteArrayOutputStream().also { original.compress(Bitmap.CompressFormat.JPEG,60,it) }.toByteArray()
            val (item,uri) = publishFixture(bytes,"capsule_${name}_${System.nanoTime()}.jpg","image/jpeg",folder,600,400)
            val source = PhotoRenderer.loadPreview(testContext,uri,item.mimeType)
            val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)
            val selection = MaskStroke(listOf(NPoint(70/600f,136/400f),NPoint(530/600f,136/400f),
                NPoint(530/600f,224/400f),NPoint(70/600f,224/400f)),1/600f,false,fill=true,exact=true)
            LamaInpainter(testContext).use { model ->
                val result = ObjectRemover.remove(testContext,uri,source,emptyList(),emptyMap(),listOf(selection),model)
                assertEquals("$name capsule invoked a neural guess",0L,result.modelMs)
                assertFalse("$name capsule blends the old letters back",result.annotation.feather)
                val out = PhotoRenderer.composite(decoded.copy(Bitmap.Config.ARGB_8888,true),listOf(result.annotation),600,400,
                    scale=1f,patches=mapOf(result.annotation.patchKey to result.patch))
                var maximum = 0
                for (y in 0 until 400) for (x in 0 until 600) {
                    if (x < 69 || x > 531 || y < 135 || y > 225) {
                        assertEquals("$name changed unselected $x,$y",decoded.getPixel(x,y),out.getPixel(x,y))
                    }
                    if (x in 85..515 && y in 143..217) {
                        val c = out.getPixel(x,y)
                        maximum = maxOf(maximum,abs(((c ushr 16) and 255)-r),abs(((c ushr 8) and 255)-g),abs((c and 255)-b))
                    }
                }
                Log.i("FlatEraserTest","$name capsule: max error $maximum/255, model ${result.modelMs} ms")
                assertTrue("$name capsule left a text ghost: $maximum",maximum <= 5)
                val sheet = Bitmap.createBitmap(1200,400,Bitmap.Config.ARGB_8888)
                Canvas(sheet).apply {drawBitmap(decoded,0f,0f,null);drawBitmap(out,600f,0f,null)}
                saveQualityEvidence("capsule_$name.png",sheet)
                logShot("capsule_$name",sheet,maxWidth=800)
                result.patch.recycle();out.recycle();sheet.recycle()
            }
            assertArrayEquals(bytes,testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            original.recycle();decoded.recycle();source.preview.recycle()
        }
    }

    @Test fun jpegCardDoesNotNeedModelLoadingOrHallucinatedReplacement() {
        val card = Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888)
        Canvas(card).apply {
            drawColor(0xff20201e.toInt())
            val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=0xffeeeeec.toInt(); textSize=28f }
            drawText("Usage       100%",40f,190f,p)
            p.color=0xffec3d40.toInt();p.strokeWidth=14f;p.strokeCap=Paint.Cap.ROUND
            drawLine(45f,225f,550f,225f,p)
        }
        val bytes=ByteArrayOutputStream().also {card.compress(Bitmap.CompressFormat.JPEG,60,it)}.toByteArray()
        val (item,uri)=publishFixture(bytes,"jpeg_card_${System.nanoTime()}.jpg","image/jpeg",folder,600,400)
        val source=PhotoRenderer.loadPreview(testContext,uri,item.mimeType)
        val original=android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)
        val mask=MaskStroke(listOf(NPoint(25/600f,207/400f),NPoint(570/600f,207/400f),
            NPoint(570/600f,243/400f),NPoint(25/600f,243/400f)),1/600f,false,fill=true,exact=true)
        LamaInpainter(testContext).use { model ->
            val result=ObjectRemover.remove(testContext,uri,source,emptyList(),emptyMap(),listOf(mask),model)
            assertEquals("JPEG surface required neural inference",0L,result.modelMs)
            val out=PhotoRenderer.composite(original.copy(Bitmap.Config.ARGB_8888,true),listOf(result.annotation),600,400,
                scale=1f,patches=mapOf(result.annotation.patchKey to result.patch))
            var maximum=0
            for(y in 0 until 400) for(x in 0 until 600) {
                if(x<24||x>571||y<206||y>244) assertEquals(original.getPixel(x,y),out.getPixel(x,y))
                if(x in 40..555 && y in 218..232) {
                    val c=out.getPixel(x,y)
                    maximum=maxOf(maximum,abs(((c shr 16) and 255)-32),abs(((c shr 8) and 255)-32),abs((c and 255)-30))
                }
            }
            Log.i("FlatEraserTest","JPEG60 card: max error $maximum, no neural run, total ${result.totalMs} ms")
            assertTrue("JPEG card left a ghost: $maximum",maximum<=5)
            result.patch.recycle();out.recycle()
        }
        card.recycle();original.recycle();source.preview.recycle()
    }

    @Test fun removesExactlySelectedBarOrRowWithoutGhostLetters() {
        val original = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        Canvas(original).apply {
            drawColor(0xff20201e.toInt())
            p.color = 0xffeeeeec.toInt(); p.textSize = 28f
            drawText("Monthly quota", 40f, 90f, p)
            drawText("Storage used      100%", 40f, 190f, p)
            drawText("Next reset tomorrow", 40f, 290f, p)
            p.color = 0xffec3d40.toInt(); p.strokeWidth = 14f; p.strokeCap = Paint.Cap.ROUND
            drawLine(45f, 225f, 550f, 225f, p)
        }
        val bytes = ByteArrayOutputStream().also { original.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val (item, uri) = publishFixture(bytes, "card_${System.nanoTime()}.png", "image/png", folder, 600, 400)
        val source = PhotoRenderer.loadPreview(testContext, uri, item.mimeType)
        LamaInpainter(testContext).use { inpainter ->
            for ((name, top, bottom) in listOf(Triple("bar", 207, 243), Triple("row", 150, 245), Triple("tight_bar", 217, 233))) {
                val selection = MaskStroke(listOf(NPoint(25/600f, top/400f), NPoint(570/600f, top/400f),
                    NPoint(570/600f, bottom/400f), NPoint(25/600f, bottom/400f)), 1/600f, false, fill = true, exact = true)
                // A manually excluded spot inside the selection must also remain untouched.
                val erased = MaskStroke(listOf(NPoint(300/600f, 225/400f)), 16/600f, true, exact = true)
                val strokes = listOf(selection, erased)
                val result = ObjectRemover.remove(testContext, uri, source, emptyList(), emptyMap(), strokes, inpainter)
                assertEquals("Removal silently changed the visible selection", strokes, result.annotation.strokes)
                assertFalse("Smooth surface must not blend old letters back at its edge", result.annotation.feather)
                assertEquals("Flat card unnecessarily invoked the neural model", 0L, result.modelMs)
                val out = PhotoRenderer.composite(original.copy(Bitmap.Config.ARGB_8888, true), listOf(result.annotation),
                    600, 400, scale = 1f, patches = mapOf(result.annotation.patchKey to result.patch))
                var maximum = 0
                for (y in 0 until 400) for (x in 0 until 600) {
                    // The selected object's own halo (antialiased letter edge) may be replaced with it; nothing else.
                    val halo = result.annotation.margin.any { m ->
                        (-1..1).any { dy -> (-1..1).any { dx -> ObjectMask.contains(m.points, NPoint((x + dx + .5f) / 600f, (y + dy + .5f) / 400f)) } }
                    }
                    if (!halo && (x < 24 || x > 571 || y < top-1 || y > bottom+1 || (x-300)*(x-300)+(y-225)*(y-225) < 36)) {
                        assertEquals("$name changed unselected $x,$y", original.getPixel(x,y), out.getPixel(x,y))
                    }
                    val inset = if (name == "tight_bar") 1 else 10
                    if (x in 42..553 && y in top+inset..bottom-inset && abs(x-300) > 18) {
                        val color = out.getPixel(x,y)
                        maximum = maxOf(maximum, abs(((color shr 16) and 255)-32), abs(((color shr 8) and 255)-32), abs((color and 255)-30))
                    }
                }
                Log.i("FlatEraserTest", "$name: max background error $maximum, visible strokes preserved, model ${result.modelMs} ms")
                assertTrue("$name left letters/a smudge: $maximum", maximum <= 3)
                val sheet = Bitmap.createBitmap(1200,400,Bitmap.Config.ARGB_8888)
                Canvas(sheet).apply { drawBitmap(original,0f,0f,null); drawBitmap(out,600f,0f,null) }
                saveQualityEvidence("flat_card_$name.png", sheet)
                logShot("flat_card_$name", sheet, maxWidth = 800)
                result.patch.recycle(); out.recycle(); sheet.recycle()
            }
        }
        assertArrayEquals(bytes, testContext.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        original.recycle(); source.preview.recycle()
    }
}
