"""
Доводка слежения мозаики на DAVIS 2017 val (как track_eval.py, мера «закрыт» — ≥ 95 % объекта под мозаикой).

- vit_cv: VitTrack из OpenCV (эталон); vit: перенос tools/track/vit.py (как будет в приложении) — проверка, что
  перенос совпадает (IoU рамок с эталоном); vit_rgb / vit_pil — чувствительность к порядку каналов и уменьшению.
- union K: мозаика кадра — объединение рамок трекера в кадрах i−K..i+K (не отстаёт при быстром движении).
- sam R: раз в R кадров SAM 2.1 small по рамке трекера находит объект; поиск трекера переносится на его рамку.

Запуск: python track_eval2.py <DAVIS> <vittrack.onnx> <каталог SAM 2.1 small> <выход>
"""
import json
import os
import sys
import time

import cv2
import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "segment"))
import track_eval as te  # noqa: E402
from vit import Vit  # noqa: E402

PADS = (0.15, 0.20, 0.30)


def run_vit(make, frames, first, box, sam=None, every=0):
    t = make()
    x0, y0, x1, y1 = box
    rgb = (lambda f: f) if not getattr(t, "rgb", False) else (lambda f: cv2.cvtColor(f, cv2.COLOR_BGR2RGB))
    t.init(rgb(frames[first]), (int(x0), int(y0), int(x1 - x0), int(y1 - y0)))
    out = {first: np.array(box, float)}
    last = out[first]
    spent = 0.0
    for i in range(first + 1, len(frames)):
        s = time.perf_counter()
        ok, r = t.update(rgb(frames[i]))
        spent += time.perf_counter() - s
        if ok:
            last = np.array([r[0], r[1], r[0] + r[2], r[1] + r[3]], float)
        if sam is not None and every and (i - first) % every == 0:
            fixed = refine(sam, frames[i], last)
            if fixed is not None:
                last = fixed
                if hasattr(t, "set_center"):
                    t.set_center((fixed[0] + fixed[2]) / 2, (fixed[1] + fixed[3]) / 2, fixed[2] - fixed[0], fixed[3] - fixed[1])
        out[i] = last
    return out, spent / max(1, len(frames) - first - 1)


def refine(sam, frame, box):
    """Рамка объекта по SAM 2.1 (подсказка — рамка трекера с запасом 10 %); None — маска не похожа на объект."""
    h, w = frame.shape[:2]
    bw, bh = box[2] - box[0], box[3] - box[1]
    x0, y0 = max(0, box[0] - bw * 0.1), max(0, box[1] - bh * 0.1)
    x1, y1 = min(w - 1, box[2] + bw * 0.1), min(h - 1, box[3] + bh * 0.1)
    e = sam.embed(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
    masks, scores, _ = sam.mask_all(e, [(x0, y0, 2), (x1, y1, 3)])
    m = masks[0]
    if m.sum() < 30:
        return None
    ys, xs = np.nonzero(m)
    nb = np.array([xs.min(), ys.min(), xs.max() + 1, ys.max() + 1], float)
    ratio = (nb[2] - nb[0]) * (nb[3] - nb[1]) / max(1.0, bw * bh)
    if not 0.3 <= ratio <= 2.0:
        return None
    return nb


def union(boxes, k):
    keys = sorted(boxes)
    out = {}
    for i in keys:
        win = [boxes[j] for j in range(i - k, i + k + 1) if j in boxes]
        a = np.array(win)
        out[i] = np.array([a[:, 0].min(), a[:, 1].min(), a[:, 2].max(), a[:, 3].max()])
    return out


def iou(a, b):
    ix = max(0, min(a[2], b[2]) - max(a[0], b[0]))
    iy = max(0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    return inter / max(1e-6, (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter)


class CvVit:
    def __init__(self, path):
        p = cv2.TrackerVit_Params()
        p.net = path
        self.t = cv2.TrackerVit_create(p)

    def init(self, f, box):
        self.t.init(f, box)

    def update(self, f):
        return self.t.update(f)


class RgbVit(Vit):
    rgb = True


def main(root, vit_path, sam_dir, out):
    os.makedirs(out, exist_ok=True)
    from compare_segmenters import Sam2Segmenter
    sam = Sam2Segmenter(os.path.join(sam_dir, "sam2_encoder.onnx"), os.path.join(sam_dir, "sam2_decoder.onnx"))
    variants = {
        "vit_cv": (lambda: CvVit(vit_path), 0),
        "vit": (lambda: Vit(vit_path), 0),
        "vit_rgb": (lambda: RgbVit(vit_path), 0),
        "vit_pil": (lambda: Vit(vit_path, resize="pil"), 0),
        "vit+sam12": (lambda: Vit(vit_path), 12),
        "vit+sam6": (lambda: Vit(vit_path), 6),
    }
    rows = {}
    fidelity = []
    ms = {k: [] for k in variants}
    for seq in te.sequences(root):
        frames, masks = te.load(root, seq)
        for oid in [int(v) for v in np.unique(masks[0]) if v != 0]:
            first = next((i for i, m in enumerate(masks) if (m == oid).sum() >= 30), None)
            if first is None:
                continue
            box = te.bbox(masks[first] == oid)
            got = {}
            for name, (make, every) in variants.items():
                boxes, sec = run_vit(make, frames, first, box, sam if every else None, every)
                ms[name].append(sec)
                got[name] = boxes
            fidelity += [iou(got["vit_cv"][i], got["vit"][i]) for i in got["vit"] if i != first]
            for name, boxes in list(got.items()):
                for k in (0, 2, 4):
                    b = boxes if k == 0 else union(boxes, k)
                    for p in PADS:
                        rows.setdefault(f"{name} union{k} pad{int(p * 100)}", []).extend(te.score(b, masks, oid, first, p))
        print(seq, "done", flush=True)
    report = {"port_vs_opencv_box_iou_mean": round(float(np.mean(fidelity)), 4),
              "port_vs_opencv_box_iou_p05": round(float(np.percentile(fidelity, 5)), 4),
              "ms_per_frame": {k: round(1000 * float(np.mean(v)), 1) for k, v in ms.items()}}
    for key, v in rows.items():
        arr = np.array(v)
        report[key] = {"frames": len(v), "hidden_share": round(float((arr[:, 0] >= 0.95).mean()), 3),
                       "mostly_hidden_share": round(float((arr[:, 0] >= 0.8).mean()), 3),
                       "coverage_mean": round(float(arr[:, 0].mean()), 3), "size_ratio_median": round(float(np.median(arr[:, 1])), 2)}
    with open(os.path.join(out, "track_eval2.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:5])
