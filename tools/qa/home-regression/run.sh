#!/usr/bin/env bash
set -euo pipefail
serial="$(adb get-serialno | tr -d '\r')"
[[ "$serial" == emulator-* ]] && test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
root="$(cd "$(dirname "$0")" && pwd)"
sdk="$ANDROID_HOME"; bt="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
jarfile="$sdk/platforms/android-35/android.jar"; test -f "$jarfile"
work="$(mktemp -d)";mkdir -p "$work/assets" "$work/classes" "$work/dex"
ffmpeg -v error -f lavfi -i testsrc2=size=128x96:rate=15 -t 3 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$work/assets/sample.mp4"
"$bt/aapt2" link -I "$jarfile" --manifest "$root/AndroidManifest.xml" -A "$work/assets" -o "$work/base.apk"
javac -encoding UTF-8 --release 8 -classpath "$jarfile" -d "$work/classes" "$root/Probe.java"
"$bt/d8" --min-api 30 --lib "$jarfile" --output "$work/dex" $(find "$work/classes" -name '*.class')
(cd "$work/dex"; zip -q "$work/base.apk" classes.dex)
"$bt/zipalign" -f 4 "$work/base.apk" "$work/align.apk"
keytool -genkeypair -noprompt -keystore "$work/fixture.p12" -storetype PKCS12 -storepass fixture-only -keypass fixture-only -alias synthetic -keyalg RSA -keysize 2048 -validity 30 -dname CN=Gallery-QA-Fixture >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/fixture.p12" --ks-pass pass:fixture-only --key-pass pass:fixture-only --out "$work/fixture.apk" "$work/align.apk"
mapfile -t old < <(find "$RUNNER_TEMP/old" -type f -name '*.apk')
mapfile -t new < <(find "$RUNNER_TEMP/new" -type f -name '*.apk')
test "${#old[@]}" = 1 && test "${#new[@]}" = 1
for f in "${old[0]}" "${new[0]}";do "$bt/aapt2" dump badging "$f"|sed -n '1p';done
sig(){ "$bt/apksigner" verify --print-certs "$1"|grep 'Signer #1 certificate SHA-256 digest:'; }
test "$(sig "${old[0]}")" = "$(sig "${new[0]}")"
adb install -r "$work/fixture.apk"
adb install -r -g "${old[0]}"
probe(){ adb shell am instrument -w -e phase "$1" io.personal.gallery.homeprobe/.Probe | tr -d '\r' | tee "$GITHUB_WORKSPACE/home-$2.log"; grep -qx 'INSTRUMENTATION_CODE: -1' "$GITHUB_WORKSPACE/home-$2.log"; }
probe seed seed
uid(){ adb shell dumpsys package io.personal.gallery | grep -m1 -E 'userId=|appId=' | tr -d '\r'; }
before="$(uid)";test -n "$before";echo "INITIAL_UID $before"
# Even when an actual baseline error is seen, collect the newer run without resetting.
set +e
probe observe old; old_rc=$?
set -e
adb install -r -g "${new[0]}"; after="$(uid)"; echo "UPDATED_UID $after";test "$before" = "$after"
set +e
probe observe new;new_rc=$?
set -e
echo "BASELINE_RC=$old_rc CANDIDATE_RC=$new_rc" | tee "$GITHUB_WORKSPACE/home-result.log"
test "$old_rc" = 0 && test "$new_rc" = 0
