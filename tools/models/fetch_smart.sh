#!/usr/bin/env bash
# Модели умного поиска и «Улучшить» (CLIP-кодировщик и векторы понятий, PP-OCRv5 det + eslav rec, NomosUni SPAN 2×)
# в assets приложения с проверкой SHA-256. Файлы — в служебном выпуске (экспорт: .github/workflows/smart-models.yml),
# нужен GH_TOKEN. Используется только при сборке (CI); приложение в сеть не обращается.
set -euo pipefail

# Пока модели не опубликованы (нет списка SHA-256), сборка идёт без них: поиск и «Улучшить» скрыты в приложении.
if [ ! -s tools/models/smart.sha256 ]; then
  echo "::warning::tools/models/smart.sha256 нет — сборка без моделей поиска и «Улучшить»"
  exit 0
fi

TAG="$(tr -d ' \n' < tools/models/smart.release)"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

missing=0
while read -r sum name; do
  [ -s "$DEST/$name" ] || missing=1
done < tools/models/smart.sha256
if [ "$missing" = 1 ]; then
  while read -r sum name; do
    gh release download "$TAG" --repo "${GITHUB_REPOSITORY:-georg1995105-hash/android-gallery}" \
      --pattern "$name" --dir "$DEST" --clobber
  done < tools/models/smart.sha256
fi

if ! (cd "$DEST" && sha256sum -c -) < tools/models/smart.sha256; then
  echo "::error::SHA-256 моделей поиска/«Улучшить» не совпадает с tools/models/smart.sha256"
  while read -r sum name; do rm -f "$DEST/$name"; done < tools/models/smart.sha256
  exit 1
fi
