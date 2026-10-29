"""
Мозаика по «умному» видеотрекеру с памятью (семейство SAM 2: EdgeTAM, SAM 2.1) на том же DAVIS 2017 val со склейками,
что и код приложения (tools/track/jvm/src/FollowEval.kt): кадры 640 px по ширине, 24 к/с; «склейка» — середина видео
заменена 42 кадрами чужого видео (объекта нет), затем объект возвращается. Подсказка — рамка объекта с запасом 10 %
(как ставит пользователь). Мозаика — рамка маски трекера ×1,2, объединение рамок ±160 мс (как в приложении); нет маски
(модель говорит «объекта нет») — мозаики нет. Меры те же: закрыт (≥ 95 % объекта под мозаикой), лишняя мозаика,
раздута (> 0,5 кадра), возврат.

Запуск: PYTHONPATH=<исходники модели> python tam_eval.py <DAVIS> <config> <checkpoint> <имя> <выход> [последовательностей]
"""
import json
import os
import shutil
import sys
import tempfile
import time

import numpy as np
import torch
from PIL import Image

SIDE = 640
FPS = 24.0
UNION = 3  # кадров: ±160 мс при 24 к/с


def load(root, name):
    d = os.path.join(root, "JPEGImages/480p", name)
    files = sorted(f for f in os.listdir(d) if f.endswith(".jpg"))
    frames, masks = [], []
    for f in files:
        im = Image.open(os.path.join(d, f)).convert("RGB")
        h = int(im.height * SIDE / im.width)
        frames.append(im.resize((SIDE, h), Image.BILINEAR))
        m = Image.open(os.path.join(root, "Annotations/480p", name, f.replace(".jpg", ".png")))
        masks.append(np.asarray(m.resize((SIDE, h), Image.NEAREST)))
    return frames, masks


def bbox(m):
    ys, xs = np.nonzero(m)
    if len(xs) == 0:
        return None
    return np.array([xs.min(), ys.min(), xs.max() + 1, ys.max() + 1], np.float32)


def scaled(b, k=1.2):
    cx, cy = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
    hw, hh = (b[2] - b[0]) * k / 2, (b[3] - b[1]) * k / 2
    return np.array([cx - hw, cy - hh, cx + hw, cy + hh], np.float32)


class Stats:
    def __init__(self):
        self.present = self.hidden = self.mostly = self.absent = self.false = self.blown = 0
        self.delays = []
        self.frames = 0
        self.sec = 0.0

    def json(self):
        r = lambda a, b: round(a / b, 3) if b else 0.0  # noqa: E731
        d = sorted(self.delays)
        return {"present": self.present, "hidden_share": r(self.hidden, self.present), "mostly_hidden_share": r(self.mostly, self.present),
                "absent": self.absent, "false_mosaic_share": r(self.false, self.absent), "blown_share": r(self.blown, self.present + self.absent),
                "reacquire_delay_median": d[len(d) // 2] if d else -1, "reacquire_never": sum(1 for x in d if x < 0), "returns": len(d),
                "ms_per_frame": round(self.sec * 1000 / max(1, self.frames), 1)}


def run(predictor, frames, first, prompt_box, work):
    """Маски трекера для кадров first.. (вперёд). Кадры пишутся JPEG в [work] (так читает init_state)."""
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    for i, f in enumerate(frames[first:]):
        f.save(os.path.join(work, f"{i:05d}.jpg"), quality=95)
    out = {}
    with torch.inference_mode():
        state = predictor.init_state(video_path=work)
        predictor.add_new_points_or_box(state, frame_idx=0, obj_id=1, box=prompt_box)
        t = time.perf_counter()
        for idx, _, logits in predictor.propagate_in_video(state):
            out[first + idx] = (logits[0, 0] > 0).cpu().numpy()
        sec = time.perf_counter() - t
        predictor.reset_state(state)
    return out, sec


def evaluate(masks, gts, first, stats, return_at, h, w):
    boxes = {}
    for i, m in masks.items():
        b = bbox(m) if m.sum() >= 30 else None
        boxes[i] = scaled(b) if b is not None else None
    returned = -1
    n = len(gts)
    for i in range(first + 1, n):
        b = boxes.get(i)
        if b is not None:
            # Объединение с видимыми соседями подряд в пределах ±UNION кадров (как MosaicTracking.follow).
            u = b.copy()
            for step in (-1, 1):
                j = i + step
                while abs(j - i) <= UNION and boxes.get(j) is not None:
                    u[:2] = np.minimum(u[:2], boxes[j][:2])
                    u[2:] = np.maximum(u[2:], boxes[j][2:])
                    j += step
            b = np.clip(u, 0, [w, h, w, h])
        gt = gts[i]
        area = 0 if gt is None else int(gt.sum())
        if b is not None and (b[2] - b[0]) * (b[3] - b[1]) > 0.5 * w * h:
            stats.blown += 1
        if area < 30:
            stats.absent += 1
            if b is not None:
                stats.false += 1
            continue
        stats.present += 1
        cover = 0.0
        if b is not None:
            x0, y0, x1, y1 = [int(v) for v in b]
            cover = gt[y0:y1, x0:x1].sum() / area
        if cover >= 0.95:
            stats.hidden += 1
        if cover >= 0.8:
            stats.mostly += 1
        if return_at is not None and i >= return_at and returned < 0 and cover >= 0.5:
            returned = i - return_at
    if return_at is not None:
        stats.delays.append(returned)


def main(root, cfg, ckpt, name, out, limit=None):
    from sam2.build_sam import build_sam2_video_predictor
    torch.set_num_threads(os.cpu_count() or 4)
    predictor = build_sam2_video_predictor(cfg, ckpt, device="cpu")
    os.makedirs(out, exist_ok=True)
    names = [s.strip() for s in open(os.path.join(root, "ImageSets/2017/val.txt")) if s.strip()]
    seqs = names[:int(limit)] if limit else names
    work = tempfile.mkdtemp()
    cut, plain = Stats(), Stats()
    for si, s in enumerate(seqs):
        frames, masks = load(root, s)
        other, _ = load(root, names[(si + 7) % len(names)])
        h, w = masks[0].shape
        if other[0].size != frames[0].size:
            continue
        for oid in [v for v in np.unique(masks[0]) if v != 0]:
            gt = [m == oid for m in masks]
            first = next((i for i, g in enumerate(gt) if g.sum() >= 30), None)
            if first is None:
                continue
            box = scaled(bbox(gt[first]), 1.2)
            res, sec = run(predictor, frames, first, box, work)
            evaluate(res, gt, first, plain, None, h, w)
            plain.frames += len(frames) - first - 1
            plain.sec += sec
            split = first + (len(frames) - first) // 2
            gap = min(len(other), 42)
            cf = frames[:split] + other[:gap] + frames[split:]
            cg = gt[:split] + [None] * gap + gt[split:]
            res, sec = run(predictor, cf, first, box, work)
            evaluate(res, cg, first, cut, split + gap, h, w)
            cut.frames += len(cf) - first - 1
            cut.sec += sec
        print(s, "cut", cut.json(), flush=True)
    report = {"model": name, "cut": cut.json(), "plain": plain.json()}
    with open(os.path.join(out, f"tam_{name}.json"), "w") as fp:
        json.dump(report, fp, indent=1)
    print(json.dumps(report, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:7])
