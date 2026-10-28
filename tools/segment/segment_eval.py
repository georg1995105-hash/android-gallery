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

    def mask_all(self, e, points):
        """Все четыре маски декодера: bool [4,H,W], оценки [4], мс. 0 — для многих точек, 1–3 — для одной."""
        coords = np.array([[[x * e["k"], y * e["k"]] for x, y, _ in points]], np.float32)
        labels = np.array([[l for _, _, l in points]], np.float32)
        t = time.perf_counter()
        masks, iou, _ = self.dec.run(None, {
            "image_embeddings": e["emb"], "point_coords": coords, "point_labels": labels,
            "mask_input": np.zeros((1, 1, 256, 256), np.float32), "has_mask_input": np.zeros(1, np.float32),
            "orig_im_size": np.array([e["h"], e["w"]], np.float32),
        })
        return masks[0] > 0, iou[0].astype(float), (time.perf_counter() - t) * 1000

    def mask(self, e, points):
        """Одна маска, как SamOnnxModel.select_masks: одна точка — лучшая из 1–3, много точек — маска 0."""
        masks, scores, ms = self.mask_all(e, points)
        i = 0 if len(points) > 2 else 1 + int(np.argmax(scores[1:]))
        return masks[i], float(scores[i]), ms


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


def continues(prev, wider, limit=0.8):
    """Как ObjectMask.continues: шире выделено продолжение прежнего объекта (сохранено >= limit его пикселей)."""
    total = prev.sum()
    return total > 0 and (prev & wider).sum() >= total * limit


def detect(seg, e, pts, width, user):
    """Как в приложении: касание — точка; мазок — рамка мазка с точками, а пока объект в неё упирается —
    рамка вдвое больше по оси упора; подложку (другой объект внутри прежней рамки) не берём."""
    if len(pts) == 1:
        t = time.perf_counter()
        m, score = choose(tap_candidates(seg, e, pts[0], user), "middle")
        return m, score, (time.perf_counter() - t) * 1000, "tap"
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
        if not found.any() or not continues(selected, found):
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
    if px <= 0 or not m.any():
        return m
    # Круглое расширение через карту расстояний: быстро и без огромного ядра на больших радиусах.
    return ndimage.distance_transform_edt(~m) <= px


def grow_halo(mask, img, max_px, tol=28):
    """Как ObjectMask.growHalo: маска растёт до [max_px] пикселей только в пиксели, отличные от фона вокруг
    (кайма, тень, сглаженный край объекта), связно с объектом. Фон — медиана кольца за пределами роста;
    соседний объект, отделённый полосой фона, не захватывается."""
    if not mask.any() or max_px < 1:
        return mask
    ring = dilate(mask, max_px + 6) & ~dilate(mask, max_px + 2)
    if not ring.any():
        return mask
    bg = np.median(img[ring].astype(np.float32), axis=0)
    differs = np.abs(img.astype(np.float32) - bg).max(axis=2) > tol
    grown = mask.copy()
    cross = ndimage.generate_binary_structure(2, 1)
    for _ in range(int(max_px)):
        nxt = grown | (ndimage.binary_dilation(grown, structure=cross) & differs)
        if (nxt == grown).all():
            break
        grown = nxt
    return grown


def grow_shadow(mask, img, max_px, darker=0.88, deepest=0.3, hue=0.06):
    """Как ObjectMask.growShadow: маска растёт до [max_px] шагов в примыкающую тень — пиксели темнее фона вокруг
    (яркость ниже [darker] от фона, но не чернее [deepest]) того же оттенка (доли каналов отличаются не больше
    [hue]). Фон — медиана кольца за пределом роста. Тень больше полутора площадей объекта не берётся."""
    if not mask.any() or max_px < 1:
        return mask
    ring = dilate(mask, max_px + 8) & ~dilate(mask, max_px + 3)
    if not ring.any():
        return mask
    f = img.astype(np.float32)
    bg = np.median(f[ring], axis=0)
    lb = bg.sum()
    if lb < 30:
        return mask
    lum = f.sum(-1)
    share = f / np.maximum(lum, 1)[..., None]
    bshare = bg / lb
    shadow = (lum < darker * lb) & (lum > deepest * lb) & (np.abs(share - bshare).max(-1) < hue)
    grown = mask.copy()
    cross = ndimage.generate_binary_structure(2, 1)
    for _ in range(int(max_px)):
        nxt = grown | (ndimage.binary_dilation(grown, structure=cross) & shadow)
        if (nxt == grown).all():
            break
        grown = nxt
    if (grown & ~mask).sum() > 1.5 * mask.sum():
        return mask
    return grown


def object_side(m):
    ys, xs = np.nonzero(m)
    return max(ys.max() - ys.min(), xs.max() - xs.min()) + 1


def removal_halo(user, sam_mask, img, frac=0.012, halo=0.08, shadow=0.0):
    """Маска удаления «кайма»: объект растёт по кайме до [halo] своего размера (и в тень до [shadow]), мазок —
    без роста; затем общий запас [frac] стороны области, как InpaintMath.dilationPx."""
    grown = grow_halo(sam_mask, img, object_side(sam_mask) * halo) if sam_mask.any() else sam_mask
    if shadow and grown.any():
        grown = grow_shadow(grown, img, object_side(sam_mask) * shadow)
    m = user | grown
    side = object_side(m) * 3
    return dilate(m, max(3, side * frac))


def removal_mask(user, sam_mask, h, w, frac=0.012):
    """Итоговая маска удаления: мазок ∪ объект, расширенные на [frac] стороны области (≈3 стороны маски, как InpaintMath)."""
    m = user | sam_mask
    ys, xs = np.nonzero(m)
    side = max(ys.max() - ys.min(), xs.max() - xs.min()) * 3
    return dilate(m, max(3, side * frac))


def declutter(crop, hole, zone=48, tol=40, flat=14):
    """Как InpaintClean.declutter: вокруг дыры (до [zone] px) на ровной поверхности убирает компактные мелкие
    детали — буквы, значки, пятна, — заменяя их местной медианой, чтобы LaMa не продолжала их в дыру. Длинные
    тонкие линии (край этикетки, провод) остаются: их LaMa должна достроить. Меняется только вход модели."""
    img = crop.astype(np.float32)
    dist = ndimage.distance_transform_edt(~hole)
    zone_m = (~hole) & (dist <= zone)
    if not zone_m.any():
        return crop
    base = img.copy()
    base[hole] = np.median(img[zone_m], axis=0)
    med = np.stack([ndimage.median_filter(base[..., c], size=31) for c in range(3)], -1)
    dev = np.abs(img - med).max(-1)
    outlier = zone_m & (dev > tol)
    inl = (zone_m & ~outlier).astype(np.float32)
    t = ndimage.uniform_filter(np.where(zone_m & ~outlier, dev, 0), 15) / np.maximum(ndimage.uniform_filter(inl, 15), 1e-6)
    cand = outlier & (t < flat)
    lab, n = ndimage.label(cand, structure=np.ones((3, 3)))
    clean = np.zeros_like(cand)
    for i, sl in enumerate(ndimage.find_objects(lab), start=1):
        comp = lab[sl] == i
        ys, xs = np.nonzero(comp)
        if len(ys) < 3:
            clean[sl] |= comp
            continue
        cov = np.cov(np.stack([xs, ys]).astype(np.float64))
        ev_ = np.sort(np.linalg.eigvalsh(cov))
        length = 4 * np.sqrt(max(ev_[1], 0))
        thin = np.sqrt(max(ev_[0], 0)) / max(np.sqrt(ev_[1]), 1e-6)
        if length >= 60 and thin <= 0.2:
            continue  # длинная тонкая линия — оставить
        if len(ys) > 400 or max(xs.max() - xs.min(), ys.max() - ys.min()) + 1 > 40:
            continue  # крупное (рука, лицо, предмет) — модель должна это видеть
        # Как InpaintClean.partOfLarger: продолжение по похожему цвету больше буквы — часть крупного предмета.
        full = np.zeros_like(cand)
        full[sl] = comp
        mean = img[full].mean(0)
        sim = np.abs(img - mean).max(-1) <= 30
        sim |= full
        lab2, _ = ndimage.label(sim, structure=np.ones((3, 3)))
        grown = np.isin(lab2, np.unique(lab2[full]))
        gy, gx = np.nonzero(grown)
        if grown.sum() > 800 or max(gx.max() - gx.min(), gy.max() - gy.min()) + 1 > 40:
            continue
        clean[sl] |= comp
    clean = dilate(clean, 2) & zone_m
    out = img.copy()
    out[clean] = med[clean]
    return out.astype(np.uint8)


def noise_level(img, where):
    """Уровень мелкого шума (зерна) в [where]: устойчивое СКО разности с размытием σ=1 по каналам."""
    f = img.astype(np.float32)
    hp = f - ndimage.gaussian_filter(f, (1, 1, 0))
    v = hp[where]
    if len(v) < 50:
        return np.zeros(3, np.float32)
    return 1.4826 * np.median(np.abs(v - np.median(v, axis=0)), axis=0)


def add_grain(res, img, hole, seed=1):
    """Как PhotoRenderer (зерно): в заливку добавляется шум до уровня зерна фото вокруг дыры — заплатка не
    выглядит гладким пятном. Шум яркостный (общий для каналов) с поправкой по каналам."""
    ring = dilate(hole, 12) & ~dilate(hole, 3)
    add = 0.8 * np.minimum(noise_level(img, ring), 5.0)  # как InpaintGrain.SHARE и MAX_SIGMA
    if add.max() < 0.5:
        return res
    n = np.random.default_rng(seed).normal(0, 1, hole.shape).astype(np.float32)
    out = res.astype(np.float32).copy()
    out[hole] += n[hole][:, None] * add[None, :]
    return np.clip(out, 0, 255).astype(np.uint8)


def lama_remove(lama, img, mask, context=1.0, clean_zone=0, grain=False):
    h, w = mask.shape
    ys, xs = np.nonzero(mask)
    y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
    side = min(max(int(max(y1 - y0, x1 - x0) * (1 + 2 * context)), 256), max(h, w))
    top = int(np.clip((y0 + y1) // 2 - side // 2, 0, max(0, h - side)))
    left = int(np.clip((x0 + x1) // 2 - side // 2, 0, max(0, w - side)))
    ch, cw = min(side, h - top), min(side, w - left)
    crop = img[top:top + ch, left:left + cw]
    cm = mask[top:top + ch, left:left + cw]
    c512 = np.asarray(Image.fromarray(crop).resize((LAMA, LAMA), Image.BILINEAR))
    m512 = np.asarray(Image.fromarray((cm * 255).astype(np.uint8)).resize((LAMA, LAMA), Image.NEAREST)) > 127
    if clean_zone:
        c512 = declutter(c512, m512, clean_zone)
    x512 = c512.astype(np.float32) / 255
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
    res = np.clip(res, 0, 255).astype(np.uint8)
    if grain:
        res = add_grain(res, img, mask)
    return res, ms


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


def label_scene(with_qr):
    """Этикетка модуля Wi-Fi, как на фото владельца: светлая наклейка на плате, строки текста, а справа QR-код
    вплотную к строке серийного номера. Без QR — чистая этикетка для сравнения. Возвращает (изображение, маска QR)."""
    w, h = 1200, 900
    rng = np.random.default_rng(11)
    base = np.empty((h, w, 3), np.float32)
    base[:] = (40, 95, 60)
    base += rng.normal(0, 9, (h, w, 3))
    img = Image.fromarray(np.clip(base, 0, 255).astype(np.uint8))
    d = ImageDraw.Draw(img)
    d.rectangle((150, 150, 1050, 750), fill=(232, 233, 230), outline=(168, 170, 165), width=6)
    for i, t in enumerate(["MAC ID:", "23S18CF5E511D67", "FRU P/N:04X6022", "EC#:640130"]):
        d.text((300, 190 + i * 66), t, font=font(46), fill=(25, 25, 25))
    d.text((420, 472), "8SSW10A11527L1CZ46705BN", font=font(38), fill=(25, 25, 25))
    d.text((200, 688), "11S20200558ZZ1004675BN", font=font(38), fill=(25, 25, 25))
    arr = np.asarray(img).copy()

    def matrix(x0, y0, side, seed):
        cells = 18
        grid = np.random.default_rng(seed).random((cells, cells)) > 0.5
        grid[:, 0] = True
        grid[-1, :] = True
        cell = side // cells
        block = np.kron(grid, np.ones((cell, cell), bool))
        arr[y0:y0 + block.shape[0], x0:x0 + block.shape[1]][block] = (20, 20, 20)
        m = np.zeros((h, w), bool)
        m[y0:y0 + block.shape[0], x0:x0 + block.shape[1]] = True
        return m

    matrix(195, 500, 162, 3)
    qr = np.zeros((h, w), bool)
    if with_qr:
        qr = matrix(790, 200, 252, 5)
    return arr, qr


def tap_candidates(seg, e, pt, user):
    """Варианты декодера для касания после разбора (касание, без дыр, не фон): [(маска, оценка, доля кадра)]."""
    masks, scores, _ = seg.mask_all(e, [(pt[0], pt[1], 1), (0, 0, -1)])
    out = []
    for i in (1, 2, 3):
        m = postprocess(masks[i], user)
        out.append((m, float(scores[i]), float(m.mean())))
    return out


def choose(cands, policy):
    """Выбор варианта касания: best — лучшая оценка (как сейчас); larger — самый большой из почти таких же
    уверенных (оценка не ниже лучшей − 0,05); largest — самый большой с оценкой ≥ 0,75."""
    ok = [c for c in cands if c[0].any()]
    if not ok:
        return np.zeros_like(cands[0][0]), 0.0
    best = max(ok, key=lambda c: c[1])
    if policy == "best":
        pick = best
    elif policy == "middle":
        # Как ObjectMask.chooseTap: средний по площади из непустых, из двух — меньший.
        by_area = sorted(ok, key=lambda c: (c[2], -c[1]))
        pick = by_area[0] if len(by_area) <= 2 else by_area[len(by_area) // 2]
    elif policy == "larger":
        pick = max((c for c in ok if c[1] >= best[1] - 0.05), key=lambda c: c[2])
    else:
        conf = [c for c in ok if c[1] >= 0.75] or [best]
        pick = max(conf, key=lambda c: c[2])
    return pick[0], pick[1]


def panel(photo, pt, cands, path):
    """Касание и три варианта маски рядом — для глазной проверки."""
    tiles = []
    for m, score, frac in cands:
        t = overlay(photo, m)
        d = ImageDraw.Draw(t)
        d.ellipse((pt[0] - 6, pt[1] - 6, pt[0] + 6, pt[1] + 6), outline=(0, 255, 0), width=3)
        d.rectangle((0, 0, 230, 26), fill=(0, 0, 0))
        d.text((4, 4), f"{score:.2f} / {frac * 100:.1f}%", fill=(255, 255, 255), font=font(18))
        tiles.append(t)
    w, h = tiles[0].size
    sheet = Image.new("RGB", (w * 3, h))
    for i, t in enumerate(tiles):
        sheet.paste(t, (i * w, 0))
    k = min(1.0, 1800 / sheet.width)
    sheet.resize((int(sheet.width * k), int(sheet.height * k))).save(path)


# Касания по фото для глазной проверки: человек, предметы, тонкие конструкции.
PHOTO_TAPS = {
    "astronaut": {"face": (225, 120), "suit": (110, 330), "helmet": (390, 430), "shuttle": (400, 180), "flag": (40, 200)},
    "coffee": {"cup": (290, 150), "spoon": (365, 285), "saucer": (130, 300)},
    "rocket": {"rocket": (322, 260), "tower": (600, 200), "mast": (190, 280)},
    "chelsea": {"eye": (170, 115), "nose": (262, 243)},
}


def label_eval(seg, lama, out):
    """Этикетка с QR вплотную к тексту: качество удаления QR и порча соседних строк при разных запасах маски."""
    img, gt = label_scene(True)
    clean, _ = label_scene(False)
    Image.fromarray(img).save(os.path.join(out, "label.png"))
    e = seg.embed(img)
    h, w = gt.shape
    ys, xs = np.nonzero(gt)
    cx, cy = int(xs.mean()), int(ys.mean())
    strokes = {
        "tap": ([(cx, cy)], 40),
        # Как у владельца: небрежный мазок по QR с заходом за край этикетки на плату.
        "scribble": ([(800, 230), (1080, 260), (810, 330), (1085, 360), (800, 430), (1070, 445)], 44),
        "thin": ([(830, 320), (990, 330)], 18),
    }
    rows = []
    diff = dilate(gt, 6)
    near = dilate(gt, 120) & ~diff
    for sname, (pts, width) in strokes.items():
        user = stroke_mask(h, w, pts, width)
        sam, score, ms, chosen = detect(seg, e, pts, width, user)
        row = {"image": "label", "object": "qr", "stroke": sname, "prompt": chosen, "iou_pred": round(score, 3),
               "iou_sam": round(iou(sam, gt), 3), "decoder_ms": round(ms)}
        if lama is not None:
            variants = [("brush", dilate(user, max(3, object_side(user) * 3 * 0.012))),
                        ("ideal", removal_mask(gt, np.zeros_like(gt), h, w))]
            variants += [(f"auto{round(f * 1000)}", removal_mask(user, sam, h, w, f))
                         for f in (0.012, 0.03)]
            variants += [("halo", removal_halo(user, sam, img))]
            for label, m in variants:
                res, _ = lama_remove(lama, img, m)
                err = np.abs(res.astype(np.float32) - clean)
                row[f"err_{label}"] = round(float(err[diff].mean()), 2)
                row[f"near_{label}"] = round(float(err[near].mean()), 2)
                crop = (slice(140, 760), slice(380, 1110))
                Image.fromarray(res[crop]).save(os.path.join(out, f"label_{sname}_{label}.png"))
                if label in ("auto30", "halo", "brush"):
                    Image.fromarray(np.asarray(overlay(img, m))[crop]).save(os.path.join(out, f"label_{sname}_{label}_mask.png"))
        rows.append(row)
    return rows


def wire_scene(with_bird):
    """Небо с проводом и птицей на нём: при удалении птицы провод должен остаться целым. (изображение, маска птицы, провод)."""
    w, h = 1000, 700
    rng = np.random.default_rng(5)
    y = np.linspace(0, 1, h)[:, None, None]
    sky = np.array([120, 160, 215]) * (1 - y) + np.array([190, 210, 235]) * y + rng.normal(0, 1.5, (h, w, 3))
    img = Image.fromarray(np.clip(sky, 0, 255).astype(np.uint8))
    d = ImageDraw.Draw(img)
    d.line((0, 260, 1000, 420), fill=(40, 40, 45), width=4)
    wire = np.zeros((h, w), bool)
    wm = Image.new("L", (w, h), 0)
    ImageDraw.Draw(wm).line((0, 260, 1000, 420), fill=255, width=4)
    wire = np.asarray(wm) > 127
    bird = np.zeros((h, w), bool)
    if with_bird:
        bm = Image.new("L", (w, h), 0)
        bd = ImageDraw.Draw(bm)
        bd.ellipse((440, 270, 540, 340), fill=255)
        bd.ellipse((505, 245, 545, 285), fill=255)
        bird = np.asarray(bm) > 127
        arr = np.asarray(img).copy()
        arr[bird] = (60, 50, 45)
        img = Image.fromarray(arr)
    return np.asarray(img).copy(), bird, wire


def shadow_scene(with_object):
    """Предмет с мягкой тенью на светлом полу и тёмное пятно рядом (не тень — не трогать).
    (изображение, маска предмета, маска тени, маска пятна)."""
    w, h = 900, 700
    rng = np.random.default_rng(9)
    y = np.linspace(0, 1, h)[:, None, None]
    floor = np.array([214, 206, 196]) * (1 - y) + np.array([190, 182, 170]) * y + rng.normal(0, 2.5, (h, w, 3))
    img = np.clip(floor, 0, 255).astype(np.float32)
    # Тёмное пятно (коврик) правее: того же оттенка, что тень, отдельно от предмета.
    spot = np.zeros((h, w), bool)
    spot[300:420, 690:780] = True
    img[spot] *= 0.62
    obj = np.zeros((h, w), bool)
    shadow = np.zeros((h, w), bool)
    if with_object:
        sm = Image.new("L", (w, h), 0)
        ImageDraw.Draw(sm).ellipse((360, 430, 640, 520), fill=255)
        soft = np.asarray(sm.filter(ImageFilter.GaussianBlur(9)), np.float32) / 255
        shadow = soft > 0.08
        img *= (1 - 0.4 * soft)[..., None]
        om = Image.new("L", (w, h), 0)
        ImageDraw.Draw(om).rounded_rectangle((380, 230, 560, 470), 18, fill=255)
        obj = np.asarray(om) > 127
        img[obj] = (40, 70, 150)
    return np.clip(img, 0, 255).astype(np.uint8), obj, shadow & ~obj, spot


def removal_eval(lama, out):
    """Удаление: LaMa как есть и с очисткой окрестности (declutter) — этикетка, постер, провод в небе."""
    rows = []
    if lama is None:
        return rows
    cases = []
    img, qr = label_scene(True)
    clean, _ = label_scene(False)
    cases.append(("label", img, clean, qr))
    p, objs = poster(True)
    pc, _ = poster(False)
    cases.append(("poster_icon0", p, pc, objs["icon0"]))
    cases.append(("poster_text2", p, pc, objs["text2"]))
    wimg, bird, wire = wire_scene(True)
    wclean, _, _ = wire_scene(False)
    cases.append(("wire", wimg, wclean, bird))
    simg, sobj, sshadow, sspot = shadow_scene(True)
    sclean, _, _, _ = shadow_scene(False)
    cases.append(("shadow", simg, sclean, sobj))
    for name, img, clean, gt in cases:
        h, w = gt.shape
        diff = dilate(gt, 6)
        near = dilate(gt, 120) & ~diff
        if name == "shadow":
            diff = dilate(gt | sshadow, 6)
            near = dilate(gt, 160) & ~diff
        row = {"image": name, "object": "removal", "stroke": "ideal-halo"}
        variants = [("lama", 0, 0.0, False), ("clean", 48, 0.0, False), ("shadow", 48, 0.5, False), ("grain", 48, 0.5, True)]
        for label, zone, sh, gr in variants:
            m = removal_halo(np.zeros_like(gt), gt, img, shadow=sh)
            if name == "shadow":
                row[f"shadow_cover_{label}"] = round(float((m & sshadow).sum() / max(1, sshadow.sum())), 3)
                row[f"spot_taken_{label}"] = round(float((m & sspot).sum() / sspot.sum()), 3)
            res, _ = lama_remove(lama, img, m, clean_zone=zone, grain=gr)
            err = np.abs(res.astype(np.float32) - clean)
            row[f"noise_{label}"] = round(float(noise_level(res, gt & ~dilate(~gt, 3)).mean()), 2)
            row["noise_truth"] = round(float(noise_level(clean, gt & ~dilate(~gt, 3)).mean()), 2)
            row[f"err_{label}"] = round(float(err[diff].mean()), 2)
            row[f"near_{label}"] = round(float(err[near].mean()), 2)
            if name == "wire":
                row[f"wire_{label}"] = round(float(err[wire & diff].mean()), 2)
            ys, xs = np.nonzero(dilate(gt, 90))
            crop = (slice(ys.min(), ys.max()), slice(xs.min(), xs.max()))
            Image.fromarray(res[crop]).save(os.path.join(out, f"removal_{name}_{label}.png"))
        rows.append(row)
    return rows


def tap_eval(seg, poster_img, objects, out, lama=None):
    """Касание: три варианта декодера и правила выбора. Постер и этикетка — IoU с точной маской; фото — картинки."""
    rows = []
    scenes = [("poster", poster_img, objects)]
    limg, lgt = label_scene(True)
    scenes.append(("label", limg, {"qr": lgt}))
    for scene, img, objs in scenes:
        e = seg.embed(img)
        h, w = img.shape[:2]
        for name, gt in objs.items():
            dist = ndimage.distance_transform_edt(gt)
            y, x = np.unravel_index(np.argmax(dist), dist.shape)
            user = stroke_mask(h, w, [(x, y)], 24)
            cands = tap_candidates(seg, e, (x, y), user)
            row = {"image": scene, "object": name, "stroke": "tap-candidates",
                   "cands": [f"{c[1]:.2f}/{c[2] * 100:.1f}%/iou{iou(c[0], gt):.2f}" for c in cands]}
            for policy in ("best", "middle", "larger", "largest"):
                m, sc = choose(cands, policy)
                row[f"iou_{policy}"] = round(iou(m, gt), 3)
            rows.append(row)
            if name in ("icon0", "text2", "qr"):
                panel(img, (x, y), cands, os.path.join(out, f"tap_{scene}_{name}.png"))
    for case, taps in PHOTO_TAPS.items():
        photo = np.asarray(Image.open(os.path.join(IMAGES, case + ".png")).convert("RGB")).copy()
        e = seg.embed(photo)
        h, w = photo.shape[:2]
        for name, pt in taps.items():
            user = stroke_mask(h, w, [pt], 24)
            cands = tap_candidates(seg, e, pt, user)
            row = {"image": case, "object": name, "stroke": "tap-candidates",
                   "cands": [f"{c[1]:.2f}/{c[2] * 100:.1f}%" for c in cands]}
            for policy in ("best", "middle", "larger", "largest"):
                m, sc = choose(cands, policy)
                row[f"area_{policy}"] = round(float(m.mean()) * 100, 1)
            rows.append(row)
            panel(photo, pt, cands, os.path.join(out, f"tap_{case}_{name}.png"))
            if lama is not None:
                # Весь путь приложения: касание → вариант «объект» → кайма → очистка окрестности → LaMa → зерно.
                m, _ = choose(cands, "middle")
                if m.any():
                    rm = removal_halo(user, m, photo)
                    res, _ = lama_remove(lama, photo, rm, clean_zone=48, grain=True)
                    ys, xs = np.nonzero(dilate(rm, 40))
                    crop = (slice(ys.min(), ys.max() + 1), slice(xs.min(), xs.max() + 1))
                    pair = np.concatenate([np.asarray(overlay(photo, rm))[crop], res[crop]], 1)
                    Image.fromarray(pair).save(os.path.join(out, f"app_{case}_{name}.png"))
    return rows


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
                    variants += [("halo", removal_halo(user, sam, img))]
                    near = dilate(gt, 120) & ~diff
                    for label, m in variants:
                        res, lms = lama_remove(lama, img, m)
                        err = np.abs(res.astype(np.float32) - clean)
                        row[f"err_{label}"] = round(float(err[diff].mean()), 2)
                        # Порча соседнего: отличие от чистого фона рядом с объектом, но вне него.
                        row[f"near_{label}"] = round(float(err[near].mean()), 2)
                        row["lama_ms"] = round(lms)
                        ys, xs = np.nonzero(dilate(gt, 60))
                        crop = (slice(ys.min(), ys.max()), slice(xs.min(), xs.max()))
                        Image.fromarray(res[crop]).save(os.path.join(out, f"poster_{name}_{sname}_{label}.png"))
                        if label in ("brush", "auto12", "auto30"):
                            Image.fromarray(np.asarray(overlay(img, m))[crop]).save(
                                os.path.join(out, f"poster_{name}_{sname}_{label}_mask.png"))
                rows.append(row)

    rows += removal_eval(lama, out)
    rows += label_eval(seg, lama, out)
    rows += tap_eval(seg, img, objects, out, lama)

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
                    m = removal_halo(user, sam, photo)
                    res, _ = lama_remove(lama, photo, m)
                    Image.fromarray(res).save(os.path.join(out, f"{case}_{sname}_{mode}_removed.png"))
                    res, _ = lama_remove(lama, photo, m, clean_zone=48)
                    Image.fromarray(res).save(os.path.join(out, f"{case}_{sname}_{mode}_removed_clean.png"))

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
