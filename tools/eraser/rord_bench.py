"""
Умный ластик на настоящих парах «с предметом / без него» — тени, блики, свечение у предмета настоящие (не вклейки):
- RemovalBench (OmniEraser, 70 пар из видео): images/, gt/, masks/;
- OBER test (ObjectClear): parquet с картинкой, чистым фоном и масками.
Путь как в приложении: касание в глубине предмета → SAM 2.1 small (варианты декодера, правило выбора) → маска удаления
(tools/eraser/masks.py) → LaMa 512 (очистка окрестности, зерно). Отдельно — маска набора как идеальный мазок
(проверка только запаса вокруг). Мера — средняя ошибка (0..255) против чистого фото там, где предмет менял кадр
(сам предмет и его тень/отражение/свечение рядом), и в дыре; меньше — лучше. «Призрак» — доля случаев, где
в месте предмета ошибка больше 20.
Картинки наборов не сохраняются, кроме листа сравнения в артефакте запуска.
Запуск: python rord_bench.py <каталог моделей> <выход> [варианты через запятую]
"""
import hashlib
import io
import json
import os
import sys
import time

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "segment"))
sys.path.insert(0, HERE)
import masks as M  # noqa: E402
import segment_eval as ev  # noqa: E402
from select_bench import Logits, candidates, choose  # noqa: E402

MAX_SIDE = 1600
POLICY_NEW = os.environ.get("TAP_POLICY", "stable:0.85:0.2")


def fit(img, mode=Image.BILINEAR):
    k = MAX_SIDE / max(img.size)
    if k < 1:
        img = img.resize((round(img.width * k), round(img.height * k)), mode)
    return img


def removal_bench():
    from huggingface_hub import snapshot_download
    d = snapshot_download("BaiLing/RemovalBench", repo_type="dataset", allow_patterns=["images/*", "gt/*", "masks/*", "README.md"])
    names = sorted(os.listdir(os.path.join(d, "images")), key=lambda n: (len(n), n))
    for n in names:
        stem = os.path.splitext(n)[0]
        def find(sub):
            for ext in (".png", ".jpg", ".jpeg"):
                p = os.path.join(d, sub, stem + ext)
                if os.path.exists(p):
                    return p
            return None
        g, m = find("gt"), find("masks")
        if g and m:
            yield "rb_" + stem, Image.open(os.path.join(d, "images", n)), Image.open(g), Image.open(m)


def ober(limit):
    from huggingface_hub import hf_hub_download
    import pyarrow.parquet as pq
    p = hf_hub_download("sczhou/OBERDataset_ObjectClear", "data/test-00000-of-00001.parquet", repo_type="dataset")
    t = pq.ParquetFile(p)
    print("OBER columns:", t.schema_arrow, flush=True)
    seen = 0
    for batch in t.iter_batches(batch_size=8):
        rows = batch.to_pylist()
        for r in rows:
            imgs = {}
            for k, v in r.items():
                if isinstance(v, dict) and v.get("bytes"):
                    imgs[k] = Image.open(io.BytesIO(v["bytes"]))
            if seen == 0:
                print("OBER first row keys:", {k: (type(v).__name__ if not isinstance(v, dict) else list(v)) for k, v in r.items()}, flush=True)
            key = lambda *words: next((k for k in imgs if any(w in k.lower() for w in words)), None)  # noqa: E731
            gk = key("gt", "target", "clean", "background", "output")
            mk = key("mask")
            ik = next((k for k in imgs if k not in (gk, mk)), None)
            if not (gk and mk and ik):
                print("OBER: не узнаю столбцы", list(imgs), flush=True)
                return
            yield f"ob_{seen}", imgs[ik], imgs[gk], imgs[mk]
            seen += 1
            if seen >= limit:
                return


def prepare(img, gt, mask):
    img = fit(img.convert("RGB"))
    gt = gt.convert("RGB").resize(img.size, Image.BILINEAR)
    m = np.asarray(mask.convert("L").resize(img.size, Image.NEAREST)) > 127
    return np.asarray(img).copy(), np.asarray(gt).copy(), m


def changed_region(img, gt, obj):
    """Где предмет менял кадр: отличие от чистого фото рядом с предметом (сам предмет, тень, отражение, свечение)."""
    diff = np.abs(ndimage.gaussian_filter(img.astype(np.float32), (1.5, 1.5, 0)) -
                  ndimage.gaussian_filter(gt.astype(np.float32), (1.5, 1.5, 0))).max(-1) > 18
    diff = ndimage.binary_opening(diff, iterations=1)
    near = M.dilate(obj, max(8, M.side(obj) * 0.6))
    region = (diff & near) | obj
    lab, _ = ndimage.label(region)
    keep = np.unique(lab[obj])
    return np.isin(lab, keep[keep > 0])


def deepest(m):
    dist = ndimage.distance_transform_edt(m)
    y, x = np.unravel_index(np.argmax(dist), dist.shape)
    return int(x), int(y)


def main(models, out, only=""):
    os.makedirs(out, exist_ok=True)
    seg = Logits(os.path.join(models, "sam2_small_encoder.onnx"), os.path.join(models, "sam2_small_decoder.onnx"))
    lama = ev.session(os.path.join(models, "lama_fp16.onnx"))
    combos = [("larger", v) for v in ("now", "halo8+smooth14", "uni14")]
    combos += [("new", v) for v in M.VARIANTS]
    combos += [("gt", v) for v in ("now", "uni10", "uni14", "smooth14", "halo8+smooth14", "effect+smooth14")]
    if only:
        want = set(only.split(","))
        combos = [c for c in combos if c[1] in want or f"{c[0]}/{c[1]}" in want]
    rows = {f"{p}/{v}": [] for p, v in combos}
    sheet = []
    t0 = time.time()
    cases = list(removal_bench()) + list(ober(int(os.environ.get("OBER_LIMIT", "80"))))
    print("cases", len(cases), flush=True)
    for ci, (name, im, g, mk) in enumerate(cases):
        img, gt, obj = prepare(im, g, mk)
        if obj.sum() < 50:
            continue
        h, w = obj.shape
        effect = changed_region(img, gt, obj)
        e = seg.embed(img)
        pt = deepest(obj)
        user = ev.stroke_mask(h, w, [pt], max(12, max(h, w) * 0.03))
        cands = candidates(seg, e, pt, user)
        sels = {"larger": choose(cands, "larger"), "new": choose(cands, POLICY_NEW), "gt": obj}
        cache = {}
        for p, v in combos:
            sel = sels[p]
            if not sel.any():
                sel = user
            hole = M.VARIANTS[v](sel, img)
            k = hashlib.md5(np.packbits(hole).tobytes()).hexdigest()
            if k not in cache:
                res, _ = ev.lama_remove(lama, img, hole, clean_zone=48, grain=True)
                cache[k] = res
            res = cache[k]
            err = np.abs(res.astype(np.float32) - gt.astype(np.float32)).max(-1)
            area = M.dilate(effect | hole, 3)
            rows[f"{p}/{v}"].append({
                "case": name, "err": float(err[area].mean()), "err_effect": float(err[effect].mean()),
                "covered": float((hole & effect).sum() / max(1, effect.sum())),
                "sel_iou": float((sel & obj).sum() / max(1, (sel | obj).sum())),
            })
            if ci < 24 and (p, v) in (("larger", "now"), ("new", "halo8+smooth14"), ("new", "uni14")):
                ys, xs = np.nonzero(M.dilate(effect, M.side(obj) * 0.6))
                box = (xs.min(), ys.min(), xs.max() + 1, ys.max() + 1)
                t = Image.fromarray(res).crop(box)
                t.thumbnail((256, 256))
                sheet.append((name, f"{p}/{v}", t, Image.fromarray(img).crop(box), Image.fromarray(gt).crop(box)))
        if ci % 10 == 0:
            print(ci, name, round(time.time() - t0), "s", flush=True)
    summary = {}
    for key, v in rows.items():
        if not v:
            continue
        a = lambda f: np.array([r[f] for r in v])  # noqa: E731
        summary[key] = {
            "cases": len(v), "err_mean": round(float(a("err").mean()), 2), "err_median": round(float(np.median(a("err"))), 2),
            "err_effect_mean": round(float(a("err_effect").mean()), 2),
            "ghost_share": round(float((a("err_effect") > 20).mean()), 3),
            "effect_covered_mean": round(float(a("covered").mean()), 3), "sel_iou_mean": round(float(a("sel_iou").mean()), 3),
        }
        for prefix in ("rb_", "ob_"):
            sub = [r for r in v if r["case"].startswith(prefix)]
            if sub:
                summary[key][prefix + "err_mean"] = round(float(np.mean([r["err"] for r in sub])), 2)
    # Попарно с нынешним приложением: в скольких случаях лучше / хуже больше чем на 1.
    base = {r["case"]: r["err"] for r in rows.get("larger/now", [])}
    for key, v in rows.items():
        if key in summary and base:
            d = [r["err"] - base[r["case"]] for r in v if r["case"] in base]
            summary[key]["better_than_app"] = int(sum(x < -1 for x in d))
            summary[key]["worse_than_app"] = int(sum(x > 1 for x in d))
    with open(os.path.join(out, "removal_bench.json"), "w") as fp:
        json.dump({"policy_new": POLICY_NEW, "summary": summary, "rows": rows}, fp, ensure_ascii=False, indent=1)
    for key, s in sorted(summary.items(), key=lambda kv: kv[1]["err_mean"]):
        print(key, s)
    if sheet:
        W = Image.new("RGB", (256 * 3, 256 * len(sheet)))
        for i, (n, k, r, a, b) in enumerate(sheet):
            for j, t in enumerate((a, r, b)):
                t = t.copy()
                t.thumbnail((256, 256))
                W.paste(t, (j * 256, i * 256))
            ImageDraw.Draw(W).text((260, i * 256 + 4), f"{n} {k}", fill=(255, 255, 0))
        W.save(os.path.join(out, "sheet.jpg"), quality=85)


if __name__ == "__main__":
    main(*sys.argv[1:4])
