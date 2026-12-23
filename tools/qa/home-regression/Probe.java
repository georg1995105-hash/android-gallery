package io.personal.gallery.homeprobe;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.*;
import java.util.*;

public final class Probe extends Instrumentation {
  private Bundle args; private UiAutomation ui; private Context ctx;
  private static final String APP="io.personal.gallery";
  public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
  static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
  String shell(String cmd) throws Exception {
    ParcelFileDescriptor p=ui.executeShellCommand(cmd);
    try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(p);ByteArrayOutputStream out=new ByteArrayOutputStream()){
      byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);return out.toString("UTF-8");
    }
  }
  static void nap(long ms){SystemClock.sleep(ms);}
  String pkg(){AccessibilityNodeInfo root=ui.getRootInActiveWindow();return root==null?"":String.valueOf(root.getPackageName());}
  void launch() throws Exception{shell("am start -W -n "+APP+"/.MainActivity -a android.intent.action.MAIN -c android.intent.category.LAUNCHER");}
  void foreground(long limit)throws Exception{
    long end=SystemClock.elapsedRealtime()+limit;
    while(SystemClock.elapsedRealtime()<end){if(APP.equals(pkg()))return;nap(90);}
    throw new AssertionError("gallery did not become foreground: "+pkg());
  }
  void home()throws Exception{
    shell("input keyevent KEYCODE_HOME");
    long end=SystemClock.elapsedRealtime()+4000;
    boolean outside=false;
    while(SystemClock.elapsedRealtime()<end){
      String p=pkg();
      if(!p.isEmpty()&&!APP.equals(p))outside=true;
      else if(outside&&APP.equals(p))throw new AssertionError("foreground returned without explicit start");
      nap(100);
    }
    check(outside,"Home did not leave gallery"); 
  }
  AccessibilityNodeInfo find(AccessibilityNodeInfo r,String prefix){
    if(r==null)return null;
    String desc=r.getContentDescription()==null?"":r.getContentDescription().toString();
    String text=r.getText()==null?"":r.getText().toString();
    if(r.isVisibleToUser()&&(desc.startsWith(prefix)||text.startsWith(prefix)))return r;
    for(int i=0;i<r.getChildCount();i++){AccessibilityNodeInfo f=find(r.getChild(i),prefix);if(f!=null)return f;}
    return null;
  }
  AccessibilityNodeInfo waitNode(String prefix,long timeout){
    long end=SystemClock.elapsedRealtime()+timeout;
    do{
      AccessibilityNodeInfo n=find(ui.getRootInActiveWindow(),prefix);if(n!=null)return n;
      nap(100);
    }while(SystemClock.elapsedRealtime()<end);
    throw new AssertionError("missing visible node "+prefix+", pkg="+pkg());
  }
  void tap(String prefix)throws Exception{
    AccessibilityNodeInfo n=waitNode(prefix,25000); Rect r=new Rect();n.getBoundsInScreen(r);
    check(r.width()>0&&r.height()>0,"empty bounds "+prefix);
    shell("input tap "+r.centerX()+" "+r.centerY());
  }
  void back()throws Exception{shell("input keyevent KEYCODE_BACK");nap(450);}
  int countOwned()throws Exception{
    try(android.database.Cursor c=ctx.getContentResolver().query(MediaStore.Files.getContentUri("external"),new String[]{"_id"},
      "relative_path=?",new String[]{"Pictures/GalleryHomeRegression/"},null)){return c==null?0:c.getCount();}
  }
  void seed()throws Exception{
    check(countOwned()==0,"fixture must start clean");
    ContentResolver cr=ctx.getContentResolver();
    Bitmap image=Bitmap.createBitmap(72,54,Bitmap.Config.ARGB_8888);
    long now=System.currentTimeMillis();
    for(int i=0;i<900;i++){
      ContentValues cv=new ContentValues();cv.put("relative_path","Pictures/GalleryHomeRegression/");cv.put("_display_name","qa-"+i+".png");cv.put("mime_type","image/png");cv.put("is_pending",1);cv.put("datetaken",now-10000-i*5000L);
      Uri uri=cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),cv);check(uri!=null,"image insert");
      image.eraseColor(0xff000000|((i*91753)&0xffffff));
      try(OutputStream o=cr.openOutputStream(uri)){check(image.compress(Bitmap.CompressFormat.PNG,100,o),"image write");}
      cv.clear();cv.put("is_pending",0);check(cr.update(uri,cv,null,null)==1,"image publish");
    }
    image.recycle();
    ContentValues cv=new ContentValues();cv.put("relative_path","Movies/GalleryHomeRegression/");cv.put("_display_name","qa-video.mp4");cv.put("mime_type","video/mp4");cv.put("is_pending",1);cv.put("datetaken",now);
    Uri uri=cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),cv);check(uri!=null,"video insert");
    try(InputStream in=ctx.getAssets().open("sample.mp4");OutputStream o=cr.openOutputStream(uri)){
      byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)o.write(b,0,n);
    }
    cv.clear();cv.put("is_pending",0);check(cr.update(uri,cv,null,null)==1,"video publish");
    check(countOwned()==900,"fixture image count");
  }
  void probe(Bundle report)throws Exception{
    check(countOwned()==900,"same synthetic media count");
    long t=SystemClock.elapsedRealtime();launch();foreground(30000);waitNode("Фото,",60000);
    report.putLong("open_grid_ms",SystemClock.elapsedRealtime()-t);
    for(int i=0;i<3;i++){home();launch();foreground(20000);}
    shell("input keyevent KEYCODE_APP_SWITCH");nap(900);
    home();launch();foreground(20000);
    report.putString("home_recents","three Home paths + Recents to Home remained outside until explicit launcher");
    tap("Фото,");waitNode("Изменить",15000);tap("Изменить");waitNode("Сохранить",15000);home();launch();foreground(20000);waitNode("Сохранить",15000);
    back();waitNode("Изменить",20000);back();waitNode("Фото,",20000);
    report.putString("photo_editor","photo open, editor open, Home/resume, Back; fixture unchanged");
    tap("Видео,");waitNode("Изменить",15000);tap("Изменить");waitNode("Сохранить",20000);home();launch();foreground(20000);waitNode("Сохранить",20000);
    back();waitNode("Изменить",20000);back();waitNode("Фото,",20000);
    report.putString("video_editor","video open, editor open, Home/resume, Back; no pixel/codec-quality assertion");
    check(countOwned()==900,"fixture image count changed");
  }
  public void onStart(){
    ctx=getTargetContext();ui=getUiAutomation();Bundle report=new Bundle();
    try{
      check(ctx.getPackageName().equals("io.personal.gallery.homeprobe"),"wrong fixture");
      if("seed".equals(args.getString("phase"))){seed();report.putString("seed","900 images + video");}
      else probe(report);
      finish(Activity.RESULT_OK,report);
    }catch(Throwable e){report.putString("error",e.toString());finish(Activity.RESULT_CANCELED,report);}
  }
}
