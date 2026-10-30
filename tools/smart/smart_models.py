"""
Модели умного поиска: выбор и экспорт.

1. Поиск по содержимому. Кандидаты — компактные CLIP-модели (MobileCLIP, MobileCLIP2). Для каждой: точность
   на фото COCO val2017 (есть ли на снимке кот, машина, пицца…; правило «понятие среди K лучших из словаря»),
   время кодировщика изображения в ONNX Runtime на процессоре, размер. На телефон идёт только кодировщик
   изображения; векторы русских понятий словаря (concepts.tsv) считаются здесь, текстовый кодировщик не нужен.
2. Текст на фото (OCR): PP-OCRv5 mobile — детектор строк и распознаватель восточнославянских языков (русский,
   украинский, белорусский, английский). Эталонный конвейер на Python (тот же, что в приложении), проверка
   на синтетических русских надписях: доля верных символов.

Картинки COCO не сохраняются — только числа. Запуск:
python smart_models.py <instances_val2017.json> <каталог картинок> <выход>
"""
import io
import json
import math
import os
import sys
import time
import urllib.request

import numpy as np
import onnx
import onnxruntime as ort
import torch
from PIL import Image, ImageDraw, ImageFilter, ImageFont

torch.set_num_threads(4)
HERE = os.path.dirname(os.path.abspath(__file__))

# Сравнение 30.10.2026 (1500 фото COCO, правило «среди k лучших»): MobileCLIP2-S0 — точность 0,878, полнота 0,537,
# 38 мс, 11,4 млн; MobileCLIP-S1 — 0,862/0,573, 72 мс, 21,5 млн; MobileCLIP2-S2 — 0,856/0,600, 106 мс, 35,7 млн;
# MobileCLIP-S2 — 0,854/0,612, 109 мс, 35,7 млн. Выбран S0: втрое быстрее индексация и вчетверо меньше при той же точности.
CANDIDATES = [("MobileCLIP2-S0", "dfndr2b")]
TEMPLATES = ["a photo of a {}.", "a photo of the {}.", "a close-up photo of a {}.", "a blurry photo of a {}.",
             "a cropped photo of a {}.", "a bright photo of a {}.", "a dark photo of a {}.", "a picture of {}."]
# Понятие словаря -> категория COCO (проверка «есть на снимке»).
COCO_MAP = {"cat": "cat", "dog": "dog", "car": "car", "bus": "bus", "truck": "truck", "motorcycle": "motorcycle",
            "bicycle": "bicycle", "train": "train", "airplane": "airplane", "boat": "boat", "bird": "bird",
            "horse": "horse", "sheep": "sheep", "cow": "cow", "elephant": "elephant", "bear": "bear",
            "pizza": "pizza", "cake": "cake", "sandwich": "sandwich", "banana": "banana", "television": "tv",
            "computer": "laptop", "bed": "bed", "phone": "cell phone", "book": "book", "clock": "clock"}


def concepts():
    rows = []
    for line in open(os.path.join(HERE, "concepts.tsv"), encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        en, ru = line.split("\t")
        rows.append((en, ru))
    return rows


def coco_images(ann_path, cache, limit):
    from pycocotools.coco import COCO
    coco = COCO(ann_path)
    names = {c["id"]: c["name"] for c in coco.loadCats(coco.getCatIds())}
    ids = sorted(coco.getImgIds())[:limit]
    out = []
    os.makedirs(cache, exist_ok=True)
    for img_id in ids:
        info = coco.loadImgs(img_id)[0]
        path = os.path.join(cache, info["file_name"])
        if not os.path.exists(path):
            for attempt in range(3):
                try:
                    urllib.request.urlretrieve(info["coco_url"], path)
                    break
                except Exception:
                    time.sleep(2)
        if not os.path.exists(path):
            continue
        area = info["width"] * info["height"]
        present, faint = set(), set()
        for a in coco.loadAnns(coco.getAnnIds(imgIds=img_id, iscrowd=None)):
            n = names[a["category_id"]]
            (present if a["area"] >= 0.01 * area else faint).add(n)
        out.append((path, present, faint - present))
    return out


def reparameterize(model):
    for mod in ("timm.utils.model", "open_clip.utils", "mobileclip.modules.common.mobileone"):
        try:
            m = __import__(mod, fromlist=["reparameterize_model"])
            return m.reparameterize_model(model)
        except Exception:
            continue
    return model


class Visual(torch.nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, image):
        f = self.model.encode_image(image)
        return f / f.norm(dim=-1, keepdim=True)


def preprocess_cfg(model, preprocess):
    size = 256
    mean, std = (0.0, 0.0, 0.0), (1.0, 1.0, 1.0)
    cfg = getattr(model.visual, "preprocess_cfg", None) or {}
    if cfg:
        size = cfg.get("size", size)
        size = size[0] if isinstance(size, (list, tuple)) else size
        mean = tuple(cfg.get("mean", mean))
        std = tuple(cfg.get("std", std))
    else:
        for t in getattr(preprocess, "transforms", []):
            if t.__class__.__name__ == "Normalize":
                mean, std = tuple(t.mean), tuple(t.std)
            if t.__class__.__name__ == "CenterCrop":
                size = t.size[0] if isinstance(t.size, (list, tuple)) else t.size
    return int(size), [float(x) for x in mean], [float(x) for x in std]


def prepare(path, size, mean, std):
    """Как в приложении: короткая сторона к size (билинейно, со сглаживанием), центральный квадрат."""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    k = size / min(w, h)
    im = im.resize((max(size, round(w * k)), max(size, round(h * k))), Image.BILINEAR, reducing_gap=2.0)
    w, h = im.size
    left, top = (w - size) // 2, (h - size) // 2
    im = im.crop((left, top, left + size, top + size))
    x = np.asarray(im, dtype=np.float32) / 255.0
    x = (x - np.array(mean, np.float32)) / np.array(std, np.float32)
    return x.transpose(2, 0, 1)[None]


def text_bank(model, tokenizer, rows):
    vecs = []
    with torch.no_grad():
        for en, _ in rows:
            t = tokenizer([tpl.format(en) for tpl in TEMPLATES])
            f = model.encode_text(t)
            f = f / f.norm(dim=-1, keepdim=True)
            m = f.mean(0)
            vecs.append((m / m.norm()).numpy())
    return np.stack(vecs).astype(np.float32)


def evaluate_rule(probs_all, truth, faint, rows, k, pmin):
    """Понятие найдено, если оно среди k лучших для снимка и его вероятность >= pmin (softmax по словарю)."""
    idx = {en: i for i, (en, _) in enumerate(rows)}
    tp = fp = fn = 0
    per = {}
    for en, cat in COCO_MAP.items():
        if en not in idx:
            continue
        c = idx[en]
        t = f = n = 0
        for probs, present, weak in zip(probs_all, truth, faint):
            top = np.argsort(-probs)[:k]
            hit = c in top and probs[c] >= pmin
            if cat in present:
                t += hit
                n += not hit
            elif hit and cat not in weak:
                f += 1
        per[en] = (t, f, n)
        tp += t; fp += f; fn += n
    prec = tp / max(1, tp + fp)
    rec = tp / max(1, tp + fn)
    return prec, rec, per


def export_visual(model, size, path):
    vis = Visual(model).eval()
    dummy = torch.zeros(1, 3, size, size)
    torch.onnx.export(vis, dummy, path, input_names=["image"], output_names=["embedding"], opset_version=17,
                      dynamic_axes={"image": {0: "n"}, "embedding": {0: "n"}}, dynamo=False)
    return vis


def ort_session(path):
    so = ort.SessionOptions()
    so.intra_op_num_threads = 4
    return ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])


def clip_part(ann, cache, out, limit):
    import open_clip
    rows = concepts()
    imgs = coco_images(ann, cache, limit)
    print(f"COCO images: {len(imgs)}", flush=True)
    report = {}
    best = None
    for name, tag in CANDIDATES:
        try:
            model, _, preprocess = open_clip.create_model_and_transforms(name, pretrained=tag)
            tokenizer = open_clip.get_tokenizer(name)
        except Exception as e:
            print(f"skip {name}: {e}", flush=True)
            report[name] = {"error": str(e)[:300]}
            continue
        model.eval()
        model = reparameterize(model)
        size, mean, std = preprocess_cfg(model, preprocess)
        bank = text_bank(model, tokenizer, rows)
        onnx_path = os.path.join(out, f"{name}_visual.onnx")
        export_visual(model, size, onnx_path)
        sess = ort_session(onnx_path)
        scale = float(model.logit_scale.exp().item()) if hasattr(model, "logit_scale") else 100.0
        probs_all, truth, faint, times = [], [], [], []
        for path, present, weak in imgs:
            x = prepare(path, size, mean, std)
            t0 = time.perf_counter()
            e = sess.run(None, {"image": x})[0][0]
            times.append(time.perf_counter() - t0)
            logits = scale * (bank @ e)
            p = np.exp(logits - logits.max())
            probs_all.append(p / p.sum())
            truth.append(present)
            faint.append(weak)
        params = sum(p.numel() for p in model.visual.parameters())
        rules = {}
        for k in (1, 2, 3, 5):
            for pmin in (0.0, 0.05, 0.1, 0.2):
                prec, rec, _ = evaluate_rule(probs_all, truth, faint, rows, k, pmin)
                rules[f"k{k}_p{pmin}"] = (round(prec, 3), round(rec, 3))
        # Правило по умолчанию: точность важнее полноты (лишний снимок в выдаче раздражает больше).
        chosen = max(rules.items(), key=lambda kv: (kv[1][0] >= 0.85, kv[1][1] if kv[1][0] >= 0.85 else kv[1][0]))
        prec, rec, per = evaluate_rule(probs_all, truth, faint, rows, int(chosen[0][1]), float(chosen[0].split("_p")[1]))
        report[name] = {"pretrained": tag, "size": size, "mean": mean, "std": std, "params_visual": params,
                        "onnx_mb": round(os.path.getsize(onnx_path) / 1e6, 1),
                        "ms_per_image": round(1000 * float(np.median(times)), 1), "rules": rules,
                        "chosen_rule": chosen[0], "precision": round(prec, 3), "recall": round(rec, 3),
                        "per_concept": per, "logit_scale": scale}
        print(name, json.dumps({k: v for k, v in report[name].items() if k not in ("rules", "per_concept")}), flush=True)
        f1 = 2 * prec * rec / max(1e-6, prec + rec)
        # Лучшая по F1 при точности >= 0,85; при близком F1 (±0,02) — более лёгкая.
        if prec >= 0.85 and (best is None or f1 > best[1] + 0.02 or (abs(f1 - best[1]) <= 0.02 and params < best[2])):
            best = (name, f1, params, model, bank, size, mean, std, scale, chosen[0], onnx_path)
    json.dump(report, open(os.path.join(out, "clip_report.json"), "w"), indent=1, ensure_ascii=False,
              default=lambda o: o.item() if hasattr(o, "item") else str(o))
    if best is None:
        raise SystemExit("no CLIP candidate reached precision 0.85")
    name, f1, params, model, bank, size, mean, std, scale, rule, onnx_path = best
    print(f"chosen {name} f1 {f1:.3f}", flush=True)
    # Кодировщик с весами float16 (расчёт во float32), проверка совпадения векторов.
    sys.path.insert(0, os.path.join(HERE, "..", "models"))
    from fp16_weights import convert
    final = os.path.join(out, "publish", "clip_image.onnx")
    os.makedirs(os.path.dirname(final), exist_ok=True)
    convert(onnx_path, final)
    a, b = ort_session(onnx_path), ort_session(final)
    cos = []
    for path, _, _ in imgs[:40]:
        x = prepare(path, size, mean, std)
        e1 = a.run(None, {"image": x})[0][0]
        e2 = b.run(None, {"image": x})[0][0]
        cos.append(float(e1 @ e2))
    if min(cos) < 0.999:
        raise SystemExit(f"fp16 weights changed embeddings: min cos {min(cos)}")
    rows = concepts()
    bank.astype("<f2").tofile(os.path.join(out, "publish", "concepts.bin"))
    with open(os.path.join(out, "publish", "concepts.txt"), "w", encoding="utf-8") as f:
        for en, ru in rows:
            f.write(f"{en}\t{ru}\n")
    k, pmin = int(rule[1]), float(rule.split("_p")[1])
    return {"model": name, "pretrained": report[name]["pretrained"], "size": size, "mean": mean, "std": std,
            "dim": int(bank.shape[1]), "concepts": len(rows), "logit_scale": scale, "top_k": k, "min_prob": pmin,
            "fp16_min_cos": round(min(cos), 5)}


# ---------------- OCR ----------------

def find_ocr_models(dest):
    from huggingface_hub import HfApi, hf_hub_download
    api = HfApi()
    found = {}
    for repo, key in (("PaddlePaddle/PP-OCRv5_mobile_det_onnx", "det"), ("PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx", "rec")):
        try:
            files = api.list_repo_files(repo)
            print(repo, files, flush=True)
            onnx_name = next(f for f in files if f.endswith(".onnx"))
            found[key] = hf_hub_download(repo, onnx_name, local_dir=os.path.join(dest, key))
            ymls = [f for f in files if f.endswith((".yml", ".yaml"))]
            if ymls:
                found[key + "_yml"] = hf_hub_download(repo, ymls[0], local_dir=os.path.join(dest, key))
            found[key + "_repo"] = repo
        except Exception as e:
            print(f"official {repo}: {e}", flush=True)
    if "det" not in found or "rec" not in found:
        repo = "monkt/paddleocr-onnx"
        files = api.list_repo_files(repo)
        print(repo, files, flush=True)
        if "det" not in found:
            det = next(f for f in files if "det" in f and f.endswith(".onnx") and "v5" in f.lower()) if any("v5" in f.lower() and "det" in f for f in files) else next(f for f in files if "det" in f and f.endswith(".onnx"))
            found["det"] = hf_hub_download(repo, det, local_dir=os.path.join(dest, "det"))
            found["det_repo"] = f"{repo}/{det}"
        if "rec" not in found:
            rec = next(f for f in files if "eslav" in f and f.endswith(".onnx"))
            found["rec"] = hf_hub_download(repo, rec, local_dir=os.path.join(dest, "rec"))
            found["rec_repo"] = f"{repo}/{rec}"
            dicts = [f for f in files if "eslav" in f and f.endswith(".txt")]
            if dicts:
                found["rec_dict"] = hf_hub_download(repo, dicts[0], local_dir=os.path.join(dest, "rec"))
    return found


def load_dict(found):
    import yaml
    chars = None
    if "rec_yml" in found:
        cfg = yaml.safe_load(open(found["rec_yml"], encoding="utf-8"))
        chars = (cfg.get("PostProcess") or {}).get("character_dict")
    if chars is None and "rec_dict" in found:
        chars = [l.rstrip("\n") for l in open(found["rec_dict"], encoding="utf-8")]
    if chars is None:
        raise SystemExit("no recognition dictionary")
    return chars


def det_boxes(sess, rgb, limit=960, thresh=0.3, box_thresh=0.6, unclip=1.6):
    """Тот же алгоритм, что в приложении: карта вероятностей, связные области, рамка с запасом."""
    h, w = rgb.shape[:2]
    k = min(1.0, limit / max(h, w))
    nh, nw = max(32, int(round(h * k / 32)) * 32), max(32, int(round(w * k / 32)) * 32)
    im = np.asarray(Image.fromarray(rgb).resize((nw, nh), Image.BILINEAR), dtype=np.float32) / 255.0
    # PaddleOCR подаёт кадр в порядке BGR и нормирует каналы в этом порядке (как приложение).
    im = (im[:, :, ::-1] - np.array([0.485, 0.456, 0.406], np.float32)) / np.array([0.229, 0.224, 0.225], np.float32)
    x = im.transpose(2, 0, 1)[None].copy()
    prob = sess.run(None, {sess.get_inputs()[0].name: x})[0][0, 0]
    from scipy import ndimage
    lab, n = ndimage.label(prob > thresh)
    boxes = []
    for i, sl in enumerate(ndimage.find_objects(lab)):
        if sl is None:
            continue
        region = lab[sl] == i + 1
        area = int(region.sum())
        if area < 8:
            continue
        score = float(prob[sl][region].mean())
        if score < box_thresh:
            continue
        y0, y1, x0, x1 = sl[0].start, sl[0].stop, sl[1].start, sl[1].stop
        bw, bh = x1 - x0, y1 - y0
        d = area * unclip / (2 * (bw + bh))
        boxes.append(((x0 - d) * w / nw, (y0 - d) * h / nh, (x1 + d) * w / nw, (y1 + d) * h / nh))
    boxes.sort(key=lambda b: (round(b[1] / 16), b[0]))
    return boxes


def rec_text(sess, rgb, box, chars):
    h, w = rgb.shape[:2]
    x0, y0, x1, y1 = max(0, int(box[0])), max(0, int(box[1])), min(w, int(math.ceil(box[2]))), min(h, int(math.ceil(box[3])))
    if x1 - x0 < 4 or y1 - y0 < 4:
        return ""
    crop = Image.fromarray(rgb[y0:y1, x0:x1])
    tw = max(16, min(1280, int(math.ceil(48 * (x1 - x0) / (y1 - y0)))))
    im = np.asarray(crop.resize((tw, 48), Image.BILINEAR), dtype=np.float32) / 255.0
    im = (im - 0.5) / 0.5
    x = im[:, :, ::-1].transpose(2, 0, 1)[None].copy()
    out = sess.run(None, {sess.get_inputs()[0].name: x})[0][0]
    ids = out.argmax(-1)
    text, prev = [], -1
    for t in ids:
        if t != prev and t != 0:
            text.append(chars[t - 1] if t - 1 < len(chars) else " ")
        prev = t
    return "".join(text)


def cer(ref, hyp):
    a, b = ref.lower(), hyp.lower()
    d = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(b) + 1):
            cur = d[j]
            d[j] = min(d[j] + 1, d[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
            prev = cur
    return d[len(b)] / max(1, len(a))


def ocr_samples():
    phrases = ["Счёт на оплату № 1452", "Паспорт гражданина", "Махачкала, ул. Ленина 12", "Нимесулид 100 мг",
               "Аспирин кардио", "Скидка 30% на всё", "Договор аренды квартиры", "Расписание поездов",
               "Wi-Fi пароль: kavkaz2026", "Итого к оплате 2 340 ₽"]
    fonts = ["/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf",
             "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"]
    from skimage import data
    backs = [np.full((480, 720, 3), 245, np.uint8), np.asarray(Image.fromarray(data.coffee()).resize((720, 480))),
             np.asarray(Image.fromarray(data.astronaut()).resize((720, 480)))]
    rng = np.random.default_rng(1)
    out = []
    for i, ph in enumerate(phrases):
        back = backs[i % 3].copy()
        im = Image.fromarray(back)
        d = ImageDraw.Draw(im)
        size = [22, 30, 40][i % 3]
        font = ImageFont.truetype(fonts[i % 3], size)
        x, y = 30 + int(rng.integers(0, 60)), 60 + int(rng.integers(0, 300))
        tb = d.textbbox((x, y), ph, font=font)
        if i % 3 != 0:
            d.rectangle((tb[0] - 10, tb[1] - 8, tb[2] + 10, tb[3] + 8), fill=(250, 250, 250))
        d.text((x, y), ph, font=font, fill=(25, 25, 30))
        if i % 2:
            im = im.filter(ImageFilter.GaussianBlur(0.8))
        buf = io.BytesIO()
        im.save(buf, "JPEG", quality=70)
        out.append((ph, np.asarray(Image.open(io.BytesIO(buf.getvalue())).convert("RGB"))))
    return out


def ocr_part(out):
    found = find_ocr_models(os.path.join(out, "ocr_src"))
    chars = load_dict(found)
    det, rec = ort_session(found["det"]), ort_session(found["rec"])
    results, errs, times = [], [], []
    for ph, rgb in ocr_samples():
        t0 = time.perf_counter()
        boxes = det_boxes(det, rgb)
        texts = [rec_text(rec, rgb, b, chars) for b in boxes]
        times.append(time.perf_counter() - t0)
        best = min(texts, key=lambda t: cer(ph, t)) if texts else ""
        errs.append(cer(ph, best))
        results.append({"ref": ph, "best": best, "all": texts, "cer": round(errs[-1], 3)})
    report = {"det": found.get("det_repo"), "rec": found.get("rec_repo"), "dict_size": len(chars),
              "mean_cer": round(float(np.mean(errs)), 3), "ms_per_image": round(1000 * float(np.median(times))),
              "samples": results,
              "det_mb": round(os.path.getsize(found["det"]) / 1e6, 1), "rec_mb": round(os.path.getsize(found["rec"]) / 1e6, 1)}
    json.dump(report, open(os.path.join(out, "ocr_report.json"), "w"), indent=1, ensure_ascii=False)
    print("OCR", json.dumps({k: v for k, v in report.items() if k != "samples"}, ensure_ascii=False), flush=True)
    for r in results:
        print("  ", r["ref"], "->", r["best"], r["cer"], flush=True)
    if report["mean_cer"] > 0.15:
        raise SystemExit(f"OCR too inaccurate: CER {report['mean_cer']}")
    pub = os.path.join(out, "publish")
    os.makedirs(pub, exist_ok=True)
    import shutil
    shutil.copy(found["det"], os.path.join(pub, "ocr_det.onnx"))
    shutil.copy(found["rec"], os.path.join(pub, "ocr_rec.onnx"))
    with open(os.path.join(pub, "ocr_dict.txt"), "w", encoding="utf-8") as f:
        for c in chars:
            f.write(c + "\n")
    return {"det": report["det"], "rec": report["rec"], "dict_size": len(chars), "mean_cer": report["mean_cer"]}


def main():
    ann, cache, out = sys.argv[1:4]
    os.makedirs(out, exist_ok=True)
    meta = {"ocr": ocr_part(out), "clip": clip_part(ann, cache, out, int(os.environ.get("COCO_LIMIT", "1500")))}
    json.dump(meta, open(os.path.join(out, "publish", "smart_meta.json"), "w"), indent=1, ensure_ascii=False)
    print(json.dumps(meta, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
