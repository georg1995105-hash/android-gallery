"""
Выбор варианта касания для умного ластика на фото COCO val2017 (те же 840 касаний, что в tools/segment/coco_bench.py):
SAM 2.1 small из приложения, варианты декодера 1–3 → разбор как в приложении → правило выбора. Против точной маски
объекта COCO: IoU, «точно» (IoU ≥ 0,8), «часть» (взято меньше 60 % объекта), «вылезло» (больше 20 % выделения вне
объекта). Правила:
- larger — нынешнее ObjectMask.chooseTap: самый крупный с оценкой не ниже лучшей − 0,05;
- stable:S:A — самый крупный из устойчивых: доля пикселей с логитом > 1 среди логита > −1 не меньше S и оценка
  не ниже A (устойчивая маска — целый предмет с чёткой границей; мусор «полкадра» неустойчив); нет таких — larger.
Картинки COCO не сохраняются — только числа.
Запуск: python select_bench.py <каталог моделей> <instances_val2017.json> <кэш картинок> <выход>
"""
import json
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "segment"))
import coco_bench as cb  # noqa: E402
import segment_eval as ev  # noqa: E402
from compare_segmenters import Sam2Segmenter  # noqa: E402


class Logits(Sam2Segmenter):
    def logits(self, e, pt):
        masks, iou = self.dec.run(None, {
            "image_embed": e["emb"][0], "high_res_feats_0": e["emb"][1], "high_res_feats_1": e["emb"][2],
            "point_coords": np.array([[[pt[0], pt[1]], [0, 0]]], np.float32),
            "point_labels": np.array([[1, -1]], np.float32),
            "orig_im_size": np.array([e["h"], e["w"]], np.float32),
        })
        return masks[0], iou[0].astype(float)


def candidates(seg, e, pt, user):
    """[(маска после разбора, оценка, площадь, устойчивость)] для вариантов 1–3."""
    logits, scores = seg.logits(e, pt)
    out = []
    for i in (1, 2, 3):
        m = ev.postprocess(logits[i] > 0, user)
        lo = ev.postprocess(logits[i] > -1, user)
        hi = logits[i] > 1
        stab = float((hi & lo).sum() / max(1, lo.sum())) if m.any() else 0.0
        out.append((m, float(scores[i]), int(m.sum()), stab))
    return out


def choose(cands, policy):
    ok = [c for c in cands if c[2] > 0]
    if not ok:
        return np.zeros_like(cands[0][0])
    best = max(c[1] for c in ok)
    larger = max((c for c in ok if c[1] >= best - 0.05), key=lambda c: (c[2], c[1]))
    if policy == "larger":
        return larger[0]
    _, s, a = policy.split(":")
    stable = [c for c in ok if c[3] >= float(s) and c[1] >= float(a)]
    if not stable:
        return larger[0]
    return max(stable, key=lambda c: (c[2], c[1]))[0]


def main(models, ann, cache, out):
    os.makedirs(cache, exist_ok=True)
    os.makedirs(out, exist_ok=True)
    coco = cb.load(ann)
    anns = cb.pick_instances(coco)
    seg = Logits(os.path.join(models, "sam2_small_encoder.onnx"), os.path.join(models, "sam2_small_decoder.onnx"))
    policies = ["larger"] + [f"stable:{s}:{a}" for s in ("0.8", "0.85", "0.9", "0.95") for a in ("0.0", "0.2", "0.4", "0.6")]
    rows = {p: [] for p in policies}
    last = None
    for n, a in enumerate(anns):
        img = cb.image(coco, a["image_id"], cache)
        gt = coco.annToMask(a).astype(bool)
        if last != a["image_id"]:
            e = seg.embed(img)
            last = a["image_id"]
        h, w = gt.shape
        for _, pt in cb.tap_points(gt):
            user = ev.stroke_mask(h, w, [pt], max(12, max(h, w) * 0.03))
            cands = candidates(seg, e, pt, user)
            for p in policies:
                rows[p].append(cb.score(choose(cands, p), gt))
        if n % 50 == 0:
            print(n, flush=True)
    summary = {}
    for p, v in rows.items():
        iou, outside, cover, found = np.array(v, dtype=np.float64).T
        summary[p] = {
            "taps": len(v), "iou_mean": round(float(iou.mean()), 3), "iou_median": round(float(np.median(iou)), 3),
            "exact_share": round(float((iou >= 0.8).mean()), 3),
            "part_share": round(float(((cover < 0.6) & (found > 0)).mean()), 3),
            "leak_share": round(float((outside > 0.2).mean()), 3),
            "nothing_share": round(float((found == 0).mean()), 3),
        }
    with open(os.path.join(out, "select_bench.json"), "w") as fp:
        json.dump(summary, fp, ensure_ascii=False, indent=1)
    for p, s in sorted(summary.items(), key=lambda kv: -kv[1]["iou_mean"]):
        print(p, s)


if __name__ == "__main__":
    main(*sys.argv[1:5])
