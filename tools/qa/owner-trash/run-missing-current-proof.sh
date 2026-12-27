#!/usr/bin/env bash
set -Eeuo pipefail
test "$#" -eq 4
root="$(cd "$(dirname "$0")" && pwd)"
bash "$root/current-theme-fixture.sh"
bash "$root/run-current-proof.sh" "$@"
