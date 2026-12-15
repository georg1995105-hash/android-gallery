#!/usr/bin/env python3
"""Generate Gallery's local vision tower and multilingual label bank from pinned TinyCLIP.
Run with: numpy==2.5.5 onnx==1.22.0 onnxruntime==1.32.0 tokenizers==0.22.1.
This takes the supplier's ONNX bundle as read-only; the text model is never part of the APK.
"""
import argparse
import hashlib
import json
from pathlib import Path
import numpy as np
import onnx
from onnx import numpy_helper
import onnxruntime as ort
from tokenizers import Tokenizer

TEMPLATES = (
    "a photo of a {}.", "a photo of the {}.", "a close-up photo of a {}.", "a blurry photo of a {}.",
    "a cropped photo of a {}.", "a bright photo of a {}.", "a dark photo of a {}.", "a picture of {}.",
)

def sess(path):
    so = ort.SessionOptions()
    so.intra_op_num_threads = 1
    so.inter_op_num_threads = 1
    so.enable_cpu_mem_arena = False
    return ort.InferenceSession(str(path), so, providers=["CPUExecutionProvider"])

def norm(values):
    return values / np.linalg.norm(values, axis=-1, keepdims=True)

def text_vectors(model, tok, labels):
    encs = tok.encode_batch([tpl.format(label) for label in labels for tpl in TEMPLATES])
    inputs = {
        "input_ids": np.asarray([row.ids for row in encs], dtype=np.int64),
        "attention_mask": np.asarray([row.attention_mask for row in encs], dtype=np.int64),
    }
    out = model.run(None, {spec.name: inputs[spec.name] for spec in model.get_inputs()})[0]
    return norm(norm(out).reshape(len(labels), len(TEMPLATES), -1).mean(axis=1))

def scalar_scale(model_path, text_out, image_out, input_names):
    ref = sess(model_path)
    ones = np.ones((1, 8), dtype=np.int64)
    feeds = {
        "pixel_values": np.zeros((1, 3, 224, 224), dtype=np.float32),
        "input_ids": np.array([[49406, 320, 1125, 539, 320, 2368, 269, 49407]], dtype=np.int64),
        "attention_mask": ones,
    }
    values = ref.run(["logits_per_image", text_out, image_out],
                     {name: feeds[name] for name in input_names})
    logits, text, image = values
    dot = float((norm(text) @ norm(image).T)[0, 0])
    if not abs(dot) > 0.00001:
        raise RuntimeError("Cannot infer logit scale on reference sample")
    scale = float(logits[0, 0] / dot)
    if not 1.0 <= scale <= 200.0:
        raise RuntimeError("Implausible logit scale")
    return scale

def generate(bundle, concept_file, output, label, sha, top_k, min_prob, relaxed_min_prob):
    model_path = bundle / "model.onnx"
    with model_path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != sha:
            raise RuntimeError("Unexpected ONNX model SHA-256")
    model = onnx.load(model_path)
    inputs = [v.name for v in model.graph.input]
    outputs = [v.name for v in model.graph.output]
    print("Graph inputs:", inputs, "outputs:", outputs, flush=True)
    im = next(s for s in outputs if "image_embed" in s)
    te = next(s for s in outputs if "text_embed" in s)
    output.mkdir(parents=True, exist_ok=True)
    image_path = output / "clip_image.onnx"
    text_path = bundle / "text_only.onnx"
    # ONNX extraction prunes the unreferenced tower and its initializers.
    onnx.utils.extract_model(str(model_path), str(image_path), ["pixel_values"], [im])
    onnx.utils.extract_model(str(model_path), str(text_path), [n for n in inputs if n != "pixel_values"], [te])
    tokenizer = Tokenizer.from_file(str(bundle / "tokenizer.json"))
    tokenizer.enable_truncation(max_length=77)
    tokenizer.enable_padding(length=77, pad_id=49407, pad_token="<|endoftext|>")
    rows = [line for line in concept_file.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    labels = [line.split("\t")[0] for line in rows]
    text_session = sess(text_path)
    bank = np.concatenate([text_vectors(text_session, tokenizer, labels[i:i+8]) for i in range(0, len(labels), 8)])
    (output / "concepts.txt").write_text("\n".join(rows) + "\n", encoding="utf-8")
    bank.astype("<f2").tofile(output / "concepts.bin")
    scale = scalar_scale(model_path, te, im, inputs)
    preproc = json.loads((bundle / "preprocessor_config.json").read_text())
    meta = {"clip": {"model": label, "pretrained": "TinyCLIP", "size": 224,
                     "mean": preproc["image_mean"], "std": preproc["image_std"],
                     "dim": int(bank.shape[1]), "concepts": len(labels), "logit_scale": scale,
                     "top_k": top_k, "min_prob": min_prob, "relaxed_min_prob": relaxed_min_prob}}
    (output / "smart_meta.json").write_text(json.dumps(meta, indent=1) + "\n")
    image_session = sess(image_path)
    result = image_session.run(None, {"pixel_values": np.zeros((1, 3, 224, 224), dtype=np.float32)})[0]
    if result.shape != (1, bank.shape[1]) or not np.isfinite(result).all():
        raise RuntimeError("Vision output is incompatible with concept bank or non-finite")
    assert bank.shape[0] == 188 and np.isfinite(bank).all()
    print("Assets:", [(f.name,f.stat().st_size) for f in output.iterdir()])
    print("Metadata:", meta)
    return meta

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("concept_file", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--label", required=True)
    parser.add_argument("--sha", required=True)
    parser.add_argument("--top-k", type=int, default=2)
    parser.add_argument("--min-prob", type=float, default=0.20)
    parser.add_argument("--relaxed-min-prob", type=float, default=0.05)
    a = parser.parse_args()
    generate(a.bundle, a.concept_file, a.output, a.label, a.sha, a.top_k, a.min_prob, a.relaxed_min_prob)

if __name__ == "__main__":
    main()

