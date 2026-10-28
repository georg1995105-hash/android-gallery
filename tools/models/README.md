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
Приложение не обращается к сети.

# Модель автовыделения объекта

| | |
|---|---|
| Модель | MobileSAM (Zhang et al., «Faster Segment Anything: Towards Lightweight SAM for Mobile Applications», 2023) |
| Исходники и веса | [ChaoningZhang/MobileSAM](https://github.com/ChaoningZhang/MobileSAM), коммит `f706ad9`, `weights/mobile_sam.pt` sha256 `6dbb9052…6c2f` |
| Лицензия | Apache-2.0 |
| Файлы | `mobilesam_encoder.onnx`, `mobilesam_decoder.onnx`; SHA-256 в `mobilesam.sha256`, выпуск-хранилище в `mobilesam.release` |
| Экспорт | `tools/segment/export_mobilesam.py` в `.github/workflows/segment-eval.yml` (там же проверка качества) |
| Вход | кодировщик: `image` float [1,3,1024,1024] RGB 0..255 (вписано в 1024, остаток — средний цвет SAM); декодер — стандартный SamOnnxModel со всеми четырьмя масками (выпуск `models-mobilesam-2`; 0 — для рамки мазка, 1–3 — варианты для касания) |
| Движок | ONNX Runtime Android (тот же, что у LaMa), CPU |

Кодировщик считается один раз на кадр, декодер — на каждый мазок или касание. Модели скачиваются только при
сборке (`fetch_sam.sh`, проверка SHA-256, нужен `GH_TOKEN`) и кладутся в APK без сжатия.
