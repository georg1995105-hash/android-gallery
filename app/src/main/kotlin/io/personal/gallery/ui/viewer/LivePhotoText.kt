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

internal data class TextPoint(val line: Int, val index: Int) : Comparable<TextPoint> {
    override fun compareTo(other: TextPoint) = if (line != other.line) line.compareTo(other.line) else index.compareTo(other.index)
}
internal data class PhotoTextRange(val start: TextPoint, val end: TextPoint) {
    init { require(start < end) }
}
internal data class LiveDocument(val boxes: List<Rect>, val read: Map<Int, String> = emptyMap(),
    val geometry: Map<Int, List<Float>> = emptyMap()) {
    private val lines get() = boxes.indices.filter { !read[it].isNullOrBlank() }
    fun hit(p: Offset): Int? = boxes.indices.filter { boxes[it].contains(p) }.minByOrNull { boxes[it].width * boxes[it].height }
    fun complete() = boxes.indices.all { it in read }
    fun allText() = lines.joinToString("\n") { read.getValue(it) }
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
    fun text(range: PhotoTextRange): String = lines.filter { it in range.start.line..range.end.line }.mapNotNull { id ->
        val s=read.getValue(id)
        val a=if(id==range.start.line)range.start.index else 0
        val b=if(id==range.end.line)range.end.index else s.length
        s.substring(a,b).takeIf {it.isNotEmpty()}
    }.joinToString("\n")
    fun highlights(range: PhotoTextRange): List<Rect> = lines.filter { it in range.start.line..range.end.line }.mapNotNull { id ->
        val a=if(id==range.start.line)range.start.index else 0
        val b=if(id==range.end.line)range.end.index else read.getValue(id).length
        val bounds=boxes[id]
        if(a>=b)null else Rect(cut(id,a),bounds.top,cut(id,b),bounds.bottom)
    }
    fun handle(p: TextPoint) = Offset(cut(p.line,p.index),boxes[p.line].bottom)
    fun step(p:TextPoint,direction:Int):TextPoint? {
        val n=read[p.line]?.length ?: return null
        if(p.index+direction in 0..n)return TextPoint(p.line,p.index+direction)
        val line=if(direction>0)lines.firstOrNull{it>p.line}else lines.lastOrNull{it<p.line}
        return line?.let{TextPoint(it,if(direction>0)0 else read.getValue(it).length)}
    }
    fun nearest(p: Offset): TextPoint? {
        val id=lines.minByOrNull { i ->
            val b=boxes[i]; val dy=max(0f,max(b.top-p.y,p.y-b.bottom))
            val dx=max(0f,max(b.left-p.x,p.x-b.right))
            dy*4f+dx*.15f
        } ?: return null
        val cut=(0..read.getValue(id).length).minByOrNull { abs(cut(id,it)-p.x) }!!
        return TextPoint(id,cut)
    }
    fun moved(range: PhotoTextRange, start: Boolean, p: Offset): PhotoTextRange {
        val point=nearest(p) ?: return range
        return if(start && point < range.end) PhotoTextRange(point,range.end)
        else if(!start && point > range.start) PhotoTextRange(range.start,point)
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
                        val doc=cached ?: LiveDocument(ocr.detect(bitmap).map { b -> Rect(b.left/width,b.top/height,b.right/width,b.bottom/height) })
                        val hit=doc.hit(p) ?: return@use doc.also {onHit(it)}
                        val result=doc.read.toMutableMap(); val coords=doc.geometry.toMutableMap()
                        fun snapshot()=LiveDocument(doc.boxes,result.toMap(),coords.toMap())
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
