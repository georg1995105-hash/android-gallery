package io.personal.gallery.fixture;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.view.accessibility.*;
import java.io.*;
import java.util.*;
import java.util.function.Predicate;

/** Separate producer UID, never instrument or sign as the Gallery. Only its synthetic rows are touched. */
public final class Proof extends Instrumentation {
    Bundle arg, out = new Bundle();
    UiAutomation ui;
    Context ctx;
    String gallery;
    volatile boolean armed, seenZero, seenSuccess, seenReadbackError;
    long observationStart;
    final LinkedHashMap<String,Long> feedbackTimeline=new LinkedHashMap<>();
    @Override public void onCreate(Bundle b) { super.onCreate(b); arg=b; start(); }
    @Override public void onStart() {
        try {
            ctx=getTargetContext(); ui=getUiAutomation(); gallery=arg.getString("gallery");
            android.accessibilityservice.AccessibilityServiceInfo info=ui.getServiceInfo();
            info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS|android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            info.notificationTimeout=0;
            info.eventTypes|=android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED|
                android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED|
                android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT;
            ui.setServiceInfo(info);
            check("io.personal.gallery.fixture".equals(ctx.getPackageName()), "wrong fixture");
            check(gallery!=null && !gallery.equals(ctx.getPackageName()), "invalid Gallery package");
            String[] split=arg.getString("phase","").split("-",2);
            String phase=split[0], scenario=split.length>1?split[1]:"";
            if ("seed".equals(phase)) { writeMedia(true); writeMedia(false); }
            else if("dismiss".equals(phase)&&"seed".equals(scenario)){DismissProof.seed(this);}
            else {
                check("old".equals(phase) || "candidate".equals(phase), "invalid phase");
                ui.setOnAccessibilityEventListener(e->{
                    if(!armed||e.getEventTime()<observationStart||!gallery.equals(str(e.getPackageName())))return;
                    for(CharSequence s:e.getText())observe(str(s));observe(str(e.getContentDescription()));
                    AccessibilityNodeInfo src=e.getSource();
                    if(src!=null && gallery(src)){observe(str(src.getText()));observe(str(src.getContentDescription()));}
                });
                boolean strict="candidate".equals(phase);
                startRealGallery();requireGalleryWindowAndGrants();
                check(java.util.Arrays.asList("consent","selection","viewer","mark","verify","cancel","feed","held","currentlayout","theme-prefs","theme-reopen","dismiss").contains(scenario),"invalid scenario");
                check(!scenario.equals("mark") || !strict,"cannot reset candidate marker");
                check(!(scenario.equals("cancel")||scenario.equals("feed")||scenario.equals("held")) || strict,"candidate-only check");
                if(scenario.equals("consent")){check(!strict,"unexpected candidate consent phase");enterLarge();out.putString("consent_stage","real large screen after confirmed grants; no media changed");}
                if(scenario.equals("verify")){
                    verifyFavoriteMarker();
                    if(strict && "75".equals(arg.getString("baseline",""))) ThemeUpgradeProof.verifyViewerBack(this);
                }
                if(scenario.equals("theme-prefs")||scenario.equals("theme-reopen")) ThemeUpgradeProof.run(this,strict,scenario);
                if(scenario.equals("held"))HeldProof.run(this);
                if(scenario.equals("dismiss"))DismissProof.run(this,strict);
                if(scenario.equals("currentlayout")) {
                    check(!strict,"old layout proof must run on .38 only");
                    HeldProof.baseline38(this);
                }
                if(scenario.equals("selection")||scenario.equals("viewer")){
                    String entry=scenario;
                    // run.sh launched a fresh real Gallery process for this independent entry point.
                    untrash(true);check(normalVisible(true),"fixture video not visible in normal collection before "+entry);
                    enterLarge();target(true, entry.equals("selection"));
                    SystemClock.sleep(350);evidence("entry-ui");
                    if(entry.equals("viewer"))waitViewerReadyForTrash();
                    prepareObservation();
                    waitTap(gallery,entry.equals("selection")?new String[]{"В корзину","Переместить в корзину","action_trash","selection_trash"}:new String[]{"В корзину","viewer_trash"},false);
                    boolean consent=waitForTrashConsent(true,strict);
                    boolean actual=false, nativeRecovery=false;
                    long until=SystemClock.uptimeMillis()+14000;
                    while (SystemClock.uptimeMillis()<until) {
                        scanGalleryMessages();captureVisibleFeedback();
                        scan(activeRoot(),0);
                        actual=state(true)==1;
                        if(strict && !actual && !nativeRecovery)nativeRecovery=allowVisibleRecoveryForFixtureVideo();
                        if ((seenZero || seenSuccess) && actual) break;
                        SystemClock.sleep(80);
                    }
                    armed=false;
                    boolean normal=normalVisible(true);
                    out.putString(entry,"system_consent="+consent+"; is_trashed="+actual+"; visible_in_normal="+normal+"; native_recovery="+nativeRecovery+"; old_zero="+seenZero+"; success_feedback="+seenSuccess+"; readback_error="+seenReadbackError+"; gallery_feedback_ms_since_arming="+observedFeedback());
                    if (strict) {
                        check(consent && actual && !normal && !seenZero && !seenReadbackError,
                            "candidate did not perform exact native trash: "+out.getString(entry));
                        if(!seenSuccess) {
                            // Do not set proof_ok from state alone. Host must independently OCR exact
                            // positive text from time-bracketed actual pixels or the mandatory gate fails.
                            requireActualVisualProof(phase+"-"+scenario);
                        }
                    }
                    // Restore solely this fixture-owned row via its own UID for the next identical entry point.
                    untrash(true);
                }
                if(scenario.equals("mark"))createFavoriteMarker();
                // Refusing Android consent must not touch the second fixture-owned item.
                if (scenario.equals("cancel")) {
                    openOriginalPhoto(); waitViewerReadyForTrash(); prepareObservation(); waitTap(gallery,new String[]{"В корзину","viewer_trash"},false);
                    waitForTrashConsent(false,true); SystemClock.sleep(900); armed=false;
                    check(state(false)==0 && normalVisible(false) && !seenSuccess, "cancel changed photo or reported success");
                    out.putString("cancel","photo remained in normal collection");

                }
            }
            if("candidate".equals(phase)&&scenario.equals("feed"))checkOfficialFeed();
            if(visualFeedbackPending){
                out.putString("proof_nonvisual_ok","true");
                out.putString("proof_pending","visual-feedback");
                out.putString("visual_feedback_phase",arg.getString("phase"));
            }else out.putString("proof_ok","true");
            finish(Activity.RESULT_OK,out);
        } catch(Throwable e) {
            armed=false; evidence("failure-ui");out.putString("fixture_error",e.getClass().getSimpleName()+": "+e.getMessage()); finish(Activity.RESULT_CANCELED,out);
        }
    }
    void check(boolean c,String m) { if(!c)throw new AssertionError(m); }
    static String str(CharSequence s){return s==null?"":s.toString();}
    Uri uri(boolean video) {
        String s=ctx.getSharedPreferences("proof",0).getString(video?"video":"photo",null);
        check(s!=null,"missing fixture URI"); return Uri.parse(s);
    }
    void writeMedia(boolean v) throws Exception {
        ContentValues cv=new ContentValues();
        cv.put("_display_name",v?"gallery-qa-external-135.mp4":"gallery-qa-external.png");
        cv.put("mime_type",v?"video/mp4":"image/png"); cv.put("relative_path",v?"Movies/GalleryQA/":"Pictures/GalleryQA/");
        cv.put("is_pending",1);
        Uri base=v?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri u=ctx.getContentResolver().insert(base,cv); check(u!=null,"fixture insert");
        try (OutputStream os=ctx.getContentResolver().openOutputStream(u,"w")) {
            if (v) {
                byte[] tmp=new byte[65536]; long n=0;
                try(InputStream is=ctx.getAssets().open("clip.mp4")) {int k;while((k=is.read(tmp))!=-1){os.write(tmp,0,k);n+=k;}}
                // Valid ISO BMFF free atom; exact size matches the reported selected video.
                int padding=Math.toIntExact(135L*1024*1024-n); check(padding>=8,"sample too large");
                DataOutputStream d=new DataOutputStream(os);d.writeInt(padding);d.writeBytes("free");
                Arrays.fill(tmp,(byte)0);for(int rem=padding-8;rem>0;rem-=Math.min(tmp.length,rem))os.write(tmp,0,Math.min(tmp.length,rem));
            } else {
                Bitmap b=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888); b.eraseColor(0xff335577);
                check(b.compress(Bitmap.CompressFormat.PNG,100,os),"synthetic PNG"); b.recycle();
            }
        }
        cv.clear(); cv.put("is_pending",0); check(ctx.getContentResolver().update(u,cv,null,null)==1,"fixture publish");
        check(ctx.getSharedPreferences("proof",0).edit().putString(v?"video":"photo",u.toString()).commit(),"store fixture URI");
        check(state(v)==0,"seed not visible"); out.putString(v?"video_id":"photo_id",u.getLastPathSegment());
    }
    static final class MissingFixtureRow extends AssertionError {
        MissingFixtureRow(String kind){super(kind);}
    }
    int state(boolean v) {
        Bundle b=new Bundle();b.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
        try(Cursor c=ctx.getContentResolver().query(uri(v),new String[]{"is_trashed","owner_package_name","_size","_display_name"},b,null)){
            if(c==null)throw new MissingFixtureRow("null cursor");
            if(!c.moveToFirst())throw new MissingFixtureRow("empty cursor");
            check(ctx.getPackageName().equals(c.getString(1)), "unexpected owner");
            if(v)check(c.getLong(2)==135L*1024*1024,"wrong fixture size");
            return c.getInt(0);
        }
    }
    boolean normalVisible(boolean v) {
        Bundle b=new Bundle(); b.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_EXCLUDE);
        b.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,"_id=?");
        b.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,new String[]{uri(v).getLastPathSegment()});
        Uri table=v?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        try(Cursor c=ctx.getContentResolver().query(table,new String[]{"_id"},b,null)){check(c!=null,"null normal query");return c.moveToFirst();}
    }
    int observeOwnedRestoreRow(boolean v, Uri same, boolean after) {
        final String stage=after?"post":"pre";String last="no sample";int samples=0;
        for(long stop=now()+3000;;SystemClock.sleep(100)){
            check(same.equals(uri(v)),"fixture URI changed");
            try{
                int value=state(v); // Existing exact item URI, fixture owner and video size checks are mandatory.
                check(value==0||value==1,"unexpected fixture trash state");
                boolean normal=normalVisible(v);
                last="is_trashed="+value+"; normal="+normal;
                samples++;
                if((!after||value==0) && normal==(value==0)){
                    out.putString("fixture_restore_"+stage,"id="+same.getLastPathSegment()+"; samples="+samples+"; "+last);
                    return value;
                }
            }catch(MissingFixtureRow missing){samples++;last=String.valueOf(missing.getMessage());}
            if(now()>=stop)throw new AssertionError("fixture "+stage+" read timed out at unchanged id "+same.getLastPathSegment()+": "+last+"; samples="+samples);
        }
    }
    void untrash(boolean v) {
        Uri same=uri(v);
        check("media".equals(same.getAuthority()) && MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(MediaStore.getVolumeName(same))
            && ContentUris.parseId(same)>=0,"invalid fixture restore URI");
        if(observeOwnedRestoreRow(v,same,false)==0)return;
        ContentValues cv=new ContentValues();cv.put("is_trashed",0);
        int changed=ctx.getContentResolver().update(same,cv,null,null); // Exactly one update; no fallback or replacement row.
        out.putString("fixture_restore_update","id="+same.getLastPathSegment()+"; rows="+changed);
        check(changed==1,"fixture restore update did not affect exactly the same one row");
        check(observeOwnedRestoreRow(v,same,true)==0,"owned fixture not restored");
        SystemClock.sleep(500);
    }
    long now(){return SystemClock.uptimeMillis();}
    String rid(AccessibilityNodeInfo n){String s=str(n.getViewIdResourceName());return s.substring(s.lastIndexOf('/')+1);}
    boolean has(AccessibilityNodeInfo n,String... names){
        String t=str(n.getText()),d=str(n.getContentDescription()),r=rid(n);
        for(String s:names)if(t.equalsIgnoreCase(s)||d.equalsIgnoreCase(s)||r.equals(s))return true;
        return false;
    }
    AccessibilityNodeInfo find(AccessibilityNodeInfo n,Predicate<AccessibilityNodeInfo> p,int depth){
        if(n==null || depth>35 || !n.refresh())return null;
        if(n.isVisibleToUser()&&p.test(n))return n;
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo found=find(n.getChild(i),p,depth+1);if(found!=null)return found;}
        return null;
    }
    AccessibilityNodeInfo get(Predicate<AccessibilityNodeInfo> p){return find(activeRoot(),p,0);}
    void touch(AccessibilityNodeInfo n,boolean hold){
        Rect r=new Rect();n.getBoundsInScreen(r);check(r.width()>0&&r.height()>0,"empty control bounds");
        long d=now();
        for(int action:new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}){
            MotionEvent e=MotionEvent.obtain(d,now(),action,r.exactCenterX(),r.exactCenterY(),0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);check(ui.injectInputEvent(e,true),"touch injection");e.recycle();
            if(action==MotionEvent.ACTION_DOWN)SystemClock.sleep(hold?850:55);
        }
    }
    boolean gallery(AccessibilityNodeInfo n){return gallery.equals(str(n.getPackageName()));}
    boolean permission(AccessibilityNodeInfo n){return str(n.getPackageName()).endsWith(".permissioncontroller");}
    boolean mediaDialog(AccessibilityNodeInfo n){
        String p=str(n.getPackageName());return p.equals("com.android.providers.media") || p.equals("com.android.providers.media.module") || p.equals("com.google.android.providers.media.module");
    }
    // The test instrumentation now exists before starting Gallery, so its accessibility connection observes the
    // real Android permission window from the beginning. All tested app launches are real MAIN/LAUNCHER starts.
    AccessibilityNodeInfo activeRoot(){
        try{
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows=ui.getWindows();
            if(windows!=null)for(android.view.accessibility.AccessibilityWindowInfo w:windows){
                if(!w.isActive()||!w.isFocused())continue;
                AccessibilityNodeInfo n=w.getRoot();if(n!=null && n.refresh())return n;
            }
        }catch(IllegalStateException unavailable){/* fallback to active root below */}
        AccessibilityNodeInfo r=ui.getRootInActiveWindow();return r!=null&&r.refresh()?r:null;
    }
    boolean closeLabImmersiveTip(){
        if(!"io.personal.gallery.fixture".equals(ctx.getPackageName()) ||
           !(android.os.Build.FINGERPRINT.contains("generic")||android.os.Build.MODEL.contains("sdk")||android.os.Build.HARDWARE.contains("ranchu")))return false;
        for(android.view.accessibility.AccessibilityWindowInfo w:ui.getWindows()){
            if(w.getType()!=android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM||!w.isActive()||!w.isFocused())continue;
            AccessibilityNodeInfo r=w.getRoot();if(r==null)continue;
            String owner=str(r.getPackageName());
            // Only these two system packages own the first-use full-screen education window.
            // This match is never used for storage consent or Gallery/PermissionController input.
            if(!("android".equals(owner)||"com.android.systemui".equals(owner)))continue;
            AccessibilityNodeInfo title=find(r,x->rid(x).equals("immersive_cling_title")&&str(x.getText()).equals("Viewing full screen"),0);
            AccessibilityNodeInfo ok=find(r,x->rid(x).equals("ok")&&"android.widget.Button".equals(str(x.getClassName()))&&str(x.getText()).equals("Got it"),0);
            if(title!=null&&ok!=null&&ok.isEnabled()&&ok.isClickable()){
                out.putString("system_tutorial","actual first-use immersive help; Android Got it; NOT the media consent");
                return ok.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        return false;
    }

    // A real tap must go to Gallery, not the immersive tutorial that may appear right after video opens.
    // Wait for the foreground viewer; the existing waitTap handles auto-hidden viewer controls.
    void waitViewerReadyForTrash() {
        long stable=0;
        for(long stop=now()+18000;now()<stop;){
            if(closeLabImmersiveTip()){stable=0;SystemClock.sleep(120);continue;}
            AccessibilityNodeInfo r=activeRoot();
            if(r!=null && gallery(r) && !folderTools() && !isLargePage()){
                if(stable==0)stable=now();
                if(now()-stable>=850)return;
            }else stable=0;
            SystemClock.sleep(90);
        }
        throw new AssertionError("Viewer did not regain focus before the trash action: "+routeSnapshot());
    }
    void startRealGallery() throws Exception {
        check("io.personal.gallery".equals(gallery)&&"io.personal.gallery.fixture".equals(ctx.getPackageName()),"not the isolated Gallery fixture");
        boolean ok=false;String activity="",line;
        try(BufferedReader br=new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(
                ui.executeShellCommand("am start -W --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n io.personal.gallery/.MainActivity"))))){
            while((line=br.readLine())!=null){String l=line.trim();if(l.equals("Status: ok"))ok=true;
                if(l.startsWith("Activity: "))activity=l.substring(10).replaceAll("[^a-zA-Z0-9._/$]","");}
        }
        out.putString("launcher_result","Status="+ok+" Activity="+activity);
        check(ok,"real launcher did not start Gallery: Activity="+activity);
    }
    boolean[] readGalleryGrants() throws Exception {
        boolean image=false,video=false,user0=false;
        try(BufferedReader br=new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(
                ui.executeShellCommand("dumpsys package io.personal.gallery"))))){
            String line;while((line=br.readLine())!=null){String l=line.trim();
                if(l.matches("User [0-9]+:.*"))user0=l.startsWith("User 0:");
                if(!user0)continue;
                if(l.startsWith("android.permission.READ_MEDIA_IMAGES: granted=true"))image=true;
                if(l.startsWith("android.permission.READ_MEDIA_VIDEO: granted=true"))video=true;
            }
        }
        return new boolean[]{image,video};
    }
    boolean closeOnlyLabPixelLauncherAnr(){
        if(!android.os.Build.FINGERPRINT.contains("generic")&&!android.os.Build.MODEL.contains("sdk")&&!android.os.Build.HARDWARE.contains("ranchu"))return false;
        for(android.view.accessibility.AccessibilityWindowInfo w:ui.getWindows()){
            if(w.getType()!=android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM||!w.isActive()||!w.isFocused())continue;
            AccessibilityNodeInfo r=w.getRoot();
            if(r==null||!"android".equals(str(r.getPackageName())))continue;
            AccessibilityNodeInfo title=find(r,x->"android".equals(str(x.getPackageName()))&&rid(x).equals("alertTitle")&&str(x.getText()).equals("Pixel Launcher isn't responding"),0);
            AccessibilityNodeInfo close=find(r,x->"android".equals(str(x.getPackageName()))&&rid(x).equals("aerr_close")&&str(x.getText()).equals("Close app"),0);
            if(title!=null&&close!=null&&close.isEnabled()){
                out.putString("launcher_recovery","Closed Pixel Launcher ANR on synthetic emulator only; no Gallery/permission/state change");
                return close.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        return false;
    }
    void requireGalleryWindowAndGrants() throws Exception {
        java.util.LinkedHashSet<String> seen=new java.util.LinkedHashSet<>();boolean[] grants={false,false};
        String last="no-window";int presses=0;long readAt=0;int labAnr=0;
        for(long stop=now()+45000;now()<stop;){
            if(labAnr<2&&closeOnlyLabPixelLauncherAnr()){labAnr++;SystemClock.sleep(450);continue;}
            last=routeSnapshot();if(seen.size()<12)seen.add(last); // Capture package/class/controllers BEFORE filtering.
            if(now()>=readAt){grants=readGalleryGrants();readAt=now()+950;}
            AccessibilityNodeInfo root=activeRoot();
            if(grants[0]&&grants[1]&&root!=null&&gallery(root)
                    &&get(x->gallery(x)&&(has(x,"Фото","Папки","Избранное","Корзина","tab_photos","tab_folders","tab_favorites","tab_trash","Крупные файлы")||
                        str(x.getContentDescription()).startsWith("Фото,")||str(x.getContentDescription()).startsWith("Видео,")))!=null){
                out.putString("foreground","Gallery actual application window, READ_MEDIA_IMAGES=true READ_MEDIA_VIDEO=true; "+last);
                out.putString("permission_ui","native-read actions="+presses+" observed="+seen);return;
            }
            if(tryReadConsent()){presses++;continue;}
            SystemClock.sleep(130);
        }
        try(BufferedReader br=new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("dumpsys window windows"))))){
            String s;while((s=br.readLine())!=null){if(s.contains("mCurrentFocus=")||s.contains("mFocusedApp="))out.putString(s.contains("mCurrentFocus=")?"qa_window_focus":"qa_focused_activity",s.trim().substring(0,Math.min(220,s.trim().length())));}
        }
        StringBuilder d=new StringBuilder();for(android.view.accessibility.AccessibilityWindowInfo w:ui.getWindows()){
            AccessibilityNodeInfo r=w.getRoot();if(r==null||d.length()>550)continue;
            d.append(" type=").append(w.getType()).append(" active=").append(w.isActive()).append(" focus=").append(w.isFocused()).append(" pkg=").append(r.getPackageName()).append(" children=").append(r.getChildCount());
        }
        out.putString("qa_window_owners",d.toString());
        throw new AssertionError("real Gallery window/media grants unresolved; image="+grants[0]+" video="+grants[1]+" native-actions="+presses+" actual="+last+" visited="+seen);
    }
    // A framework-owned FrameLayout can wrap the real permission-controller view.
    // Never grant by shell, use coordinates through an obscuring window, or accept an
    // unrelated consent request. Select the live visual-media control in its own tree.
    AccessibilityNodeInfo consentIn(AccessibilityNodeInfo root) {
        if(root==null)return null;
        final boolean visual=find(root,x->{
            String text=(str(x.getText())+" "+str(x.getContentDescription())).toLowerCase(java.util.Locale.ROOT);
            return permission(x)&&(text.contains("photos")||text.contains("videos")||text.contains("фото")||text.contains("видео")||rid(x).equals("permission_allow_selected_button"));
        },0)!=null;
        AccessibilityNodeInfo all=find(root,x->permission(x)&&has(x,"permission_allow_all_button","Allow all photos and videos","Разрешить доступ ко всем фото и видео"),0);
        if(all!=null)return all;
        return visual?find(root,x->permission(x)&&has(x,"permission_allow_button","Allow","Allow all","Allow full access","Разрешить","Разрешить все","Разрешить всё","Полный доступ"),0):null;
    }
    boolean tryReadConsent() {
        AccessibilityNodeInfo root=activeRoot();
        AccessibilityNodeInfo n=consentIn(root);
        if(n==null){
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws=ui.getWindows();
            if(ws!=null)for(android.view.accessibility.AccessibilityWindowInfo w:ws){
                if(!w.isActive()&&!w.isFocused())continue;
                n=consentIn(w.getRoot());if(n!=null)break;
            }
        }
        if(n==null&&root!=null&&gallery(root)){
            n=get(x->gallery(x)&&has(x,"Предоставить доступ","Разрешить доступ","Дать доступ","Разрешить доступ к фото и видео","grant_access"));
            if(n==null)n=get(x->gallery(x)&&(str(x.getText()).startsWith("Предоставить доступ к")||str(x.getText()).startsWith("Разрешить доступ к")));
        }
        if(n==null)return false;
        // A genuine user button, never pm grant/appops or shell permission identity.
        boolean clicked=false;AccessibilityNodeInfo p=n;
        for(int i=0;p!=null&&i<5;i++,p=p.getParent())if(p.isClickable()&&p.isEnabled()){clicked=p.performAction(AccessibilityNodeInfo.ACTION_CLICK);break;}
        if(!clicked)touch(n,false);
        SystemClock.sleep(300);return true;
    }
    boolean viewerScreen(){
        if(get(x->gallery(x)&&(has(x,"viewer","viewer_pager","viewer_back","viewer_edit","Изменить","Пауза","Воспроизвести","В избранное","Убрать из избранного")
                || rid(x).startsWith("video_")||rid(x).startsWith("photo_")||str(x.getClassName()).endsWith(".SurfaceView")||str(x.getClassName()).endsWith(".TextureView")))!=null)return true;
        return false;
    }
    void tapContentSide(AccessibilityNodeInfo root){
        Rect r=new Rect();root.getBoundsInScreen(r);float x=r.left+r.width()*.27f,y=r.top+r.height()*.39f;long d=now();
        for(int a:new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}){
            MotionEvent e=MotionEvent.obtain(d,now(),a,x,y,0);
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);check(ui.injectInputEvent(e,true),"viewer reveal touch");e.recycle();
            if(a==MotionEvent.ACTION_DOWN)SystemClock.sleep(60);
        }
    }
    void waitTap(String pkg,String[] names,boolean hold){
        boolean needsViewer=Arrays.asList(names).contains("viewer_trash") || Arrays.asList(names).contains("В избранное");
        boolean viewerTrash=Arrays.asList(names).contains("viewer_trash");
        long start=now(),lastReveal=0,focusSince=0;int reveals=0;java.util.LinkedHashSet<String> seen=new java.util.LinkedHashSet<>();
        for(long stop=start+23000;now()<stop;){
            // The first-use tutorial can be posted AFTER the viewer initially got focus. Check throughout
            // this wait, never click through a foreign window, and never repeat the Gallery trash action.
            AccessibilityNodeInfo focus=null;
            if(viewerTrash){
                if(closeLabImmersiveTip()){focusSince=0;SystemClock.sleep(120);continue;}
                focus=activeRoot();
                if(focus==null || !gallery(focus)){focusSince=0;SystemClock.sleep(90);continue;}
                if(focusSince==0)focusSince=now();
                if(now()-focusSince<300){SystemClock.sleep(75);continue;}
            }
            AccessibilityNodeInfo n=get(x->pkg.equals(str(x.getPackageName()))&&has(x,names));
            boolean collection=needsViewer&&isLargePage();
            if(n!=null && (!needsViewer || !collection || viewerScreen())){
                // Recheck because finding a node and establishing the route can cross a window transition.
                if(viewerTrash){
                    AccessibilityNodeInfo active=activeRoot();
                    if(active==null||!gallery(active)||active.getWindowId()!=focus.getWindowId()
                        ||active.getWindowId()!=n.getWindowId()||!n.refresh()||!n.isVisibleToUser()||!n.isEnabled()){
                        focusSince=0;SystemClock.sleep(90);continue;
                    }
                }
                if(viewerTrash && !hold) {
                    // Click the public viewer action exactly once, not its screen coordinates:
                    // a first-use SystemUI overlay can consume raw touch even after Gallery had focus.
                    AccessibilityNodeInfo button=n;
                    for(int i=0;i<4 && button!=null && gallery(button) && button.getWindowId()==n.getWindowId();i++,button=button.getParent()){
                        if(button.isVisibleToUser() && button.isEnabled() && button.isClickable()){
                            check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK),"exact Gallery viewer trash action rejected");
                            out.putString("viewer_action","single accessibility CLICK on visible Gallery viewer control");
                            return;
                        }
                    }
                    throw new AssertionError("no clickable native Gallery viewer control: "+routeSnapshot());
                }
                touch(n,hold);return;
            }
            if(needsViewer){
                String snap=routeSnapshot();if(seen.size()<12)seen.add(snap);
                AccessibilityNodeInfo r=activeRoot();
                // VideoPage's central play target is not the surface chrome-toggle. Touch the safe side instead.
                boolean transitioned=r!=null&&gallery(r)&&!collection && get(x->gallery(x)&&(has(x,"tool_large","От самых больших")||str(x.getText()).startsWith("Выбрано:"))) == null;
                if((viewerScreen()||transitioned) && r!=null && now()-start>550 && now()-lastReveal>2200 && reveals<3){
                    tapContentSide(r);lastReveal=now();reveals++;
                }
            }
            if(!tryReadConsent())SystemClock.sleep(100);
        }
        throw new AssertionError("control not found: "+Arrays.toString(names)+" actual="+routeSnapshot()+" reveal="+reveals+" visited="+seen);
    }
    private void knownRoles(AccessibilityNodeInfo n,java.util.LinkedHashSet<String> roles,int depth){
        if(n==null||depth>32||roles.size()>22)return;
        if(n.isVisibleToUser()){
            String id=rid(n);
            if(permission(n)&&id.startsWith("permission_"))roles.add(id);
            if(gallery(n)&&(id.startsWith("viewer_")||id.equals("viewer")||id.startsWith("video_")||id.startsWith("photo_")))roles.add(id.replaceAll("[0-9]+","#"));
            if(gallery(n)&&(str(n.getClassName()).endsWith(".SurfaceView")||str(n.getClassName()).endsWith(".TextureView")))roles.add(str(n.getClassName()));
            if(gallery(n)&&str(n.getText()).startsWith("Выбрано:"))roles.add("selection-mode");
            if(gallery(n))for(String s:new String[]{"Папки","Фото","Видео","Крупные файлы","От самых больших","Разрешить доступ","Открыть настройки","large_all","large_photo","large_video","viewer_trash","Закрыть","В корзину"})
                if(has(n,s))roles.add(s);
        }
        for(int i=0;i<n.getChildCount();i++)knownRoles(n.getChild(i),roles,depth+1);
    }
    String routeSnapshot(){
        AccessibilityNodeInfo n=activeRoot();if(n==null)return "no-window";
        java.util.LinkedHashSet<String> roles=new java.util.LinkedHashSet<>();knownRoles(n,roles,0);
        return "pkg="+str(n.getPackageName())+" class="+str(n.getClassName())+" controls="+roles;
    }
    boolean isLargePage(){
        if(get(x->gallery(x)&&has(x,"large_all","large_photo","large_video"))!=null)return true;
        return get(x->gallery(x)&&has(x,"Крупные файлы"))!=null && get(x->gallery(x)&&has(x,"Все"))!=null && get(x->gallery(x)&&has(x,"Видео"))!=null;
    }
    void enterLarge(){
        long end=now()+42000,lastTap=0,lastBack=0;int backs=0;
        java.util.LinkedHashSet<String> trace=new java.util.LinkedHashSet<>();
        for(;now()<end;){
            String snap=routeSnapshot();if(trace.size()<10)trace.add(snap);
            if(isLargePage()){out.putString("large_route","confirmed large-files filters; "+routeSnapshot());return;}
            if(tryReadConsent())continue;
            AccessibilityNodeInfo root=activeRoot();
            if(root==null||!gallery(root)){SystemClock.sleep(140);continue;} // Never blindly Back out of system consent or launcher.
            AccessibilityNodeInfo tool=get(x->gallery(x)&&has(x,"Крупные файлы","tool_large","От самых больших"));
            if(tool!=null){
                if(now()-lastTap>1300){touch(tool,false);lastTap=now();}
                SystemClock.sleep(170);continue; // Wait for the actual list, not merely a successful tap.
            }
            Rect scr=new Rect();root.getBoundsInScreen(scr);
            AccessibilityNodeInfo tab=get(x->{Rect a=new Rect();x.getBoundsInScreen(a);
                return gallery(x)&&has(x,"Папки","tab_folders")&&a.centerY()>scr.top+scr.height()*0.68;});
            if(tab!=null){
                if(now()-lastTap>1300){touch(tab,false);lastTap=now();}
                SystemClock.sleep(170);continue;
            }
            // Only leave an identified Gallery subpage/selection. Unknown windows are preserved for diagnosis.
            boolean nested=get(x->gallery(x)&&has(x,"viewer_trash","В корзину","Назад","Снять выделение","Отменить выбор"))!=null;
            if(nested&&backs<3&&now()-lastBack>2200&&now()-lastTap>1800){
                ui.injectInputEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK),true);
                ui.injectInputEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK),true);lastBack=now();backs++;
            }
            SystemClock.sleep(140);
        }
        throw new AssertionError("Папки → Крупные файлы not reached; actual="+routeSnapshot()+"; visited="+trace);
    }
    // A tile can become accessible while the entering grid still lays out or scrolls.
    // Wait for the SAME visible MediaStore tile and stable physical coordinates before
    // touching it, then require the actual selection bar. Never toggle selected state
    // directly or issue a MediaStore delete on behalf of Gallery.
    AccessibilityNodeInfo stableVideo(String id) { return stableVideo(id,false); }
    AccessibilityNodeInfo stableVideo(String id, boolean home) {
        boolean exactVideoIndex;
        try{exactVideoIndex=solePublicMediaIs(uri(true).getLastPathSegment(),true);}catch(Exception e){throw new AssertionError("cannot establish synthetic video identity",e);}
        Rect previous=new Rect();long stableSince=0;
        for(long stop=now()+12000;now()<stop;){
            AccessibilityNodeInfo n=get(x->gallery(x)&&rid(x).equals(id));
            if(n==null){
                check(exactVideoIndex,"cannot map anonymous grid tile to the sole known fixture video");
                n=get(x->gallery(x)&&str(x.getContentDescription()).startsWith("Видео,")&&(home||str(x.getContentDescription()).contains("135")));
            }
            boolean route = isLargePage();
            if(home) {
                route=heldHomeRoute();
            }
            if(n!=null&&route){
                Rect pos=new Rect();n.getBoundsInScreen(pos);
                if(pos.width()>8&&pos.height()>8&&pos.equals(previous)){
                    if(stableSince!=0&&now()-stableSince>=650)return n;
                }else{previous.set(pos);stableSince=now();}
            }else{previous.setEmpty();stableSince=0;}
            SystemClock.sleep(100);
        }
        throw new AssertionError("Original visible video not stable in "+(home?"Фото":"Крупные файлы")+": "+id+" "+routeSnapshot());
    }
    // Synthetic, lab-only forensic evidence. Never used with an owner device.
    void evidence(String stage){
        try {
            if(!android.os.Build.FINGERPRINT.contains("generic")&&!android.os.Build.MODEL.contains("sdk")&&!android.os.Build.HARDWARE.contains("ranchu"))return;
            String name=arg.getString("phase","unknown").replaceAll("[^a-z-]","")+"-"+stage;
            java.io.File dir=new java.io.File(ctx.getExternalFilesDir(null),"gallery-proof");dir.mkdirs();
            android.graphics.Bitmap b=ui.takeScreenshot(); if(b!=null){try(java.io.FileOutputStream f=new java.io.FileOutputStream(new java.io.File(dir,name+".png"))){b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,f);}finally{b.recycle();}}
            try(java.io.PrintWriter f=new java.io.PrintWriter(new java.io.OutputStreamWriter(new java.io.FileOutputStream(new java.io.File(dir,name+".txt")),"UTF-8"))){
                for(android.view.accessibility.AccessibilityWindowInfo w:ui.getWindows()){
                    if(!w.isActive()&&!w.isFocused())continue;
                    f.println("active="+w.isActive()+" focused="+w.isFocused()+" type="+w.getType());
                    evidenceNode(w.getRoot(),f,0,new int[]{0});
                }
            }
        } catch(Exception e){out.putString("capture_error",e.getClass().getSimpleName());}
    }
    void evidenceNode(AccessibilityNodeInfo n,java.io.PrintWriter f,int depth,int[] counter){
        if(n==null || depth>35||counter[0]++>1000)return;
        n.refresh();Rect b=new Rect();n.getBoundsInScreen(b);
        java.util.ArrayList<String> acts=new java.util.ArrayList<>();
        for(AccessibilityNodeInfo.AccessibilityAction a:n.getActionList())acts.add(a.getId()+":"+str(a.getLabel()));
        f.println(depth+" pkg="+str(n.getPackageName())+" class="+str(n.getClassName())+" id="+rid(n)+" text="+str(n.getText())+" desc="+str(n.getContentDescription())+" selected="+n.isSelected()+" visible="+n.isVisibleToUser()+" b="+b+" actions="+acts);
        for(int i=0;i<n.getChildCount();i++)evidenceNode(n.getChild(i),f,depth+1,counter);
    }
    String selectAccessibleVideo(String id) {
        evidence("before-selection");
        AccessibilityNodeInfo tile=stableVideo(id);
        String label=str(tile.getContentDescription());
        AccessibilityNodeInfo control=null, cursor=tile;
        for(int i=0;cursor!=null&&i<4&&gallery(cursor);i++,cursor=cursor.getParent()){
            for(AccessibilityNodeInfo.AccessibilityAction a:cursor.getActionList()){
                if(a.getId()==AccessibilityNodeInfo.ACTION_LONG_CLICK && str(a.getLabel()).equals("Выбрать"))control=cursor;
            }
            if(control!=null)break;
        }
        check(control!=null,"missing public Gallery Выбрать action for exact fixture "+id+"; "+tile.getActionList());
        check(control.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK),"Gallery declined Выбрать: "+id);
        SystemClock.sleep(400);evidence("after-selection");
        for(long stop=now()+7000;now()<stop;){
            boolean toolbar=get(x->gallery(x)&&has(x,"action_trash","В корзину","Переместить в корзину"))!=null;
            boolean selected=get(x->gallery(x)&&(rid(x).equals(id)||(!label.isEmpty()&&str(x.getContentDescription()).equals(label)))&&x.isSelected())!=null;
            boolean one=get(x->gallery(x)&&(str(x.getText()).trim().equals("Выбрано: 1")||str(x.getContentDescription()).trim().equals("Выбрано: 1")))!=null;
            if(toolbar && (selected||one)){
                out.putString("selected_tile",id+"; explicit Выбрать; action_trash; selected="+selected+"; Выбрано:1="+one);return label;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("selection bar not reached using Gallery Выбрать on "+id+": "+routeSnapshot());
    }
    String target(boolean v, boolean hold){
        String id="media_"+uri(v).getLastPathSegment();
        if(v&&hold)return selectAccessibleVideo(id);
        for(long stop=now()+14000;now()<stop;){
            AccessibilityNodeInfo n=get(x-> {
                if(!gallery(x))return false;
                String d=str(x.getContentDescription());return rid(x).equals(id)||(v?d.startsWith("Видео,")&&d.contains("135"):d.startsWith("Фото,"));
            });
            if(n!=null){String label=str(n.getContentDescription());touch(n,hold);return label;} SystemClock.sleep(90);
        }
        throw new AssertionError("synthetic visible tile not found "+id);
    }
    String tabId(String name){
        if(name.equals("Фото"))return "tab_photos";if(name.equals("Папки"))return "tab_folders";
        if(name.equals("Избранное"))return "tab_favorites";if(name.equals("Корзина"))return "tab_trash";
        throw new AssertionError("unknown Gallery tab: "+name);
    }
    boolean tabLabel(AccessibilityNodeInfo n,String name){
        if(!gallery(n))return false;
        if(has(n,tabId(name),name))return true;
        String t=str(n.getText()),d=str(n.getContentDescription());
        return t.startsWith(name+",")||d.startsWith(name+",")||d.startsWith(name+"\n");
    }
    boolean tabSelection(AccessibilityNodeInfo n){
        for(int i=0;n!=null&&i<4;i++,n=n.getParent())if(n.isSelected()||(n.isCheckable()&&n.isChecked()))return true;
        return false;
    }
    boolean inNavBand(AccessibilityNodeInfo n,Rect screen,boolean rail){
        Rect a=new Rect();n.getBoundsInScreen(a);
        return !a.isEmpty()&&(rail ? a.centerX()<screen.left+screen.width()*.30 : a.centerY()>screen.top+screen.height()*.53);
    }
    AccessibilityNodeInfo navTab(String name,Rect screen){
        AccessibilityNodeInfo explicit=get(x->gallery(x)&&rid(x).equals(tabId(name)));if(explicit!=null)return explicit;
        boolean rail=screen.width()>screen.height();
        AccessibilityNodeInfo tab=get(x->tabLabel(x,name)&&inNavBand(x,screen,rail));if(tab==null)return null;
        Rect here=new Rect();tab.getBoundsInScreen(here);int peers=0;
        for(String s:new String[]{"Фото","Папки","Избранное","Корзина"}) {
            AccessibilityNodeInfo other=get(x->{
                if(!tabLabel(x,s)||!inNavBand(x,screen,rail))return false;
                Rect b=new Rect();x.getBoundsInScreen(b);
                return rail?Math.abs(b.centerX()-here.centerX())<screen.width()*.12:Math.abs(b.centerY()-here.centerY())<screen.height()*.10;});
            if(other!=null)peers++;
        }
        // Never mistake an album/heading or an unrelated control for the destination.
        return peers>=3?tab:null;
    }
    boolean heldHomeRoute(){
        AccessibilityNodeInfo root=activeRoot(); if(root==null || !gallery(root))return false;
        Rect bounds=new Rect();root.getBoundsInScreen(bounds);if(bounds.isEmpty())return false;
        return heading("Галерея") && !folderTools() && !isLargePage() && navTab("Фото",bounds)!=null;
    }
    void openHeldHome() throws Exception {
        String id="media_"+uri(true).getLastPathSegment();
        check(normalVisible(true) && state(true)==0,"held home fixture is not a normal (untrashed) video");
        long lastPress=0;
        for(long stop=now()+28000;now()<stop;){
            if(heldHomeRoute()){
                // This also proves the exact row (or the sole synthetic fixture in this isolated store),
                // the real page, and stable bounds. A selected navigation label alone is never success.
                stableVideo(id,true);out.putString("held_home_route","real Фото grid; "+id+"; "+routeSnapshot());return;
            }
            AccessibilityNodeInfo root=activeRoot();
            if(root!=null && gallery(root) && now()-lastPress>1500){
                Rect b=new Rect();root.getBoundsInScreen(b);
                AccessibilityNodeInfo tab=navTab("Фото",b);
                if(tab!=null && inNavBand(tab,b,b.width()>b.height())){
                    touch(tab,false); lastPress=now();
                }
            }
            SystemClock.sleep(130);
        }
        throw new AssertionError("Did not reach actual Фото grid for "+id+": "+routeSnapshot());
    }
    void openTab(String name) {
        long end=now()+36000,lastClick=0;boolean pressed=false;String last="no-window";
        while(now()<end){
            if(tryReadConsent())continue;
            AccessibilityNodeInfo root=activeRoot();
            if(root==null||!gallery(root)){SystemClock.sleep(120);continue;} // Cold launch / launcher / permission: never send Back.
            Rect screen=new Rect();root.getBoundsInScreen(screen);
            AccessibilityNodeInfo tab=navTab(name,screen);
            if(tab!=null){
                boolean rail=screen.width()>screen.height();
                AccessibilityNodeInfo heading=get(x->{Rect a=new Rect();x.getBoundsInScreen(a);return tabLabel(x,name)
                        &&!inNavBand(x,screen,rail)&&a.centerY()<screen.top+screen.height()*.51;});
                if(tabSelection(tab)||(pressed&&heading!=null)){
                    out.putString("tab_"+tabId(name),"verified "+name+(tabSelection(tab)?" [selected]":" [heading]"));return;
                }
                if(now()-lastClick>1600){
                    boolean clicked=false;AccessibilityNodeInfo p=tab;for(int lvl=0;p!=null&&lvl<4;lvl++,p=p.getParent())
                        if(p.isEnabled()&&p.isClickable()){clicked=p.performAction(AccessibilityNodeInfo.ACTION_CLICK);break;}
                    if(!clicked)touch(tab,false);pressed=true;lastClick=now();
                }
            }
            last=routeSnapshot();SystemClock.sleep(140);
        }
        throw new AssertionError("tab not active on actual Gallery after cold launch: "+name+" pressed="+pressed+" actual="+last);
    }
    // No mock or launcher shortcut: open the real menu and check the official public feed on the same installation.
    void checkOfficialFeed(){
        requireFoldersOverview();
        // Settings is a separate gear in TitleBar, not an item in the folder's overflow sheet.
        waitTap(gallery,new String[]{"open_settings","Настройки"},false);
        long end=now()+18000;
        AccessibilityNodeInfo button=null;
        while(now()<end){
            button=get(x->gallery(x)&&x.isVisibleToUser()&&has(x,"Проверить обновления"));
            if(button!=null)break;
            AccessibilityNodeInfo list=get(x->gallery(x)&&x.isVisibleToUser()&&x.isScrollable());
            if(list!=null)list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            SystemClock.sleep(350);
        }
        check(button!=null,"Settings update action not visible after scrolling");
        touch(button,false);
        end=now()+65000;
        boolean actual=false;
        while(now()<end){
            actual=get(x->gallery(x)&&x.isVisibleToUser()&&has(x,"Установлена актуальная версия."))!=null;
            if(actual)break;
            SystemClock.sleep(180);
        }
        check(actual,"Official public feed did not report current version to the unopened signed candidate");
        waitTap(gallery,new String[]{"Закрыть"},false);
        out.putString("updater_feed","real HTTPS stable feed: candidate current; no update installed by this readback");
    }

    boolean phrase(AccessibilityNodeInfo n,String label){
        if(!gallery(n))return false;
        for(CharSequence raw:new CharSequence[]{n.getText(),n.getContentDescription()}){
            if(raw==null)continue;for(String part:raw.toString().split("[,\\n]"))if(part.trim().equalsIgnoreCase(label))return true;
        }
        return false;
    }
    boolean folderTools(){
        return get(x->gallery(x)&&(has(x,"tool_large","tool_search","folders_grid")||phrase(x,"От самых больших")||phrase(x,"Поиск по фото")))!=null;
    }
    boolean heading(String name){
        AccessibilityNodeInfo r=activeRoot();if(r==null||!gallery(r))return false;
        Rect screen=new Rect();r.getBoundsInScreen(screen);
        return get(x->{Rect a=new Rect();x.getBoundsInScreen(a);return phrase(x,name)&&a.centerY()<screen.top+screen.height()*.39;})!=null;
    }
    void requireFoldersOverview(){
        long end=now()+16000,last=0;
        while(now()<end){
            if(folderTools()&&heading("Папки"))return;
            AccessibilityNodeInfo r=activeRoot();if(r!=null&&gallery(r)){
                Rect scr=new Rect();r.getBoundsInScreen(scr);
                AccessibilityNodeInfo tab=get(x->{Rect a=new Rect();x.getBoundsInScreen(a);return gallery(x)
                    && has(x,"Папки","tab_folders")&&a.centerY()>scr.top+scr.height()*.66;});
                if(tab!=null&&now()-last>2200){touch(tab,false);last=now();}
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("real Folders overview not found: "+routeSnapshot());
    }
    boolean solePublicImageIs(String id) throws Exception { return solePublicMediaIs(id,false); }
    boolean solePublicMediaIs(String id,boolean video) throws Exception {
        check(id.matches("[0-9]+"),"invalid synthetic row ID");
        int count=0;boolean match=false;
        // Diagnostic row IDs only on a fresh isolated AVD. Never read arbitrary image files.
        try(BufferedReader br=new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(
                "content query --user 0 --uri content://media/external_primary/"+(video?"video":"images")+"/media --projection _id"))))){
            for(String l;(l=br.readLine())!=null;){
                java.util.regex.Matcher m=java.util.regex.Pattern.compile("^Row:\\s*[0-9]+\\s+_id=([0-9]+)\\s*$").matcher(l.trim());
                if(m.matches()){count++;if(m.group(1).equals(id))match=true;}
            }
        }
        return count==1&&match;
    }
    String photoDigest() throws Exception {
        check(state(false)==0 && normalVisible(false),"fixture owner/URI is not live");
        java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");int total=0;
        try(InputStream in=ctx.getContentResolver().openInputStream(uri(false))){
            check(in!=null,"missing fixture-owned photo");byte[] b=new byte[4096];int n;
            while((n=in.read(b))>=0){total+=n;check(total<=1024*1024,"wrong synthetic PNG size");d.update(b,0,n);}
        }
        check(total>0,"empty test PNG");StringBuilder out=new StringBuilder();for(byte b:d.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    String openOriginalPhoto() throws Exception {
        String id=uri(false).getLastPathSegment(),resource="media_"+id;
        check(state(false)==0&&normalVisible(false),"original fixture not in normal collection");
        boolean unique=solePublicImageIs(id);
        requireFoldersOverview();out.putString("photo_route_stage","actual Folders overview");
        boolean tried=false,second=false;long since=0,lastScroll=0;int scrolls=0;long stop=now()+23000;
        while(now()<stop){
            AccessibilityNodeInfo tile=get(x->gallery(x)&&rid(x).equals(resource));
            if(tile==null&&unique)tile=get(x->gallery(x)&&str(x.getContentDescription()).startsWith("Фото,"));
            if(tried&&heading("Все фото")&&!folderTools()&&tile!=null){
                String label=str(tile.getContentDescription());touch(tile,false);
                out.putString("photo_route_stage","Folders → real Все фото → verified external PNG row "+id);
                return label;
            }
            AccessibilityNodeInfo card=get(x->phrase(x,"Все фото"));
            if(card!=null&&folderTools()&&(!tried||(!second&&now()-since>3200))){
                if(!tried){touch(card,false);tried=true;since=now();}
                else{boolean clicked=false;AccessibilityNodeInfo n=card;
                    for(int i=0;n!=null&&i<5;i++,n=n.getParent())if(n.isClickable()&&n.isEnabled()){clicked=n.performAction(AccessibilityNodeInfo.ACTION_CLICK);break;}
                    if(!clicked)touch(card,false);second=true;}
            }else if(!tried&&card==null&&scrolls<3&&now()-lastScroll>1100){
                AccessibilityNodeInfo list=get(x->gallery(x)&&x.isScrollable()&&rid(x).equals("folders_grid"));
                if(list==null&&heading("Папки"))list=get(x->gallery(x)&&x.isScrollable());
                if(list!=null){list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);lastScroll=now();scrolls++;}
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("All Photos card/heading/original PNG not verified: id="+id+" uniquelyEnumerated="+unique+" clicked="+tried+" actual="+routeSnapshot());
    }
    AccessibilityNodeInfo requireStar(boolean on,boolean rejectOpposite){
        String wanted=on?"Убрать из избранного":"В избранное",other=on?"В избранное":"Убрать из избранного";
        long start=now(),last=0;int reveals=0;
        for(long stop=start+12000;now()<stop;){
            AccessibilityNodeInfo button=get(x->gallery(x)&&has(x,wanted));
            if(button!=null)return button;
            if(rejectOpposite&&get(x->gallery(x)&&has(x,other))!=null)
                throw new AssertionError("actual original PNG star state was "+other+", expected "+wanted);
            AccessibilityNodeInfo r=activeRoot();
            if(r!=null&&gallery(r)&&!heading("Все фото")&&!folderTools()&&now()-start>750&&now()-last>2400&&reveals<3){
                tapContentSide(r);last=now();reveals++;
            }
            SystemClock.sleep(90);
        }
        throw new AssertionError("actual viewer star action "+wanted+" missing: "+routeSnapshot());
    }
    void createFavoriteMarker() throws Exception {
        String digest=photoDigest();String label=openOriginalPhoto();
        AccessibilityNodeInfo off=requireStar(false,true);touch(off,false);
        requireStar(true,false); // Positive readback, not merely a tap.
        check(digest.equals(photoDigest()),"starring changed original PNG bytes");
        check(ctx.getSharedPreferences("proof",0).edit().putString("favoriteLabel",label)
                .putString("favoriteUri",uri(false).toString()).putString("favoriteSha256",digest).commit(),"fixture evidence persistence");
        out.putString("favorite","OFF→ON on exact synthetic PNG; URI="+uri(false)+" sha256="+digest);
    }
    void verifyFavoriteMarker() throws Exception {
        android.content.SharedPreferences marker=ctx.getSharedPreferences("proof",0);
        String expected=marker.getString("favoriteSha256",null);
        check(uri(false).toString().equals(marker.getString("favoriteUri",null))&&expected!=null&&expected.equals(photoDigest()),"original URI, UID or PNG bytes changed");
        openOriginalPhoto();
        requireStar(true,true); // Read ON without pressing the favorite action.
        check(expected.equals(photoDigest()),"reading favorite changed original PNG bytes");
        out.putString("favorite","same URI, owner and PNG SHA-256; viewer reports Убрать из избранного after separate Gallery launch; URI="+uri(false)+" sha256="+expected);
    }
    String feedbackKind(String s){
        String t=s.trim().toLowerCase(Locale.ROOT);
        if(t.contains("выполнено для 0 из 1")||t.contains("android не переместил файлы в корзину"))return "legacy_zero";
        if(t.startsWith("не удалось проверить результат в медиатеке android"))return "readback_unknown";
        if(t.startsWith("android не подтвердил операцию"))return "readback_zero";
        if(t.contains("остальные файлы не подтверждены"))return "readback_partial";
        if(t.startsWith("отменено")&&t.contains("не изменены"))return "canceled";
        if(t.startsWith("android отклонил запрос")||t.startsWith("не удалось открыть подтверждение android"))return "request_error";
        if(t.contains("перемещено в корзину")||t.contains("перемещён в корзину")||t.contains("перемещен в корзину"))return "success";
        return "";
    }
    // Real-pixel fallback only for Android15's intermittent missing accessibility Snackbar events.
    // Product state is never changed by this observer. It records only our synthetic fixture's
    // focused Gallery after the one exact native Allow click, with monotonic time and window identity.
    long nativeClickAt=-1L, nextVisualCaptureAt=0L;
    java.io.File visualDirectory;
    org.json.JSONArray visualFrames = new org.json.JSONArray();
    boolean visualFeedbackPending=false;
    boolean visualFallbackEnabled() {
        String phase=arg.getString("phase","");
        return android.os.Build.VERSION.SDK_INT==35 &&
            ("candidate-selection".equals(phase)||"candidate-viewer".equals(phase));
    }
    void resetVisualCapture() {
        if(!visualFallbackEnabled())return;
        nativeClickAt=-1L;nextVisualCaptureAt=0L;visualFeedbackPending=false;
        visualFrames=new org.json.JSONArray();
        java.io.File evidenceRoot=new java.io.File(ctx.getExternalFilesDir(null),"gallery-proof");
        visualDirectory=new java.io.File(evidenceRoot,"visual-"+arg.getString("phase"));
        if(!visualDirectory.isDirectory())check(visualDirectory.mkdirs(),"cannot create synthetic visual proof directory");
        java.io.File[] existing=visualDirectory.listFiles();
        if(existing!=null)for(java.io.File old:existing){
            check(old.isFile()&&(old.getName().matches("frame-[0-9]+\\.png")||old.getName().equals("manifest.json")),
                "unexpected file in synthetic visual proof directory");
            check(old.delete(),"cannot remove stale synthetic visual proof");
        }
    }
    int focusedGalleryWindow() {
        for(android.view.accessibility.AccessibilityWindowInfo win:ui.getWindows()){
            if(!win.isActive()||!win.isFocused())continue;
            AccessibilityNodeInfo root=win.getRoot();
            if(root!=null&&gallery(root)&&root.isVisibleToUser())return win.getId();
        }
        return -1;
    }
    void captureVisibleFeedback() {
        if(!visualFallbackEnabled()||!armed||seenSuccess||nativeClickAt<=0||visualDirectory==null||
            now()<nextVisualCaptureAt||visualFrames.length()>=46||now()-nativeClickAt>19000)return;
        int window=focusedGalleryWindow();
        if(window<0)return;
        nextVisualCaptureAt=now()+260;
        android.graphics.Bitmap screenshot=null,crop=null;
        try{
            screenshot=ui.takeScreenshot();
            if(screenshot==null||focusedGalleryWindow()!=window)return;
            long time=now()-nativeClickAt;
            if(time<=0||time>20000)return;
            int width=screenshot.getWidth(),height=screenshot.getHeight();
            int top=height*77/100,bottom=height*96/100;
            if(width<=0||bottom<=top)return;
            crop=android.graphics.Bitmap.createBitmap(screenshot,0,top,width,bottom-top);
            String filename="frame-"+time+".png";
            java.io.File file=new java.io.File(visualDirectory,filename);
            if(file.exists())return;
            try(java.io.FileOutputStream stream=new java.io.FileOutputStream(file)){
                check(crop.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream),"cannot encode actual UI crop");
            }
            org.json.JSONObject entry=new org.json.JSONObject();
            entry.put("elapsed_ms",time);entry.put("window_id",window);entry.put("file",filename);
            entry.put("package",gallery);entry.put("active_focused_before",true);entry.put("active_focused_after",true);
            visualFrames.put(entry);
        }catch(Exception failure){
            // A capture failure is never an inferred success; an absent/invalid manifest fails closed.
            out.putString("visual_capture_error",failure.getClass().getSimpleName());
        }finally{
            if(crop!=null&&crop!=screenshot)crop.recycle();
            if(screenshot!=null)screenshot.recycle();
        }
    }
    void requireActualVisualProof(String phase) throws Exception {
        check(visualFallbackEnabled()&&nativeClickAt>0&&visualFrames.length()>=2&&visualDirectory!=null,
            "no synchronized actual Gallery screenshots for missing accessibility feedback");
        org.json.JSONObject manifest=new org.json.JSONObject();
        manifest.put("phase",phase);manifest.put("package",gallery);
        manifest.put("native_click_uptime_ms",nativeClickAt);manifest.put("frames",visualFrames);
        manifest.put("media_id",uri(true).getLastPathSegment());manifest.put("is_trashed",true);
        manifest.put("normal_visible",false);manifest.put("native_consent",true);
        manifest.put("readback_error",false);
        try(java.io.OutputStreamWriter stream=new java.io.OutputStreamWriter(
            new java.io.FileOutputStream(new java.io.File(visualDirectory,"manifest.json")),"UTF-8")){
            stream.write(manifest.toString());
        }
        visualFeedbackPending=true;
    }
    synchronized void observe(String s){
        if(!armed)return;
        String k=feedbackKind(s);if(k.isEmpty())return;
        if(!feedbackTimeline.containsKey(k))feedbackTimeline.put(k,now()-observationStart);
        if(k.equals("legacy_zero"))seenZero=true;
        else if(k.equals("success"))seenSuccess=true;
        else seenReadbackError=true;
    }
    synchronized void armFeedback(){
        armed=false; feedbackTimeline.clear(); seenZero=false;seenSuccess=false;seenReadbackError=false;
        observationStart=now();armed=true;
    }
    synchronized String observedFeedback(){
        return feedbackTimeline.isEmpty()?"none observed":feedbackTimeline.toString();
    }
    boolean scanGalleryMessages() {
        boolean visibleFeedback=false;
        // Look up actual Snackbar text in the app windows, including while Android's return
        // animation still owns focus. No inferred success from merely hiding or trashing the row.
        for(android.view.accessibility.AccessibilityWindowInfo win:ui.getWindows()) {
            AccessibilityNodeInfo root=win.getRoot(); if(root==null||!gallery(root)||!root.refresh())continue;
            for(String token:new String[]{"корзину","подтверд","проверить","Отменено","Выполнено","отклонил"}){
                java.util.List<AccessibilityNodeInfo> xs=root.findAccessibilityNodeInfosByText(token);
                if(xs!=null)for(AccessibilityNodeInfo x:xs)if(gallery(x)&&x.isVisibleToUser()){
                    String text=str(x.getText()), description=str(x.getContentDescription());
                    if(!feedbackKind(text).isEmpty()||!feedbackKind(description).isEmpty())visibleFeedback=true;
                    if(armed){ observe(text); observe(description); }
                }
            }
        }
        return visibleFeedback;
    }
    void scan(AccessibilityNodeInfo n,int d){
        if(n==null || d>32)return; if(gallery(n)){observe(str(n.getText()));observe(str(n.getContentDescription()));}
        for(int i=0;i<n.getChildCount();i++)scan(n.getChild(i),d+1);
    }
    void prepareObservation(){
        // Do not attribute a snackbar still visible from the preceding action to this action.
        for(long stop=now()+6000;now()<stop;){
            AccessibilityNodeInfo old=get(x->gallery(x)&&(!feedbackKind(str(x.getText())).isEmpty()||!feedbackKind(str(x.getContentDescription())).isEmpty()));
            if(old==null&&!scanGalleryMessages()){resetVisualCapture();armFeedback();return;} SystemClock.sleep(120);
        }
        throw new AssertionError("previous feedback did not clear");
    }
    // Android may accept createTrashRequest while leaving this same row unchanged. A targeted
    // write-consent is a DIFFERENT system dialog: only handle it in this explicit synthetic test.
    // The test never grants by shell, mutates Gallery state, or tries again after a denial.
    boolean allowVisibleRecoveryForFixtureVideo(){
        if(state(true)!=0||!normalVisible(true))return false;
        AccessibilityNodeInfo prompt=get(x->{
            if(!mediaDialog(x))return false;
            String t=(str(x.getText())+" "+str(x.getContentDescription())).toLowerCase(Locale.ROOT);
            return (t.contains("modify")||t.contains("измен")||t.contains("редактир")) &&
                (t.contains("video")||t.contains("видео")||t.contains("this item")||t.contains("этот объект"));
        });
        if(prompt==null)return false;
        AccessibilityNodeInfo ok=get(x->mediaDialog(x)&&has(x,"button1","positive","Allow","Разрешить"));
        if(ok==null)return false;
        touch(ok,false);return true;
    }
    boolean waitForTrashConsent(boolean allow, boolean strict){
        for(long stop=now()+10000;now()<stop;){
            if(closeLabImmersiveTip()){ SystemClock.sleep(120); continue; }
            AccessibilityNodeInfo top=activeRoot();
            if(top==null||!mediaDialog(top)){ scan(top,0); if(!strict && seenZero)return false; SystemClock.sleep(75); continue; }
            AccessibilityNodeInfo dialog=get(x->mediaDialog(x)&&(str(x.getText()).toLowerCase(Locale.ROOT).contains("trash")||str(x.getText()).toLowerCase(Locale.ROOT).contains("корзин")));
            AccessibilityNodeInfo btn=get(x->mediaDialog(x)&&(allow?has(x,"button1","positive","Move to trash","Trash","В корзину","Allow","Разрешить","Переместить в корзину"):has(x,"button2","negative","Cancel","Отмена","Deny","Не разрешать")));
            String filename=allow?"gallery-qa-external-135.mp4":"gallery-qa-external.png";
            AccessibilityNodeInfo ownThumb=find(top,x->mediaDialog(x)&&filename.equals(str(x.getContentDescription())),0);
            if(dialog!=null&&btn!=null&&ownThumb!=null&&btn.getWindowId()==top.getWindowId()&&dialog.getWindowId()==top.getWindowId()){
                check("io.personal.gallery.fixture".equals(ctx.getPackageName()) && state(allow)==0 && normalVisible(allow),"not an active, fixture-owned synthetic row");
                evidence("native-trash-consent");
                // Screenshot & UI dump may outlive the bounds of an animating permission window.
                // Re-fetch the exact OS window, filename and genuine enabled action, click ONCE.
                AccessibilityNodeInfo live=activeRoot();
                check(live!=null&&mediaDialog(live)&&live.getWindowId()==top.getWindowId(),"original consent window changed before click");
                AccessibilityNodeInfo thumb=find(live,n->mediaDialog(n)&&filename.equals(str(n.getContentDescription())),0);
                AccessibilityNodeInfo action=find(live,n->mediaDialog(n)&&n.isVisibleToUser()&&n.isEnabled()&&n.isClickable()&&
                    (allow?has(n,"button1","positive","Move to trash","Trash","В корзину","Allow","Разрешить","Переместить в корзину"):has(n,"button2","negative","Cancel","Отмена","Deny","Не разрешать")),0);
                check(thumb!=null&&action!=null&&action.getWindowId()==live.getWindowId()&&action.refresh()&&action.isVisibleToUser()&&
                    action.performAction(AccessibilityNodeInfo.ACTION_CLICK),"exact OS consent action did not dispatch for original synthetic media");
                if(allow&&visualFallbackEnabled())nativeClickAt=now();
                // Decline or accept must actually close this exact request, not just queue a tap.
                for(long until=now()+5500;now()<until;){
                    scanGalleryMessages();captureVisibleFeedback();
                    AccessibilityNodeInfo cur=activeRoot();
                    if(cur!=null&&(!mediaDialog(cur)||cur.getWindowId()!=live.getWindowId()||
                        find(cur,n->mediaDialog(n)&&filename.equals(str(n.getContentDescription())),0)==null))return true;
                    SystemClock.sleep(60);
                }
                evidence("original-consent-still-open");throw new AssertionError("exact original MediaProvider request remained after one OS action");

            }
            scan(activeRoot(),0); if(!strict && seenZero)return false; SystemClock.sleep(75);
        }
        throw new AssertionError("no Android MediaProvider trash confirmation; never auto-grant or treat missing consent as pass");
    }
}
