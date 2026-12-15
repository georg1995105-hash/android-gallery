#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/build-tools/36.0.0:$ANDROID_HOME/platform-tools:$PATH"
jar="$ANDROID_HOME/platforms/android-36/android.jar"
repo="$PWD"
apk="$repo/app/build/outputs/apk/debug/app-debug.apk"
sender="$(mktemp -d)"
trap 'rm -rf -- "$sender"' EXIT
cd "$sender"
mkdir -p classes assets
cp "$repo/app/src/androidTest/assets/attachments/synthetic.mp4" assets/synthetic.mp4
cat > AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="test.gallery.attachment.sender">
    <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="36" />
    <queries><package android:name="io.personal.gallery.debug" /></queries>
    <application android:label="Проверка вложений">
        <activity android:name=".Sender" android:exported="true" />
        <provider android:name=".Sender$Fixture" android:authorities="test.gallery.attachment.sender.files" android:exported="false" android:grantUriPermissions="true" />
    </application>
</manifest>
XML
cat > Sender.java <<'JAVA'
package test.gallery.attachment.sender;
import android.content.*;
import android.content.pm.*;
import android.database.Cursor;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import android.widget.TextView;
import java.io.*;
public class Sender extends android.app.Activity {
    static final String PKG="io.personal.gallery.debug";
    static final String ROOT="content://test.gallery.attachment.sender.files/";
    public static class Fixture extends ContentProvider {
        @Override public boolean onCreate(){return true;}
        @Override public String getType(Uri u){
            switch(u.getPathSegments().get(0)){
                case "video": return "video/mp4";
                case "photo": return "image/jpeg";
                case "generic": return "application/octet-stream";
                case "plain": return "text/plain";
                default: return null;
            }
        }
        @Override public Cursor query(Uri u,String[] p,String w,String[] a,String s){return null;}
        @Override public int delete(Uri u,String w,String[] a){return 0;}
        @Override public int update(Uri u,ContentValues c,String w,String[] a){return 0;}
        @Override public Uri insert(Uri u,ContentValues c){return null;}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
            if(!mode.equals("r") || getContext()==null) throw new FileNotFoundException();
            String id=uri.getLastPathSegment();
            boolean video=uri.getPathSegments().get(0).equals("video") || id.toLowerCase(java.util.Locale.ROOT).endsWith(".mp4");
            Log.i("AttachmentFixture","read "+uri.getPath()+" read-only");
            try {
                File f=File.createTempFile("attachment",".bin",getContext().getCacheDir());
                try (FileOutputStream o=new FileOutputStream(f)) {
                    if(video) try(InputStream v=getContext().getAssets().open("synthetic.mp4")) { v.transferTo(o); }
                    else {
                        Bitmap b=Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888);
                        Canvas c=new Canvas(b); c.drawColor(Color.rgb(12,150,76)); Paint p=new Paint(); p.setColor(Color.YELLOW);
                        c.drawCircle(320,240,100,p); b.compress(Bitmap.CompressFormat.JPEG,98,o); b.recycle();
                    }
                }
                ParcelFileDescriptor fd=ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
                f.delete();
                return fd;
            } catch(IOException e){ throw new FileNotFoundException(e.toString()); }
        }
    }
    Intent view(String path,String type){
        Uri u=Uri.parse(ROOT+path);
        Intent i=new Intent(Intent.ACTION_VIEW).setPackage(PKG);
        if(type==null) i.setData(u); else i.setDataAndType(u,type);
        return i;
    }
    boolean resolve(Intent i){
        ResolveInfo r=getPackageManager().resolveActivity(i,PackageManager.MATCH_DEFAULT_ONLY);
        return r!=null && PKG.equals(r.activityInfo.packageName) && r.loadIcon(getPackageManager())!=null;
    }
    void check(String path,String type,boolean expected){
        boolean got=resolve(view(path,type));
        Log.i("AttachmentFixture","MATRIX "+path+" "+type+" "+(got==expected?"PASS":"FAIL"));
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        String mode=getIntent().getStringExtra("mode");
        TextView t=new TextView(this); t.setText("Проверка вложений: "+mode); t.setGravity(17); setContentView(t);
        Intent i;
        switch(mode){
            case "matrix":
                check("photo/opaque","image/jpeg",true);
                check("video/opaque","video/mp4",true);
                check("generic/track.MP4","application/octet-stream",true);
                check("plain/panorama.jpg","text/plain",true);
                check("unknown/track.MP4",null,true);
                check("generic/report.pdf","application/octet-stream",false);
                check("generic/file.zip","application/octet-stream",false);
                check("generic/opaque","application/octet-stream",false);
                check("generic/fake.jpg","application/pdf",false);
                return;
            case "photo": i=view("photo/opaque","image/jpeg");break;
            case "video": i=view("video/opaque","video/mp4");break;
            case "named-video": i=view("generic/track.MP4","application/octet-stream");break;
            case "named-photo": i=view("plain/panorama.jpg","text/plain");break;
            default: throw new IllegalArgumentException(mode);
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }
}
JAVA
javac -source 17 -target 17 -classpath "$jar" -d classes Sender.java
d8 --min-api 30 --lib "$jar" --output . classes/test/gallery/attachment/sender/*.class
aapt2 link -I "$jar" --manifest AndroidManifest.xml -A assets -o unsigned.apk
zip -q -u unsigned.apk classes.dex
zipalign -f 4 unsigned.apk aligned.apk
apksigner sign --ks "$repo/signing/test-signing.jks" --ks-key-alias gallery-test --ks-pass pass:gallery-test --out fixture.apk aligned.apk
apksigner verify fixture.apk
adb install -r -t "$apk"
adb install -r -t fixture.apk
adb logcat -c
adb shell am start -W -n test.gallery.attachment.sender/.Sender --es mode matrix
adb logcat -d -s AttachmentFixture:I | tee matrix.log
test "$(grep -c 'MATRIX .* PASS' matrix.log)" -eq 9
test "$(adb shell pm list packages -U | grep -E 'package:(io.personal.gallery.debug|test.gallery.attachment.sender) ' | awk '{print $NF}' | sort -u | wc -l)" -eq 2
python3 - <<'PY'
import collections, re, time, struct, subprocess

def adb(*args, timeout=16):
    return subprocess.check_output(["adb",*args],timeout=timeout,stderr=subprocess.STDOUT)
def capture():
    raw=adb("exec-out","screencap")
    w,h,fmt=struct.unpack_from("<III",raw)
    off=len(raw)-4*w*h
    assert 0<off<128,(w,h,fmt,off)
    return w,h,raw[off:]
def morph(frame, verbose=False):
    w,h,rgba=frame
    colors=collections.Counter()
    rows=[]
    for y in range(int(h*.20),int(h*.80),max(1,h//34)):
        line=""
        for x in range(int(w*.06),int(w*.94),max(1,w//36)):
            i=4*(y*w+x)
            r,g,b=rgba[i:i+3]
            v="Y" if r>=135 and g>=135 and abs(r-g)<65 and b+50<min(r,g) else (
                "." if max(r,g,b)<35 else "W" if min(r,g,b)>195 else
                "G" if g>r+34 and g>b+27 else "B" if b>r+20 and b>g+15 else "o")
            line+=v
            colors[v]+=1
        rows.append(line)
    if verbose:
        print("screen map", w,h,dict(colors),"\n"+"\n".join(rows),flush=True)
    return colors["Y"]>=12
def video_pattern(frame):
    # The fixture has a 36x20 blue box at (4,4) and a yellow backdrop on a 96x64 frame.
    # Media3's controller applies a variable dark scrim. Compare chroma, not absolute brightness.
    w,h,rgba=frame
    video_h=w*64/96
    video_y=(h-video_h)/2
    def samples(x,y):
        return [rgba[4*(dy*w+dx):4*(dy*w+dx)+3]
                for dy in (int(y-8),int(y),int(y+8)) for dx in (int(x-8),int(x),int(x+8))]
    blue=samples(w*.24, video_y+video_h*.23)
    yellow=samples(w*.74, video_y+video_h*.23)
    return (sum(b-max(r,g)>=15 for r,g,b in blue)>=6
            and sum(min(r,g)-b>=19 and abs(r-g)<=65 for r,g,b in yellow)>=6)
def video_position():
    try:
        adb("shell","uiautomator","dump","/sdcard/gallery-proof.xml",timeout=8)
        text=adb("shell","cat","/sdcard/gallery-proof.xml").decode(errors="replace")
        for t in re.findall(r"<node [^>]+",text):
            if ":id/exo_position" not in t: continue
            v=re.search(r'text="([0-9]+):([0-9]+)"',t)
            if v: return int(v[1])*60+int(v[2])
    except subprocess.SubprocessError:
        pass
    return 0
def wait(condition, seconds=15):
    until=time.monotonic()+seconds
    while time.monotonic()<until:
        if condition(): return True
        time.sleep(0.35)
    return False
def focus():
    lines=adb("shell","dumpsys","window").decode(errors="replace").splitlines()
    return "\n".join(line.strip() for line in lines if "mCurrentFocus" in line or "mFocusedApp" in line)
def dump(tag):
    print("DIAGNOSTICS",tag,flush=True)
    morph(capture(), verbose=True)
    print(focus())
    print(adb("shell","dumpsys","SurfaceFlinger","--list").decode(errors="replace").splitlines()[-35:])
    print(adb("logcat","-d","-s","AttachmentFixture:I","ExoPlayerImpl:I","MediaCodec:I","MediaCodecVideoRenderer:I",
              "CCodec:I","MediaCodecRenderer:E","LoadTask:E","AndroidRuntime:E","PlaybackStatsListener:I",
              "WindowManager:I","ActivityTaskManager:I","BufferQueueProducer:E","BLASTBufferQueue:E")
          .decode(errors="replace")[-14000:])
    try:
        adb("shell","uiautomator","dump","/sdcard/gallery-proof.xml",timeout=8)
        text=adb("shell","cat","/sdcard/gallery-proof.xml").decode(errors="replace")
        print("UI controls:", [(m.get("id"),m.get("text"),m.get("desc")) for t in re.findall(r"<node [^>]+",text)
              if (m:=dict(re.findall(r'(?:resource-)?(id|text|desc)="([^"]+)"',t)))][:40])
    except subprocess.SubprocessError as e:
        print("UI dump unavailable",type(e).__name__)
def tap_play():
    w,h,_=capture()
    adb("shell","input","keyevent","KEYCODE_MEDIA_PLAY")
    time.sleep(.6)
    if video_position()>=1: return
    try:
        adb("shell","uiautomator","dump","/sdcard/gallery-proof.xml",timeout=8)
        xml=adb("shell","cat","/sdcard/gallery-proof.xml").decode(errors="replace")
        for t in re.findall(r"<node [^>]+",xml):
            if "exo_play_pause" not in t and 'content-desc="Play"' not in t: continue
            bounds=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t)
            if bounds:
                x,y,r,b=map(int,bounds.groups())
                adb("shell","input","tap",str((x+r)//2),str((y+b)//2))
                return
    except subprocess.SubprocessError:
        pass
    adb("shell","input","tap",str(w//2),str(h//2))

failed=[]
fixtures=(("photo","/photo/opaque"),("video","/video/opaque"),("named-photo","/plain/panorama.jpg"),("named-video","/generic/track.MP4"))
for kind,path in fixtures:
    try:
        adb("shell","am","force-stop","io.personal.gallery.debug")
        adb("shell","am","force-stop","test.gallery.attachment.sender")
        adb("logcat","-c")
        print(kind,adb("shell","am","start","-W","-n","test.gallery.attachment.sender/.Sender","--es","mode",kind).decode(),flush=True)
        assert wait(lambda:"io.personal.gallery.debug" in focus(),10),focus()
        read=("read "+path+" read-only").encode()
        assert wait(lambda:read in adb("logcat","-d","-s","AttachmentFixture:I"),8),"No content read"
        if "video" in kind:
            if not wait(lambda:video_pattern(capture()),8):
                w,h,_=capture()
                # Tap outside the Play controls to clear a possible dimming overlay.
                adb("shell","input","tap",str(int(w*.84)),str(int(h*.40)))
                assert wait(lambda:video_pattern(capture()),5),"Video's two-color layout not visible"
            print("DRAWN VIDEO PATTERN",kind,flush=True)
            tap_play()
            time.sleep(2.2)
            elapsed=video_position()
            print("PLAYBACK POSITION",kind,elapsed,flush=True)
            assert elapsed>=1,"Video playback position did not advance"
        else:
            assert wait(lambda:morph(capture()),9),"No synthetic photograph was visible"
        adb("shell","input","keyevent","4")
        assert wait(lambda:"test.gallery.attachment.sender" in focus(),10),"Did not return to sender"
        print("CROSS UID + RENDERING + BACK: PASS",kind,flush=True)
    except (AssertionError,subprocess.SubprocessError) as e:
        print("FAIL",kind,e,flush=True)
        dump(kind)
        failed.append(kind)
assert not failed,failed
PY
