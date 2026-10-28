"""
Сравнение моделей выделения для умного ластика на одних и тех же сценах: MobileSAM (в приложении) и SAM 2.1.
Постер и этикетка — IoU с точной маской для касания и мазков (тот же разбор, что в приложении); фото —
картинки вариантов касания для глазной проверки; время кодировщика и декодера на CPU.

Запуск: python compare_segmenters.py <каталог результата> <имя>=<encoder.onnx>,<decoder.onnx>[,sam2] ...
"""
import json
import os
import sys
import time

import numpy as np
from PIL import Image

import segment_eval as ev


class Sam2Segmenter(ev.Segmenter):
    """SAM 2.1: кадр растягивается до 1024×1024, координаты — в пикселях исходника (пересчёт внутри декодера)."""

    def embed(self, img):
        h, w = img.shape[:2]
        x = np.asarray(Image.fromarray(img).resize((ev.SAM, ev.SAM), Image.BILINEAR), np.float32)
        t = time.perf_counter()
        emb = self.enc.run(None, {"image": x.transpose(2, 0, 1)[None].copy()})
        return {"emb": emb, "k": 1.0, "h": h, "w": w, "ms": (time.perf_counter() - t) * 1000}

    def mask_all(self, e, points):
        coords = np.array([[[x, y] for x, y, _ in points]], np.float32)
        labels = np.array([[l for _, _, l in points]], np.float32)
        t = time.perf_counter()
        masks, iou = self.dec.run(None, {
            "image_embed": e["emb"][0], "high_res_feats_0": e["emb"][1], "high_res_feats_1": e["emb"][2],
            "point_coords": coords, "point_labels": labels, "orig_im_size": np.array([e["h"], e["w"]], np.float32),
        })
        return masks[0] > 0, iou[0].astype(float), (time.perf_counter() - t) * 1000


def evaluate(name, seg, out):
    rows = []
    img, objects = ev.poster(True)
    e = seg.embed(img)
    h, w = img.shape[:2]
    for obj, gt in objects.items():
        for sname, (pts, width) in ev.strokes_for(gt).items():
            user = ev.stroke_mask(h, w, pts, width)
            sam, score, ms, chosen = ev.detect(seg, e, pts, width, user)
            rows.append({"model": name, "image": "poster", "object": obj, "stroke": sname, "iou": round(ev.iou(sam, gt), 3),
                         "prompt": chosen, "decoder_ms": round(ms)})
    limg, qr = ev.label_scene(True)
    le = seg.embed(limg)
    lh, lw = qr.shape
    ys, xs = np.nonzero(qr)
    strokes = {"tap": ([(int(xs.mean()), int(ys.mean()))], 40),
               "scribble": ([(800, 230), (1080, 260), (810, 330), (1085, 360), (800, 430), (1070, 445)], 44),
               "thin": ([(830, 320), (990, 330)], 18)}
    for sname, (pts, width) in strokes.items():
        user = ev.stroke_mask(lh, lw, pts, width)
        sam, score, ms, chosen = ev.detect(seg, le, pts, width, user)
        rows.append({"model": name, "image": "label", "object": "qr", "stroke": sname, "iou": round(ev.iou(sam, qr), 3),
                     "prompt": chosen, "decoder_ms": round(ms)})
    for case, taps in ev.PHOTO_TAPS.items():
        photo = np.asarray(Image.open(os.path.join(ev.IMAGES, case + ".png")).convert("RGB")).copy()
        pe = seg.embed(photo)
        ph, pw = photo.shape[:2]
        for tap, pt in taps.items():
            user = ev.stroke_mask(ph, pw, [pt], 24)
            cands = ev.tap_candidates(seg, pe, pt, user)
            ev.panel(photo, pt, cands, os.path.join(out, f"cmp_{name}_{case}_{tap}.png"))
            m, _ = ev.choose(cands, "middle")
            rows.append({"model": name, "image": case, "object": tap, "stroke": "tap",
                         "cands": [f"{c[1]:.2f}/{c[2] * 100:.1f}%" for c in cands], "area_middle": round(float(m.mean()) * 100, 1)})
    timing = {"encoder_ms": round(min(seg.embed(img)["ms"] for _ in range(2)))}
    return rows, timing


def main(out, *specs):
    os.makedirs(out, exist_ok=True)
    rows = []
    report = {}
    for spec in specs:
        name, files = spec.split("=", 1)
        parts = files.split(",")
        cls = Sam2Segmenter if len(parts) > 2 and parts[2] == "sam2" else ev.Segmenter
        seg = cls(parts[0], parts[1])
        r, timing = evaluate(name, seg, out)
        rows += r
        report[name] = {"timing": timing, "sizes": {os.path.basename(p): os.path.getsize(p) for p in parts[:2]}}
        # Средний IoU по сценам с точной маской: значки, надписи, QR — по видам подсказки.
        for kind in ("tap", "partial", "thin", "scribble"):
            v = [x["iou"] for x in r if x.get("stroke") == kind and "iou" in x]
            if v:
                report[name][f"iou_{kind}"] = round(float(np.mean(v)), 3)
    with open(os.path.join(out, "compare.json"), "w") as fp:
        json.dump({"report": report, "rows": rows}, fp, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:])
