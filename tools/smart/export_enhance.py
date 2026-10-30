"""
Экспорт модели «Улучшить» (2× или 4×, по самой модели) в ONNX для телефона. 2×: 2xNomosUni_span_multijpg_ldl (Phhofm, SPAN, 2,2 млн параметров,
обучена на фото с JPEG-сжатием) — выбрана по tools/enhance: естественные лица и шерсть, текст без выдуманных букв,
в 16 раз быстрее прежней RealPLKSR (0,5 с против 8,1 с на окно 256×256 на процессоре CI). 4×: 4xNomosUni_span_multijpg
(SPAN, та же скорость) — по tools/enhance (EVAL_SCALE=4) естественнее RealESRGAN general-x4v3 и x4plus, без искажения лиц.

Вход фиксированный: [1,3,T,T] RGB 0..1 → [1,3,S·T,S·T], T = ENHANCE_TILE (по умолчанию 512). Приложение режет фото
на перекрывающиеся окна; крупное окно — меньше перекрытий и быстрее.
Проверки: совпадение ONNX (веса float16, расчёт float32) с PyTorch по PSNR, время окна в ONNX Runtime.

Запуск: python export_enhance.py <модель.pth|.safetensors> <выход>
"""
import json
import os
import sys
import time

import numpy as np
import onnxruntime as ort
import torch
from PIL import Image

TILE = int(os.environ.get("ENHANCE_TILE", "512"))


def main():
    src, out = sys.argv[1:3]
    os.makedirs(os.path.join(out, "publish"), exist_ok=True)
    from spandrel import ModelLoader
    desc = ModelLoader().load_from_file(src)
    scale = desc.scale
    assert scale in (2, 4), scale
    model = desc.model.eval()
    raw = os.path.join(out, f"enhance{scale}_fp32.onnx")
    torch.onnx.export(model, torch.zeros(1, 3, TILE, TILE), raw, input_names=["image"], output_names=["output"],
                      opset_version=17, dynamo=False)
    here = os.path.dirname(os.path.abspath(__file__))
    sys.path.insert(0, os.path.join(here, "..", "models"))
    from fp16_weights import convert
    final = os.path.join(out, "publish", f"enhance_x{scale}.onnx")
    convert(raw, final)

    from skimage import data
    tests = [data.astronaut(), data.chelsea(), data.coffee()]
    so = ort.SessionOptions()
    so.intra_op_num_threads = 4
    sess = ort.InferenceSession(final, so, providers=["CPUExecutionProvider"])
    psnrs, times = [], []
    for img in tests:
        x = np.asarray(Image.fromarray(img).resize((TILE, TILE), Image.BICUBIC), np.float32).transpose(2, 0, 1)[None] / 255.0
        with torch.no_grad():
            ref = model(torch.from_numpy(x)).clamp(0, 1).numpy()
        t0 = time.perf_counter()
        y = np.clip(sess.run(None, {"image": x})[0], 0, 1)
        times.append(time.perf_counter() - t0)
        mse = float(np.mean((ref - y) ** 2))
        psnrs.append(10 * np.log10(1 / max(mse, 1e-12)))
    report = {"source": os.path.basename(src), "scale": scale, "params_m": round(sum(p.numel() for p in model.parameters()) / 1e6, 2),
              "tile": TILE, "onnx_mb": round(os.path.getsize(final) / 1e6, 1),
              "min_psnr_vs_torch": round(min(psnrs), 1), "ms_per_tile": round(1000 * float(np.median(times)))}
    json.dump(report, open(os.path.join(out, f"enhance{scale}_report.json"), "w"), indent=1)
    print("enhance", json.dumps(report), flush=True)
    if min(psnrs) < 40:
        raise SystemExit(f"ONNX output differs from PyTorch: PSNR {min(psnrs):.1f}")


if __name__ == "__main__":
    main()
