#!/usr/bin/env bash
set -Eeuo pipefail
[[ "$#" -eq 4 || "$#" -eq 5 ]]
root="$(cd "$(dirname "$0")" && pwd)"
bash "$root/current-theme-fixture.sh"
if [[ "${5:-both}" = 75-only ]]; then
  export GALLERY_EXPECTED_VERSION_CODE="$2"
  out="${RUNNER_TEMP:?}/gallery-current-signed-proof.log"
  bash "$root/current-theme-upgrade.sh" "$1" "$3" "$4" 75-only | tee "$out"
  grep -F "VERIFIED_CURRENT_OWNER_UPGRADE_75_TO_$2:" "$out"
  grep -F 'INSTRUMENTATION_RESULT: current_viewer_back=one physical Back closed actual details window' "$out"
  echo "EXACT_75_UPGRADE_BACK_RECEIPT_CONFIRMED $2"
else
  bash "$root/run-current-proof.sh" "$@"
fi
