#!/usr/bin/env bash
# Скачивает модель умного ластика (Big-LaMa, ONNX fp32, Apache-2.0) в assets приложения и проверяет SHA-256.
# Используется только при сборке (CI); приложение в сеть не обращается.
set -euo pipefail

REPO="Carve/LaMa-ONNX"
REV="$(tr -d ' \n' < tools/models/lama_fp32.revision)"
EXPECTED="$(tr -d ' \n' < tools/models/lama_fp32.sha256)"
DEST="app/src/main/assets/models/lama_fp32.onnx"

mkdir -p "$(dirname "$DEST")"
if [ ! -s "$DEST" ]; then
  curl -fL --retry 4 --retry-delay 5 -o "$DEST.part" "https://huggingface.co/$REPO/resolve/$REV/lama_fp32.onnx"
  mv "$DEST.part" "$DEST"
fi

ACTUAL="$(sha256sum "$DEST" | cut -d' ' -f1)"
echo "lama_fp32.onnx: $(stat -c %s "$DEST") bytes, sha256 $ACTUAL (revision $REV)"
if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "::error::SHA-256 модели не совпадает с tools/models/lama_fp32.sha256"
  rm -f "$DEST"
  exit 1
fi
