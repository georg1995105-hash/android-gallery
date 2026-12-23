package io.personal.gallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable AVD only. Two independent observations during ONE real press, without selecting or trashing anything. */
@RunWith(AndroidJUnit4::class)
class HeldPlaybackSurfaceProof {
    @get:Rule val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
    private val ins get()=InstrumentationRegistry.getInstrumentation()
    private val ui get()=ins.uiAutomation
    private fun now()=SystemClock.uptimeMillis()
    private fun videoTable()=MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private fun seed(c:Context):Uri {
        c.contentResolver.query(videoTable(),arrayOf("_id"),null,null,null)!!.use { check(it.count==0){"expect empty disposable video collection"} }
        val cv=ContentValues().apply{put("_display_name","held-colored-proof.mp4");put("relative_path","Movies/GalleryHeldQA/");put("mime_type","video/mp4");put("is_pending",1)}
        val u=checkNotNull(c.contentResolver.insert(videoTable(),cv))
        try {
            c.contentResolver.openOutputStream(u,"w")!!.use { os ->
                val d=DataOutputStream(os); val bytes=ins.context.assets.open("held-motion/clip.mp4").use { it.copyTo(d) }
                val pad=Math.toIntExact(135L*1024*1024-bytes);check(pad>=8)
                d.writeInt(pad);d.writeBytes("free");val zeros=ByteArray(65536);var left=pad-8
                while(left>0){val count=minOf(left,zeros.size);d.write(zeros,0,count);left-=count};d.flush()
            }
            cv.clear();cv.put("is_pending",0);check(c.contentResolver.update(u,cv,null,null)==1)
            c.contentResolver.query(u,arrayOf("_id","_size","owner_package_name"),null,null,null)!!.use {
                check(it.moveToFirst() && it.getLong(0).toString()==u.lastPathSegment && it.getLong(1)==135L*1024*1024 && it.getString(2)==c.packageName)
            }
            return u
        } catch(t:Throwable){c.contentResolver.delete(u,null,null);throw t}
    }
    private fun nodes(n:AccessibilityNodeInfo?,out:MutableList<AccessibilityNodeInfo>,depth:Int=0) {
        if(n==null || depth>32 || out.size>300)return
        if(n.isVisibleToUser)out.add(n)
        for(i in 0 until n.childCount)nodes(n.getChild(i),out,depth+1)
    }
    private fun snapshot(pkg:String):List<AccessibilityNodeInfo>{
        val root=ui.rootInActiveWindow?:return emptyList();if(root.packageName?.toString()!=pkg)return emptyList()
        return mutableListOf<AccessibilityNodeInfo>().also { nodes(root,it) }
    }
    private fun words(n:AccessibilityNodeInfo)=listOfNotNull(n.text?.toString(),n.contentDescription?.toString(),n.stateDescription?.toString(),n.viewIdResourceName?.substringAfterLast('/'))
    private fun actualTile(pkg:String,id:String):Rect {
        repeat(90){
            val ns=snapshot(pkg)
            val named=ns.filter{n-> n.contentDescription?.toString()?.startsWith("Видео,")==true}
            val target=ns.firstOrNull{n->words(n).contains("media_"+id)}?:named.singleOrNull()
            if(target!=null && named.size==1 && ns.any{n->words(n).contains("Галерея")}){
                val rect=Rect();target.getBoundsInScreen(rect);if(rect.width()>10&&rect.height()>10)return rect
            }
            SystemClock.sleep(120)
        };error("real home tile for sole fixture id "+id+" not exposed")
    }
    private fun touch(down:Long, action:Int,x:Float,y:Float){
        val m=MotionEvent.obtain(down,now(),action,x,y,0);m.source=InputDevice.SOURCE_TOUCHSCREEN
        try{check(ui.injectInputEvent(m,true)){"touch rejected"}}finally{m.recycle()}
    }
    private fun textures(v:View,acc:MutableList<TextureView>){if(v is TextureView && v.isShown && v.isAvailable)acc+=v
        if(v is ViewGroup)for(i in 0 until v.childCount)textures(v.getChildAt(i),acc)}
    /** Normalized horizontal centroid of the known red square from the DISPLAY, not a decoder callback or a thumbnail. */
    private fun redX(b:Bitmap,r:Rect):Double?{
        if(r.left<0||r.top<0||r.right>b.width||r.bottom>b.height||r.width()<32||r.height()<32)return null
        val w=r.width();var n=0;var total=0.0;val cols=mutableSetOf<Int>()
        for(yi in 0..4){val y=r.top+(r.height()*(.45+yi*.025)).toInt()
            for(i in 2..97){val c=b.getPixel(r.left+w*i/100,y)
                if(Color.red(c)>135 && Color.red(c)>Color.green(c)*1.8 && Color.red(c)>Color.blue(c)*1.8){total+=i;n++;cols.add(i)}
            }
        }
        // Each encoded frame has one 12/64-width red square, not merely a partly dimmed picture.
        return if(n>=24 && cols.size in 7..29 && ((cols.maxOrNull()?:0)-(cols.minOrNull()?:0))<30)total/n/100.0 else null
    }
    @Test fun changingVisibleFramesAndExternalSemanticsDuringSameRealHold(){
        check(Build.VERSION.SDK_INT==35 && (Build.HARDWARE.contains("ranchu")||Build.HARDWARE.contains("goldfish"))){"disposable Android 15 emulator only"}
        val ctx=ins.targetContext;val u=seed(ctx);val id=u.lastPathSegment!!
        try{
            ActivityScenario.launch(MainActivity::class.java).use{sc->
                val tile=actualTile(ctx.packageName,id);val x=tile.exactCenterX();val y=tile.exactCenterY();val down=now()
                var hasTexture=false;var hasCard=false;var nativeReady=false;var nativeLoading=false
                var hasKeep=false;var hasTrash=false;var stable:Rect?=null
                val samples=mutableListOf<Pair<Long,Double>>()
                touch(down,MotionEvent.ACTION_DOWN,x,y)
                try{
                    while(now()-down<10500){
                        val ns=snapshot(ctx.packageName);val label=ns.flatMap(::words).toSet()
                        hasCard=hasCard || "Предпросмотр медиа" in label || "hold_review_card" in label
                        nativeReady=nativeReady || "Видео воспроизводится без звука" in label
                        nativeLoading=nativeLoading || "Загрузка видео" in label
                        hasKeep=hasKeep || "Оставить файл" in label || "hold_keep" in label
                        hasTrash=hasTrash || "Корзина предпросмотра" in label || "hold_trash" in label
                        var rr:Rect?=null
                        sc.onActivity{a->val arr=mutableListOf<TextureView>();textures(a.window.decorView,arr)
                            arr.singleOrNull()?.let { v->val xy=IntArray(2);v.getLocationOnScreen(xy)
                                if(v.width>40&&v.height>40)rr=Rect(xy[0],xy[1],xy[0]+v.width,xy[1]+v.height) }}
                        val rect=rr
                        if(rect!=null){
                            hasTexture=true
                            val shot=ui.takeScreenshot()
                            if(shot!=null){
                                val frame=if(shot.config==Bitmap.Config.HARDWARE)shot.copy(Bitmap.Config.ARGB_8888,false) else shot
                                try{
                                    if(frame!=null && rect.width()<frame.width*.82 && rect.height()<frame.height*.68){
                                        if(stable==null || kotlin.math.abs(stable!!.width()-rect.width())>4 || kotlin.math.abs(stable!!.height()-rect.height())>4){stable=Rect(rect);samples.clear()}
                                        redX(frame,rect)?.let { px->samples+=Pair(now()-down,px) }
                                    }
                                }finally{if(frame!=null && frame!==shot)frame.recycle();shot.recycle()}
                            }
                        }
                        if(samples.size>=5 && samples.last().first-samples.first().first>1400 &&
                            samples.map{(it.second*100).toInt()/4}.distinct().size>=3 &&
                            samples.maxOf{it.second}-samples.minOf{it.second}>.15 && nativeReady)break
                        SystemClock.sleep(65)
                    }
                    val spread=if(samples.isEmpty())0.0 else samples.maxOf{it.second}-samples.minOf{it.second}
                    val motion=samples.size>=4 && samples.last().first-samples.first().first>1000 &&
                        samples.map{(it.second*100).toInt()/4}.distinct().size>=3 && spread>.15
                    val diag="id="+id+"; texture="+hasTexture+"; card="+hasCard+"; keep="+hasKeep+"; trash="+hasTrash+"; externalLoading="+nativeLoading+"; externalPlaying="+nativeReady+"; visibleMovingSquare="+motion+"; timeMs:redX="+samples.take(22)
                    android.util.Log.i("GalleryHeldProof",diag)
                    assertTrue("No proven video motion during the continuous press: "+diag,motion)
                    assertTrue("Proven visible motion but missing original external playback label: "+diag,nativeReady)
                }finally{touch(down,MotionEvent.ACTION_CANCEL,x,y)}
            }
        }finally{ctx.contentResolver.delete(u,null,null)}
    }
}
