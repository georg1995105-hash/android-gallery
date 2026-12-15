#!/usr/bin/env python3
"""Extract the already checked TinyCLIP vision-only graph, with no inference dependencies."""
import argparse, hashlib
from pathlib import Path
import onnx

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("source", type=Path)
parser.add_argument("output", type=Path)
parser.add_argument("source_sha")
args = parser.parse_args()
with args.source.open("rb") as stream:
    if hashlib.file_digest(stream, "sha256").hexdigest() != args.source_sha:
        raise SystemExit("Unexpected TinyCLIP source SHA-256")
onnx.utils.extract_model(str(args.source), str(args.output), ["pixel_values"], ["image_embeds"])

