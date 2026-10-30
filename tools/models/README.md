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

# Модели умного поиска и «Улучшить»

Служебный выпуск `models-smart-1` (экспорт и проверка — `tools/smart`, `.github/workflows/smart-models.yml`),
SHA-256 в `smart.sha256`, скачиваются при сборке `fetch_smart.sh`. Всё работает на телефоне без сети.

| Файл | Модель | Лицензия | Размер |
|---|---|---|---|
| `clip_image.onnx` | MobileCLIP2-S0 (Apple, open_clip `dfndr2b`), кодировщик изображения, веса float16 | Apple ML Research Model License (личное использование) | 23 МБ |
| `concepts.bin`, `concepts.txt` | Векторы 188 понятий словаря `tools/smart/concepts.tsv` (8 шаблонов подсказок) | — | 0,2 МБ |
| `ocr_det.onnx` | PP-OCRv5 mobile det (PaddlePaddle) | Apache-2.0 | 4,8 МБ |
| `ocr_rec.onnx`, `ocr_dict.txt` | eslav PP-OCRv5 mobile rec: русский, украинский, белорусский, английский | Apache-2.0 | 7,9 МБ |
| `enhance_x4.onnx` | 4xNomosUni_span_multijpg (Phhofm, SPAN, обучена на фото с JPEG), окно 512 → 2048, веса float16 | CC-BY-4.0 (автор Philip Hofmann) | ~0,8 МБ |
| `enhance_x2.onnx` | 2xNomosUni_span_multijpg_ldl (Phhofm, SPAN, обучена на фото с JPEG), окно 512 → 1024, веса float16 | CC-BY-4.0 (автор Philip Hofmann) | 0,8 МБ |

Почему эти модели (30.10.2026):
- Поиск: на 1500 фото COCO (правило «понятие среди 2 лучших, вероятность ≥ 0,2») MobileCLIP2-S0 — точность 0,878,
  полнота 0,537, 38 мс на снимок; MobileCLIP-S1 0,862/0,573, 72 мс; MobileCLIP2-S2 0,856/0,600, 106 мс; MobileCLIP-S2
  0,854/0,612, 109 мс. Выбран S0: та же точность, втрое быстрее индексация, вчетверо меньше.
- OCR: на 10 русских надписях (фото, документ, разные шрифты, смаз, JPEG 70) доля ошибочных символов 0,9 %, 160 мс.
- «Улучшить» (выпуск `models-smart-2`): на телефоне прежняя RealPLKSR обрабатывала фото до 5 минут — недопустимо.
  Сравнение быстрых фото-моделей 2× (`enhance-eval.yml`, время окна 256 на процессоре CI, LPIPS к оригиналу):
  RealPLKSR 8126 мс (лицо 0,114, кот 0,188); RealESRGAN x2plus 3588 мс; NomosUni Compact 677 мс (лицо 0,097,
  кот 0,213); **NomosUni SPAN ldl 496 мс** (лицо 0,105, кот 0,188, скриншот 0,099); аниме-модели HFA2k — мазки,
  отклонены. Выбрана SPAN: в 16 раз быстрее при том же качестве шерсти и лучшем лице, без выдуманных букв.
  4× (выпуск `models-smart-3`, `EVAL_SCALE=4`, вход в 4 раза меньше, смазан и пережат JPEG 55; LPIPS / мс на 128×128):
  RealESRGAN x4plus 0,242 / 2523 мс (резче, но искажает лицо, в 30 раз медленнее); realesr-general-x4v3 0,343 / 143 мс
  («замыливает»); **4xNomosUni_span_multijpg 0,351 / 80 мс** (естественные лицо и глаз кота, JPEG-блоки убраны);
  4xNomos2_hq_mosr 0,452 — полосы. Выбрана SPAN.
  Ранее (13 моделей, `tools/enhance`): HAT и SwinIR-L немного лучше по LPIPS, но в 7–15 раз медленнее RealPLKSR. Все GAN-модели придумывают буквы в нечитаемом тексте, поэтому строки
  текста (детектор OCR) берутся из точного увеличения.
