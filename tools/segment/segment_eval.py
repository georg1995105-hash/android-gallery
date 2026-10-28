"""
Проверка автоопределения объекта для умного ластика: MobileSAM (ONNX) + LaMa на одном конвейере с приложением.

Сценарии:
1. Синтетический «постер» (как присланный владельцем: значки в скруглённых плашках, надписи на светлом фоне).
   Известны точные маски объектов и чистый фон без них → IoU выделения и ошибка заливки относительно чистого фона.
2. Фото из tools/inpaint-eval/images: маска из *_mask.png считается приблизительной разметкой → IoU.

Подсказки модели — как в приложении: касание (одна точка) или мазок (рамка мазка + точки вдоль него).
Сравниваются: мазок без автоопределения / мазок ∪ маска SAM / идеальная маска.

Запуск: python segment_eval.py <каталог с ONNX> <lama_fp32.onnx> <каталог результата>
"""
import json
import os
import sys
import time

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
from scipy import ndimage

HERE = os.path.dirname(os.path.abspath(__file__))
IMAGES = os.path.join(HERE, "..", "inpaint-eval", "images")
MEAN = np.array([123.675, 116.28, 103.53], dtype=np.float32)
SAM = 1024
LAMA = 512


def session(path, threads=4):
    import onnxruntime as ort
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    o.inter_op_num_threads = 1
    return ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])


class Segmenter:
    """Кодировщик считается один раз на изображение (в приложении — на кадр предпросмотра), декодер — на подсказку."""

    def __init__(self, enc, dec, threads=4):
        self.enc = session(enc, threads)
        self.dec = session(dec, threads)

    def embed(self, img):
        h, w = img.shape[:2]
        k = SAM / max(h, w)
        rw, rh = max(1, round(w * k)), max(1, round(h * k))
        canvas = np.empty((SAM, SAM, 3), np.float32)
        canvas[:] = MEAN
        canvas[:rh, :rw] = np.asarray(Image.fromarray(img).resize((rw, rh), Image.BILINEAR), np.float32)
        t = time.perf_counter()
        emb = self.enc.run(None, {"image": canvas.transpose(2, 0, 1)[None].copy()})[0]
        return {"emb": emb, "k": k, "h": h, "w": w, "ms": (time.perf_counter() - t) * 1000}

    def mask(self, e, points):
        """points: [(x, y, label)] в пикселях изображения. Возвращает bool HxW, iou, мс."""
        coords = np.array([[[x * e["k"], y * e["k"]] for x, y, _ in points]], np.float32)
        labels = np.array([[l for _, _, l in points]], np.float32)
        t = time.perf_counter()
        masks, iou, _ = self.dec.run(None, {
            "image_embeddings": e["emb"], "point_coords": coords, "point_labels": labels,
            "mask_input": np.zeros((1, 1, 256, 256), np.float32), "has_mask_input": np.zeros(1, np.float32),
            "orig_im_size": np.array([e["h"], e["w"]], np.float32),
        })
        return masks[0, 0] > 0, float(iou[0, 0]), (time.perf_counter() - t) * 1000


def stroke_mask(h, w, pts, width):
    m = Image.new("L", (w, h), 0)
    d = ImageDraw.Draw(m)
    if len(pts) == 1:
        x, y = pts[0]
        d.ellipse([x - width / 2, y - width / 2, x + width / 2, y + width / 2], fill=255)
    else:
        d.line(pts, fill=255, width=int(width), joint="curve")
        for x, y in (pts[0], pts[-1]):
            d.ellipse([x - width / 2, y - width / 2, x + width / 2, y + width / 2], fill=255)
    return np.asarray(m) > 127


def stroke_box(pts, width):
    """Как ObjectMask.box: рамка мазка с его шириной."""
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    r = width / 2
    return min(xs) - r, min(ys) - r, max(xs) + r, max(ys) + r


def widen(box, horizontal, vertical, shape):
    """Как ObjectMask.widen: рамка вдвое больше по осям, где объект упёрся, с тем же центром и в пределах кадра."""
    h, w = shape
    x0, y0, x1, y1 = box
    hw = (x1 - x0) if horizontal else (x1 - x0) / 2
    hh = (y1 - y0) if vertical else (y1 - y0) / 2
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    return max(0, cx - hw), max(0, cy - hh), min(w, cx + hw), min(h, cy + hh)


def prompt(pts, width, mode, box=None):
    """Подсказка SAM из мазка — так же строит приложение (ObjectMask.prompt); [box] — рамка поиска."""
    if len(pts) == 1 or mode == "tap":
        x, y = pts[len(pts) // 2]
        return [(x, y, 1), (0, 0, -1)]
    if box is None:
        box = stroke_box(pts, width)
        if mode.startswith("wide"):
            box = widen(box, True, True, (1 << 30, 1 << 30))
    x0, y0, x1, y1 = box
    box = [(x0, y0, 2), (x1, y1, 3)]
    if mode in ("box", "wide"):
        return box
    n = min(6, len(pts))
    idx = np.linspace(0, len(pts) - 1, n).round().astype(int)
    along = [(pts[i][0], pts[i][1], 1) for i in idx]
    if mode == "points":
        return along
    return box + along


def clipped_axes(mask, box, limit=0.1):
    """Как ObjectMask.clippedAxes: (бока, верх/низ) — объект занимает больше [limit] пары сторон; края кадра не в счёт."""
    h, w = mask.shape
    x0, x1 = int(np.clip(box[0], 0, w - 1)), int(np.clip(box[2], 0, w - 1))
    y0, y1 = int(np.clip(box[1], 0, h - 1)), int(np.clip(box[3], 0, h - 1))

    def touches(sides):
        sides = [s for inside, s in sides if inside]
        return bool(sides) and np.concatenate(sides).mean() > limit

    horizontal = touches([(x0 > 0, mask[y0:y1 + 1, x0]), (x1 < w - 1, mask[y0:y1 + 1, x1])])
    vertical = touches([(y0 > 0, mask[y0, x0:x1 + 1]), (y1 < h - 1, mask[y1, x0:x1 + 1])])
    return horizontal, vertical


MAX_WIDEN = 3


def continues(prev, wider, box, limit=0.6):
    """Как ObjectMask.continues: внутри прежней рамки шире выделен тот же объект, а не подложка (IoU >= limit)."""
    h, w = prev.shape
    x0, x1 = int(np.clip(box[0], 0, w - 1)), int(np.clip(box[2], 0, w - 1))
    y0, y1 = int(np.clip(box[1], 0, h - 1)), int(np.clip(box[3], 0, h - 1))
    a, b = prev[y0:y1 + 1, x0:x1 + 1], wider[y0:y1 + 1, x0:x1 + 1]
    union = (a | b).sum()
    return union > 0 and (a & b).sum() >= union * limit


def detect(seg, e, pts, width, user):
    """Как в приложении: касание — точка; мазок — рамка мазка с точками, а пока объект в неё упирается —
    рамка вдвое больше по оси упора; подложку (другой объект внутри прежней рамки) не берём."""
    if len(pts) == 1:
        raw, score, ms = seg.mask(e, prompt(pts, width, "tap"))
        return postprocess(raw, user), score, ms, "tap"
    shape = user.shape
    box = stroke_box(pts, width)
    raw, score, ms = seg.mask(e, prompt(pts, width, "box+points", box))
    selected = postprocess(raw, user)
    steps = ""
    for _ in range(MAX_WIDEN):
        horizontal, vertical = clipped_axes(selected, box)
        if not (horizontal or vertical):
            break
        wider = widen(box, horizontal, vertical, shape)
        raw, s2, ms2 = seg.mask(e, prompt(pts, width, "box+points", wider))
        ms += ms2
        found = postprocess(raw, user)
        if not found.any() or not continues(selected, found, box):
            steps += "x"
            break
        steps += ("h" if horizontal else "") + ("v" if vertical else "") + "."
        selected, score, box = found, s2, wider
    return selected, score, ms, f"widen{steps or '0'}"


def postprocess(sam, user, max_fraction=0.5):
    """Только части маски, касающиеся мазка; дыры заполнены; слишком большая маска (фон) отбрасывается."""
    if sam.sum() == 0 or sam.mean() > max_fraction:
        return np.zeros_like(sam)
    lab, n = ndimage.label(sam)
    touch = np.unique(lab[ndimage.binary_dilation(user, iterations=3) & sam])
    keep = np.isin(lab, touch[touch > 0])
    return ndimage.binary_fill_holes(keep)


def dilate(m, px):
    px = int(round(px))
    if px <= 0:
        return m
    y, x = np.ogrid[-px:px + 1, -px:px + 1]
    return ndimage.binary_dilation(m, structure=(x * x + y * y) <= px * px)


def removal_mask(user, sam_mask, h, w, frac=0.012):
    """Итоговая маска удаления: мазок ∪ объект, расширенные на [frac] стороны области (≈3 стороны маски, как InpaintMath)."""
    m = user | sam_mask
    ys, xs = np.nonzero(m)
    side = max(ys.max() - ys.min(), xs.max() - xs.min()) * 3
    return dilate(m, max(3, side * frac))


def lama_remove(lama, img, mask, context=1.0):
    h, w = mask.shape
    ys, xs = np.nonzero(mask)
    y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
    side = min(max(int(max(y1 - y0, x1 - x0) * (1 + 2 * context)), 256), max(h, w))
    top = int(np.clip((y0 + y1) // 2 - side // 2, 0, max(0, h - side)))
    left = int(np.clip((x0 + x1) // 2 - side // 2, 0, max(0, w - side)))
    ch, cw = min(side, h - top), min(side, w - left)
    crop = img[top:top + ch, left:left + cw]
    cm = mask[top:top + ch, left:left + cw]
    x512 = np.asarray(Image.fromarray(crop).resize((LAMA, LAMA), Image.BILINEAR), np.float32) / 255
    m512 = np.asarray(Image.fromarray((cm * 255).astype(np.uint8)).resize((LAMA, LAMA), Image.NEAREST)) > 127
    names = [i.name for i in lama.get_inputs()]
    mname = next(n for n in names if "mask" in n.lower())
    iname = next(n for n in names if n != mname)
    t = time.perf_counter()
    out = lama.run(None, {iname: x512.transpose(2, 0, 1)[None].copy(), mname: m512.astype(np.float32)[None, None]})[0][0]
    ms = (time.perf_counter() - t) * 1000
    out = out.transpose(1, 2, 0)
    if out.max() <= 1.5:
        out = out * 255
    patch = np.asarray(Image.fromarray(np.clip(out, 0, 255).astype(np.uint8)).resize((cw, ch), Image.BILINEAR), np.float32)
    a = np.asarray(Image.fromarray((cm * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(max(1.0, side * 0.003))),
                   np.float32)[..., None] / 255 * cm[..., None]
    res = img.astype(np.float32).copy()
    res[top:top + ch, left:left + cw] = crop * (1 - a) + patch * a
    return np.clip(res, 0, 255).astype(np.uint8), ms


# ---------- синтетический постер ----------

def font(size):
    for path in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default(size=size)


def poster(with_objects):
    """Возвращает (изображение, {имя: маска объекта}). Без объектов — чистый фон для сравнения."""
    w, h = 1086, 1448
    rng = np.random.default_rng(7)
    y = np.linspace(0, 1, h)[:, None, None]
    base = (np.array([232, 240, 242]) * (1 - y) + np.array([205, 220, 224]) * y) + rng.normal(0, 2.0, (h, w, 3))
    img = Image.fromarray(np.clip(base, 0, 255).astype(np.uint8))
    d = ImageDraw.Draw(img)
    objects = {}
    boxes = [(30, 345, 530, 685), (555, 345, 1055, 685), (30, 830, 530, 1170), (555, 830, 1055, 1170)]
    names = [("Golovko", "Viktoria"), ("Mkrtchyan", "Maria"), ("Anapiev", "Tahir"), ("Cheldieva", "Alina")]
    for i, (x0, y0, x1, y1) in enumerate(boxes):
        d.rounded_rectangle((x0 + 4, y0 + 6, x1 + 4, y1 + 6), 28, fill=(196, 210, 214))
        d.rounded_rectangle((x0, y0, x1, y1), 28, fill=(236, 243, 245), outline=(214, 228, 231), width=2)
        # Портрет справа: «голова» и «плечи» — сложный объект с текстурой.
        px = x1 - 150
        d.ellipse((px - 55, y0 + 40, px + 55, y0 + 170), fill=(214, 170, 140))
        d.pieslice((px - 130, y0 + 170, px + 130, y0 + 430), 180, 360, fill=(246, 246, 246), outline=(200, 205, 210))
        if not with_objects:
            continue
        cx, cy, r = x0 + 70, y0 + 80, 44
        m = Image.new("L", img.size, 0)
        ImageDraw.Draw(m).ellipse((cx - r - 3, cy - r - 3, cx + r + 3, cy + r + 3), fill=255)
        d.ellipse((cx - r - 3, cy - r - 3, cx + r + 3, cy + r + 3), fill=(200, 222, 224))
        d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(44, 112, 118))
        d.arc((cx - 22, cy - 18, cx + 22, cy + 22), 20, 160, fill=(255, 255, 255), width=4)
        d.ellipse((cx - 14, cy - 12, cx - 6, cy - 4), fill=(255, 255, 255))
        d.ellipse((cx + 6, cy - 12, cx + 14, cy - 4), fill=(255, 255, 255))
        objects[f"icon{i}"] = np.asarray(m) > 127
        tm = Image.new("L", img.size, 0)
        for j, t in enumerate(names[i]):
            d.text((x0 + 30, y0 + 150 + j * 38), t, font=font(32), fill=(28, 40, 44))
            ImageDraw.Draw(tm).text((x0 + 30, y0 + 150 + j * 38), t, font=font(32), fill=255)
        objects[f"text{i}"] = dilate(np.asarray(tm) > 40, 2)
    return np.asarray(img).copy(), objects


def strokes_for(obj):
    """Мазки, какими владелец обычно обводит объект: касание, короткий мазок через часть объекта, небрежный мазок."""
    ys, xs = np.nonzero(obj)
    cy, cx = int(ys.mean()), int(xs.mean())
    bw, bh = xs.max() - xs.min(), ys.max() - ys.min()
    width = max(12, min(bw, bh) * 0.35)
    return {
        "tap": ([(cx, cy)], width),
        "partial": ([(cx - bw * 0.25, cy - bh * 0.1), (cx + bw * 0.2, cy + bh * 0.05)], width),
        # Тонкая кисть через часть объекта: рамка мазка узкая поперёк — как в ObjectSegmenterTest.
        "thin": ([(cx - bw * 0.25, cy - bh * 0.05), (cx + bw * 0.2, cy + bh * 0.03)], max(8, min(bw, bh) * 0.15)),
        "scribble": ([(cx - bw * 0.4, cy - bh * 0.3), (cx + bw * 0.35, cy - bh * 0.25), (cx - bw * 0.3, cy + bh * 0.1),
                      (cx + bw * 0.4, cy + bh * 0.3)], width),
    }


def iou(a, b):
    return float((a & b).sum() / max(1, (a | b).sum()))


def overlay(img, mask, color=(255, 59, 48)):
    o = img.astype(np.float32).copy()
    o[mask] = o[mask] * 0.45 + np.array(color) * 0.55
    edge = mask ^ ndimage.binary_erosion(mask, iterations=2)
    o[edge] = color
    return Image.fromarray(o.astype(np.uint8))


def main(models, lama_path, out):
    os.makedirs(out, exist_ok=True)
    seg = Segmenter(os.path.join(models, "mobilesam_encoder.onnx"), os.path.join(models, "mobilesam_decoder.onnx"))
    lama = session(lama_path) if lama_path and os.path.exists(lama_path) else None
    report = {"sizes": {f: os.path.getsize(os.path.join(models, f)) for f in sorted(os.listdir(models)) if f.endswith(".onnx")}}
    rows = []

    img, objects = poster(True)
    clean, _ = poster(False)
    Image.fromarray(img).save(os.path.join(out, "poster.png"))
    e = seg.embed(img)
    report["poster_encoder_ms"] = round(e["ms"])
    h, w = img.shape[:2]
    for name, gt in objects.items():
        for sname, (pts, width) in strokes_for(gt).items():
            user = stroke_mask(h, w, pts, width)
            for mode in (["tap"] if sname == "tap" else ["box+points", "wide+points", "adaptive"]):
                if mode == "adaptive" or mode == "tap":
                    sam, score, ms, chosen = detect(seg, e, pts, width, user)
                else:
                    raw, score, ms = seg.mask(e, prompt(pts, width, mode))
                    sam = postprocess(raw, user)
                    chosen = mode
                row = {"image": "poster", "object": name, "stroke": sname, "prompt": f"{mode}:{chosen}", "iou_pred": round(score, 3),
                       "iou_sam": round(iou(sam, gt), 3), "cover_user": round(float((user & gt).sum() / gt.sum()), 3),
                       "cover_union": round(float(((user | sam) & gt).sum() / gt.sum()), 3), "decoder_ms": round(ms)}
                if lama is not None and name in ("icon0", "text2") and mode in ("tap", "adaptive"):
                    diff = dilate(gt, 6)
                    variants = [("brush", dilate(user, max(3, width * 0.1))), ("ideal", removal_mask(gt, np.zeros_like(gt), h, w))]
                    variants += [(f"auto{round(f * 1000)}", removal_mask(user, sam, h, w, f)) for f in (0.012, 0.03)]
                    for label, m in variants:
                        res, lms = lama_remove(lama, img, m)
                        row[f"err_{label}"] = round(float(np.abs(res.astype(np.float32) - clean)[diff].mean()), 2)
                        row["lama_ms"] = round(lms)
                        ys, xs = np.nonzero(dilate(gt, 60))
                        crop = (slice(ys.min(), ys.max()), slice(xs.min(), xs.max()))
                        Image.fromarray(res[crop]).save(os.path.join(out, f"poster_{name}_{sname}_{label}.png"))
                        if label in ("brush", "auto12", "auto30"):
                            Image.fromarray(np.asarray(overlay(img, m))[crop]).save(
                                os.path.join(out, f"poster_{name}_{sname}_{label}_mask.png"))
                rows.append(row)

    for f in sorted(os.listdir(IMAGES)):
        if not f.endswith("_mask.png"):
            continue
        case = f[:-9]
        photo = np.asarray(Image.open(os.path.join(IMAGES, case.split("_")[0] + ".png")).convert("RGB")).copy()
        gt = np.asarray(Image.open(os.path.join(IMAGES, f)).convert("L")) > 127
        if "scribble" in case or "patch" in case:
            continue
        e = seg.embed(photo)
        h, w = gt.shape
        for sname, (pts, width) in strokes_for(gt).items():
            user = stroke_mask(h, w, pts, width)
            for mode in (["tap"] if sname == "tap" else ["adaptive"]):
                sam, score, ms, chosen = detect(seg, e, pts, width, user)
                rows.append({"image": case, "object": case, "stroke": sname, "prompt": f"{mode}:{chosen}", "iou_pred": round(score, 3),
                             "iou_sam": round(iou(sam, gt), 3), "cover_user": round(float((user & gt).sum() / gt.sum()), 3),
                             "cover_union": round(float(((user | sam) & gt).sum() / gt.sum()), 3), "decoder_ms": round(ms),
                             "encoder_ms": round(e["ms"])})
                overlay(photo, sam | user).save(os.path.join(out, f"{case}_{sname}_{mode}.png"))
                if lama is not None and (sam | user).any():
                    res, _ = lama_remove(lama, photo, removal_mask(user, sam, h, w, 0.03))
                    Image.fromarray(res).save(os.path.join(out, f"{case}_{sname}_{mode}_removed.png"))

    seg1 = Segmenter(os.path.join(models, "mobilesam_encoder.onnx"), os.path.join(models, "mobilesam_decoder.onnx"), threads=1)
    report["encoder_ms_1thread"] = round(min(seg1.embed(img)["ms"] for _ in range(2)))
    report["encoder_ms_4threads"] = round(min(seg.embed(img)["ms"] for _ in range(2)))
    report["rows"] = rows
    with open(os.path.join(out, "report.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    keys = list(dict.fromkeys(k for r in rows for k in r))
    with open(os.path.join(out, "report.md"), "w") as fp:
        fp.write("| " + " | ".join(keys) + " |\n|" + "---|" * len(keys) + "\n")
        for r in rows:
            fp.write("| " + " | ".join(str(r.get(k, "")) for k in keys) + " |\n")
        fp.write("\n" + json.dumps({k: v for k, v in report.items() if k != "rows"}, ensure_ascii=False) + "\n")
    print(open(os.path.join(out, "report.md")).read())


if __name__ == "__main__":
    main(*sys.argv[1:4])
