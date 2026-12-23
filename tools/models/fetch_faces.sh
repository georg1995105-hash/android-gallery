#!/usr/bin/env bash
# Build time only. No Gallery traffic or media. These files are never loaded from
# the network on a phone. Complete upstream licenses are embedded beside the assets.
set -euo pipefail
REV=48b10fa505aeb51fbd127fc60a5c660040e823b7
DEST="$(cd "$(dirname "$0")" && pwd)/../../app/src/main/assets/models"
mkdir -p "$DEST"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
get() {
  local sum="$1" path="$2" url="$3"
  if [[ -f "$DEST/$path" ]] && (cd "$DEST" && printf '%s  %s\n' "$sum" "$path" | sha256sum --status -c -); then return; fi
  curl -fsSL --retry 3 --proto '=https' --proto-redir '=https' --connect-timeout 15 --max-time 180 "$url" -o "$TMP/$path"
  (cd "$TMP" && printf '%s  %s\n' "$sum" "$path" | sha256sum -c -)
  install -m 0644 "$TMP/$path" "$DEST/$path"
}
MODELS="https://media.githubusercontent.com/media/opencv/opencv_zoo/$REV/models"
TEXT="https://raw.githubusercontent.com/opencv/opencv_zoo/$REV/models"
get 8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4 face_yunet.onnx "$MODELS/face_detection_yunet/face_detection_yunet_2023mar.onnx"
get 2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a face_sface_int8.onnx "$MODELS/face_recognition_sface/face_recognition_sface_2021dec_int8.onnx"
get c83b8120c50ccbd4c4f96edf53141bdd566ebb8f8e9227e415326aa1b1aba958 face_yunet_LICENSE.txt "$TEXT/face_detection_yunet/LICENSE"
get cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30 face_sface_LICENSE.txt "$TEXT/face_recognition_sface/LICENSE"

