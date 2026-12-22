#!/usr/bin/env bash
# Requires the already booted disposable API 35 AVD from the existing emulator runner.
# Usage: bash tools/qa/owner-trash/run.sh --baseline-only | path/to/already-owner-signed.apk
set -euo pipefail
test "$#" -eq 1
q="$(adb shell getprop ro.kernel.qemu | tr -d '\r')"
test "$q" = 1 || { echo "Refusing to touch a non-emulator device" >&2; exit 2; }
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
root="$(cd "$(dirname "$0")" && pwd)"; work="$(mktemp -d)"; trap 'rm -rf -- "$work"' EXIT
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK missing}}"
bt="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
jarfile="$sdk/platforms/android-35/android.jar"; test -f "$jarfile"
base_url="https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v0.1.31/gallery-stable.apk"
curl -fsSL --retry 2 "$base_url" -o "$work/base.apk"
echo "d90ffd863acac9d5680e0a732a643da1058951a34fe70ce4caca64303e199e94  $work/base.apk" | sha256sum -c -
badging() { "$bt/aapt" dump badging "$1" | sed -n '1p'; }
pkg() { badging "$1" | sed -n "s/^package: name='\([^']*\)'.*/\1/p"; }
ver() { badging "$1" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p"; }
cert() { "$bt/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p'; }
app="$(pkg "$work/base.apk")"; oldver="$(ver "$work/base.apk")"; oldcert="$(cert "$work/base.apk")"
test -n "$app"; test "$oldver" = 1000031; test -n "$oldcert"
if [[ "$1" != --baseline-only ]]; then
  candidate="$(realpath "$1")"
  test -f "$candidate" && test "$(pkg "$candidate")" = "$app" && test "$(cert "$candidate")" = "$oldcert"
  newver="$(ver "$candidate")"; test "$newver" -gt "$oldver"
fi
mkdir -p "$work/assets" "$work/classes" "$work/dex"
command -v ffmpeg >/dev/null
ffmpeg -v error -f lavfi -i color=c=black:s=64x64:r=10 -t 1 -threads 1 -c:v mpeg4 -y "$work/assets/clip.mp4"
"$bt/aapt2" link -I "$jarfile" --manifest "$root/AndroidManifest.xml" -A "$work/assets" -o "$work/unpacked.apk"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jarfile" -d "$work/classes" "$root/Proof.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$bt/d8" --min-api 30 --lib "$jarfile" --output "$work/dex" "$work/classes.jar"
(cd "$work/dex" && zip -q "$work/unpacked.apk" classes.dex)
"$bt/zipalign" -f 4 "$work/unpacked.apk" "$work/aligned.apk"
# An isolated, random fixture-only signing identity; never read/use a Gallery signing key.
keytool -genkeypair -noprompt -keystore "$work/fixture.p12" -storetype PKCS12 -storepass fixture-only -keypass fixture-only -alias synthetic -keyalg RSA -keysize 2048 -validity 30 -dname CN=Gallery-QA-Fixture >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/fixture.p12" --ks-pass pass:fixture-only --key-pass pass:fixture-only --out "$work/fixture.apk" "$work/aligned.apk"
adb install -r "$work/fixture.apk"; adb install -r "$work/base.apk"
phase() {
  local p="$1"
  adb shell am instrument -w -e phase "$p" -e gallery "$app" io.personal.gallery.fixture/.Proof | tr -d '\r' | tee "$work/$p.log"
  grep -q '^INSTRUMENTATION_RESULT: proof_ok=true' "$work/$p.log"
  grep -q '^INSTRUMENTATION_CODE: -1' "$work/$p.log"
}
launch() {
  local activity; activity="$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$app" | tr -d '\r' | tail -1)"
  [[ "$activity" == "$app/"* ]]; adb shell am start -W -n "$activity"
}
identity() { adb shell dumpsys package "$app" | tr -d '\r' | grep -E '^ *userId=|^ *appId=|^ *firstInstallTime=' | sort -u; }
phase seed
launch; phase old
if grep -q 'old_zero=true' "$work/old.log"; then echo 'BASELINE_REPRODUCED on API35 AVD'; else echo 'BASELINE_NOT_REPRODUCED on API35 AVD; not evidence about the owner phone'; fi
if [[ "$1" != --baseline-only ]]; then
  before="$(identity)"; test -n "$before"; adb install -r "$candidate"; after="$(identity)"
  test "$after" = "$before" || { echo "Gallery UID or firstInstallTime changed" >&2; exit 1; }
  launch; phase candidate
  echo "VERIFIED signed install-over $oldver -> $newver (no clear/uninstall), external video trash in both entrypoints and photo cancel on API35 AVD."
fi
