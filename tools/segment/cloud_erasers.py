"""
Проверка бесплатных облачных ластиков высшего уровня (Hugging Face Spaces на бесплатных GPU) на тех же фото,
что и ластик приложения: ObjectClear (CVPR 2026) и OmniEraser. Маска — та же, что строит приложение.

1. Описание API каждого Space (имена функций и параметров).
2. Попытка удаления на нескольких сценах; результаты — картинки рядом с результатом приложения.

Запуск: python cloud_erasers.py <каталог ONNX> <lama.onnx> <выход>
"""
import json
import os
import sys
import time
import traceback

import numpy as np
from PIL import Image

import segment_eval as ev

SPACES = ["jixin0101/ObjectClear", "theSure/Omnieraser"]
CASES = [("coffee", "spoon"), ("coffee", "cup"), ("astronaut", "shuttle"), ("rocket", "mast"), ("astronaut", "helmet")]


def describe(name):
    from gradio_client import Client
    c = Client(name, verbose=False)
    return c, c.view_api(return_format="dict", print_info=False)


def main(models, lama_path, out):
    os.makedirs(out, exist_ok=True)
    report = {}
    clients = {}
    for name in SPACES:
        try:
            c, api = describe(name)
            clients[name] = c
            report[name] = {"api": api}
        except Exception as e:
            report[name] = {"error": f"{type(e).__name__}: {str(e)[:300]}"}
    with open(os.path.join(out, "cloud_api.json"), "w") as fp:
        json.dump(report, fp, ensure_ascii=False, indent=1, default=str)
    print(json.dumps(report, ensure_ascii=False, indent=1, default=str)[:6000])

    seg = ev.Segmenter(os.path.join(models, "mobilesam_encoder.onnx"), os.path.join(models, "mobilesam_decoder.onnx"))
    lama = ev.session(lama_path)
    for case, tap in CASES:
        photo = np.asarray(Image.open(os.path.join(ev.IMAGES, case + ".png")).convert("RGB")).copy()
        pt = ev.PHOTO_TAPS[case][tap]
        h, w = photo.shape[:2]
        e = seg.embed(photo)
        user = ev.stroke_mask(h, w, [pt], 24)
        m, _ = ev.choose(ev.tap_candidates(seg, e, pt, user), "middle")
        mask = ev.removal_halo(user, m, photo)
        Image.fromarray(photo).save(os.path.join(out, f"in_{case}_{tap}.png"))
        Image.fromarray((mask * 255).astype(np.uint8)).save(os.path.join(out, f"mask_{case}_{tap}.png"))
        app, _ = ev.lama_remove(lama, photo, mask, clean_zone=48, grain=True)
        tiles = [np.asarray(ev.overlay(photo, mask)), app]
        for name, c in clients.items():
            res = None
            t = time.time()
            try:
                res = call(name, c, os.path.join(out, f"in_{case}_{tap}.png"), os.path.join(out, f"mask_{case}_{tap}.png"))
                report[name].setdefault("runs", []).append({"case": f"{case}_{tap}", "s": round(time.time() - t, 1)})
            except Exception as e:
                report[name].setdefault("runs", []).append({"case": f"{case}_{tap}", "error": f"{type(e).__name__}: {str(e)[:300]}"})
                traceback.print_exc()
            if res is not None:
                tiles.append(np.asarray(Image.open(res).convert("RGB").resize((w, h), Image.BICUBIC)))
            else:
                tiles.append(np.zeros_like(photo))
        Image.fromarray(np.concatenate(tiles, 1)).save(os.path.join(out, f"cloud_{case}_{tap}.png"))
        with open(os.path.join(out, "cloud_api.json"), "w") as fp:
            json.dump(report, fp, ensure_ascii=False, indent=1, default=str)
    print(json.dumps({k: v.get("runs", v.get("error")) for k, v in report.items()}, ensure_ascii=False, indent=1))


def call(name, client, image_path, mask_path):
    """Вызов по описанию API: первая функция, принимающая изображения; маска — вторым изображением или слоем."""
    from gradio_client import handle_file
    api = client.view_api(return_format="dict", print_info=False)
    endpoints = api.get("named_endpoints", {})
    for ep, spec in endpoints.items():
        params = spec.get("parameters", [])
        kinds = [str(p.get("component", "")) + ":" + str(p.get("parameter_name", "")) for p in params]
        imgs = [i for i, p in enumerate(params) if p.get("component") in ("Image", "ImageEditor", "Imagemask", "Sketchpad")]
        if not imgs:
            continue
        args = []
        for i, p in enumerate(params):
            comp = p.get("component")
            pname = str(p.get("parameter_name", "")).lower()
            if comp == "ImageEditor":
                args.append({"background": handle_file(image_path), "layers": [handle_file(mask_path)], "composite": None})
            elif comp in ("Image", "Imagemask", "Sketchpad"):
                args.append(handle_file(mask_path if "mask" in pname else image_path))
            elif p.get("parameter_has_default"):
                args.append(p.get("parameter_default"))
            else:
                args.append(None)
        print(name, ep, kinds, flush=True)
        result = client.predict(*args, api_name=ep)
        path = first_image(result)
        if path:
            return path
    raise RuntimeError("Нет подходящей функции: " + ", ".join(endpoints))


def first_image(result):
    if isinstance(result, str) and os.path.exists(result):
        return result
    if isinstance(result, dict):
        for v in result.values():
            p = first_image(v)
            if p:
                return p
    if isinstance(result, (list, tuple)):
        for v in result:
            p = first_image(v)
            if p:
                return p
    return None


if __name__ == "__main__":
    main(*sys.argv[1:4])
