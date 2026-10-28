"""
Общая проверка умного ластика на сотнях настоящих фото (COCO val2017, 80 видов объектов: люди, посуда, машины,
животные, мебель…), а не на одном примере.

1. Выделение касанием: точка внутри объекта (самая глубокая и случайная) → тот же разбор, что в приложении
   (варианты декодера, выбор, кайма). Против точной маски COCO: IoU, «точно» (IoU ≥ 0,8), «сползло» (больше
   20 % выделения вне объекта), «мало» (взято меньше половины объекта). Сравниваются правила выбора варианта.
2. Удаление: объект из одного фото вклеивается в другое (правда — фото без вклейки), касание по нему → весь
   путь приложения → ошибка в месте объекта и порча рядом. Сравниваются варианты конвейера.

Картинки COCO не сохраняются (чужие фото, в т. ч. люди) — только числа.
Запуск: python coco_bench.py <instances_val2017.json> <каталог для картинок> <каталог ONNX> <lama.onnx> <выход>
"""
import json
import os
import sys
import urllib.request
from collections import defaultdict

import numpy as np
from PIL import Image
from scipy import ndimage

import segment_eval as ev

RNG = np.random.default_rng(2026)


def load(ann_path):
    from pycocotools.coco import COCO
    return COCO(ann_path)


def pick_instances(coco, limit=420, per_cat=6):
    """Объекты 0,5–35 % кадра, не толпа, не больше [per_cat] на вид, по одному на фото — разнообразно."""
    by_cat = defaultdict(list)
    used = set()
    ids = coco.getImgIds()
    RNG.shuffle(ids)
    for img_id in ids:
        info = coco.loadImgs(img_id)[0]
        area_img = info["width"] * info["height"]
        anns = [a for a in coco.loadAnns(coco.getAnnIds(imgIds=img_id, iscrowd=False))
                if 0.005 <= a["area"] / area_img <= 0.35]
        RNG.shuffle(anns)
        for a in anns:
            if len(by_cat[a["category_id"]]) < per_cat and img_id not in used:
                by_cat[a["category_id"]].append(a)
                used.add(img_id)
                break
    out = [a for v in by_cat.values() for a in v]
    RNG.shuffle(out)
    return out[:limit]


def image(coco, img_id, cache):
    info = coco.loadImgs(img_id)[0]
    path = os.path.join(cache, info["file_name"])
    if not os.path.exists(path):
        urllib.request.urlretrieve(info["coco_url"], path)
    return np.asarray(Image.open(path).convert("RGB")).copy()


def tap_points(gt):
    """Самая глубокая точка и случайная точка в глубине объекта (не у края)."""
    dist = ndimage.distance_transform_edt(gt)
    y, x = np.unravel_index(np.argmax(dist), dist.shape)
    deep = np.argwhere(dist >= max(2.0, dist.max() * 0.35))
    ry, rx = deep[RNG.integers(len(deep))]
    return [("deep", (int(x), int(y))), ("random", (int(rx), int(ry)))]


def score(sel, gt):
    s = sel.sum()
    inter = (sel & gt).sum()
    union = (sel | gt).sum()
    iou = inter / max(1, union)
    outside = (sel & ~ev.dilate(gt, 3)).sum() / max(1, s)
    cover = inter / max(1, gt.sum())
    return float(iou), float(outside), float(cover), bool(s > 0)


def selection_bench(coco, anns, seg, cache, policies):
    stats = {p: [] for p in policies}
    per_cat = defaultdict(lambda: defaultdict(list))
    last = None
    for a in anns:
        img = image(coco, a["image_id"], cache)
        gt = coco.annToMask(a).astype(bool)
        if last != a["image_id"]:
            e = seg.embed(img)
            last = a["image_id"]
        h, w = gt.shape
        cat = coco.loadCats(a["category_id"])[0]["name"]
        for kind, pt in tap_points(gt):
            user = ev.stroke_mask(h, w, [pt], max(12, max(h, w) * 0.03))
            cands = ev.tap_candidates(seg, e, pt, user)
            for p in policies:
                m, _ = ev.choose(cands, p)
                stats[p].append(score(m, gt))
                if kind == "deep":
                    per_cat[p][cat].append(score(m, gt)[0])
    summary = {}
    for p, v in stats.items():
        arr = np.array([[x[0], x[1], x[2], x[3]] for x in v], dtype=np.float64)
        iou, outside, cover, found = arr.T
        summary[p] = {
            "taps": len(v),
            "iou_median": round(float(np.median(iou)), 3),
            "iou_mean": round(float(iou.mean()), 3),
            "exact_share": round(float((iou >= 0.8).mean()), 3),
            "leak_share": round(float((outside > 0.2).mean()), 3),
            "small_share": round(float(((cover < 0.5) & (found > 0)).mean()), 3),
            "nothing_share": round(float((found == 0).mean()), 3),
        }
        worst = sorted(((float(np.mean(x)), c) for c, x in per_cat[p].items()))[:8]
        summary[p]["worst_categories"] = [f"{c} {v:.2f}" for v, c in worst]
    return summary


def removal_bench(coco, anns, seg, lama, cache, variants, limit=60):
    """Вклейка объекта в другое фото → касание → удаление. Правда — фото до вклейки."""
    rows = defaultdict(list)
    donors = anns[:limit]
    hosts = anns[limit:limit * 2] if len(anns) >= limit * 2 else anns[::-1][:limit]
    for donor, host in zip(donors, hosts):
        src = image(coco, donor["image_id"], cache)
        m = coco.annToMask(donor).astype(bool)
        bg = image(coco, host["image_id"], cache)
        ys, xs = np.nonzero(m)
        obj = src[ys.min():ys.max() + 1, xs.min():xs.max() + 1]
        om = m[ys.min():ys.max() + 1, xs.min():xs.max() + 1]
        k = min(1.0, 0.45 * min(bg.shape[0] / om.shape[0], bg.shape[1] / om.shape[1]))
        if k < 1:
            nh, nw = max(8, int(om.shape[0] * k)), max(8, int(om.shape[1] * k))
            obj = np.asarray(Image.fromarray(obj).resize((nw, nh), Image.BILINEAR))
            om = np.asarray(Image.fromarray(om.astype(np.uint8) * 255).resize((nw, nh), Image.NEAREST)) > 127
        oh, ow = om.shape
        top = int(RNG.integers(0, bg.shape[0] - oh + 1))
        left = int(RNG.integers(0, bg.shape[1] - ow + 1))
        img = bg.copy()
        gt = np.zeros(bg.shape[:2], bool)
        region = img[top:top + oh, left:left + ow]
        region[om] = obj[om]
        gt[top:top + oh, left:left + ow] = om
        e = seg.embed(img)
        h, w = gt.shape
        _, pt = tap_points(gt)[0]
        user = ev.stroke_mask(h, w, [pt], max(12, max(h, w) * 0.03))
        sel, _ = ev.choose(ev.tap_candidates(seg, e, pt, user), "middle")
        diff = ev.dilate(gt, 4)
        near = ev.dilate(gt, max(20, int(ev.object_side(gt) * 0.6))) & ~ev.dilate(gt, 8)
        for name, (zone, grain, halo) in variants.items():
            sm = sel if sel.any() else user
            mask = ev.removal_halo(user, sm, img) if halo else ev.removal_mask(user, sm, h, w)
            res, _ = ev.lama_remove(lama, img, mask, clean_zone=zone, grain=grain)
            err = np.abs(res.astype(np.float32) - bg.astype(np.float32))
            missed = (gt & ~mask).sum() / gt.sum()
            rows[name].append((float(err[diff].mean()), float(err[near].mean()), float(missed)))
    out = {}
    for name, v in rows.items():
        arr = np.array(v)
        out[name] = {"cases": len(v), "err_object": round(float(arr[:, 0].mean()), 2),
                     "err_near": round(float(arr[:, 1].mean()), 2),
                     "object_left_share": round(float((arr[:, 2] > 0.05).mean()), 3)}
    return out


def main(ann_path, cache, models, lama_path, out, removal="true"):
    os.makedirs(cache, exist_ok=True)
    os.makedirs(out, exist_ok=True)
    coco = load(ann_path)
    anns = pick_instances(coco)
    seg = ev.Segmenter(os.path.join(models, "mobilesam_encoder.onnx"), os.path.join(models, "mobilesam_decoder.onnx"))
    report = {"instances": len(anns)}
    report["selection"] = selection_bench(coco, anns, seg, cache, ["best", "middle", "larger", "largest"])
    # Другие модели выделения (SAM 2.1), если экспортированы рядом: тот же набор касаний.
    from compare_segmenters import Sam2Segmenter
    for kind in ("tiny", "small"):
        d = os.path.join(os.path.dirname(models.rstrip("/")), f"models_sam2_{kind}")
        if os.path.exists(os.path.join(d, "sam2_encoder.onnx")):
            other = Sam2Segmenter(os.path.join(d, "sam2_encoder.onnx"), os.path.join(d, "sam2_decoder.onnx"))
            report[f"selection_sam2_{kind}"] = selection_bench(coco, anns, other, cache, ["best", "middle", "larger"])
    print(json.dumps(report, ensure_ascii=False, indent=1), flush=True)
    if removal == "true" and lama_path and os.path.exists(lama_path):
        lama = ev.session(lama_path)
        report["removal"] = removal_bench(coco, anns, seg, lama, cache, {
            "lama": (0, False, False),
            "halo": (0, False, True),
            "halo+clean": (48, False, True),
            "halo+clean+grain": (48, True, True),
        })
    with open(os.path.join(out, "coco_bench.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main(*sys.argv[1:7])
