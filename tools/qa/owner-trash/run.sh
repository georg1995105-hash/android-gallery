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
root="$(cd "$(dirname "$0")" && pwd)"; work="$(mktemp -d)"
capture_synthetic_failure() {
  local rc="$?" dst
  trap - EXIT
  if [[ "$rc" -ne 0 && -n "${GITHUB_WORKSPACE:-}" && "$serial" =~ ^emulator-[0-9]+$ && ( "$q" == 1 || "$bootq" == 1 ) ]]; then
    dst="$GITHUB_WORKSPACE/gallery-qa-failure"
    mkdir -p -- "$dst"
    adb pull /sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/. "$dst/" >/dev/null 2>&1 || :
    find "$work" -maxdepth 1 -type f -name '*.log' -exec cp -- '{}' "$dst/" ';' || :
  fi
  rm -rf -- "$work"
  exit "$rc"
}
trap capture_synthetic_failure EXIT
# A moving picture alone cannot prove silence. Guard the signed source's mute policy
# independently: exactly one assignment, before media preparation, no later unmute.
python3 - "$root/../../../app/src/main/kotlin/io/personal/gallery/ui/gallery/HeldReview.kt" <<'GALLERY_MUTE_GUARD'
from pathlib import Path
import re,sys
source=Path(sys.argv[1]).read_text().split("private fun HeldVideo(",1)[1]
assign=re.findall(r"player\s*\.\s*volume\s*=\s*([^\s;/]+)",source)
assert assign==["0f"] and not re.search(r"player\s*\.\s*setVolume\s*\(",source), "held playback mute invariant changed"
assert source.index("player.volume = 0f") < source.index("player.setMediaItem(") < source.index("player.prepare()")
print("Signed-source held-video mute guard: fixed zero volume before media/prepare; no later unmute")
GALLERY_MUTE_GUARD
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
ffmpeg -v error -f lavfi -i color=c=red:s=320x240:r=24 -vf "drawbox=x=0:y=0:w=iw:h=ih:color=blue:t=fill:enable='lt(mod(t,1),0.5)'" -t 3 -threads 1 -c:v libx264 -profile:v baseline -level 3.0 -pix_fmt yuv420p -movflags +faststart -y "$work/assets/clip.mp4"
"$bt/aapt2" link -I "$jarfile" --manifest "$root/AndroidManifest.xml" -A "$work/assets" -o "$work/unpacked.apk"
javac -encoding UTF-8 --release 8 -classpath "$jarfile" -d "$work/classes" "$root/Proof.java" "$root/HeldProof.java" "$root/ThemeUpgradeProof.java" "$root/DismissProof.java"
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
  grep -q '^INSTRUMENTATION_CODE: -1' "$work/$p.log"
  if grep -q '^INSTRUMENTATION_RESULT: proof_ok=true' "$work/$p.log"; then return 0; fi
  # Only the actual API35 native trash routes may offer a pending positive-pixel proof.
  # An instrumentation error, row mismatch, denial, readback error or missing OCR remains fatal.
  test "$expected_api" = 35
  [[ "$p" == candidate-selection || "$p" == candidate-viewer ]]
  if grep -q '^INSTRUMENTATION_RESULT: fixture_error=' "$work/$p.log"; then return 1; fi
  grep -qx 'INSTRUMENTATION_RESULT: proof_nonvisual_ok=true' "$work/$p.log"
  grep -qx 'INSTRUMENTATION_RESULT: proof_pending=visual-feedback' "$work/$p.log"
  grep -qx "INSTRUMENTATION_RESULT: visual_feedback_phase=$p" "$work/$p.log"
  grep -Eq "^INSTRUMENTATION_RESULT: ${p#candidate-}=system_consent=true; is_trashed=true; visible_in_normal=false; native_recovery=(true|false); old_zero=false; success_feedback=false; readback_error=false;" "$work/$p.log"
  local checkdir="$work/actual-visual-$p"; mkdir "$checkdir"
  adb pull "/sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/visual-$p/." "$checkdir/"
  local proofdir="${GITHUB_WORKSPACE:-$work}/gallery-qa-visible-feedback/$p"
  python3 -I -S -B "$root/verify_visible_feedback.py" --frames "$checkdir" --evidence "$proofdir" --phase "$p"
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
fresh_phase old-consent
fresh_phase old-selection
adb shell dumpsys package "$app" | tr -d '\r' | grep -E 'android.permission.READ_MEDIA_IMAGES: granted=true'
adb shell dumpsys package "$app" | tr -d '\r' | grep -E 'android.permission.READ_MEDIA_VIDEO: granted=true'
fresh_phase old-viewer
fresh_phase old-mark
fresh_phase old-verify
if grep -q 'old_zero=true' "$work/old-selection.log" "$work/old-viewer.log"; then echo "BASELINE_REPRODUCED on API$expected_api AVD"; else echo "BASELINE_NOT_REPRODUCED on API$expected_api AVD; not evidence about the owner phone"; fi
if [[ "$1" != --baseline-only ]]; then
  # API35 retains the direct .31 upgrade; API37 additionally exercises the owner's .38 over that
  # same UID/database, then installs our exact candidate without clearing anything.
  if [[ "$expected_api" == 37 ]]; then
    prev_url="https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v0.1.38/gallery-stable.apk"
    curl -fsSL --retry 2 "$prev_url" -o "$work/previous38.apk"
    echo "3b6d148efc79c6e15a8d7fde319a768e5ddacc9e3a9300e2c73d5f8b448ac905  $work/previous38.apk" | sha256sum -c -
    (cd "$work/verify" && python3 "$verify" "$work/previous38.apk")
    adb install -r "$work/previous38.apk"
    oldver="$(android_version)"; test "$oldver" = 1000038
    test "$(identity)" = "$initial_identity"
    fresh_phase old-currentlayout
  fi
  before="$(identity)"; test "$before" = "$initial_identity"; adb install -r "$candidate"; after="$(identity)"
  newver="$(android_version)"; echo "Updated Gallery versionCode=$newver"; test "$newver" -gt "$oldver"
  if [[ -n "${GALLERY_EXPECTED_VERSION_CODE:-}" ]]; then test "$newver" = "$GALLERY_EXPECTED_VERSION_CODE"; fi
  test "$after" = "$before" || { echo "Gallery UID or firstInstallTime changed" >&2; exit 1; }
  fresh_phase candidate-verify
  fresh_phase candidate-selection
  fresh_phase candidate-viewer
  fresh_phase candidate-cancel
  fresh_phase candidate-held
  if [[ "$expected_api" == 35 ]]; then fresh_phase candidate-feed; fi
  echo "VERIFIED signed install-over $oldver -> $newver (no clear/uninstall), external video trash in both entrypoints and photo cancel on API$expected_api AVD."
  if [[ "${GALLERY_VERIFY_DISMISS76:-false}" == true ]]; then
    # The legacy fixture has completed unchanged. Reset only this disposable
    # AVD's Gallery package to install the exact prior public .76. From this
    # baseline onward upgrade in place, maintaining UID, firstInstallTime and rows.
    test "$expected_api" = 37
    prior76="https://github.com/georg1995105-hash/android-gallery/releases/download/personal-v0.1.76/gallery-stable.apk"
    curl -fsSL --retry 2 "$prior76" -o "$work/prior76.apk"
    echo "27f1835dec10aa32bf2ac0d67e3c9b6a94248c734bb5f32281507c5dc49af30e  $work/prior76.apk" | sha256sum -c -
    (cd "$work/verify" && python3 "$verify" "$work/prior76.apk")
    adb uninstall "$app"; adb install -r "$work/prior76.apk"
    test "$(android_version)" = 1000076
    phase dismiss-seed
    identity76="$(identity)"; test -n "$identity76"
    fresh_phase old-dismiss
    grep -qx 'INSTRUMENTATION_RESULT: dismiss_result=OPAQUE_BASELINE_PHOTO_VIDEO_UP_DOWN; ORIGINAL_BYTES' "$work/old-dismiss.log"
    test "$(identity)" = "$identity76"
    adb install -r "$candidate"
    test "$(identity)" = "$identity76"
    test "$(android_version)" = "$newver"
    fresh_phase candidate-dismiss
    grep -qx 'INSTRUMENTATION_RESULT: dismiss_result=LIVE_GRID_PHOTO_VIDEO_UP_DOWN; CANCEL_BACK; ORIGINAL_BYTES' "$work/candidate-dismiss.log"
    test "$(identity)" = "$identity76"
    mkdir -p "$GITHUB_WORKSPACE/gallery-dismiss-evidence"
    adb pull /sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/dismiss/. "$GITHUB_WORKSPACE/gallery-dismiss-evidence/"
    test "$(find "$GITHUB_WORKSPACE/gallery-dismiss-evidence" -name '*-drag-held.png' -type f | wc -l)" = 8
    echo "VERIFIED .76 -> $newver signed same-install reveal: actual old/new held frames, photo/video up/down, short cancel, Back, original bytes and unchanged UID/firstInstallTime"
  fi
fi
