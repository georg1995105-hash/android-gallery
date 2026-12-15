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
import time, struct, subprocess

def adb(*args):
    return subprocess.check_output(["adb",*args],timeout=30)
def wait(condition, message):
    until=time.monotonic()+80
    while time.monotonic()<until:
        if condition(): return
        time.sleep(0.6)
    raise RuntimeError(message)
def frame():
    raw=adb("exec-out","screencap")
    w,h,fmt=struct.unpack_from("<III",raw)
    off=len(raw)-4*w*h
    assert 0<off<128,(w,h,fmt,off)
    yellows=0
    for y in range(int(h*.43),int(h*.57),max(1,h//90)):
        for x in range(int(w*.30),int(w*.70),max(1,w//60)):
            i=off+4*(y*w+x)
            r,g,b=raw[i:i+3]
            yellows+=r>180 and g>180 and b<100
    return yellows>12
def sender():
    lines=adb("shell","dumpsys","window").decode(errors="replace").splitlines()
    return any("mCurrentFocus" in line and "test.gallery.attachment.sender" in line for line in lines)
for kind, path in (("photo","/photo/opaque"),("video","/video/opaque"),("named-photo","/plain/panorama.jpg"),("named-video","/generic/track.MP4")):
    adb("shell","am","force-stop","io.personal.gallery.debug")
    adb("shell","am","force-stop","test.gallery.attachment.sender")
    adb("logcat","-c")
    adb("shell","am","start","-W","-n","test.gallery.attachment.sender/.Sender","--es","mode",kind)
    wait(frame, "No synthetic image or video frame rendered: "+kind)
    assert ("read "+path+" read-only").encode() in adb("logcat","-d","-s","AttachmentFixture:I")
    adb("shell","input","keyevent","4")
    wait(sender, "Did not return to sender: "+kind)
    print("CROSS UID + RENDERING + BACK: PASS", kind)
PY
