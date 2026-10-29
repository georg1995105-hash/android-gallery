"""
1) ONNX-графы EdgeTAM (export_edgetam.py) против исходного SAM2VideoPredictor на видео DAVIS: совпадение масок
   по кадрам (IoU) и ответа «объект в кадре»; 2) время графов на процессоре; 3) мозаика по ONNX-слежению на DAVIS
   со склейками (те же меры, что tam_eval.py и код приложения), каждый кадр и каждый второй (между ними — рамка
   соседнего обработанного кадра).
Запуск: PYTHONPATH=<клон EdgeTAM> python edgetam_check.py <клон EdgeTAM> <DAVIS> <каталог ONNX> <выход> [суффикс] [check|eval|both] [шаги кадров, 1,2] [метка]
"""
import json
import os
import sys
import tempfile
import time

import numpy as np
import torch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import tam_eval as te  # noqa: E402
from edgetam_onnx import OnnxTracker, to_video  # noqa: E402


def onnx_masks(tr, frames, first, box, stride=1):
    w, h = frames[0].size
    out = {}
    mask, score = tr.start(frames[first], box)
    out[first] = to_video(mask, w, h) if score[0, 0] > 0 else np.zeros((h, w), bool)
    done = [first]
    for i in range(first + stride, len(frames), stride):
        mask, score = tr.step(frames[i])
        out[i] = to_video(mask, w, h) if score[0, 0] > 0 else np.zeros((h, w), bool)
        done.append(i)
    if stride > 1:
        # Между обработанными кадрами — маска ближайшего обработанного (в приложении — рамка с объединением ±160 мс).
        for i in range(first, len(frames)):
            if i not in out:
                j = min(done, key=lambda d: (abs(d - i), d))
                out[i] = out[j]
    return out


def check(repo, root, folder, out, suffix):
    from sam2.build_sam import build_sam2_video_predictor
    torch.set_num_threads(4)
    pred = build_sam2_video_predictor("configs/edgetam.yaml", os.path.join(repo, "checkpoints/edgetam.pt"), device="cpu")
    tr = OnnxTracker(folder, suffix)
    names = [s.strip() for s in open(os.path.join(root, "ImageSets/2017/val.txt")) if s.strip()]
    rows = []
    work = tempfile.mkdtemp()
    for s in names[:6]:
        frames, masks = te.load(root, s)
        oid = [v for v in np.unique(masks[0]) if v != 0][0]
        gt = [m == oid for m in masks]
        box = te.scaled(te.bbox(gt[0]), 1.2)
        ref, _ = te.run(pred, frames, 0, box, work)
        got = onnx_masks(tr, frames, 0, box)
        ious, agree = [], []
        for i in range(1, len(frames)):
            a, b = ref[i], got[i]
            agree.append(bool(a.any()) == bool(b.any()))
            if a.any() or b.any():
                ious.append((a & b).sum() / max(1, (a | b).sum()))
        rows.append({"seq": s, "frames": len(frames), "iou_mean": round(float(np.mean(ious)), 4),
                     "iou_min": round(float(np.min(ious)), 4), "presence_agree": round(float(np.mean(agree)), 4)})
        print(rows[-1], flush=True)
    timing = {k: round(tr.ms[k] / max(1, tr.calls[k]), 1) for k in tr.ms}
    report = {"suffix": suffix, "vs_pytorch": rows, "ms_per_call": timing}
    with open(os.path.join(out, f"edgetam_check{suffix}.json"), "w") as fp:
        json.dump(report, fp, indent=1)
    print(json.dumps(report, indent=1), flush=True)


def evaluate(root, folder, out, suffix, strides=(1, 2), tag=""):
    tr = OnnxTracker(folder, suffix)
    names = [s.strip() for s in open(os.path.join(root, "ImageSets/2017/val.txt")) if s.strip()]
    stats = {st: (te.Stats(), te.Stats()) for st in strides}
    t0 = time.time()
    for si, s in enumerate(names):
        frames, masks = te.load(root, s)
        other, _ = te.load(root, names[(si + 7) % len(names)])
        h, w = masks[0].shape
        if other[0].size != frames[0].size:
            continue
        for oid in [v for v in np.unique(masks[0]) if v != 0]:
            gt = [m == oid for m in masks]
            first = next((i for i, g in enumerate(gt) if g.sum() >= 30), None)
            if first is None:
                continue
            box = te.scaled(te.bbox(gt[first]), 1.2)
            split = first + (len(frames) - first) // 2
            gap = min(len(other), 42)
            cf = frames[:split] + other[:gap] + frames[split:]
            cg = gt[:split] + [None] * gap + gt[split:]
            for st in strides:
                cut, plain = stats[st]
                te.evaluate(onnx_masks(tr, frames, first, box, st), gt, first, plain, None, h, w)
                te.evaluate(onnx_masks(tr, cf, first, box, st), cg, first, cut, split + gap, h, w)
        print(s, {st: stats[st][0].json() for st in strides}, round(time.time() - t0), "s", flush=True)
    report = {f"stride{st}": {"cut": stats[st][0].json(), "plain": stats[st][1].json()} for st in strides}
    report["ms_per_call"] = {k: round(tr.ms[k] / max(1, tr.calls[k]), 1) for k in tr.ms}
    with open(os.path.join(out, f"edgetam_onnx_eval{suffix}{tag}.json"), "w") as fp:
        json.dump(report, fp, indent=1)
    print(json.dumps(report, indent=1))


if __name__ == "__main__":
    repo, root, folder, out = sys.argv[1:5]
    suffix = sys.argv[5] if len(sys.argv) > 5 else ""
    os.makedirs(out, exist_ok=True)
    mode = sys.argv[6] if len(sys.argv) > 6 else "both"
    strides = tuple(int(x) for x in (sys.argv[7] if len(sys.argv) > 7 else "1,2").split(","))
    tag = sys.argv[8] if len(sys.argv) > 8 else ""
    if mode in ("check", "both"):
        check(repo, root, folder, out, suffix)
    if mode in ("eval", "both"):
        evaluate(root, folder, out, suffix, strides, tag)
