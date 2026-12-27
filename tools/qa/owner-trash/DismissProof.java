package io.personal.gallery.fixture;

import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.util.Locale;
import java.util.function.Predicate;

/** Owner-independent, synthetic fixture. Observe real frames WHILE the pointer is
 * down, not an app callback or a screenshot after the viewer has disappeared. */
final class DismissProof {
    private static SharedPreferences prefs(Proof p){return p.ctx.getSharedPreferences("dismiss-proof",0);}
    private static boolean green(int c){return Color.green(c)>115&&Color.green(c)-Color.red(c)>65&&Color.green(c)-Color.blue(c)>55;}
    private static boolean magenta(int c){return Color.red(c)>135&&Color.blue(c)>135&&Color.red(c)-Color.green(c)>75&&Color.blue(c)-Color.green(c)>75;}
    private static Uri write(Proof p,String name,boolean video,long taken,int index)throws Exception{
        ContentValues cv=new ContentValues();
        cv.put("_display_name",name);cv.put("mime_type",video?"video/mp4":"image/png");
        cv.put("relative_path",video?"Movies/GalleryDismissQA/":"Pictures/GalleryDismissQA/");
        cv.put("datetaken",taken);cv.put("is_pending",1);
        Uri base=video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri=p.ctx.getContentResolver().insert(base,cv);p.check(uri!=null,"dismiss fixture insert");
        try(OutputStream out=p.ctx.getContentResolver().openOutputStream(uri,"w")){
            p.check(out!=null,"dismiss fixture output");
            if(video)try(InputStream in=p.ctx.getAssets().open("clip.mp4")){
                byte[] bytes=new byte[32768];for(int n;(n=in.read(bytes))!=-1;)out.write(bytes,0,n);
            }else{
                Bitmap bitmap=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888);
                if(index<0)bitmap.eraseColor(0xffed23eb);
                else for(int y=0;y<96;y++)for(int x=0;x<96;x++){
                    int stripe=(x/24+y/24+index)%3;
                    bitmap.setPixel(x,y,Color.rgb(12+stripe*12,155+((index*39+stripe*25)%95),22+stripe*15));
                }
                p.check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out),"dismiss PNG");bitmap.recycle();
            }
        }
        cv.clear();cv.put("is_pending",0);p.check(p.ctx.getContentResolver().update(uri,cv,null,null)==1,"dismiss fixture published");
        return uri;
    }
    static void seed(Proof p)throws Exception{
        p.check(prefs(p).getString("photo","").isEmpty(),"dismiss fixture already seeded");
        long now=System.currentTimeMillis();
        for(int i=29;i>=0;i--)write(p,"dismiss-grid-"+i+".png",false,now-2000-i*1000L,i);
        Uri photo=write(p,"dismiss-target-photo.png",false,now-1000,-1);
        Uri video=write(p,"dismiss-target-video.mp4",true,now,-1);
        p.check(prefs(p).edit().putString("photo",photo.toString()).putString("video",video.toString())
                .putString("photoSha",digest(p,photo)).putString("videoSha",digest(p,video)).commit(),"store proof IDs/hash");
        p.out.putString("dismiss_seed","30 coloured tiles and distinct photo/video; external producer UID, exact IDs");
    }
    private static String digest(Proof p,Uri uri)throws Exception{
        try(Cursor c=p.ctx.getContentResolver().query(uri,new String[]{"owner_package_name","is_trashed"},null,null,null)){
            p.check(c!=null&&c.moveToFirst()&&p.ctx.getPackageName().equals(c.getString(0))&&c.getInt(1)==0,"dismiss fixture identity/trash changed");
        }
        java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");
        try(InputStream in=p.ctx.getContentResolver().openInputStream(uri)){
            p.check(in!=null,"dismiss fixture read");byte[] b=new byte[32768];for(int n;(n=in.read(b))!=-1;)d.update(b,0,n);
        }
        StringBuilder out=new StringBuilder();for(byte b:d.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    private static Uri uri(Proof p,boolean video){return Uri.parse(prefs(p).getString(video?"video":"photo",""));}
    private static Bitmap screenshot(Proof p){
        for(int i=0;i<5;i++){Bitmap b=p.ui.takeScreenshot();if(b!=null)return b;SystemClock.sleep(80);}
        throw new AssertionError("real screenshot unavailable");
    }
    private static void save(Proof p,String name,Bitmap b)throws Exception{
        File dir=new File(p.ctx.getExternalFilesDir(null),"gallery-proof/dismiss");p.check(dir.isDirectory()||dir.mkdirs(),"evidence dir");
        try(OutputStream out=new FileOutputStream(new File(dir,p.arg.getString("phase")+"-"+name+".png"))){
            p.check(b.compress(Bitmap.CompressFormat.PNG,100,out),"save actual frame");
        }
    }
    private static Rect bounds(AccessibilityNodeInfo n){Rect b=new Rect();n.getBoundsInScreen(b);return b;}
    private static AccessibilityNodeInfo visible(Proof p,Predicate<AccessibilityNodeInfo> kind){
        for(long stop=p.now()+12000;p.now()<stop;){
            AccessibilityNodeInfo n=p.get(x->p.gallery(x)&&kind.test(x));if(n!=null)return n;
            SystemClock.sleep(100);
        }
        throw new AssertionError("missing actual visible control "+p.routeSnapshot());
    }
    private static AccessibilityNodeInfo tile(Proof p,boolean video,Bitmap grid){
        String tag="media_"+uri(p,video).getLastPathSegment();
        AccessibilityNodeInfo node=p.get(n->p.gallery(n)&&p.rid(n).equals(tag));
        if(node!=null)return node;
        // Test tags are not guaranteed in a release accessibility bridge. Select
        // the unique synthetic magenta photo or sole recent visible video by its real tile.
        if(!video){
            node=p.get(n->{
                if(!p.gallery(n)||!Proof.str(n.getContentDescription()).startsWith("Фото,"))return false;
                Rect b=bounds(n);int x=b.centerX(),y=b.centerY();
                return x>=0&&y>=0&&x<grid.getWidth()&&y<grid.getHeight()&&magenta(grid.getPixel(x,y));
            });
        }else{
            final int[] count={0};
            p.find(p.activeRoot(),n->{
                if(p.gallery(n)&&Proof.str(n.getContentDescription()).startsWith("Видео,"))count[0]++;
                return false;
            },0);
            p.check(count[0]==1,"cannot uniquely identify recent visible video, count="+count[0]);
            node=p.get(n->p.gallery(n)&&Proof.str(n.getContentDescription()).startsWith("Видео,"));
        }
        p.check(node!=null,"synthetic target not visible "+tag);
        return node;
    }
    private static double greenFraction(Bitmap b,int from,int to){
        int good=0,total=0;
        for(int y=from;y<to;y+=8)for(int x=b.getWidth()/12;x<b.getWidth()*11/12;x+=8){
            total++;if(green(b.getPixel(x,y)))good++;
        }
        return good/(double)Math.max(total,1);
    }
    private static double match(Bitmap grid,Bitmap current,int from,int to){
        int good=0,total=0;
        for(int y=from;y<to;y+=6)for(int x=grid.getWidth()/12;x<grid.getWidth()*11/12;x+=6){
            int a=grid.getPixel(x,y);if(!green(a))continue;
            int b=current.getPixel(x,y);total++;
            int diff=Math.abs(Color.red(a)-Color.red(b))+Math.abs(Color.green(a)-Color.green(b))+Math.abs(Color.blue(a)-Color.blue(b));
            if(green(b)&&diff<85)good++;
        }
        return good/(double)Math.max(total,1);
    }
    // The .76 failure dump proves the selected Photos accessibility descendant
    // and real visible grid exist, but the old generic navTab helper misses it.
    // Use those actual semantic nodes directly, never a guessed coordinate.
    private static boolean collectionVisible(Proof p){
        return p.get(n->p.gallery(n)&&n.isSelected()&&p.has(n,"Фото"))!=null &&
               p.get(n->p.gallery(n)&&p.has(n,"Галерея"))!=null &&
               p.get(n->p.gallery(n)&&Proof.str(n.getContentDescription()).startsWith("Фото,"))!=null;
    }
    private static void reachCollection(Proof p){
        long lastClick=0;
        for(long stop=p.now()+20000;p.now()<stop;){
            if(collectionVisible(p))return;
            AccessibilityNodeInfo n=p.get(x->p.gallery(x)&&p.has(x,"Фото")&&!x.isSelected());
            AccessibilityNodeInfo root=p.activeRoot();
            if(n!=null&&root!=null&&bounds(n).centerY()>bounds(root).height()*.7&&p.now()-lastClick>2000){
                p.touch(n,false);lastClick=p.now();
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("actual selected Photos node, Gallery title and visible media grid absent "+p.routeSnapshot());
    }
    private static Bitmap grid(Proof p,boolean video,int sign)throws Exception{
        long stop=p.now()+16000;
        while(p.now()<stop){
            if(!collectionVisible(p)){SystemClock.sleep(120);continue;}
            Bitmap b=screenshot(p);int h=b.getHeight(),from=sign>0?(int)(h*.16):(int)(h*.59),to=sign>0?(int)(h*.40):(int)(h*.83);
            if(greenFraction(b,from,to)>.16){
                try{tile(p,video,b);return b;}catch(AssertionError loading){}
            }
            b.recycle();SystemClock.sleep(180);
        }
        throw new AssertionError("actual coloured grid/target not loaded");
    }
    private static void send(Proof p,long down,int action,float x,float y){
        MotionEvent e=MotionEvent.obtain(down,p.now(),action,x,y,0);
        try{e.setSource(InputDevice.SOURCE_TOUCHSCREEN);p.check(p.ui.injectInputEvent(e,true),"dismiss gesture injection");}
        finally{e.recycle();}
    }
    private static void waitViewer(Proof p,boolean video){
        for(long end=p.now()+14000;p.now()<end;){
            if(p.closeLabImmersiveTip()){SystemClock.sleep(150);continue;}
            AccessibilityNodeInfo root=p.activeRoot();
            if(root!=null&&p.gallery(root)&&!collectionVisible(p)){
                Bitmap b=screenshot(p);
                int c=b.getPixel(b.getWidth()/2,b.getHeight()/2);b.recycle();
                if(video?(Color.red(c)>105&&Color.red(c)-Color.green(c)>65||Color.blue(c)>105&&Color.blue(c)-Color.green(c)>65):magenta(c))return;
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("target photo/video not actually rendered in foreground");
    }
    private static void waitGrid(Proof p){
        for(long end=p.now()+8000;p.now()<end;){
            if(collectionVisible(p)&&!p.viewerScreen())return;SystemClock.sleep(120);
        }
        throw new AssertionError("one release/system Back failed to close viewer "+p.routeSnapshot());
    }
    private static void gesture(Proof p,boolean strict,boolean video,int sign)throws Exception{
        String name=(video?"video":"photo")+(sign>0?"-down":"-up");
        Bitmap base=grid(p,video,sign);
        try{
            save(p,name+"-grid",base);p.touch(tile(p,video,base),false);waitViewer(p,video);
            if(!video&&sign>0){
                // A real application-state marker on this exact .76 installation;
                // after upgrade read it without pressing the favorite action.
                if(!strict){p.touch(p.requireStar(false,true),false);p.requireStar(true,false);}
                else p.requireStar(true,true);
                p.out.putString("dismiss_favorite",strict?"retained ON after signed in-place upgrade":"OFF to ON on exact baseline photo");
            }
            if(video&&sign<0){SystemClock.sleep(2400);waitViewer(p,true); // also exercise the hidden-controls entry point
                if(strict)p.check(p.get(n->p.gallery(n)&&p.has(n,"viewer_tools","viewer_menu_info","Сведения"))==null,"viewer controls did not auto-hide");
            }
            Bitmap full=screenshot(p);save(p,name+"-viewer",full);full.recycle();
            int h=base.getHeight(),w=base.getWidth();
            int from=sign>0?(int)(h*.16):(int)(h*.59),to=sign>0?(int)(h*.40):(int)(h*.83);
            float x=w*.50f,y=h*.50f,end=y+sign*h*.31f;long down=p.now();boolean holding=false;
            try{
                send(p,down,MotionEvent.ACTION_DOWN,x,y);holding=true;
                for(int i=1;i<=12;i++){send(p,down,MotionEvent.ACTION_MOVE,x,y+(end-y)*i/12f);SystemClock.sleep(20);}
                // The finger stays down; the old app at this point cannot reveal
                // the real grid. Wait for Android's actual composited frame.
                SystemClock.sleep(450);
                Bitmap mid=screenshot(p);
                try{
                    save(p,name+"-drag-held",mid);
                    p.check(mid.getWidth()==w&&mid.getHeight()==h,"screen resized during gesture");
                    double fraction=greenFraction(mid,from,to),matching=match(base,mid,from,to);
                    p.check(!collectionVisible(p),"viewer already closed before ACTION_UP");
                    if(strict){
                        p.check(fraction>0.12&&matching>.45,"actual live grid concealed during "+name+" fraction="+fraction+" matching="+matching);
                        int shifted=mid.getPixel(w/2,(int)end);
                        boolean movingMedia=video?(Color.red(shifted)>105&&Color.red(shifted)-Color.green(shifted)>65||Color.blue(shifted)>105&&Color.blue(shifted)-Color.green(shifted)>65):magenta(shifted);
                        p.check(movingMedia,"the moving photo/video itself disappeared from "+name+" at shifted center "+Integer.toHexString(shifted));
                        p.check(p.get(n->p.gallery(n)&&p.has(n,"viewer_tools","viewer_menu_info","Сведения","Поделиться"))==null,"floating toolbar during drag");
                    }else p.check(matching<.15,"baseline opaque-background bug not reproduced "+name+" matching="+matching);
                    p.out.putString("dismiss_"+name,"pointer DOWN through actual frame; gridGreen="+greenFraction(base,from,to)+" heldGreen="+fraction+" matching="+matching);
                }finally{mid.recycle();}
                send(p,down,MotionEvent.ACTION_UP,x,end);holding=false;
            }finally{if(holding)send(p,down,MotionEvent.ACTION_CANCEL,x,end);}
            waitGrid(p);Bitmap after=screenshot(p);save(p,name+"-return",after);after.recycle();
        }finally{base.recycle();}
    }
    private static void cancelAndBack(Proof p)throws Exception{
        Bitmap base=grid(p,false,1);
        try{p.touch(tile(p,false,base),false);waitViewer(p,false);
            float x=base.getWidth()*.50f,y=base.getHeight()*.50f,end=y+base.getHeight()*.07f;
            long d=p.now();boolean holding=false;
            try{
                send(p,d,MotionEvent.ACTION_DOWN,x,y);holding=true;
                for(int i=1;i<=12;i++){send(p,d,MotionEvent.ACTION_MOVE,x,y+(end-y)*i/12f);SystemClock.sleep(55);}
                send(p,d,MotionEvent.ACTION_UP,x,end);holding=false;
            }finally{if(holding)send(p,d,MotionEvent.ACTION_CANCEL,x,end);}
            SystemClock.sleep(650);waitViewer(p,false);
            Bitmap snap=screenshot(p);try{
                save(p,"cancel-snapback",snap);
                p.check(magenta(snap.getPixel(snap.getWidth()/2,snap.getHeight()/2))&&greenFraction(snap,(int)(snap.getHeight()*.16),(int)(snap.getHeight()*.4))<.04,"cancel did not restore isolated photo");
            }finally{snap.recycle();}
            p.check(p.ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK),"system Back rejected");waitGrid(p);
            p.out.putString("dismiss_cancel_back","short swipe recovered same photo; one actual system Back returned to collection");
        }finally{base.recycle();}
    }
    static void run(Proof p,boolean strict)throws Exception{
        reachCollection(p);
        for(boolean video:new boolean[]{false,true})for(int sign:new int[]{1,-1})gesture(p,strict,video,sign);
        if(strict)cancelAndBack(p);
        for(boolean video:new boolean[]{false,true})p.check(digest(p,uri(p,video)).equals(prefs(p).getString(video?"videoSha":"photoSha","")),"original synthetic file bytes changed");
        p.out.putString("dismiss_result",strict?"LIVE_GRID_PHOTO_VIDEO_UP_DOWN; CANCEL_BACK; ORIGINAL_BYTES":"OPAQUE_BASELINE_PHOTO_VIDEO_UP_DOWN; ORIGINAL_BYTES");
    }
}
