"""
Сравнение моделей «Улучшить» (повышение разрешения 2× или 4× с восстановлением) на одинаковых снимках.

Для каждого снимка эталоном служит исходник, вход — его копия, уменьшенная в S раз (EVAL_SCALE, 2 или 4), слегка
смазанная и пережатая JPEG (как старое или пересланное фото). Модель повышает разрешение (модели другого масштаба
приводятся к размеру эталона Lanczos). Сохраняются панели увеличенных фрагментов (лица, шерсть, текст, ночь) для визуального сравнения,
PSNR/LPIPS к эталону, число параметров и время на процессоре.

Запуск: python eval.py <каталог моделей> <выход>
"""
import io
import json
import os
import sys
import time

import numpy as np
import torch
from PIL import Image, ImageDraw, ImageFilter, ImageFont

torch.set_num_threads(4)
SCALE = int(os.environ.get("EVAL_SCALE", "2"))


def images():
    from skimage import data
    out = {}
    out["face"] = data.astronaut()
    out["cat"] = data.chelsea()
    out["coffee"] = data.coffee()
    out["rocket"] = data.rocket()
    gray = data.camera()
    out["oldbw"] = np.stack([gray] * 3, -1)
    page = data.page()
    out["page"] = np.stack([page] * 3, -1)
    # Скриншот: мелкий интерфейсный текст и линии.
    shot = Image.new("RGB", (512, 512), (250, 250, 252))
    d = ImageDraw.Draw(shot)
    try:
        f = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 15)
        fb = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 22)
    except OSError:
        f = fb = ImageFont.load_default()
    d.text((20, 18), "Настройки · Settings", font=fb, fill=(20, 20, 30))
    for i, line in enumerate(["Wi-Fi: Home_5G (подключено)", "Bluetooth: выкл.", "Экран: 120 Гц, яркость 64%",
                              "Батарея 87% · 6 ч 12 мин", "Аккаунт: user@example.com", "Версия 14.2.1 (сборка 240930)"]):
        y = 70 + i * 52
        d.rounded_rectangle((16, y - 8, 496, y + 34), 10, fill=(236, 238, 243))
        d.text((30, y), line, font=f, fill=(30, 30, 40))
        d.ellipse((460, y + 2, 482, y + 24), fill=(40, 120, 255) if i % 2 == 0 else (190, 190, 200))
    out["screenshot"] = np.asarray(shot)
    # Ночь: тёмный снимок с шумом.
    night = (data.astronaut().astype(np.float32) * 0.28)
    night += np.random.default_rng(3).normal(0, 4, night.shape)
    out["night"] = np.clip(night, 0, 255).astype(np.uint8)
    return out


def degrade(img, kind):
    """В SCALE раз меньше; ночь — с шумом, старое — сильнее пережато; лёгкий смаз у всех."""
    im = Image.fromarray(img)
    w, h = im.size
    w, h = w // SCALE * SCALE, h // SCALE * SCALE
    im = im.crop((0, 0, w, h))
    gt = np.asarray(im)
    small = im.filter(ImageFilter.GaussianBlur(0.6)).resize((w // SCALE, h // SCALE), Image.BICUBIC)
    q = 30 if kind in ("oldbw", "page") else 55
    buf = io.BytesIO()
    small.save(buf, "JPEG", quality=q)
    lr = np.asarray(Image.open(buf).convert("RGB"))
    return gt, lr


CROPS = {  # (x, y, size) на эталоне — самые трудные места
    "face": [(160, 50, 160), (330, 330, 120)],
    "cat": [(130, 60, 140), (60, 200, 120)],
    "coffee": [(170, 60, 140)],
    "rocket": [(200, 60, 140)],
    "oldbw": [(200, 70, 140), (320, 300, 120)],
    "page": [(20, 20, 160), (180, 70, 120)],
    "screenshot": [(16, 60, 200), (16, 300, 200)],
    "night": [(160, 50, 160)],
}


def load(path):
    import spandrel
    desc = spandrel.ModelLoader().load_from_file(path)
    desc.model.eval()
    return desc


def run(desc, lr):
    x = torch.from_numpy(lr.astype(np.float32) / 255).permute(2, 0, 1)[None]
    with torch.no_grad():
        y = desc(x)
    out = (y[0].permute(1, 2, 0).clamp(0, 1).numpy() * 255).round().astype(np.uint8)
    if desc.scale != SCALE:
        h, w = lr.shape[0] * SCALE, lr.shape[1] * SCALE
        out = np.asarray(Image.fromarray(out).resize((w, h), Image.LANCZOS))
    return out


def psnr(a, b):
    mse = ((a.astype(np.float64) - b.astype(np.float64)) ** 2).mean()
    return 10 * np.log10(255 ** 2 / max(mse, 1e-9))


def main(models_dir, out):
    os.makedirs(out, exist_ok=True)
    import lpips
    metric = lpips.LPIPS(net="alex", verbose=False)

    def lp(a, b):
        t = lambda z: torch.from_numpy(z.astype(np.float32) / 127.5 - 1).permute(2, 0, 1)[None]
        with torch.no_grad():
            return float(metric(t(a), t(b)))

    imgs = images()
    pairs = {k: degrade(v, k) for k, v in imgs.items()}
    files = sorted(f for f in os.listdir(models_dir) if f.endswith((".pth", ".safetensors", ".pt")))
    report = {"models": {}, "images": list(pairs)}
    results = {}
    for f in files:
        name = os.path.splitext(f)[0]
        try:
            desc = load(os.path.join(models_dir, f))
        except Exception as e:
            report["models"][name] = {"error": f"{type(e).__name__}: {str(e)[:200]}"}
            continue
        params = sum(p.numel() for p in desc.model.parameters())
        info = {"arch": desc.architecture.name, "scale": desc.scale, "params_m": round(params / 1e6, 2), "per_image": {}}
        results[name] = {}
        for key, (gt, lr) in pairs.items():
            t = time.perf_counter()
            try:
                sr = run(desc, lr)
            except Exception as e:
                info["per_image"][key] = {"error": str(e)[:200]}
                continue
            ms = (time.perf_counter() - t) * 1000
            sr = sr[:gt.shape[0], :gt.shape[1]]
            results[name][key] = sr
            info["per_image"][key] = {"psnr": round(psnr(sr, gt), 2), "lpips": round(lp(sr, gt), 4), "ms": round(ms),
                                       "input": list(lr.shape[:2])}
        info["mean_lpips"] = round(float(np.mean([v["lpips"] for v in info["per_image"].values() if "lpips" in v])), 4)
        info["mean_psnr"] = round(float(np.mean([v["psnr"] for v in info["per_image"].values() if "psnr" in v])), 2)
        report["models"][name] = info
        print(name, info["arch"], info["params_m"], "M", "LPIPS", info["mean_lpips"], "PSNR", info["mean_psnr"], flush=True)
        del desc
    # Бикубическое увеличение как нижняя граница.
    results["_bicubic"] = {k: np.asarray(Image.fromarray(lr).resize((gt.shape[1], gt.shape[0]), Image.BICUBIC)) for k, (gt, lr) in pairs.items()}
    report["models"]["_bicubic"] = {"mean_lpips": round(float(np.mean([lp(results["_bicubic"][k], pairs[k][0]) for k in pairs])), 4),
                                     "mean_psnr": round(float(np.mean([psnr(results["_bicubic"][k], pairs[k][0]) for k in pairs])), 2)}
    order = ["_bicubic"] + sorted(n for n in results if n != "_bicubic")
    # Панели: строка — фрагмент; столбцы — вход (бикубика), модели, эталон. Увеличение фрагмента ×2 (без сглаживания).
    for key, crops in CROPS.items():
        gt = pairs[key][0]
        for ci, (x, y, s) in enumerate(crops):
            cells = [(n, results[n][key]) for n in order if key in results[n]] + [("_original", gt)]
            tile = s * 2
            panel = Image.new("RGB", (tile * len(cells), tile + 18), (20, 20, 24))
            d = ImageDraw.Draw(panel)
            for k, (n, im) in enumerate(cells):
                crop = Image.fromarray(im[y:y + s, x:x + s]).resize((tile, tile), Image.NEAREST)
                panel.paste(crop, (k * tile, 18))
                d.text((k * tile + 4, 3), n[:38], fill=(230, 230, 230))
            panel.save(os.path.join(out, f"crop_{key}_{ci}.png"))
    with open(os.path.join(out, "report.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps({n: {k: v for k, v in m.items() if k != "per_image"} for n, m in report["models"].items()}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
