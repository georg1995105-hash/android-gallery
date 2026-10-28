#!/usr/bin/env bash
# Скачивает модель автовыделения объектов (MobileSAM, ONNX, Apache-2.0) в assets приложения и проверяет SHA-256.
# Файлы — в служебном выпуске репозитория (экспорт: .github/workflows/segment-eval.yml), нужен GH_TOKEN.
# Используется только при сборке (CI); приложение в сеть не обращается.
set -euo pipefail

TAG="$(tr -d ' \n' < tools/models/mobilesam.release)"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

missing=0
while read -r sum name; do
  [ -s "$DEST/$name" ] || missing=1
done < tools/models/mobilesam.sha256
if [ "$missing" = 1 ]; then
  gh release download "$TAG" --repo "${GITHUB_REPOSITORY:-georg1995105-hash/android-gallery}" \
    --pattern 'mobilesam_*.onnx' --dir "$DEST" --clobber
fi

if ! (cd "$DEST" && sha256sum -c -) < tools/models/mobilesam.sha256; then
  echo "::error::SHA-256 модели MobileSAM не совпадает с tools/models/mobilesam.sha256"
  while read -r sum name; do rm -f "$DEST/$name"; done < tools/models/mobilesam.sha256
  exit 1
fi
ls -l "$DEST"/mobilesam_*.onnx
