"""
Проверка: веса в float16 (tools/models/fp16_weights.py) не меняют результат ластика.

1. LaMa: те же фото и маски, что строит приложение (касания по объектам), + случайные пятна на 40 фото COCO —
   разница результата float32 и float16-весов в пикселях (среднее и максимум по дыре, доля пикселей с разницей
   больше 2 и 8 из 255), PSNR.
2. SAM 2.1: 300 касаний по фото COCO — совпадение выбранного варианта, IoU масок float32/float16 между собой и
   точность обеих против разметки COCO.

Запуск: python fp16_check.py <lama32> <lama16> <sam2 каталог32> <sam2 каталог16> <instances_val2017.json> <кэш фото> <выход>
"""
import json
import os
import sys

import numpy as np
from PIL import Image

import coco_bench as cb
import segment_eval as ev
from compare_segmenters import Sam2Segmenter


def diff_stats(a, b, hole):
    d = np.abs(a.astype(np.float32) - b.astype(np.float32)).max(axis=2)[hole]
    mse = float((d ** 2).mean()) if d.size else 0.0
    return {"mean": float(d.mean()), "max": float(d.max()), "gt2": float((d > 2).mean()), "gt8": float((d > 8).mean()),
            "psnr": 99.0 if mse == 0 else float(10 * np.log10(255 ** 2 / mse))}


def summarize(rows):
    keys = rows[0].keys()
    return {k: round(float(np.mean([r[k] for r in rows])), 4) for k in keys} | {
        "max_of_max": round(float(max(r["max"] for r in rows)), 1), "cases": len(rows)}


def sam(d):
    return Sam2Segmenter(os.path.join(d, "sam2_encoder.onnx"), os.path.join(d, "sam2_decoder.onnx"))


def main(lama32, lama16, sam32, sam16, ann, cache, out):
    os.makedirs(out, exist_ok=True)
    os.makedirs(cache, exist_ok=True)
    l32, l16 = ev.session(lama32), ev.session(lama16)
    s32, s16 = sam(sam32), sam(sam16)
    report = {}

    rows = []
    for case, taps in ev.PHOTO_TAPS.items():
        photo = np.asarray(Image.open(os.path.join(ev.IMAGES, case + ".png")).convert("RGB")).copy()
        h, w = photo.shape[:2]
        e = s32.embed(photo)
        for name, pt in taps.items():
            user = ev.stroke_mask(h, w, [pt], 24)
            m, _ = ev.choose(ev.tap_candidates(s32, e, pt, user), "larger")
            mask = ev.removal_mask(user, m if m.any() else user, h, w)
            a, _ = ev.lama_remove(l32, photo, mask, clean_zone=48)
            b, _ = ev.lama_remove(l16, photo, mask, clean_zone=48)
            rows.append(diff_stats(a, b, mask))
            if case == "coffee" and name == "cup":
                Image.fromarray(np.concatenate([a, b, np.clip(np.abs(a.astype(int) - b.astype(int)) * 20, 0, 255).astype(np.uint8)], 1)).save(
                    os.path.join(out, "fp16_lama_coffee_cup.png"))
    report["lama_photos"] = summarize(rows)

    coco = cb.load(ann)
    anns = cb.pick_instances(coco, limit=150, per_cat=3)
    rng = np.random.default_rng(7)
    rows = []
    for a in anns[:40]:
        img = cb.image(coco, a["image_id"], cache)
        h, w = img.shape[:2]
        mask = np.zeros((h, w), bool)
        for _ in range(3):
            cy, cx = rng.integers(h // 6, h - h // 6), rng.integers(w // 6, w - w // 6)
            r = rng.integers(min(h, w) // 20, min(h, w) // 7)
            yy, xx = np.ogrid[:h, :w]
            mask |= (yy - cy) ** 2 + (xx - cx) ** 2 <= r * r
        x, _ = ev.lama_remove(l32, img, mask)
        y, _ = ev.lama_remove(l16, img, mask)
        rows.append(diff_stats(x, y, mask))
    report["lama_coco_blobs"] = summarize(rows)

    same, ious, gt32, gt16 = [], [], [], []
    last = None
    for a in anns:
        img = cb.image(coco, a["image_id"], cache)
        gt = coco.annToMask(a).astype(bool)
        if last != a["image_id"]:
            e32, e16 = s32.embed(img), s16.embed(img)
            last = a["image_id"]
        h, w = gt.shape
        for _, pt in cb.tap_points(gt):
            user = ev.stroke_mask(h, w, [pt], max(12, max(h, w) * 0.03))
            c32 = ev.tap_candidates(s32, e32, pt, user)
            c16 = ev.tap_candidates(s16, e16, pt, user)
            m32, _ = ev.choose(c32, "larger")
            m16, _ = ev.choose(c16, "larger")
            same.append(float(np.array_equal(m32, m16)))
            ious.append(float((m32 & m16).sum() / max(1, (m32 | m16).sum())))
            gt32.append(cb.score(m32, gt)[0])
            gt16.append(cb.score(m16, gt)[0])
    report["sam2_coco"] = {
        "taps": len(ious), "identical_share": round(float(np.mean(same)), 4),
        "iou_32_vs_16_mean": round(float(np.mean(ious)), 4), "iou_32_vs_16_min": round(float(np.min(ious)), 4),
        "share_iou_below_0_95": round(float((np.array(ious) < 0.95).mean()), 4),
        "gt_iou_mean_fp32": round(float(np.mean(gt32)), 4), "gt_iou_mean_fp16": round(float(np.mean(gt16)), 4),
        "gt_exact_fp32": round(float((np.array(gt32) >= 0.8).mean()), 4), "gt_exact_fp16": round(float((np.array(gt16) >= 0.8).mean()), 4),
    }
    sizes = {p: os.path.getsize(p) for p in [lama32, lama16] + [os.path.join(d, f) for d in (sam32, sam16) for f in ("sam2_encoder.onnx", "sam2_decoder.onnx")]}
    report["sizes"] = sizes
    with open(os.path.join(out, "fp16_check.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:8])
