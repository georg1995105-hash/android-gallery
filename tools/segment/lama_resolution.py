"""
Можно ли запускать текущую LaMa (Carve/LaMa-ONNX, вход 512×512) на большем входе и даёт ли это чёткость.

1. Копия модели с размерами входа image/mask, заменёнными на символьные; запуск на 512, 768 и 1024.
2. Реальные фото с известной правдой: в кадре вырезается большая дыра (без объекта — правда = исходник),
   область вокруг неё обрабатывается на разных входах; ошибка и «чёткость» (энергия мелких деталей) в дыре
   против исходника. Картинки — для глазной проверки.

Запуск: python lama_resolution.py <lama_fp32.onnx> <каталог результата>
"""
import json
import os
import sys
import time

import numpy as np
import onnx

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from PIL import Image
from scipy import ndimage

HERE = os.path.dirname(os.path.abspath(__file__))
IMAGES = os.path.join(HERE, "..", "inpaint-eval", "images")


def dynamic_copy(src, dst):
    m = onnx.load(src)
    for inp in m.graph.input:
        dims = inp.type.tensor_type.shape.dim
        if len(dims) == 4:
            dims[2].ClearField("dim_value")
            dims[2].dim_param = "height"
            dims[3].ClearField("dim_value")
            dims[3].dim_param = "width"
    for out in m.graph.output:
        dims = out.type.tensor_type.shape.dim
        if len(dims) == 4:
            dims[2].ClearField("dim_value")
            dims[2].dim_param = "height"
            dims[3].ClearField("dim_value")
            dims[3].dim_param = "width"
    del m.graph.value_info[:]
    onnx.save(m, dst)


def session(path):
    import onnxruntime as ort
    o = ort.SessionOptions()
    o.intra_op_num_threads = 4
    return ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])


def run(sess, crop, hole, side):
    x = np.asarray(Image.fromarray(crop).resize((side, side), Image.BILINEAR), np.float32) / 255
    m = np.asarray(Image.fromarray((hole * 255).astype(np.uint8)).resize((side, side), Image.NEAREST)) > 127
    names = [i.name for i in sess.get_inputs()]
    mname = next(n for n in names if "mask" in n.lower())
    iname = next(n for n in names if n != mname)
    t = time.perf_counter()
    out = sess.run(None, {iname: x.transpose(2, 0, 1)[None].copy(), mname: m.astype(np.float32)[None, None]})[0][0]
    ms = (time.perf_counter() - t) * 1000
    out = out.transpose(1, 2, 0)
    if out.max() <= 1.5:
        out = out * 255
    ch, cw = hole.shape
    patch = np.asarray(Image.fromarray(np.clip(out, 0, 255).astype(np.uint8)).resize((cw, ch), Image.BICUBIC), np.float32)
    res = crop.astype(np.float32).copy()
    res[hole] = patch[hole]
    return res, ms


def detail(img, mask):
    """Энергия мелких деталей (лапласиан яркости) в маске."""
    g = img.astype(np.float32).mean(-1)
    lap = ndimage.laplace(ndimage.gaussian_filter(g, 0.7))
    return float(np.abs(lap)[mask].mean())


def main(lama, out):
    os.makedirs(out, exist_ok=True)
    dyn = os.path.join(out, "lama_dynamic.onnx")
    dynamic_copy(lama, dyn)
    report = {"sizes": {}, "cases": []}
    try:
        sess = session(dyn)
        for side in (512,):
            z = np.zeros((side, side, 3), np.uint8)
            hole = np.zeros((side, side), bool)
            hole[side // 3:side // 2, side // 3:side // 2] = True
            _, ms = run(sess, z, hole, side)
            report["sizes"][side] = round(ms)
    except Exception as e:  # модель не принимает другой размер — это и есть ответ
        report["error"] = f"{type(e).__name__}: {str(e)[:400]}"
        print(json.dumps(report, ensure_ascii=False, indent=1))
        with open(os.path.join(out, "lama_resolution.json"), "w") as fp:
            json.dump(report, fp, ensure_ascii=False, indent=1)
        return
    # Большие дыры на фото: 4 случая, исходник увеличен ×2, чтобы область была крупнее входа модели.
    cases = [("astronaut", (300, 120, 470, 420)), ("coffee", (420, 60, 560, 340)), ("chelsea", (20, 30, 140, 200)),
             ("rocket", (520, 40, 640, 400))]
    for name, (x0, y0, x1, y1) in cases:
        photo = Image.open(os.path.join(IMAGES, name + ".png")).convert("RGB")
        photo = np.asarray(photo.resize((photo.width * 2, photo.height * 2), Image.BICUBIC))
        x0, y0, x1, y1 = [v * 2 for v in (x0, y0, x1, y1)]
        hole = np.zeros(photo.shape[:2], bool)
        hole[y0:y1, x0:x1] = True
        hs = max(y1 - y0, x1 - x0)
        side = min(max(hs * 3, 256), max(photo.shape[:2]))
        cy, cx = (y0 + y1) // 2, (x0 + x1) // 2
        top = int(np.clip(cy - side // 2, 0, max(0, photo.shape[0] - side)))
        left = int(np.clip(cx - side // 2, 0, max(0, photo.shape[1] - side)))
        crop = photo[top:top + side, left:left + side]
        ch = hole[top:top + crop.shape[0], left:left + crop.shape[1]]
        row = {"case": name, "region_px": int(max(crop.shape[:2])), "detail_truth": round(detail(crop, ch), 2)}
        import segment_eval as ev
        res, _ = run(sess, crop, ch, 512)
        g = ev.add_grain(res.astype(np.uint8), crop, ch)
        row["err_512_grain"] = round(float(np.abs(g.astype(np.float32) - crop.astype(np.float32))[ch].mean()), 2)
        row["detail_512_grain"] = round(detail(g, ch), 2)
        Image.fromarray(g).save(os.path.join(out, f"hires_{name}_512_grain.png"))
        for s in (512,):
            res, ms = run(sess, crop, ch, s)
            row[f"err_{s}"] = round(float(np.abs(res - crop.astype(np.float32))[ch].mean()), 2)
            row[f"detail_{s}"] = round(detail(res, ch), 2)
            row[f"ms_{s}"] = round(ms)
            Image.fromarray(res.astype(np.uint8)).save(os.path.join(out, f"hires_{name}_{s}.png"))
        report["cases"].append(row)
    os.remove(dyn)
    with open(os.path.join(out, "lama_resolution.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:3])
