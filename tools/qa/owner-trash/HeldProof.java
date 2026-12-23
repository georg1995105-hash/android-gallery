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

    private static void waitText(Proof p, String text) {
        long end = p.now() + 12000;
        while (p.now() < end) {
            if (p.get(n -> p.gallery(n) && p.has(n, text)) != null) return;
            SystemClock.sleep(70);
        }
        throw new AssertionError("held preview state not reached: " + text + "; " + p.routeSnapshot());
    }

    private static void drag(Proof p, int dySign, boolean cancel) {
        String tag = "media_" + p.uri(true).getLastPathSegment();
        AccessibilityNodeInfo tile = p.stableVideo(tag);
        p.check(tile != null, "owned video tile missing");
        Rect r = new Rect(), window = new Rect();
        tile.getBoundsInScreen(r);
        p.activeRoot().getBoundsInScreen(window);
        float x = r.exactCenterX(), y = r.exactCenterY();
        float dp = p.ctx.getResources().getDisplayMetrics().density;
        float dst = y + dySign * 90f * dp;
        p.check(dst > window.top + 2 && dst < window.bottom - 2, "insufficient visible swipe travel");
        long down = p.now();
        boolean touching = false;
        try {
            send(p, down, MotionEvent.ACTION_DOWN, x, y); touching = true;
            waitText(p, "↑ В корзину"); // real visible decoded preview before movement
            for (int i = 1; i <= 8; i++) {
                send(p, down, MotionEvent.ACTION_MOVE, x, y + (dst - y) * i / 8);
                SystemClock.sleep(20);
            }
            waitText(p, dySign < 0 ? "Отпустите, чтобы переместить в корзину" : "Отпустите, чтобы оставить");
            p.check(p.state(true) == 0 && p.normalVisible(true), "file moved before finger release");
            send(p, down, cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, x, dst);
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

    static void run(Proof p) throws Exception {
        p.untrash(true);
        p.check(p.state(true) == 0 && p.normalVisible(true), "video missing before held test");
        p.check(p.state(false) == 0 && p.normalVisible(false), "control photo absent before held test");
        String photo = p.photoDigest();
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
