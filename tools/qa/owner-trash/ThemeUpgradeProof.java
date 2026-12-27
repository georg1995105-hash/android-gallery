package io.personal.gallery.fixture;

import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

/** Current owner APK upgrade probe through the real Settings UI of the signed app.
 * No reading Gallery private prefs, no debug hooks, no writes to the original files. */
final class ThemeUpgradeProof {
    static AccessibilityNodeInfo node(Proof p,String tag,String label,boolean scroll) {
        long end=p.now()+16000, lastScroll=0;
        while(p.now()<end) {
            AccessibilityNodeInfo n=p.get(x->p.gallery(x)&&(p.rid(x).equals(tag)||p.phrase(x,label)));
            if(n!=null)return n;
            if(scroll && p.now()-lastScroll>650) {
                AccessibilityNodeInfo list=p.get(x->p.gallery(x)&&x.isScrollable());
                if(list!=null)list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                lastScroll=p.now();
            }
            SystemClock.sleep(120);
        }
        throw new AssertionError("Actual setting missing "+tag+" / "+label+": "+p.routeSnapshot());
    }
    static AccessibilityNodeInfo control(AccessibilityNodeInfo n) {
        for(int i=0;n!=null&&i<5;i++,n=n.getParent()) {
            if(n.isCheckable()||n.isSelected())return n;
        }
        return null;
    }
    static boolean switchOn(Proof p,AccessibilityNodeInfo n){
        AccessibilityNodeInfo c=control(n);
        p.check(c!=null&&c.isCheckable(),"Home preview not exposed as accessible switch");
        return c.isChecked();
    }
    static void selected(Proof p,String key,String title){
        long end=p.now()+5000;
        while(p.now()<end){
            AccessibilityNodeInfo hit=p.get(x->p.gallery(x)&&(p.rid(x).equals("theme_"+key)||p.phrase(x,title)));
            if(hit!=null&&p.tabSelection(hit))return;
            SystemClock.sleep(100);
        }
        throw new AssertionError("Actual theme "+title+" not selected: "+p.routeSnapshot());
    }
    static void choose(Proof p,String key,String title){
        AccessibilityNodeInfo n=node(p,"theme_"+key,title,false), c=control(n);
        // Selection nodes are often merged labels. Click the actual radio target via the UI.
        if(c==null){
            c=n;
            for(int i=0;c!=null&&i<5&&!c.isClickable();i++)c=c.getParent();
            if(c==null)c=n;
        }
        p.touch(c,false);
        selected(p,key,title);
    }
    static void run(Proof p,boolean candidate,String scenario){
        String baseline=p.arg.getString("baseline","");
        p.check("69".equals(baseline)||"75".equals(baseline),"not an approved baseline");
        p.requireFoldersOverview();
        p.waitTap(p.gallery,new String[]{"open_settings","Настройки"},false);
        if("theme-reopen".equals(scenario)){
            p.check(candidate,"invalid reopen phase");
            selected(p,"titan","Графит Титан");
            p.check(!switchOn(p,node(p,"home_hold_switch","Предпросмотр",true)),"home preview state lost after relaunch");
            p.out.putString("current_theme_reopened","titan; home preview OFF after separate process launch");
            return;
        }
        if(!candidate){
            if("75".equals(baseline)) {
                choose(p,"iris","Янтарь");
                p.out.putString("previous_theme","iris selected through actual .75 settings");
            }
            AccessibilityNodeInfo n=node(p,"home_hold_switch","Предпросмотр",true);
            p.check(switchOn(p,n),"fresh baseline should have original preview enabled");
            p.touch(control(n),false);
            SystemClock.sleep(300);
            p.check(!switchOn(p,node(p,"home_hold_switch","Предпросмотр",true)),"preview OFF did not persist in baseline UI");
            p.out.putString("previous_setting","home preview OFF");
            return;
        }
        // The same installation should have its exact previous preference after updating.
        if("75".equals(baseline))selected(p,"titan","Графит Титан");
        else selected(p,"taiga","Хвоя");
        p.check(!switchOn(p,node(p,"home_hold_switch","Предпросмотр",true)),"baseline preview flag lost on update");
        if("69".equals(baseline)){
            // Return to the top using the real Settings scroll container before selecting Titanium.
            for(int i=0;i<5;i++){
                AccessibilityNodeInfo list=p.get(x->p.gallery(x)&&x.isScrollable());
                if(list==null || !list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))break;
                SystemClock.sleep(200);
            }
            choose(p,"titan","Графит Титан");
        }
        p.out.putString("current_theme_upgrade","baseline="+baseline+"; readback="+("75".equals(baseline)?"iris migrated to titan":"absent theme defaults to taiga, titan chosen")+"; home preview OFF");
    }
    /** Actual signed updated viewer: settle the modal, press the real system Back once,
     * require the details window disappears while the same photo remains visible. */
    static void verifyViewerBack(Proof p){
        p.requireStar(true,true);
        p.waitTap(p.gallery,new String[]{"viewer_menu_info","Сведения"},false);
        long end=p.now()+5000;
        boolean details=false;
        while(p.now()<end){
            details=p.get(x->p.gallery(x)&&(p.rid(x).equals("info_sheet")||p.phrase(x,"Имя")||p.phrase(x,"Дата")))!=null;
            if(details)break;
            SystemClock.sleep(120);
        }
        p.check(details,"real details window did not open");
        SystemClock.sleep(500); // Back must target the settled dialog, never its pre-animation activity.
        p.check(p.get(x->p.gallery(x)&&(p.rid(x).equals("info_sheet")||p.phrase(x,"Имя")||p.phrase(x,"Дата")))!=null,
            "details window vanished before Back");
        // The prior instrumentation sendKeyDownUpSync/low-level injection may
        // reject a key while the modal owns a separate Android window. Execute
        // the actual OS hardware-key path once, then require window close.
        boolean sent=false;
        try(java.io.BufferedReader reader=new java.io.BufferedReader(new java.io.InputStreamReader(
                new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    p.ui.executeShellCommand("input keyevent 4; echo BACK_EXIT=$?"))))){
            for(String line;(line=reader.readLine())!=null;)if("BACK_EXIT=0".equals(line.trim()))sent=true;
        }catch(java.io.IOException e){throw new AssertionError("OS Back command failed",e);}
        p.check(sent,"actual OS Back command was not dispatched");
        end=p.now()+6000;
        while(p.now()<end && p.get(x->p.gallery(x)&&(p.rid(x).equals("info_sheet")||p.phrase(x,"Имя")||p.phrase(x,"Дата")))!=null)
            SystemClock.sleep(120);
        p.check(p.get(x->p.gallery(x)&&(p.rid(x).equals("info_sheet")||p.phrase(x,"Имя")||p.phrase(x,"Дата")))==null,
            "real system Back failed to close actual signed details window");
        p.requireStar(true,true);
        p.out.putString("current_viewer_back","one physical Back closed actual details window; same original photo viewer/favorite still accessible");
    }
}
