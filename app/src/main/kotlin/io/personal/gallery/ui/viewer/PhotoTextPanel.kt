package io.personal.gallery.ui.viewer

import android.app.SearchManager
import android.content.Intent
import android.graphics.Rect as AndroidRect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal const val HANDLE_START = 1
internal const val HANDLE_END = 2
internal fun handlePixel(doc:LiveDocument,p:TextPoint,image:Rect):Offset {
    val h=doc.handle(p)
    return Offset(image.left+h.x*image.width,image.top+h.y*image.height)
}
internal fun handleChoice(point:Offset,doc:LiveDocument,range:PhotoTextRange,image:Rect,radius:Float):Int? {
    val a=handlePixel(doc,range.start,image)+Offset(-radius*.27f,radius*.45f)
    val b=handlePixel(doc,range.end,image)+Offset(radius*.27f,radius*.45f)
    val da=(point-a).getDistance();val db=(point-b).getDistance()
    return if(minOf(da,db)>radius) null else if(da<=db)HANDLE_START else HANDLE_END
}

@Composable
internal fun PhotoSelectionOverlay(
    doc:LiveDocument,range:PhotoTextRange,image:Rect,viewport:IntSize,origin:Offset,busy:Boolean,dragging:Boolean,
    onRange:(PhotoTextRange)->Unit,onCopy:(String)->Unit,onClose:()->Unit,
) {
    val context=LocalContext.current;val view=LocalView.current;val density=LocalDensity.current
    val currentDoc by rememberUpdatedState(doc);val currentRange by rememberUpdatedState(range)
    val latestRange by rememberUpdatedState(onRange);val latestCopy by rememberUpdatedState(onCopy);val latestClose by rememberUpdatedState(onClose)
    val selected=doc.text(range)
    val isComplete=doc.complete()
    val rectangles=doc.highlights(range).map{it.photoRect(image)}
    val a=handlePixel(doc,range.start,image);val b=handlePixel(doc,range.end,image)
    val visible=rectangles.filter {it.right>=0&&it.left<=viewport.width&&it.bottom>=0&&it.top<=viewport.height}
    val anchor=if(visible.isNotEmpty()){
        Rect(visible.minOf{it.left}.coerceIn(0f,viewport.width.toFloat()),
            visible.minOf{it.top}.coerceIn(0f,viewport.height.toFloat()),
            visible.maxOf{it.right}.coerceIn(0f,viewport.width.toFloat()),
            visible.maxOf{it.bottom}.coerceIn(0f,viewport.height.toFloat()))
    }else Rect(0f,0f,1f,1f)
    val location=IntArray(2);view.getLocationInWindow(location)
    val absolute=AndroidRect((anchor.left+origin.x-location[0]).roundToInt(),
        (anchor.top+origin.y-location[1]).roundToInt(),(anchor.right+origin.x-location[0]).roundToInt(),
        (anchor.bottom+origin.y-location[1]).roundToInt())
    val contentRect by rememberUpdatedState(absolute)
    var mode by remember {mutableStateOf<ActionMode?>(null)}
    var attempted by remember {mutableStateOf(false)}

    fun send(text:String,search:Boolean) {
        if(text.isBlank())return
        try {
            val intent=if(search)Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY,text)
                else Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text),"Поделиться")
            context.startActivity(intent)
            latestClose()
        }catch(_:android.content.ActivityNotFoundException){
            Toast.makeText(context,"Нет подходящего приложения",Toast.LENGTH_SHORT).show()
        }
    }
    DisposableEffect(view) {
        var disposing=false
        val callback=object:ActionMode.Callback2(){
            override fun onCreateActionMode(mode:ActionMode,menu:Menu):Boolean {
                menu.add(0,android.R.id.copy,0,"Копировать").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                menu.add(0,1,1,"Поиск").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                menu.add(0,2,2,"Поделиться").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                menu.add(0,android.R.id.selectAll,3,"Выделить всё").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                return true
            }
            override fun onPrepareActionMode(mode:ActionMode,menu:Menu):Boolean{
                menu.findItem(android.R.id.selectAll)?.isEnabled=currentDoc.complete()
                return true
            }
            override fun onActionItemClicked(mode:ActionMode,item:MenuItem):Boolean{
                val text=currentDoc.text(currentRange)
                when(item.itemId){
                    android.R.id.copy -> latestCopy(text)
                    android.R.id.selectAll -> if(currentDoc.complete())currentDoc.allRange()?.let(latestRange)
                    1 -> send(text,true)
                    2 -> send(text,false)
                    else -> return false
                }
                return true
            }
            override fun onGetContentRect(mode:ActionMode,view:View,outRect:AndroidRect){outRect.set(contentRect)}
            override fun onDestroyActionMode(mode:ActionMode){if(!disposing)latestClose()}
        }
        mode=view.startActionMode(callback,ActionMode.TYPE_FLOATING)
        attempted=true
        onDispose {
            disposing=true
            mode?.finish()
            mode=null
        }
    }
    LaunchedEffect(mode,isComplete){mode?.invalidate()}
    LaunchedEffect(mode,absolute,dragging){
        // Native Android text action toolbar follows selection. Hide while handles are moving.
        if(dragging)mode?.hide(500) else {mode?.invalidateContentRect();mode?.hide(0)}
    }

    Canvas(Modifier.fillMaxSize().testTag("photo_text_highlight").semantics {
        contentDescription="Выделение текста на фотографии"
        stateDescription=selected
        customActions=listOf(
            CustomAccessibilityAction("Копировать"){onCopy(selected);true},
            CustomAccessibilityAction("Выделить всё"){doc.allRange()?.takeIf{isComplete}?.let{onRange(it);true}?:false},
        )
    }) {
        rectangles.forEach{r->
            drawRect(Color(0x8061A9FF),r.topLeft,Size(r.width,r.height))
        }
        val ink=Color(0xFF168AFB);val rad=8.dp.toPx()
        fun handle(at:Offset,start:Boolean){
            val side=if(start)-1 else 1
            val center=at+Offset(side*rad*.82f,rad*1.35f)
            val path=Path().apply{
                moveTo(at.x,at.y)
                lineTo(at.x+side*rad*1.65f,at.y+rad*1.45f)
                lineTo(at.x,at.y+rad*1.45f)
                close()
            }
            drawPath(path,ink);drawCircle(ink,rad,center)
            drawLine(ink,at-Offset(0f,4.dp.toPx()),at+Offset(0f,rad),2.dp.toPx())
        }
        handle(a,true);handle(b,false)
    }
    @Composable fun accessibleHandle(point:TextPoint,start:Boolean,pos:Offset){
        val px=with(density){24.dp.roundToPx()}
        Box(Modifier.offset{IntOffset(pos.x.roundToInt()-px,pos.y.roundToInt()-px)}.size(48.dp)
            .testTag(if(start)"photo_text_start_handle" else "photo_text_end_handle")
            .semantics {
                contentDescription=if(start)"Начало выделения" else "Конец выделения"
                customActions=listOf(-1 to "На символ назад",1 to "На символ вперёд").map{(direction,label)->
                    CustomAccessibilityAction(label){
                        doc.step(point,direction)?.let{p ->
                            val next=if(start&&doc.compare(p,range.end)<0)PhotoTextRange(p,range.end)
                            else if(!start&&doc.compare(p,range.start)>0)PhotoTextRange(range.start,p)else range
                            if(next!=range)onRange(next)
                            next!=range
                        }?:false
                    }
                }
            })
    }
    accessibleHandle(range.start,true,a);accessibleHandle(range.end,false,b)
    // The host may not create an ActionMode (window transition or OEM policy).
    // Only then use a compact anchored toolbar, never a duplicate text panel.
    if(attempted && mode==null && !dragging){
        val widthPx=with(density){272.dp.roundToPx()}
        val heightPx=with(density){46.dp.roundToPx()}
        val x=(anchor.center.x-widthPx/2).roundToInt().coerceIn(0,(viewport.width-widthPx).coerceAtLeast(0))
        val y=(if(anchor.top>heightPx+20)anchor.top-heightPx-12 else anchor.bottom+28).roundToInt()
            .coerceIn(0,(viewport.height-heightPx).coerceAtLeast(0))
        androidx.compose.material3.Surface(
            modifier=Modifier.offset{IntOffset(x,y)}.widthIn(max=272.dp).height(46.dp),
            color=io.personal.gallery.ui.theme.GalleryColors.Surface,shape=androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
            shadowElevation=6.dp
        ){
            Row(horizontalArrangement=Arrangement.Center,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                androidx.compose.material3.TextButton(onClick={latestCopy(selected)}){
                    androidx.compose.material3.Text("Копировать",color=Color.White)
                }
                androidx.compose.material3.TextButton(onClick={doc.allRange()?.let(latestRange)},enabled=isComplete){
                    androidx.compose.material3.Text("Всё",color=Color.White)
                }
                androidx.compose.material3.TextButton(onClick={send(selected,false)}){
                    androidx.compose.material3.Text("Поделиться",color=Color.White)
                }
            }
        }
    }
}
