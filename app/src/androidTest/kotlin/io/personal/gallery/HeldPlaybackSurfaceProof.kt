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
    private val ui by lazy { ins.uiAutomation.also { automation ->
        val info=automation.serviceInfo
        // Same visibility of IDs and normal application windows as the signed, separate-UID proof. No app grants.
        info.flags=info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo=info
    } }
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
    private fun active(pkg:String):AccessibilityNodeInfo? {
        val wins=ui.windows.orEmpty()
        val chosen=wins.firstOrNull{w->(w.isActive||w.isFocused) && w.root?.packageName?.toString()==pkg}
        return chosen?.root ?: ui.rootInActiveWindow
    }
    private fun snapshot(pkg:String):List<AccessibilityNodeInfo>{
        val root=active(pkg)?:return emptyList()
        return mutableListOf<AccessibilityNodeInfo>().also { nodes(root,it) }.filter { it.packageName?.toString()==pkg }
    }
    private fun words(n:AccessibilityNodeInfo)=listOfNotNull(n.text?.toString(),n.contentDescription?.toString(),n.stateDescription?.toString(),n.viewIdResourceName?.substringAfterLast('/'))
    private fun bounds(n:AccessibilityNodeInfo)=Rect().also{n.getBoundsInScreen(it)}
    private fun note(msg:String){android.util.Log.i("GalleryHeldProof",msg)}
    private fun describe(n:AccessibilityNodeInfo):String {
        val ws=words(n).map{it.take(56)};val acts=n.actionList.mapNotNull{it.label?.toString()?.take(28)}
        return n.className.toString().substringAfterLast('.')+":"+ws+":"+bounds(n).toShortString()+":"+acts
    }
    private fun reportWindow(pkg:String, id:String, stage:String, details:String, ns:List<AccessibilityNodeInfo>) {
        val wins=ui.windows.orEmpty().filter{it.isActive||it.isFocused}.map { w->
            val rect=Rect();w.getBoundsInScreen(rect);listOf(w.id,w.type,w.isActive,w.isFocused,w.root?.packageName,rect.toShortString()) }
        note("HOME_PROOF "+stage+" id="+id+" window="+wins+" predicate="+details)
        // Entire diagnostic is an empty AVD seeded solely by this test; the tree is limited to the Gallery window.
        ns.take(55).chunked(8).forEachIndexed{i, group->note("HOME_TREE_"+stage+"_"+i+" "+group.joinToString(" | "){describe(it)})}
        if(stage!="matched" && stage!="timeout")return
        if(active(pkg)?.packageName?.toString()!=pkg || ns.isEmpty())return
        val shot=ui.takeScreenshot()?:return
        try{
            val small=Bitmap.createScaledBitmap(shot,160,(160.0*shot.height/shot.width).toInt(),true)
            try{
                val buf=java.io.ByteArrayOutputStream();small.compress(Bitmap.CompressFormat.JPEG,64,buf)
                val encoded=android.util.Base64.encodeToString(buf.toByteArray(),android.util.Base64.NO_WRAP)
                if(encoded.length<34000)encoded.chunked(2800).forEachIndexed{i, chunk->note("SYNTHETIC_GALLERY_"+stage+"_JPEG_"+i+" "+chunk)}
            }finally{if(small!==shot)small.recycle()}
        }catch(e:RuntimeException){note("synthetic screenshot encoding unavailable: "+e.javaClass.simpleName)}finally{shot.recycle()}
    }
    private fun stableOwnedVideo(c:Context,id:String):Boolean {
        c.contentResolver.query(videoTable(),arrayOf("_id","_size","owner_package_name","is_trashed"),null,null,null)!!.use { cur->
            return cur.count==1 && cur.moveToFirst() && cur.getLong(0).toString()==id && cur.getLong(1)==135L*1024*1024 &&
                cur.getString(2)==c.packageName && !cur.isNull(3) && cur.getInt(3)==0
        }
    }
    private fun imageCount(c:Context)=c.contentResolver.query(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),arrayOf("_id"),null,null,null)!!.use{it.count}
    private fun actualTile(ctx:Context,id:String):Rect {
        val pkg=ctx.packageName
        check(stableOwnedVideo(ctx,id)){"synthetic video identity/size/volume before hold did not match"}
        val uniqueMedia=imageCount(ctx)==0
        ctx.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf("_id","media_type","mime_type","width","height","duration","_size","is_trashed"),"_id=?",arrayOf(id),null)?.use{c->
            note("HOME_INDEX id="+id+" rows="+c.count+"; "+(if(c.moveToFirst())(0 until c.columnCount).map{c.getColumnName(it)+"="+c.getString(it)} else emptyList<String>()))
        }
        var prev:Rect?=null;var since=0L;var selectedVia="";var last="";var lastNs=emptyList<AccessibilityNodeInfo>()
        var tabTapped=false;val start=now();var initial=false
        while(now()-start<18000){
            val root=active(pkg); val ns=snapshot(pkg);val screen=root?.let(::bounds)?:Rect()
            val actualPkg=root?.packageName?.toString();lastNs=ns
            val top=ns.filter{bounds(it).centerY()<screen.top+screen.height()*.48}
            val home=top.any{"Галерея" in words(it)}
            val folder=top.any{"Папки" in words(it) || "Крупные файлы" in words(it)}
            val nav=ns.filter{n->"Фото" in words(n) && bounds(n).centerY()>screen.top+screen.height()*.75}.map{n->
                var v=n;for(j in 0..3){if(v.isClickable||v.isSelected)break;val p=v.parent?:break
                    if(bounds(p).height()>screen.height()*.18 || p.packageName?.toString()!=pkg)break;v=p};v
            }.distinctBy(::bounds)
            val photoSelected=nav.any{it.isSelected};val gridTag=ns.any{it.viewIdResourceName?.substringAfterLast('/')=="media_grid"}
            val homeRoute=home||(tabTapped && photoSelected && gridTag)
            val named=ns.filter{n->n.contentDescription?.toString()?.trim()?.startsWith("Видео,")==true}
            val tagged=ns.filter{n->n.viewIdResourceName?.substringAfterLast('/')=="media_"+id}
            fun spatial(n:AccessibilityNodeInfo):Boolean {
                val r=bounds(n)
                return r.width()>12 && r.height()>12 && r.width().toDouble()/r.height() in .75..1.35 &&
                    screen.contains(r.centerX(),r.centerY()) && r.centerY()<screen.top+screen.height()*.88
            }
            val namedRects=named.filter(::spatial).map(::bounds).distinct()
            val tags=tagged.filter(::spatial).map(::bounds).distinct()
            // Production MediaCell defines these two labels. This fallback requires an otherwise empty
            // Photos screen AND a single verified MediaStore object; duplicate/overlapping hits never select a neighbour.
            val mediaActions=ns.filter{n->spatial(n) &&
                n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString()=="Открыть"} &&
                n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label?.toString()=="Выбрать"}
            }.map(::bounds).distinct()
            val method=when{tags.size==1->"exact-media-tag";tagged.isEmpty()&&namedRects.size==1->"sole-video+visible-description"
                tagged.isEmpty()&&named.isEmpty()&&uniqueMedia&&mediaActions.size==1->"sole-media+production-action-geometry";else->""}
            val candidate=when(method){"exact-media-tag"->tags.single();"sole-video+visible-description"->namedRects.single()
                "sole-media+production-action-geometry"->mediaActions.single();else->null}
            last="active="+actualPkg+"; GalleryTitle="+home+"; folderTitle="+folder+"; navPhoto="+nav.size+"; navSelected="+photoSelected+"; gridTag="+gridTag+
                "; exactTag="+tagged.size+"/"+tags.size+"; videoDescription="+named.size+"/"+namedRects.size+
                "; uniqueMedia="+uniqueMedia+"; actionRects="+mediaActions+"; bounds="+candidate+"; chosenBy="+method
            if(!initial&&ns.isNotEmpty()){initial=true;reportWindow(pkg,id,"opened",last,ns)}
            if(actualPkg==pkg&&homeRoute&&!folder&&candidate!=null){
                if(prev==candidate && selectedVia==method && now()-since>=650){
                    check(stableOwnedVideo(ctx,id)){"original synthetic row changed before touching"}
                    reportWindow(pkg,id,"matched",last,ns);return candidate
                }
                if(prev!=candidate||selectedVia!=method){prev=Rect(candidate);since=now();selectedVia=method}
            }else{
                prev=null;since=0
                // Deliberately navigate only via the single bottom Photos tab; no arbitrary grid or dialog actions.
                if(actualPkg==pkg&&!home&&nav.size==1&&!tabTapped&&now()-start>1100){
                    val navRect=bounds(nav.single());val d=now();touch(d,MotionEvent.ACTION_DOWN,navRect.exactCenterX(),navRect.exactCenterY())
                    touch(d,MotionEvent.ACTION_UP,navRect.exactCenterX(),navRect.exactCenterY());tabTapped=true;note("HOME_TAB tapped="+navRect.toShortString())
                }
            }
            SystemClock.sleep(120)
        }
        reportWindow(pkg,id,"timeout",last,lastNs);error("real home target unresolved: "+last)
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
                val tile=actualTile(ctx,id);val x=tile.exactCenterX();val y=tile.exactCenterY();val down=now()
                var hasTexture=false;var hasCard=false;var nativeReady=false;var nativeLoading=false
                var hasKeep=false;var hasTrash=false;var stable:Rect?=null
                val samples=mutableListOf<Pair<Long,Double>>()
                touch(down,MotionEvent.ACTION_DOWN,x,y)
                var loggedHold=false
                try{
                    while(now()-down<10500){
                        val ns=snapshot(ctx.packageName);val label=ns.flatMap(::words).toSet()
                        if(!loggedHold && now()-down>1450){reportWindow(ctx.packageName,id,"during-hold","DOWN still active",ns);loggedHold=true}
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
