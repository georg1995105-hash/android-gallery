package io.personal.gallery.fixture;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/** Uses only the QA producer's recorded fixture URIs and Gallery/System UI. No shell trash operations. */
final class HeldProof {
    private static void send(Proof p, long down, int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(down, p.now(), action, x, y, 0);
        try {
            e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            p.check(p.ui.injectInputEvent(e, true), "held preview input rejected");
        } finally { e.recycle(); }
    }

    // Independent black-box proof: a static thumbnail or a fading card cannot generate
    // red-blue-red (or blue-red-blue) in the center of this deterministic fixture.
    private static void verifyMovingFixture(Proof p) {
        waitText(p, "Предпросмотр медиа"); SystemClock.sleep(450);
        // A fresh accessibility tree walk for every frame can itself consume several seconds
        // on API 35. The stationary inspector does not move while this pointer stays down.
        AccessibilityNodeInfo card=p.get(n->p.gallery(n)&&p.has(n,"Предпросмотр медиа","hold_review_card"));
        p.check(card!=null,"real media inspector missing"); Rect r=new Rect();card.getBoundsInScreen(r);
        long end=p.now()+23000; int last=0, changes=0, red=0, blue=0;
        while(p.now()<end) {
            android.graphics.Bitmap b=p.ui.takeScreenshot();
            if(b!=null) {
                try {
                    int x=r.centerX(), y=r.centerY();
                    if(x>=0&&y>=0&&x<b.getWidth()&&y<b.getHeight()){
                        int c=b.getPixel(x,y),rr=android.graphics.Color.red(c),gg=android.graphics.Color.green(c),bb=android.graphics.Color.blue(c);
                        int current=rr>100 && rr-bb>65 && rr-gg>65 ? 1 : bb>100 && bb-rr>65 && bb-gg>65 ? 2 : 0;
                        if(current!=0) {if(current==1)red++;else blue++;if(last!=0 && last!=current)changes++;last=current;}
                    }
                }finally{b.recycle();}
            }
            if(changes>=2) { p.out.putString("held_video_motion","red="+red+" blue="+blue+" transitions="+changes+" while original finger stays down");return; }
            SystemClock.sleep(93 + (red+blue)%3 * 43);
        }
        p.evidence("no-moving-video-before-cancel"); throw new AssertionError("real fixture did not visibly play: red="+red+" blue="+blue+" transitions="+changes);
    }

    private static void waitText(Proof p, String text) {
        long end = p.now() + 12000;
        while (p.now() < end) {
            if (p.get(n -> p.gallery(n) && p.has(n, text)) != null) return;
            SystemClock.sleep(70);
        }
        p.evidence("held-before-cancel");
        throw new AssertionError("held preview state not reached: " + text + "; " + p.routeSnapshot());
    }

    private static void drag(Proof p, int dySign, boolean cancel) { drag(p,dySign,cancel,false); }
    private static void drag(Proof p, int dySign, boolean cancel, boolean home) {
        String tag = "media_" + p.uri(true).getLastPathSegment();
        AccessibilityNodeInfo tile = p.stableVideo(tag,home);
        p.check(tile != null, "owned video tile missing");
        Rect r = new Rect(), window = new Rect();
        tile.getBoundsInScreen(r);
        p.activeRoot().getBoundsInScreen(window);
        float x = r.exactCenterX(), y = r.top + r.height() * .75f;
        float dp = p.ctx.getResources().getDisplayMetrics().density;
        // The common inspector uses visible badges, not a directional fling from the thumbnail.
        // Keep the real pointer down until the displayed video is playing and its target is armed.
        String target = dySign < 0 ? "Корзина предпросмотра" : "Оставить файл";
        long down = p.now();
        boolean touching = false;
        try {
            p.out.putString("held_geometry", "tile="+r+" window="+window+" touch="+x+","+y);
            send(p, down, MotionEvent.ACTION_DOWN, x, y); touching = true;
            verifyMovingFixture(p);
            // The accessibility bridge does not expose Compose state on native TextureView.
            // Two actual alternating video-frame transitions above prove real playback.
            // run.sh independently guards the approved source's mute-before-prepare invariant.
            waitText(p, "Предпросмотр медиа");
            AccessibilityNodeInfo card=p.get(n->p.gallery(n)&&p.has(n,"Предпросмотр медиа","hold_review_card"));
            p.check(card!=null,"preview card bounds missing");
            Rect c=new Rect();card.getBoundsInScreen(c);
            p.check(c.width()>0&&c.height()>0&&c.width()<window.width()*.80&&c.height()<window.height()*.60,
                    "held preview is not a compact card: "+c+" vs "+window);
            waitText(p, target);
            AccessibilityNodeInfo badge = p.get(n -> p.gallery(n) && p.has(n, target));
            p.check(badge != null && badge.isVisibleToUser(), "preview badge disappeared");
            Rect badgeBounds = new Rect();
            badge.getBoundsInScreen(badgeBounds);
            // The card follows displacement 1:1, independent of the thumbnail location.
            // Test real edge contact without dragging all the way to the badge center.
            float gap = dySign < 0 ? c.top - badgeBounds.bottom : badgeBounds.top - c.bottom;
            p.check(c.right > badgeBounds.left && c.left < badgeBounds.right,
                "stationary card/target not horizontally aligned");
            p.check(gap >= -dp && gap <= 26f*dp,
                "target not close to the resting card edge: " + c + " -> " + badgeBounds);
            float dx=x, dst=y + dySign * (Math.max(0f,gap) + 10f*dp);
            p.check(window.contains((int)dx,(int)dst),
                "edge target not reachable by one continuous touch");
            for (int i=1;i<=8;i++) {
                send(p, down, MotionEvent.ACTION_MOVE, x, y+(dst-y)*i/8f);
                SystemClock.sleep(18);
            }
            waitText(p, dySign < 0 ? "Отпустите, чтобы переместить в корзину" : "Отпустите, чтобы оставить");
            p.check(p.state(true) == 0 && p.normalVisible(true), "file moved before finger release");
            send(p, down, cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, dx, dst);
            touching = false;
        } finally {
            if (touching) send(p, down, MotionEvent.ACTION_CANCEL, x, y);
        }
    }

    private static void kept(Proof p) {
        for (long end = p.now() + 1200; p.now() < end;) {
            p.check(p.get(p::mediaDialog) == null, "keep/cancel requested Android trash consent");
            SystemClock.sleep(80);
        }
        p.check(p.state(true) == 0 && p.normalVisible(true), "keep/cancel moved owned video");
    }

    static void baseline38(Proof p) throws Exception {
        p.openHeldHome();
        String tag = "media_" + p.uri(true).getLastPathSegment();
        AccessibilityNodeInfo tile = p.stableVideo(tag,true);
        p.check(tile != null, ".38 original video absent on home");
        Rect r = new Rect(); tile.getBoundsInScreen(r);
        long down = p.now(); float x=r.exactCenterX(), y=r.exactCenterY();
        try {
            send(p,down,MotionEvent.ACTION_DOWN,x,y);
            long end=p.now()+9000; boolean selecting=false;
            while(p.now()<end) {
                if(p.get(n->p.gallery(n)&&(p.has(n,"selection_count","Выбрано: 1","Снять выделение") ||
                    Proof.str(n.getText()).startsWith("Выбрано:")))!=null) { selecting=true; break; }
                SystemClock.sleep(70);
            }
            p.check(selecting, ".38 home hold did not reproduce selection without preview");
        } finally { send(p,down,MotionEvent.ACTION_UP,x,y); }
        p.check(p.state(true)==0 && p.normalVisible(true), ".38 selection mutated the video");
        p.ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
        p.enterLarge();
        tile=p.stableVideo(tag);p.check(tile!=null,".38 fixture missing in Large");
        tile.getBoundsInScreen(r);down=p.now();x=r.exactCenterX();y=r.exactCenterY();
        try {
            send(p,down,MotionEvent.ACTION_DOWN,x,y);
            waitText(p,"↑ В корзину");
        } finally { send(p,down,MotionEvent.ACTION_CANCEL,x,y); }
        kept(p);
        p.out.putString("baseline_38","same fixture: home selects; Large shows legacy text-only actions; no file changes");
    }

    static void run(Proof p) throws Exception {
        p.untrash(true);
        p.check(p.state(true) == 0 && p.normalVisible(true), "video missing before held test");
        p.check(p.state(false) == 0 && p.normalVisible(false), "control photo absent before held test");
        String photo = p.photoDigest();
        p.openHeldHome();
        drag(p, 1, false, true); kept(p); // exactly the .38 home entry point
        p.enterLarge();
        drag(p, 1, false); kept(p);
        drag(p, -1, true); kept(p);
        drag(p, -1, false);
        try {
            p.check(p.waitForTrashConsent(true, true), "real Android trash consent absent");
            boolean recovery=false;
            for (long end = p.now() + 14000; p.now() < end && (p.state(true) != 1 || p.normalVisible(true));) {
                if(!recovery)recovery=p.allowVisibleRecoveryForFixtureVideo();
                SystemClock.sleep(90);
            }
            p.check(p.state(true) == 1 && !p.normalVisible(true), "up did not trash the exact owned video");
            p.check(p.state(false) == 0 && p.normalVisible(false) && photo.equals(p.photoDigest()),
                    "other owned media affected by held trash");
            p.out.putString("held_review", "135 MiB: down=kept; upward cancel=kept; up+Android consent=trashed exact row; other photo unchanged");
        } finally { p.untrash(true); }
    }
}
