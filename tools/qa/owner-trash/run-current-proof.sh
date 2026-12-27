#!/usr/bin/env bash
set -Eeuo pipefail
test "$#" -eq 4
candidate="$1"; expected="$2"; stable="$3"; manual="$4"
[[ "$expected" =~ ^[0-9]+$ && "$expected" -gt 1000075 ]]
export GALLERY_EXPECTED_VERSION_CODE="$expected"
root="$(cd "$(dirname "$0")" && pwd)"
out="${RUNNER_TEMP:?}/gallery-current-signed-proof.log"
bash "$root/current-theme-upgrade.sh" "$candidate" "$stable" "$manual" | tee "$out"
grep -F "VERIFIED_CURRENT_OWNER_UPGRADE_69_TO_$expected:" "$out"
grep -F "VERIFIED_CURRENT_OWNER_UPGRADE_75_TO_$expected:" "$out"
grep -F 'INSTRUMENTATION_RESULT: current_viewer_back=one physical Back closed actual details window' "$out"
echo "REQUIRED_CURRENT_UPGRADE_RECEIPTS_CONFIRMED $expected"
