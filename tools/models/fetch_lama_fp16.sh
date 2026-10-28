#!/usr/bin/env bash
# Модель умного ластика для приложения: Big-LaMa (Apache-2.0) с весами в float16 при расчёте в float32
# (tools/models/fp16_weights.py из lama_fp32.onnx, проверка tools/segment/fp16_check.py). Файл — в служебном выпуске
# репозитория (tools/models/lama_fp16.release), нужен GH_TOKEN; проверка SHA-256. Приложение в сеть не обращается.
set -euo pipefail

TAG="$(tr -d ' \n' < tools/models/lama_fp16.release)"
EXPECTED="$(tr -d ' \n' < tools/models/lama_fp16.sha256)"
DEST="app/src/main/assets/models/lama_fp16.onnx"
mkdir -p "$(dirname "$DEST")"
rm -f app/src/main/assets/models/lama_fp32.onnx
if [ ! -s "$DEST" ] || [ "$(sha256sum "$DEST" | cut -d' ' -f1)" != "$EXPECTED" ]; then
  gh release download "$TAG" --repo "${GITHUB_REPOSITORY:-georg1995105-hash/android-gallery}" \
    --pattern 'lama_fp16.onnx' --dir "$(dirname "$DEST")" --clobber
fi
ACTUAL="$(sha256sum "$DEST" | cut -d' ' -f1)"
echo "lama_fp16.onnx: $(stat -c %s "$DEST") bytes, sha256 $ACTUAL ($TAG)"
if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "::error::SHA-256 модели LaMa не совпадает с tools/models/lama_fp16.sha256"
  rm -f "$DEST"
  exit 1
fi
