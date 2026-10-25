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
