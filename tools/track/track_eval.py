"""
Выбор трекера для мозаики, которая сама следует за объектом на видео.

Набор: DAVIS 2017 val (480p, 30 видео, ~60 объектов: люди, животные, машины, мотоциклы…) с маской каждого
объекта в каждом кадре. Объект задаётся рамкой на первом кадре, где он есть (как пользователь ставит мозаику);
дальше трекер ведёт рамку сам. Мозаика — рамка трекера с запасом [PAD] с каждой стороны.

Главная мера — «закрыт»: доля кадров, где под мозаикой не меньше 95 % пикселей объекта (лицо или номер не
видно). Ещё: средняя доля закрытого объекта, во сколько раз мозаика больше объекта, кадров в секунду.
Шаг [STEP] > 1 — трекер видит каждый STEP-й кадр, между ними рамка интерполируется (как контрольные точки).

Запуск: python track_eval.py <каталог DAVIS> <каталог моделей> <выход>
"""
import json
import os
import sys
import time

import cv2
import numpy as np
from PIL import Image

PADS = (0.10, 0.20)


def sequences(root):
    with open(os.path.join(root, "ImageSets", "2017", "val.txt")) as fp:
        return [s.strip() for s in fp if s.strip()]


def load(root, seq):
    jpgs = sorted(os.listdir(os.path.join(root, "JPEGImages", "480p", seq)))
    frames = [cv2.imread(os.path.join(root, "JPEGImages", "480p", seq, f)) for f in jpgs]
    masks = [np.array(Image.open(os.path.join(root, "Annotations", "480p", seq, f.replace(".jpg", ".png")))) for f in jpgs]
    return frames, masks


def bbox(m):
    ys, xs = np.nonzero(m)
    return xs.min(), ys.min(), xs.max() + 1, ys.max() + 1


def make(kind, models):
    if kind == "csrt":
        return cv2.TrackerCSRT_create()
    if kind == "kcf":
        return cv2.TrackerKCF_create()
    if kind == "vit":
        p = cv2.TrackerVit_Params()
        p.net = os.path.join(models, "vittrack.onnx")
        return cv2.TrackerVit_create(p)
    if kind == "nano":
        p = cv2.TrackerNano_Params()
        p.backbone = os.path.join(models, "nanotrack_backbone.onnx")
        p.neckhead = os.path.join(models, "nanotrack_head.onnx")
        return cv2.TrackerNano_create(p)
    if kind == "dasiamrpn":
        p = cv2.TrackerDaSiamRPN_Params()
        p.model = os.path.join(models, "dasiamrpn_model.onnx")
        p.kernel_cls1 = os.path.join(models, "dasiamrpn_kernel_cls1.onnx")
        p.kernel_r1 = os.path.join(models, "dasiamrpn_kernel_r1.onnx")
        return cv2.TrackerDaSiamRPN_create(p)
    raise ValueError(kind)


def run(kind, models, frames, first, box, step):
    """Рамки (x0, y0, x1, y1) для кадров first.. ; трекер видит каждый step-й кадр, между ними — интерполяция."""
    n = len(frames)
    out = {first: np.array(box, float)}
    if kind == "static":
        for i in range(first + 1, n):
            out[i] = out[first]
        return out, 0.0
    t = make(kind, models)
    x0, y0, x1, y1 = box
    t.init(frames[first], (int(x0), int(y0), int(x1 - x0), int(y1 - y0)))
    seen = [first]
    spent = 0.0
    last = out[first]
    for i in range(first + step, n, step):
        s = time.perf_counter()
        ok, r = t.update(frames[i])
        spent += time.perf_counter() - s
        if ok:
            last = np.array([r[0], r[1], r[0] + r[2], r[1] + r[3]], float)
        out[i] = last
        seen.append(i)
    if seen[-1] != n - 1:
        out[n - 1] = last
        seen.append(n - 1)
    for a, b in zip(seen, seen[1:]):
        for i in range(a + 1, b):
            k = (i - a) / (b - a)
            out[i] = out[a] + (out[b] - out[a]) * k
    return out, spent / max(1, len(seen) - 1)


def expand(b, pad, w, h):
    bw, bh = b[2] - b[0], b[3] - b[1]
    return (max(0, b[0] - bw * pad), max(0, b[1] - bh * pad), min(w, b[2] + bw * pad), min(h, b[3] + bh * pad))


def score(boxes, masks, oid, first, pad):
    h, w = masks[0].shape
    rows = []
    for i in range(first + 1, len(masks)):
        gt = masks[i] == oid
        area = gt.sum()
        if area < 30:
            continue
        x0, y0, x1, y1 = [int(round(v)) for v in expand(boxes[i], pad, w, h)]
        inside = gt[max(0, y0):max(0, y1), max(0, x0):max(0, x1)].sum()
        gx0, gy0, gx1, gy1 = bbox(gt)
        rows.append((inside / area, max(1, (x1 - x0) * (y1 - y0)) / max(1, (gx1 - gx0) * (gy1 - gy0))))
    return rows


def main(root, models, out):
    os.makedirs(out, exist_ok=True)
    kinds = [k for k in ("static", "kcf", "csrt", "nano", "vit", "dasiamrpn")
             if k in ("static", "kcf", "csrt") or os.path.exists(os.path.join(models, {
                 "nano": "nanotrack_head.onnx", "vit": "vittrack.onnx", "dasiamrpn": "dasiamrpn_model.onnx"}[k]))]
    steps = (1, 3)
    rows = {(k, s, p): [] for k in kinds for s in steps for p in PADS}
    per_obj = {}
    fps = {(k, s): [] for k in kinds for s in steps}
    for seq in sequences(root):
        frames, masks = load(root, seq)
        for oid in [int(v) for v in np.unique(masks[0]) if v != 0]:
            first = next((i for i, m in enumerate(masks) if (m == oid).sum() >= 30), None)
            if first is None:
                continue
            box = bbox(masks[first] == oid)
            for k in kinds:
                for s in steps:
                    try:
                        boxes, sec = run(k, models, frames, first, box, s)
                    except Exception as e:
                        print(seq, oid, k, "error", e, flush=True)
                        continue
                    fps[(k, s)].append(sec)
                    for p in PADS:
                        r = score(boxes, masks, oid, first, p)
                        rows[(k, s, p)] += r
                        if s == 1 and p == PADS[-1] and r:
                            per_obj.setdefault(f"{seq}#{oid}", {})[k] = round(float(np.mean([c >= 0.95 for c, _ in r])), 3)
        print(seq, "done", flush=True)
    report = {}
    for (k, s, p), v in rows.items():
        if not v:
            continue
        arr = np.array(v)
        report[f"{k} step{s} pad{int(p * 100)}"] = {
            "frames": len(v),
            "hidden_share": round(float((arr[:, 0] >= 0.95).mean()), 3),
            "mostly_hidden_share": round(float((arr[:, 0] >= 0.8).mean()), 3),
            "coverage_mean": round(float(arr[:, 0].mean()), 3),
            "size_ratio_median": round(float(np.median(arr[:, 1])), 2),
            "ms_per_frame": round(1000 * float(np.mean(fps[(k, s)])), 1) if fps[(k, s)] else 0,
        }
    report["per_object_hidden_step1_pad20"] = per_obj
    with open(os.path.join(out, "track_eval.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps({k: v for k, v in report.items() if k != "per_object_hidden_step1_pad20"}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:4])
