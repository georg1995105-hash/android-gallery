package io.personal.gallery.ui.viewer

import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** OCR detector order is NOT reading order. Its rectangles may be whole lines, pieces of
 * one line or adjacent interface labels. Build a deterministic, photo-local reading layout
 * from EXIF-oriented geometry; retain the detector IDs and character positions. */
internal class PhotoReadingLayout private constructor(
    val order: List<Int>,
    private val slots: Map<Int, Slot>,
    private val ranks: Map<Int, Int>,
    val aspect: Float,
) {
    private data class Slot(val block: Int, val row: Int, val paragraph: Int)
    fun rank(id: Int) = ranks.getValue(id)
    fun block(id: Int) = slots.getValue(id).block
    fun separator(previous: Int, next: Int): String {
        val a=slots.getValue(previous); val b=slots.getValue(next)
        return if(a.block!=b.block||a.paragraph!=b.paragraph) "\n\n" else " "
    }

    private data class Piece(val id:Int,val box:Rect)
    private data class Row(val pieces:List<Piece>) {
        val box=Rect(pieces.minOf{it.box.left},pieces.minOf{it.box.top},
            pieces.maxOf{it.box.right},pieces.maxOf{it.box.bottom})
        val h=pieces.map{it.box.height}.sorted().let{it[it.size/2]}
    }
    private class Block(first:Row) {
        val rows=mutableListOf(first)
        val last get()=rows.last()
        val h get()=rows.map{it.h}.sorted().let{it[it.size/2]}
        // Median anchors ignore a short last line; avoid drifting into an adjacent column.
        val left get()=rows.map{it.box.left}.sorted().let{it[it.size/2]}
        val right get()=rows.map{it.box.right}.sorted().let{it[it.size/2]}
    }

    companion object {
        private fun horizontalGap(a:Rect,b:Rect)=max(0f,max(a.left-b.right,b.left-a.right))
        private fun sameBaseline(a:Piece,b:Piece):Boolean {
            val x=a.box; val y=b.box
            val h=max(x.height,y.height).coerceAtLeast(.0001f)
            val lo=min(x.height,y.height)
            val dy=abs(x.center.y-y.center.y)
            val overlap=min(x.bottom,y.bottom)-max(x.top,y.top)
            val normal=lo/h>=.56f && dy<=.35f*h && overlap>=.35f*lo
            // Small punctuation can sit higher/lower than its letters, but only attach
            // when it is genuinely adjacent. Tiny UI marks far away remain separate.
            val small=minOf(x.width,y.width)<=.72f*h && overlap>0f &&
                dy<=.58f*h && horizontalGap(x,y)<=.26f*h
            return normal||small
        }
        private fun canJoinRow(a:List<Piece>,b:Piece):Boolean {
            val last=a.last();val h=min(last.box.height,b.box.height).coerceAtLeast(.0001f)
            return a.any{sameBaseline(it,b)} &&
                (horizontalGap(last.box,b.box)<=.98f*h ||
                 (horizontalGap(last.box,b.box)<=.26f*max(last.box.height,b.box.height)
                  && sameBaseline(last,b)))
        }
        private fun fit(block:Block,row:Row):Float? {
            val prev=block.last;val a=prev.box;val b=row.box
            val h=max(.0001f,(block.h+row.h)/2)
            if(min(block.h,row.h)/max(block.h,row.h)<.56f)return null
            val dy=b.center.y-a.center.y
            val gap=b.top-a.bottom
            if(dy<=.46f*h||gap<-.36f*h||gap>2.25f*h)return null
            val dl=abs(b.left-block.left)
            val overlap=max(0f,min(a.right,b.right)-max(a.left,b.left))
            val widths=min(a.width,b.width).coerceAtLeast(.0001f)
            val contained=overlap/widths>=.68f
            val allowedIndent=max(1.45f*h,.16f*max(a.width,b.width))
            val leftAligned=dl<=allowedIndent
            val rightAligned=abs(b.right-block.right)<=h*.85f && abs(a.center.x-b.center.x)<=1.4f*h
            // Require a shared column, not merely proximity in y. A very short final
            // line is valid if it retains the left anchor.
            if(!(leftAligned||rightAligned) || (!contained && dl>h*.55f))return null
            return max(0f,gap)/h + min(dl/h,4f)*.34f +
                (if(contained)0f else .5f) + abs(block.h-row.h)/h
        }
        fun build(boxes:List<Rect>,aspect:Float=1f):PhotoReadingLayout {
            val scale=aspect.takeIf{it.isFinite()&&it>0f}?:1f
            val pieces=boxes.mapIndexed { i,b -> Piece(i,Rect(b.left*scale,b.top,b.right*scale,b.bottom)) }
                .sortedWith(compareBy<Piece>({it.box.center.y},{it.box.left},{it.id}))
            // First cluster visual baselines; then split each cluster into contiguous
            // runs horizontally. Far-apart side-by-side columns never become one line.
            val baselines=mutableListOf<MutableList<Piece>>()
            for(p in pieces) {
                val host=baselines.filter{line->line.any{sameBaseline(it,p)}}
                    .minByOrNull{line->abs(line.map{it.box.center.y}.sorted().let{it[it.size/2]}-p.box.center.y)}
                if(host==null)baselines.add(mutableListOf(p))else host.add(p)
            }
            val rows=mutableListOf<Row>()
            for(line in baselines){
                var run=mutableListOf<Piece>()
                for(p in line.sortedWith(compareBy<Piece>({it.box.left},{it.box.top},{it.id}))){
                    if(run.isNotEmpty()&&!canJoinRow(run,p)){rows.add(Row(run));run=mutableListOf()}
                    run.add(p)
                }
                if(run.isNotEmpty())rows.add(Row(run))
            }
            val blocks=mutableListOf<Block>()
            for(row in rows.sortedWith(compareBy<Row>({it.box.center.y},{it.box.left}))){
                val best=blocks.mapNotNull{b->fit(b,row)?.let{b to it}}.minByOrNull{it.second}?.first
                if(best==null)blocks.add(Block(row))else best.rows.add(row)
            }
            val slots=mutableMapOf<Int,Slot>();val order=mutableListOf<Int>()
            // Keep each connected block together, with deterministic top-to-bottom/left-to-right order.
            for((bi,block)in blocks.sortedWith(compareBy<Block>({it.rows.first().box.top},{it.left})).withIndex()){
                var paragraph=0
                val gaps=block.rows.zipWithNext{a,b->(b.box.top-a.box.bottom)/max(.0001f,(a.h+b.h)/2)}
                    .filter{it>=0}.sorted()
                val usualGap=if(gaps.size>=3)gaps[(gaps.size-1)/2] else .36f
                for((ri,row)in block.rows.withIndex()){
                    if(ri>0){
                        val before=block.rows[ri-1];val gap=(row.box.top-before.box.bottom)/max(.0001f,(row.h+before.h)/2)
                        if(gap>max(1.05f,usualGap*1.85f+.25f))paragraph++
                    }
                    for(p in row.pieces){order.add(p.id);slots[p.id]=Slot(bi,ri,paragraph)}
                }
            }
            return PhotoReadingLayout(order,slots,order.withIndex().associate{it.value to it.index},scale)
        }
    }
}

/** Copy is read-only. Collapse soft wraps, while preserving punctuation, hyphens and
 * paragraph breaks. Do not transliterate names, code or arbitrary mixed text. */
internal fun naturalPhotoText(parts:List<Pair<String,String>>):String {
    val result=StringBuilder()
    for((separator,part)in parts){
        if(part.isEmpty())continue
        if(result.isNotEmpty()){
            val last=result.last();val first=part.first()
            when {
                separator=="\n\n" -> result.append("\n\n")
                first.isWhitespace()||last.isWhitespace() -> Unit
                first in ",.!?;:…)]}»”" || last in "([{«“" -> Unit
                else -> result.append(' ')
            }
        }
        result.append(part)
    }
    // PP-OCR's Cyrillic model can emit a visually identical Latin y as the Russian
    // preposition у. Correct only an isolated token with an adjacent Russian genitive
    // pronoun AND preceding unmistakable Cyrillic sentence/word context. Do not touch
    // Latin identifiers such as y, examples of variables, Yandex, or mixed-script words.
    val pattern=Regex("(?<=[А-Яа-яЁё])([.!?][ \\t]+)([yY])(?=[ \\t]+(?:тебя|меня|него|неё|нее|нас|вас|них|кого)(?![\\p{L}\\p{N}_]))",RegexOption.IGNORE_CASE)
    return pattern.replace(result.toString()){m->
        val separator=m.groupValues[1]
        val letter=if(m.groupValues[2]=="Y"||separator.any{it in ".!?"})"У" else "у"
        separator+letter
    }
}
