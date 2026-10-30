# Модель умного ластика

| | |
|---|---|
| Модель | Big-LaMa (Suvorov et al., «Resolution-robust Large Mask Inpainting with Fourier Convolutions», WACV 2022) |
| Файл | `lama_fp32.onnx` из [Carve/LaMa-ONNX](https://huggingface.co/Carve/LaMa-ONNX), ревизия в `lama_fp32.revision` |
| Лицензия | Apache-2.0 (оригинальный код и веса LaMa — Apache-2.0; карточка Carve/LaMa-ONNX — apache-2.0) |
| Размер | 208 044 816 байт, SHA-256 в `lama_fp32.sha256` |
| Вход | `image` float [1,3,512,512] в 0..1, `mask` float [1,1,512,512] (1 — удалить) |
| Движок | ONNX Runtime Android 1.31.0 (MIT), CPU |

Почему эта модель — см. `tools/inpaint-eval` (сравнение с MI-GAN, OpenCV-LaMa и int8-квантованием на одном конвейере).

Модель скачивается только при сборке (`fetch_lama.sh`, проверка SHA-256) и кладётся в APK без сжатия.
LaMa работает на телефоне без сети. Единственная сетевая функция — необязательный облачный ластик FLUX Erase
(режим «Облако» с ключом владельца, см. `app/data/inpaint/CloudEraser.kt`).

# Модель автовыделения объекта

| | |
|---|---|
| Модель | SAM 2.1 hiera small (Ravi et al., «SAM 2: Segment Anything in Images and Videos», 2024) |
| Исходники и веса | [facebookresearch/sam2](https://github.com/facebookresearch/sam2), `sam2.1_hiera_small.pt` (dl.fbaipublicfiles.com, sha256 — в журнале экспорта) |
| Лицензия | Apache-2.0 |
| Файлы | `sam2_small_encoder.onnx`, `sam2_small_decoder.onnx`; SHA-256 в `sam2.sha256`, выпуск-хранилище в `sam2.release` |
| Экспорт | `tools/segment/export_sam2.py` в `.github/workflows/segment-eval.yml` (флаг `publish_sam2`) |
| Вход | кодировщик: `image` float [1,3,1024,1024] RGB 0..255, кадр растянут до 1024×1024 (нормализация внутри) → `image_embed`, `high_res_feats_0`, `high_res_feats_1`; декодер — координаты в пикселях кадра, 4 маски (0 — для рамки мазка, 1–3 — варианты для касания) |
| Движок | ONNX Runtime Android (тот же, что у LaMa), CPU |

Почему SAM 2.1 small, а не MobileSAM: на 840 касаниях по фото COCO val2017 (`tools/segment/coco_bench.py`)
выделение вылезает за объект в 6–7 % касаний против 13,5–22 % у MobileSAM при той же доле точных (44 %).

Кодировщик считается один раз на кадр, декодер — на каждый мазок или касание. Модели скачиваются только при
сборке (`fetch_sam.sh`, проверка SHA-256, нужен `GH_TOKEN`) и кладутся в APK без сжатия.
