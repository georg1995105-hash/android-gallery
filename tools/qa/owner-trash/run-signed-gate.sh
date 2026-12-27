#!/usr/bin/env bash
# Explicit fail-closed proof driver. Never rely on emulator-runner's line splitting or shell.
set -Eeuo pipefail
test "$#" -eq 5
candidate="$1"; expected="$2"; current="$3"
[[ "$expected" =~ ^[0-9]+$ ]]
[[ "$current" = true || "$current" = false ]]
export GALLERY_EXPECTED_VERSION_CODE="$expected"
root="$(cd "$(dirname "$0")" && pwd)"
bash "$root/run.sh" "$candidate" | tee "${RUNNER_TEMP:?}/gallery-legacy-signed-proof.log"
grep -F "VERIFIED signed install-over 1000031 -> $expected " "$RUNNER_TEMP/gallery-legacy-signed-proof.log"
if [[ "$current" = true ]]; then
  bash "$root/run-current-proof.sh" "$candidate" "$2" "$4" "$5"
fi
