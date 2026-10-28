#!/usr/bin/env bash
# Скачивает модель автовыделения объектов (SAM 2.1 small, ONNX, Apache-2.0) в assets приложения и проверяет SHA-256.
# Файлы — в служебном выпуске репозитория (экспорт: .github/workflows/segment-eval.yml), нужен GH_TOKEN.
# Используется только при сборке (CI); приложение в сеть не обращается.
set -euo pipefail

TAG="$(tr -d ' \n' < tools/models/sam2.release)"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

missing=0
while read -r sum name; do
  [ -s "$DEST/$name" ] || missing=1
done < tools/models/sam2.sha256
if [ "$missing" = 1 ]; then
  gh release download "$TAG" --repo "${GITHUB_REPOSITORY:-georg1995105-hash/android-gallery}" \
    --pattern 'sam2_small_*.onnx' --dir "$DEST" --clobber
fi

if ! (cd "$DEST" && sha256sum -c -) < tools/models/sam2.sha256; then
  echo "::error::SHA-256 модели SAM 2.1 не совпадает с tools/models/sam2.sha256"
  while read -r sum name; do rm -f "$DEST/$name"; done < tools/models/sam2.sha256
  exit 1
fi
ls -l "$DEST"/sam2_small_*.onnx

# Трекер мозаики: VitTrack (OpenCV zoo, Apache-2.0), 0,7 МБ — лежит в репозитории (tools/models/vittrack), проверка SHA-256.
VIT_SHA="2990f0b7cd44d92afa48cd97db6de7be113fc1d9594fddb74e2725c10478e91d"
cp tools/models/vittrack/vittrack.onnx "$DEST/vittrack.onnx"
if ! echo "$VIT_SHA  $DEST/vittrack.onnx" | sha256sum -c -; then
  echo "::error::SHA-256 VitTrack не совпадает"
  rm -f "$DEST/vittrack.onnx"
  exit 1
fi
