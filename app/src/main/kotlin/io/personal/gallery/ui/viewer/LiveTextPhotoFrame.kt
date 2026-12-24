@file:OptIn(me.saket.telephoto.ExperimentalTelephotoApi::class)

package io.personal.gallery.ui.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import me.saket.telephoto.zoomable.spatial.isSpecified

private fun ZoomableState.photoBounds(): Rect? = with(coordinateSystem) {
    val spatial = contentBounds(clipToViewport = false)
    if (spatial.isSpecified) spatial.rectIn(CoordinateSpace.Viewport) else null
}

/** No background indexing: only the current photo can start work, and changing pages cancels it. */
@Composable
internal fun LiveTextPhotoFrame(
    uri: Uri, date: Long, generation: Long, active: Boolean, zoom: ZoomableState,
    bitmapWidth: Int, bitmapHeight: Int,
    onMode: (Boolean) -> Unit, render: @Composable (() -> Boolean) -> Unit,
) {
    val context=LocalContext.current; val view=LocalView.current; val scope=rememberCoroutineScope()
    val isCurrent by rememberUpdatedState(active)
    val latestMode by rememberUpdatedState(onMode)
    var doc by remember(uri,date,generation) {mutableStateOf<LiveDocument?>(null)}
    var range by remember(uri,date,generation) {mutableStateOf<PhotoTextRange?>(null)}
    var busy by remember(uri,date,generation) {mutableStateOf(false)}
    var dragging by remember(uri,date,generation) {mutableStateOf(false)}
    var reader by remember(uri,date,generation) {mutableStateOf<Job?>(null)}
    var ticket by remember(uri,date,generation) {mutableIntStateOf(0)}
    var viewport by remember {mutableStateOf(IntSize.Zero)}
    var origin by remember {mutableStateOf(Offset.Zero)}
    val image by rememberUpdatedState(zoom.photoBounds()?.takeIf{it.width>0 && it.height>0}
        ?: fittedPhotoBounds(viewport.width,viewport.height,bitmapWidth,bitmapHeight))
    fun clear(): Boolean {
        val was=range!=null || busy
        if(was) { ticket++;reader?.cancel();reader=null;range=null;busy=false;dragging=false;latestMode(false) }
        return was
    }
    DisposableEffect(uri,date,generation) {
        onDispose {reader?.cancel(); if(range!=null||busy)latestMode(false)}
    }
    LaunchedEffect(active) {if(!active){ clear();doc=null }}
    BackHandler(enabled=active&&(busy||range!=null)){clear()}
    fun copy(s:String) {
        if(s.isBlank()||!isCurrent)return
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Текст",s))
        clear()
    }
    fun recognize(p:Offset) {
        reader?.cancel(); val id=++ticket;busy=true;range=null;latestMode(true)
        reader=scope.launch {
            try {
                var found=false
                val result=recognizePhoto(context,uri,doc,p,onHit={partial->
                    withContext(Dispatchers.Main.immediate) {
                        if(ticket!=id||!isCurrent)return@withContext
                        doc=partial
                        val word=partial.wordAt(p)
                        if(word!=null&&view.hasWindowFocus()) {range=word;found=true}
                        else if(!found) {
                            Toast.makeText(context,"Под пальцем не найден текст",Toast.LENGTH_SHORT).show()
                            clear()
                        }
                    }
                })
                if(ticket==id&&isCurrent) doc=result
            } catch(e:CancellationException){throw e}
            catch(_:Exception){if(ticket==id&&isCurrent){
                if(range==null) {Toast.makeText(context,"Не удалось распознать текст",Toast.LENGTH_SHORT).show();clear()}
            }} finally {if(ticket==id)busy=false}
        }
    }
    val holdHere by rememberUpdatedState<(Offset)->Boolean>{pos->
        val p=image?.let{photoFraction(pos,it)}
        if(p!=null&&isCurrent&&view.hasWindowFocus()){recognize(p);true}else false
    }
    // One stable observer: the existing grid, pan, zoom and tap handlers remain untouched.
    val holdGesture=Modifier.pointerInput(uri,date,generation) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            if(!isCurrent||down.isConsumed)return@awaitEachGesture
            val threshold=viewConfiguration.longPressTimeoutMillis
            val slop=viewConfiguration.touchSlop
            val ended=withTimeoutOrNull(threshold){
                while(true){
                    val c=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()?:break
                    if(c.id!=down.id||(c.position-down.position).getDistance()>slop)break
                    if(!c.pressed){
                        if(c.uptimeMillis-down.uptimeMillis>=threshold&&holdHere(down.position))c.consume()
                        break
                    }
                };true
            }
            if(ended==null&&holdHere(down.position)){
                do {
                    val c=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()?:break
                    if(!c.pressed)c.consume()
                }while(c.pressed)
            }
        }
    }
    val hitGeometry by rememberUpdatedState(Triple(doc,range,image))
    // Observe at the frame root before its photo child. Only consume a pointer when
    // it actually starts on a handle. Else the original pager/zoom/tap owns it.
    val dragHandles=Modifier.pointerInput(uri,date,generation) {
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            val (document,selection,bounds)=hitGeometry
            if(!isCurrent||document==null||selection==null||bounds==null)return@awaitEachGesture
            val chosen=handleChoice(down.position,document,selection,bounds,24.dp.toPx())?:return@awaitEachGesture
            val isStart=chosen==HANDLE_START
            val offset=handlePixel(document,if(isStart)selection.start else selection.end,bounds)-down.position
            down.consume();dragging=true
            try {
                while(true){
                    val c=awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull{it.id==down.id}?:break
                    c.consume()
                    val (d,r,b)=hitGeometry
                    if(d!=null&&r!=null&&b!=null&&b.width>0&&b.height>0) {
                        val pos=c.position+offset
                        val f=Offset((pos.x-b.left)/b.width,(pos.y-b.top)/b.height)
                        range=d.moved(r,isStart,f)
                    }
                    if(!c.pressed)break
                }
            }finally{dragging=false}
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged{viewport=it}.onGloballyPositioned{origin=it.positionInWindow()}.then(if(active)dragHandles else Modifier)){
        Box(Modifier.matchParentSize().then(if(active)holdGesture else Modifier)){render(::clear)}
        val d=doc;val r=range;val b=image
        if(active&&d!=null&&r!=null&&b!=null){
            PhotoSelectionOverlay(d,r,b,viewport,origin,busy,dragging,onRange={range=it},
                onCopy=::copy,onClose={clear()})
        }else if(active&&busy){
            // Compact progress indicator over the actual photo, not a blocking bottom sheet.
            CircularProgressIndicator(modifier=Modifier.align(Alignment.TopCenter).padding(top=40.dp).size(24.dp),strokeWidth=2.dp)
        }
    }
}
