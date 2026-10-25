"""
Сравнение моделей удаления объектов (inpainting) для умного ластика.

Запускается на раннере GitHub Actions (там есть доступ к весам). Для каждой модели:
- тот же конвейер, что планируется в приложении: вырезка области вокруг маски с контекстом,
  приведение к 512×512, инференс, обратное масштабирование, мягкое смешивание только по маске;
- время инференса (1 и 4 потока), пиковая память процесса, размер файла модели;
- изображения результатов и сводная таблица в report.md.

Скрипт ничего не публикует наружу, кроме результатов в отдельную ветку репозитория.
"""
import json
import os
import resource
import subprocess
import sys
import time

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
IMAGES = os.path.join(HERE, "images")
SIZE = 512


def load_case(name):
    img_name = name.split("_")[0]
    img = np.array(Image.open(os.path.join(IMAGES, img_name + ".png")).convert("RGB"))
    mask = np.array(Image.open(os.path.join(IMAGES, name + "_mask.png")).convert("L")) > 127
    return img, mask


def crop_box(mask, h, w, context=1.0, min_side=192):
    """Квадратная область вокруг маски с запасом контекста (как в приложении)."""
    ys, xs = np.nonzero(mask)
    y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
    side = int(max(y1 - y0, x1 - x0) * (1 + 2 * context))
    side = max(side, min_side)
    side = min(side, max(h, w))
    cy, cx = (y0 + y1) // 2, (x0 + x1) // 2
    top = int(np.clip(cy - side // 2, 0, max(0, h - side)))
    left = int(np.clip(cx - side // 2, 0, max(0, w - side)))
    return top, left, min(side, h - top), min(side, w - left)


def blend(original, patch, mask, feather_px):
    """Мягкое смешивание: маска расширяется и размывается, вне неё пиксели исходника."""
    m = Image.fromarray((mask * 255).astype(np.uint8))
    m = m.filter(ImageFilter.MaxFilter(3 if feather_px < 3 else int(feather_px) | 1))
    m = m.filter(ImageFilter.GaussianBlur(max(1.0, feather_px / 2)))
    a = np.asarray(m).astype(np.float32)[..., None] / 255.0
    return (original * (1 - a) + patch * a).astype(np.uint8)


class Model:
    def __init__(self, name, path, threads):
        import onnxruntime as ort
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = threads
        opts.inter_op_num_threads = 1
        self.name = name
        self.sess = ort.InferenceSession(path, opts, providers=["CPUExecutionProvider"])
        self.inputs = self.sess.get_inputs()
        self.outputs = self.sess.get_outputs()

    def describe(self):
        return {
            "inputs": [(i.name, i.shape, i.type) for i in self.inputs],
            "outputs": [(o.name, o.shape, o.type) for o in self.outputs],
        }

    def run(self, img512, hole512):
        """img512: uint8 HxWx3, hole512: bool HxW (True — удалить). Возвращает uint8 HxWx3."""
        feeds = {}
        for inp in self.inputs:
            n = inp.name.lower()
            is_mask = "mask" in n
            if inp.type == "tensor(uint8)":
                if is_mask:
                    # MI-GAN: 255 — известная область, 0 — дыра.
                    feeds[inp.name] = np.where(hole512, 0, 255).astype(np.uint8)[None, None]
                else:
                    feeds[inp.name] = img512.transpose(2, 0, 1)[None].copy()
            else:
                if is_mask:
                    feeds[inp.name] = hole512.astype(np.float32)[None, None]
                else:
                    feeds[inp.name] = (img512.astype(np.float32) / 255.0).transpose(2, 0, 1)[None].copy()
        out = self.sess.run(None, feeds)[0][0]
        if out.shape[0] == 3:
            out = out.transpose(1, 2, 0)
        out = out.astype(np.float32)
        if out.max() <= 1.5:
            out = out * 255.0
        return np.clip(out, 0, 255).astype(np.uint8)


def inpaint(model, img, mask):
    h, w = mask.shape
    top, left, ch, cw = crop_box(mask, h, w)
    crop = img[top:top + ch, left:left + cw]
    cm = mask[top:top + ch, left:left + cw]
    # Небольшое расширение маски, чтобы захватить ореол объекта.
    cmi = Image.fromarray((cm * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(5))
    crop512 = np.array(Image.fromarray(crop).resize((SIZE, SIZE), Image.BICUBIC))
    hole512 = np.array(cmi.resize((SIZE, SIZE), Image.NEAREST)) > 127
    t0 = time.perf_counter()
    out512 = model.run(crop512, hole512)
    dt = time.perf_counter() - t0
    patch = np.array(Image.fromarray(out512).resize((cw, ch), Image.BICUBIC))
    feather = max(2.0, max(ch, cw) / SIZE * 3)
    merged = blend(crop, patch, np.asarray(cmi) > 127, feather)
    result = img.copy()
    result[top:top + ch, left:left + cw] = merged
    return result, dt


def child(model_name, path, cases_json, out_dir):
    """Отдельный процесс на модель: честная пиковая память и время."""
    cases = json.loads(cases_json)
    base_rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    report = {"model": model_name}
    m4 = Model(model_name, path, 4)
    report["io"] = m4.describe()
    times4 = []
    for case in cases:
        img, mask = load_case(case)
        res, dt = inpaint(m4, img, mask)
        times4.append(dt)
        Image.fromarray(res).save(os.path.join(out_dir, f"{case}__{model_name}.png"))
    # Повтор для «тёплого» времени.
    img, mask = load_case(cases[0])
    warm4 = [inpaint(m4, img, mask)[1] for _ in range(3)]
    peak_rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    del m4
    m1 = Model(model_name, path, 1)
    warm1 = [inpaint(m1, img, mask)[1] for _ in range(2)]
    report.update({
        "first_run_s": round(times4[0], 3),
        "warm_4threads_s": round(float(np.median(warm4)), 3),
        "warm_1thread_s": round(float(np.median(warm1)), 3),
        "peak_rss_mb": round(peak_rss / 1024, 1),
        "rss_over_baseline_mb": round((peak_rss - base_rss) / 1024, 1),
        "file_mb": round(os.path.getsize(path) / 1e6, 1),
    })
    print(json.dumps(report))


def grid(cases, models, out_dir):
    for case in cases:
        img, mask = load_case(case)
        ov = Image.fromarray(img).convert("RGB")
        red = Image.new("RGB", ov.size, (255, 0, 0))
        ov = Image.composite(Image.blend(ov, red, 0.5), ov, Image.fromarray((mask * 255).astype(np.uint8)))
        tiles = [("original + mask", ov)]
        for m in models:
            p = os.path.join(out_dir, f"{case}__{m}.png")
            if os.path.exists(p):
                tiles.append((m, Image.open(p)))
        w, h = ov.size
        sheet = Image.new("RGB", (w * len(tiles), h + 24), "white")
        d = ImageDraw.Draw(sheet)
        for i, (label, t) in enumerate(tiles):
            sheet.paste(t, (i * w, 24))
            d.text((i * w + 6, 5), label, fill="black")
        sheet.save(os.path.join(out_dir, f"grid_{case}.png"))


def main():
    out_dir = sys.argv[1]
    models = json.loads(sys.argv[2])  # {name: path}
    os.makedirs(out_dir, exist_ok=True)
    cases = sorted(f[:-9] for f in os.listdir(IMAGES) if f.endswith("_mask.png"))
    rows = []
    for name, path in models.items():
        proc = subprocess.run(
            [sys.executable, "-I", __file__, "--child", name, path, json.dumps(cases), out_dir],
            capture_output=True, text=True,
        )
        line = proc.stdout.strip().splitlines()[-1] if proc.stdout.strip() else ""
        try:
            rows.append(json.loads(line))
        except Exception:
            rows.append({"model": name, "error": (proc.stderr or proc.stdout)[-1500:]})
    grid(cases, list(models), out_dir)
    with open(os.path.join(out_dir, "report.md"), "w") as f:
        f.write("| Модель | Файл, МБ | Пик RSS, МБ | Прирост RSS, МБ | 1-й запуск, с | 4 потока, с | 1 поток, с |\n|---|---|---|---|---|---|---|\n")
        for r in rows:
            if "error" in r:
                f.write(f"| {r['model']} | ошибка | | | | | |\n")
            else:
                f.write(f"| {r['model']} | {r['file_mb']} | {r['peak_rss_mb']} | {r['rss_over_baseline_mb']} | {r['first_run_s']} | {r['warm_4threads_s']} | {r['warm_1thread_s']} |\n")
        f.write("\n```json\n" + json.dumps(rows, ensure_ascii=False, indent=1) + "\n```\n")
    print(open(os.path.join(out_dir, "report.md")).read())


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--child":
        child(*sys.argv[2:6])
    else:
        main()
