#!/usr/bin/env bash
# Only a separate synthetic media producer; no Gallery build, signing or legacy replay.
set -Eeuo pipefail
[[ "${GITHUB_ACTIONS:-}" = true && "$(adb get-serialno | tr -d '\r')" == emulator-* ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" = 1 ]]
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
root="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"; trap 'rm -rf -- "$work"' EXIT
sdk="${ANDROID_HOME:?}"; bt="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
jarfile="$sdk/platforms/android-35/android.jar"; test -f "$jarfile"
mkdir -p "$work/assets" "$work/classes" "$work/dex"
command -v ffmpeg >/dev/null
ffmpeg -v error -f lavfi -i color=c=red:s=320x240:r=24 -vf "drawbox=x=0:y=0:w=iw:h=ih:color=blue:t=fill:enable='lt(mod(t,1),0.5)'" -t 3 -threads 1 -c:v libx264 -profile:v baseline -level 3.0 -pix_fmt yuv420p -movflags +faststart -y "$work/assets/clip.mp4"
"$bt/aapt2" link -I "$jarfile" --manifest "$root/AndroidManifest.xml" -A "$work/assets" -o "$work/unpacked.apk"
javac -encoding UTF-8 --release 8 -classpath "$jarfile" -d "$work/classes" "$root/Proof.java" "$root/HeldProof.java" "$root/ThemeUpgradeProof.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$bt/d8" --min-api 30 --lib "$jarfile" --output "$work/dex" "$work/classes.jar"
(cd "$work/dex" && zip -q "$work/unpacked.apk" classes.dex)
"$bt/zipalign" -f 4 "$work/unpacked.apk" "$work/aligned.apk"
keytool -genkeypair -noprompt -keystore "$work/fixture.p12" -storetype PKCS12 -storepass fixture-only -keypass fixture-only -alias synthetic -keyalg RSA -keysize 2048 -validity 30 -dname CN=Gallery-QA-Fixture >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/fixture.p12" --ks-pass pass:fixture-only --key-pass pass:fixture-only --out "$work/fixture.apk" "$work/aligned.apk"
adb install -r "$work/fixture.apk"
adb shell am instrument -w -e phase seed -e gallery io.personal.gallery io.personal.gallery.fixture/.Proof | tr -d '\r' | tee "$work/seed.log"
grep -qx 'INSTRUMENTATION_CODE: -1' "$work/seed.log"
grep -qx 'INSTRUMENTATION_RESULT: proof_ok=true' "$work/seed.log"
echo 'SYNTHETIC_MEDIA_READY'
