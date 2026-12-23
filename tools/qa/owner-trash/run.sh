#!/usr/bin/env bash
# Requires the already booted disposable API 35 AVD from the existing emulator runner.
# Usage: bash tools/qa/owner-trash/run.sh --baseline-only | path/to/already-owner-signed.apk
set -Eeuo pipefail
trap 'echo "Gallery QA precondition failed at run.sh:$LINENO" >&2' ERR
test "$#" -eq 1
q="$(adb shell getprop ro.kernel.qemu | tr -d '\r')"
serial="$(adb get-serialno | tr -d '\r')"; bootq="$(adb shell getprop ro.boot.qemu | tr -d '\r')"
[[ "$serial" == emulator-* && ( "$q" == 1 || "$bootq" == 1 ) ]] || { echo "Refusing to touch a non-emulator device" >&2; exit 2; }
expected_api="${GALLERY_AVD_API:-35}"
[[ "$expected_api" == 35 || "$expected_api" == 37 ]] || exit 2
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$expected_api"
root="$(cd "$(dirname "$0")" && pwd)"; work="$(mktemp -d)"; trap 'rm -rf -- "$work"' EXIT
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK missing}}"
bt="$(find "$sdk/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
jarfile="$sdk/platforms/android-35/android.jar"; test -f "$jarfile"
base_url="https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v0.1.31/gallery-stable.apk"
curl -fsSL --retry 2 "$base_url" -o "$work/base.apk"
echo "d90ffd863acac9d5680e0a732a643da1058951a34fe70ce4caca64303e199e94  $work/base.apk" | sha256sum -c -
app=io.personal.gallery
verify="$root/../../signing/verify_personal_apk.py"
# Exactly the same public verifier and pinned signer used by the normal owner build.
echo 'Verify published .31 with the repository release verifier'
curl -fsSL --retry 2 "${base_url%/*}/certificate-sha256.txt" -o "$work/signer.txt"
echo "8bcf108d42de12ef4dfee0ac49b3a725bc4f4ef9bb6efdd10abcaa3c3d146a96  $work/signer.txt" | sha256sum -c -
GALLERY_CERT_SHA256="$(tr -d '\r\n' < "$work/signer.txt")"; export GALLERY_CERT_SHA256
mkdir "$work/verify"; ln -s "$(realpath "$root/../..")" "$work/verify/tools"
(cd "$work/verify" && python3 "$verify" "$work/base.apk")
if [[ "$1" != --baseline-only ]]; then
  candidate="$(realpath "$1")"; test -f "$candidate"
  (cd "$work/verify" && python3 "$verify" "$candidate")
fi
android_version() { adb shell dumpsys package "$app" | tr -d '\r' | sed -nE 's/^[[:space:]]*versionCode=([0-9]+).*/\1/p' | sed -n '1p'; }
printf 'API %s; target ABIs %s\n' "$(adb shell getprop ro.build.version.sdk)" "$(adb shell getprop ro.product.cpu.abilist)"
mkdir -p "$work/assets" "$work/classes" "$work/dex"
command -v ffmpeg >/dev/null
ffmpeg -v error -f lavfi -i color=c=black:s=64x64:r=10 -t 1 -threads 1 -c:v mpeg4 -y "$work/assets/clip.mp4"
"$bt/aapt2" link -I "$jarfile" --manifest "$root/AndroidManifest.xml" -A "$work/assets" -o "$work/unpacked.apk"
javac -encoding UTF-8 --release 8 -classpath "$jarfile" -d "$work/classes" "$root/Proof.java" "$root/HeldProof.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$bt/d8" --min-api 30 --lib "$jarfile" --output "$work/dex" "$work/classes.jar"
(cd "$work/dex" && zip -q "$work/unpacked.apk" classes.dex)
"$bt/zipalign" -f 4 "$work/unpacked.apk" "$work/aligned.apk"
# An isolated, random fixture-only signing identity; never read/use a Gallery signing key.
keytool -genkeypair -noprompt -keystore "$work/fixture.p12" -storetype PKCS12 -storepass fixture-only -keypass fixture-only -alias synthetic -keyalg RSA -keysize 2048 -validity 30 -dname CN=Gallery-QA-Fixture >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/fixture.p12" --ks-pass pass:fixture-only --key-pass pass:fixture-only --out "$work/fixture.apk" "$work/aligned.apk"
adb install -r "$work/fixture.apk"; adb install -r "$work/base.apk"
oldver="$(android_version)"; echo "Installed baseline package=$app versionCode=$oldver"; test "$oldver" = 1000031
phase() {
  local p="$1"
  adb shell am instrument -w -e phase "$p" -e gallery "$app" io.personal.gallery.fixture/.Proof | tr -d '\r' | tee "$work/$p.log"
  grep -q '^INSTRUMENTATION_RESULT: proof_ok=true' "$work/$p.log"
  grep -q '^INSTRUMENTATION_CODE: -1' "$work/$p.log"
}
identity() {
  local listed dump uid first
  listed="$(adb shell cmd package list packages --user 0 -U "$app" | tr -d '\r')"
  uid="$(printf '%s\n' "$listed" | awk -v n="package:$app" '$1 == n && $2 ~ /^uid:[0-9]+$/ {sub(/^uid:/,"",$2); print $2}')"
  [[ "$uid" =~ ^[0-9]+$ ]] || { echo "No unique user-0 package UID" >&2; return 1; }
  dump="$(adb shell dumpsys package "$app" | tr -d '\r')"
  first="$(printf '%s\n' "$dump" | awk '/^[[:space:]]*User [0-9]+:/ {u=($0 ~ /^[[:space:]]*User 0:/)} u && /^[[:space:]]*firstInstallTime=/ {sub(/^[[:space:]]*firstInstallTime=/,""); print}' | sort -u)"
  [[ "$first" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}[[:space:]][0-9]{2}:[0-9]{2}:[0-9]{2}$ ]] || { echo "No unique user-0 firstInstallTime" >&2; return 1; }
  printf 'uid=%s\nfirstInstallTime=%s\n' "$uid" "$first"
}
fresh_phase() {
  [[ "$app" == io.personal.gallery && "$(adb get-serialno)" =~ ^emulator-[0-9]+$ ]] || { echo "Refusing to stop anything other than the synthetic Gallery on this AVD" >&2; return 1; }
  adb shell am force-stop "$app"
  phase "$1"
}
phase seed
initial_identity="$(identity)"; test -n "$initial_identity"; printf 'BASELINE_IDENTITY\n%s\n' "$initial_identity"
mkdir -p "$GITHUB_WORKSPACE/gallery-evidence"
failures=0
observe_phase() {
  local p="$1" log="$GITHUB_WORKSPACE/gallery-evidence/$1.log"
  [[ "$app" == io.personal.gallery && "$(adb get-serialno)" =~ ^emulator-[0-9]+$ ]]
  adb shell am force-stop "$app"
  adb shell am instrument -w -e phase "$p" -e gallery "$app" io.personal.gallery.fixture/.Proof | tr -d '\r' | tee "$log"
  if grep -Fq 'INSTRUMENTATION_RESULT: proof_ok=true' "$log" && grep -Fq 'INSTRUMENTATION_CODE: -1' "$log"; then
     echo "DIAGNOSTIC_PHASE_OK $p"
  else
     echo "DIAGNOSTIC_PHASE_FAILED $p"; failures=$((failures+1))
  fi
}
observe_phase old-consent
if ! grep -Fq 'INSTRUMENTATION_RESULT: proof_ok=true' "$GITHUB_WORKSPACE/gallery-evidence/old-consent.log"; then
  adb pull /sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/. "$GITHUB_WORKSPACE/gallery-evidence/" || :
  echo "Blocking infrastructure check: native visual-media permission could not be obtained; do not time out all routes"
  exit 1
fi
observe_phase old-selection
observe_phase old-viewer
observe_phase old-mark
observe_phase old-verify
before="$(identity)"; test "$before" = "$initial_identity"; adb install -r "$candidate"; after="$(identity)"
newver="$(android_version)"; test "$newver" = 1000037; test "$after" = "$before"
printf 'AUTHENTIC_INSTALL_OVER %s -> %s; %s\n' "$oldver" "$newver" "$after"
observe_phase candidate-verify
observe_phase candidate-viewer
observe_phase candidate-selection
observe_phase candidate-held
observe_phase candidate-cancel
observe_phase candidate-feed
adb pull /sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/. "$GITHUB_WORKSPACE/gallery-evidence/" || echo 'SCREENSHOT_PULL_FAILED'
printf 'DIAGNOSTIC_TOTAL_FAILURES %s\n' "$failures"
test "$failures" -eq 0
