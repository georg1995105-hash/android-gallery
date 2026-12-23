#!/usr/bin/env bash
# Gallery smart assets: TinyCLIP vision-only from pinned public MIT weights.
# Read precomputed text-bank metadata from the reviewed repo. Do not fetch any Apple
# MobileCLIP assets, old bank, or old metadata from the legacy service release.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
DEST="$HERE/../../app/src/main/assets/models"
PIN="$HERE/tinyclip"
mkdir -p "$DEST"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

REV=737108a175dc6c043d9e64cf738baa91a272f7cb
SOURCE_SHA=5e9390262b0eb80caec3eb878acc8b77e116570a2d3b8ea4a59d13029d6f3329
VISION_SHA=833f86038f84b2c093a366ef1dc56213c4204d09e3c826437885ac9f578d4549
if ! (cd "$DEST" && printf '%s  %s\n' "$VISION_SHA" clip_image.onnx | sha256sum --status -c -); then
  curl -fsSL --retry 3 --proto '=https' \
    "https://huggingface.co/onnx-community/TinyCLIP-ViT-40M-32-Text-19M-LAION400M-ONNX/resolve/$REV/onnx/model_quantized.onnx" \
    -o "$TMP/combined.onnx"
  printf '%s  %s\n' "$SOURCE_SHA" "$TMP/combined.onnx" | sha256sum -c -
  python3 -m venv "$TMP/venv"
  "$TMP/venv/bin/python" -m pip install --disable-pip-version-check 'onnx==1.22.0'
  "$TMP/venv/bin/python" "$HERE/extract_tinyclip.py" "$TMP/combined.onnx" "$TMP/clip_image.onnx" "$SOURCE_SHA"
  install -m 0644 "$TMP/clip_image.onnx" "$DEST/clip_image.onnx"
fi

for name in concepts.bin concepts.txt smart_meta.json; do
  install -m 0644 "$PIN/$name" "$DEST/$name"
done

TAG="$(tr -d ' \n' < "$HERE/smart.release")"
while read -r sum name; do
  case "$name" in
    ocr_det.onnx|ocr_rec.onnx|ocr_dict.txt|enhance_x2.onnx|enhance_x4.onnx) ;;
    *) echo "::error::Unexpected legacy asset $name"; exit 1 ;;
  esac
  if ! (cd "$DEST" && printf '%s  %s\n' "$sum" "$name" | sha256sum --status -c -); then
    gh release download "$TAG" --repo "${GALLERY_RELEASE_REPO:-georg1995105-hash/android-gallery}" --pattern "$name" --dir "$DEST" --clobber
  fi
done < "$HERE/smart.sha256"
(cd "$DEST" && sha256sum -c -) < "$HERE/smart.sha256"
(cd "$DEST" && sha256sum -c -) < "$PIN/SHA256SUMS"


# Offline-only photo-library face groups; packaged with upstream notices.
bash "$HERE/fetch_faces.sh"
