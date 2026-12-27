#!/usr/bin/env bash
# Reuse the already booted API35 disposable owner gate. Its synthetic producer
# fixture remains installed after the legacy gate. Two separate upgrade trials:
# .69 public stable → exact signed candidate; .75 owner manual → same candidate.
set -Eeuo pipefail
[[ "$#" -eq 3 || "$#" -eq 4 ]]
mode="${4:-both}"
[[ "$mode" = both || "$mode" = 75-only ]]
candidate="$(realpath "$1")"
base69="$(realpath "$2")"
base75="$(realpath "$3")"
app=io.personal.gallery
serial="$(adb get-serialno | tr -d '\r')"
[[ "$serial" == emulator-* && ( "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ) ]]
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test "${GITHUB_ACTIONS:-}" = true
adb shell pm path io.personal.gallery.fixture | grep -q '^package:'
bt="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
expected="${GALLERY_EXPECTED_VERSION_CODE:?missing exact candidate code}"
[[ "$expected" =~ ^[0-9]+$ && "$expected" -gt 1000075 ]]
echo "c5fc422a7b3ffdc0377d78072be373f6eca4f420cb4cfbb92b144de09088f335  $base69" | sha256sum -c -
echo "7d69ed2b801807fcf854ae50260302b65793b42df1c2c7ece2c159f4185a815f  $base75" | sha256sum -c -
for spec in "$base69:1000069" "$base75:1000075" "$candidate:$expected"; do
  apk="${spec%:*}"; ver="${spec##*:}"
  # Use the same exact digest parser as verify_personal_apk.py. A different
  # apksigner presentation/spacing must not hide an error or relax the pin.
  if ! certs=$("$bt/apksigner" verify --verbose --print-certs "$apk" 2>&1); then printf '%s\n' "$certs" >&2; exit 1; fi
  pins=$(printf '%s\n' "$certs" | sed -nE 's/.*certificate SHA-256 digest:[[:space:]]*([[:xdigit:]]{64})[[:space:]]*$/\1/p' | tr '[:upper:]' '[:lower:]' | sort -u)
  if [[ "$pins" != 16c5bf1e6e070eee472e3963239552c23079efe46b7b87d5ea6bd16859f53bcc ]]; then
    printf 'Owner signer verification failed for expected version %s. Parsed pins: %s\n%s\n' "$ver" "$pins" "$certs" >&2; exit 1
  fi
  echo "EXACT_OWNER_CERTIFICATE versionCode=$ver SHA256=$pins"
  badging=$("$bt/aapt2" dump badging "$apk")
  printf '%s\n' "$badging" | sed -n '1p' | grep -F "package: name='$app' versionCode='$ver'" || { printf 'APK identity mismatch %s\n' "$badging" >&2; exit 1; }
done
identity(){
  local listed dump uid first
  listed="$(adb shell cmd package list packages --user 0 -U "$app" | tr -d '\r')"
  uid="$(printf '%s\n' "$listed" | awk -v n="package:$app" '$1 == n && $2 ~ /^uid:[0-9]+$/ {sub(/^uid:/,"",$2); print $2}')"
  dump="$(adb shell dumpsys package "$app" | tr -d '\r')"
  first="$(printf '%s\n' "$dump" | awk '/^[[:space:]]*User [0-9]+:/ {u=($0 ~ /^[[:space:]]*User 0:/)} u && /^[[:space:]]*firstInstallTime=/ {sub(/^[[:space:]]*firstInstallTime=/,""); print}' | sort -u)"
  [[ "$uid" =~ ^[0-9]+$ && "$first" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}[[:space:]][0-9]{2}:[0-9]{2}:[0-9]{2}$ ]]
  printf 'uid=%s\nfirstInstallTime=%s\n' "$uid" "$first"
}
version(){ adb shell dumpsys package "$app" | tr -d '\r' | sed -nE 's/^[[:space:]]*versionCode=([0-9]+).*/\1/p' | sed -n '1p'; }
work="$(mktemp -d)"
trap 'rc=$?; if [[ $rc -ne 0 ]]; then mkdir -p "${GITHUB_WORKSPACE}/gallery-qa-failure/current-upgrades"; cp "$work"/*.log "${GITHUB_WORKSPACE}/gallery-qa-failure/current-upgrades/" 2>/dev/null || :; adb pull /sdcard/Android/data/io.personal.gallery.fixture/files/gallery-proof/. "${GITHUB_WORKSPACE}/gallery-qa-failure/current-upgrades/" >/dev/null 2>&1 || :; fi; rm -rf -- "$work"; exit "$rc"' EXIT
phase(){
  local baseline="$1" phase="$2"
  adb shell am force-stop "$app"
  adb shell am instrument -w -e phase "$phase" -e baseline "$baseline" -e gallery "$app" io.personal.gallery.fixture/.Proof | tr -d '\r' | tee "$work/$baseline-$phase.log"
  grep -qx 'INSTRUMENTATION_CODE: -1' "$work/$baseline-$phase.log"
  grep -qx 'INSTRUMENTATION_RESULT: proof_ok=true' "$work/$baseline-$phase.log"
}
numbers=(69 75)
if [[ "$mode" = 75-only ]]; then numbers=(75); fi
for n in "${numbers[@]}"; do
  [[ "$n" = 69 ]] && base="$base69" || base="$base75"
  # This is between separate trials on our isolated AVD, never within an upgrade
  # and never on the owner's physical device. The separate producer's media stays.
  test "$(adb get-serialno | tr -d '\r')" = "$serial"
  if adb shell pm path "$app" | grep -q 'package:'; then adb uninstall "$app" | grep -q 'Success'; fi
  adb install -r "$base" | grep -q 'Success'
  test "$(version)" = "$((1000000+n))"
  phase "$n" old-mark
  phase "$n" old-theme-prefs
  before="$(identity)"; printf 'CURRENT_BASELINE_%s\n%s\n' "$n" "$before"
  # Here is the actual update-over: no clear/uninstall between baseline and candidate.
  adb install -r "$candidate" | grep -q 'Success'
  test "$(version)" = "$expected"
  test "$(identity)" = "$before"
  phase "$n" candidate-theme-prefs
  phase "$n" candidate-theme-reopen
  phase "$n" candidate-verify
  printf 'VERIFIED_CURRENT_OWNER_UPGRADE_%s_TO_%s: same UID/install time, original photo and favorite, saved preview flag and theme after restart\n' "$n" "$expected"
done
