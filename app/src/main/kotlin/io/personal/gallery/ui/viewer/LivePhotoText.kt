package io.personal.gallery.ui.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.personal.gallery.data.smart.OcrEngine
import io.personal.gallery.data.smart.HeavyWork
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal fun photoFraction(p: Offset, bounds: Rect): Offset? {
    if (!bounds.width.isFinite() || !bounds.height.isFinite() || bounds.width <= 0f || bounds.height <= 0f || !bounds.contains(p)) return null
    return Offset((p.x - bounds.left) / bounds.width, (p.y - bounds.top) / bounds.height)
}
internal fun fittedPhotoBounds(vw: Int, vh: Int, width: Int, height: Int): Rect? {
    if (vw <= 0 || vh <= 0 || width <= 0 || height <= 0) return null
    val scale = minOf(vw.toFloat() / width, vh.toFloat() / height)
    val iw = width * scale; val ih = height * scale
    val x = (vw - iw) / 2f; val y = (vh - ih) / 2f
    return Rect(x, y, x + iw, y + ih)
}
internal fun Rect.photoRect(bounds: Rect) = Rect(bounds.left + left * bounds.width, bounds.top + top * bounds.height,
    bounds.left + right * bounds.width, bounds.top + bottom * bounds.height)

internal data class TextPoint(val line: Int, val index: Int)
internal data class PhotoTextRange(val start: TextPoint, val end: TextPoint) {
    init { require(start != end) }
}
internal data class LiveDocument(val boxes: List<Rect>, val read: Map<Int, String> = emptyMap(),
    val geometry: Map<Int, List<Float>> = emptyMap(),
    val layout: PhotoReadingLayout = PhotoReadingLayout.build(boxes)) {
    private val lines get() = layout.order.filter { !read[it].isNullOrBlank() }
    fun compare(a:TextPoint,b:TextPoint):Int =
        if(a.line==b.line)a.index.compareTo(b.index)else layout.rank(a.line).compareTo(layout.rank(b.line))
    fun hit(p: Offset): Int? = boxes.indices.filter { boxes[it].contains(p) }.minByOrNull { boxes[it].width * boxes[it].height }
    fun complete() = boxes.indices.all { it in read }
    fun allText() = allRange()?.let(::text).orEmpty()
    fun cut(id: Int, index: Int): Float {
        val text = read.getValue(id)
        return geometry[id]?.takeIf { it.size == text.length+1 }?.get(index)
            ?: (boxes[id].left + boxes[id].width * index / text.length)
    }
    fun wordAt(p: Offset): PhotoTextRange? {
        val id = hit(p) ?: return null
        val s = read[id]?.takeUnless(String::isBlank) ?: return null
        // Do not fall back to an arbitrary split of detector bounds.
        if (geometry[id]?.size != s.length+1) return null
        val near = (0 until s.length).minByOrNull { i -> abs(p.x-(cut(id,i)+cut(id,i+1))/2) } ?: return null
        val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(s) }
        var a=words.preceding(near+1); var b=words.following(near)
        if (a == BreakIterator.DONE) a=0
        if (b == BreakIterator.DONE) b=s.length
        if (s.substring(a,b).isBlank()) {
            val word=(0 until s.length).filter { !s[it].isWhitespace() }.minByOrNull { abs(it-near) } ?: return null
            a=words.preceding(word+1).coerceAtLeast(0)
            b=words.following(word).let {if(it==BreakIterator.DONE)s.length else it}
        }
        return PhotoTextRange(TextPoint(id,a),TextPoint(id,b))
    }
    fun allRange(): PhotoTextRange? {
        val first=lines.firstOrNull() ?: return null
        val last=lines.last()
        return PhotoTextRange(TextPoint(first,0),TextPoint(last,read.getValue(last).length))
    }
    private data class Fragment(val id:Int,val start:Int,val end:Int)
    // The clipboard and the blue highlight must describe exactly the same characters.
    private fun selected(range:PhotoTextRange):List<Fragment>{
        val first=layout.rank(range.start.line);val last=layout.rank(range.end.line)
        if(first>last)return emptyList()
        return lines.filter{layout.rank(it) in first..last}.mapNotNull{id->
            val n=read.getValue(id).length
            val start=(if(id==range.start.line)range.start.index else 0).coerceIn(0,n)
            val end=(if(id==range.end.line)range.end.index else n).coerceIn(0,n)
            if(end>start)Fragment(id,start,end)else null
        }
    }
    fun text(range:PhotoTextRange):String {
        var previous:Int?=null
        val parts=selected(range).map{f->
            val separator=previous?.let{layout.separator(it,f.id)}.orEmpty()
            previous=f.id
            separator to read.getValue(f.id).substring(f.start,f.end)
        }
        return naturalPhotoText(parts)
    }
    fun highlights(range:PhotoTextRange):List<Rect> = selected(range).map{f->
        val b=boxes[f.id]
        Rect(cut(f.id,f.start),b.top,cut(f.id,f.end),b.bottom)
    }
    fun handle(p: TextPoint) = Offset(cut(p.line,p.index),boxes[p.line].bottom)
    fun step(p:TextPoint,direction:Int):TextPoint? {
        val n=read[p.line]?.length ?: return null
        if(p.index+direction in 0..n)return TextPoint(p.line,p.index+direction)
        val rank=layout.rank(p.line)
        val line=if(direction>0)lines.firstOrNull{layout.rank(it)>rank}else lines.lastOrNull{layout.rank(it)<rank}
        return line?.let{TextPoint(it,if(direction>0)0 else read.getValue(it).length)}
    }
    fun nearest(p:Offset,preferredBlock:Int?=null):TextPoint?{
        fun distance(i:Int):Float{
            val b=boxes[i]
            val dy=max(0f,max(b.top-p.y,p.y-b.bottom))
            val dx=max(0f,max(b.left-p.x,p.x-b.right))*layout.aspect
            return kotlin.math.sqrt(dx*dx+dy*dy)
        }
        val closest=lines.minWithOrNull(compareBy<Int>({distance(it)},
            {abs(boxes[it].center.y-p.y)},{layout.rank(it)})) ?: return null
        val preferred=preferredBlock?.let{block->lines.filter{layout.block(it)==block}
            .minByOrNull(::distance)}
        // A handle moved into the ragged right margin of a paragraph must not jump to
        // a nearby timestamp/side label. A deliberate drag farther into another block
        // still works, including selection across multiple paragraphs or columns.
        val id=if(preferred!=null&&distance(preferred)<=distance(closest)+boxes[preferred].height*.42f)preferred else closest
        val cut=(0..read.getValue(id).length).minByOrNull{abs(cut(id,it)-p.x)}!!
        return TextPoint(id,cut)
    }
    fun moved(range:PhotoTextRange,start:Boolean,p:Offset):PhotoTextRange{
        val point=nearest(p,layout.block(if(start)range.start.line else range.end.line))?:return range
        return if(start&&compare(point,range.end)<0)PhotoTextRange(point,range.end)
        else if(!start&&compare(point,range.start)>0)PhotoTextRange(range.start,point)
        else range
    }

}
private val photoReadLane = Mutex()

/** First recognize the hit line; then fill the other lines for cross-line handle motion.
 * Only this open photo, after an explicit hold. Partial results retain immutable line IDs. */
internal suspend fun recognizePhoto(
    context: Context, uri: Uri, cached: LiveDocument?, p: Offset, all: Boolean = true,
    onHit: suspend (LiveDocument) -> Unit = {},
): LiveDocument {
    if (cached != null && (if (all) cached.complete() else cached.hit(p)?.let { it in cached.read } != false)) {
        onHit(cached);return cached
    }
    return withContext(Dispatchers.Default) {
        photoReadLane.withLock {
            val finish = HeavyWork.begin()
            try {
                currentCoroutineContext().ensureActive()
                val original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { dec, info, _ ->
                    dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val side = max(info.size.width, info.size.height)
                    if (side > 2000) {
                        val factor = 2000f / side
                        dec.setTargetSize(max(1, (info.size.width * factor).roundToInt()), max(1, (info.size.height * factor).roundToInt()))
                    }
                }
                val bitmap = if (original.config == Bitmap.Config.ARGB_8888) original else try {
                    requireNotNull(original.copy(Bitmap.Config.ARGB_8888, false))
                } finally { original.recycle() }
                try {
                    val width=bitmap.width.toFloat(); val height=bitmap.height.toFloat()
                    currentCoroutineContext().ensureActive()
                    OcrEngine(context).use { ocr ->
                        val doc=cached ?: ocr.detect(bitmap).map { b -> Rect(b.left/width,b.top/height,b.right/width,b.bottom/height) }
                            .let { boxes -> LiveDocument(boxes,layout=PhotoReadingLayout.build(boxes,width/height)) }
                        val hit=doc.hit(p) ?: return@use doc.also {onHit(it)}
                        val result=doc.read.toMutableMap(); val coords=doc.geometry.toMutableMap()
                        fun snapshot()=doc.copy(read=result.toMap(),geometry=coords.toMap())
                        val indexes=listOf(hit)+(if(all) doc.boxes.indices.filter {it!=hit} else emptyList())
                        for(i in indexes) {
                            currentCoroutineContext().ensureActive()
                            if(i !in result) {
                                val b=doc.boxes[i]
                                val v=ocr.locatedLine(bitmap,RectF(b.left*width,b.top*height,b.right*width,b.bottom*height))
                                result[i]=v.text
                                coords[i]=v.cuts
                            }
                            if(i==hit)onHit(snapshot())
                        }
                        snapshot()
                    }
                } finally {bitmap.recycle()}
            } finally {finish()}
        }
    }
}
