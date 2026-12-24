#!/usr/bin/env python3
"""Strict actual-pixel fallback for one real synthetic trash confirmation (QA only)."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import shutil
import subprocess
import unicodedata

EXPECTED = "перемещено в корзину: 1 файл"
ERROR_FRAGMENTS = (
    "не удалось проверить результат",
    "android не подтвердил операцию",
    "остальные файлы не подтверждены",
    "файлы не изменены",
    "выполнено для 0 из 1",
    "не переместил файлы в корзину",
    "android отклонил запрос",
    "не удалось открыть подтверждение",
)

def normalize(text):
    return re.sub(r"\s+", " ", unicodedata.normalize("NFC", text).casefold()).strip()

def read_lines(image):
    if image.is_symlink() or not image.is_file() or image.stat().st_size > 2 * 1024 * 1024:
        raise ValueError("invalid actual screenshot")
    found = set()
    for mode in ("7", "6"):
        res = subprocess.run(
            ["tesseract", str(image), "stdout", "-l", "rus", "--psm", mode],
            text=True, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=12,
        )
        found.update(normalize(x) for x in res.stdout.splitlines() if normalize(x))
    return found

def verify(frames, evidence, phase):
    # The fixture records only actual Gallery windows, bracketed by the same focused window
    # after native click. Metadata must match this exact invocation, not a prior snackbar.
    if phase not in ("candidate-selection", "candidate-viewer"):
        raise ValueError("unexpected visual fallback phase")
    manifest = json.loads((frames / "manifest.json").read_text())
    assert manifest["phase"] == phase and manifest["native_click_uptime_ms"] > 0
    assert manifest["package"] == "io.personal.gallery"
    assert re.fullmatch(r"[0-9]+", manifest["media_id"])
    assert manifest["is_trashed"] is True and manifest["normal_visible"] is False
    assert manifest["native_consent"] is True and manifest["readback_error"] is False
    rows = manifest["frames"]
    assert isinstance(rows, list) and 2 <= len(rows) <= 48
    matched = []
    previous = -1
    error = False
    for row in rows:
        t = row["elapsed_ms"]
        assert isinstance(t, int) and previous < t <= 20000 and t > 0
        previous = t
        assert row["window_id"] >= 0 and row["package"] == "io.personal.gallery"
        assert row["active_focused_before"] is True and row["active_focused_after"] is True
        name = row["file"]
        assert re.fullmatch(r"frame-[0-9]+\.png", name)
        image = frames / name
        lines = read_lines(image)
        if any(fragment in line for fragment in ERROR_FRAGMENTS for line in lines):
            error = True
        if EXPECTED in lines:
            matched.append((t, image, hashlib.file_digest(image.open("rb"), "sha256").hexdigest()))
    assert not error, "visible error text in actual screenshot"
    assert len(matched) >= 2 and matched[-1][0] - matched[0][0] >= 100, "exact positive Russian UI text not observed twice"
    evidence.mkdir(parents=True, exist_ok=True)
    records = []
    for t, image, digest in matched:
        shutil.copyfile(image, evidence / image.name)
        records.append({"elapsed_ms": t, "file": image.name, "sha256": digest})
    result = {"phase": phase, "package": manifest["package"], "text": EXPECTED,
              "native_click_uptime_ms": manifest["native_click_uptime_ms"], "matches": records}
    (evidence / "visible-feedback.json").write_text(json.dumps(result, ensure_ascii=False))
    print("VISUAL_FEEDBACK_VERIFIED", json.dumps(result, ensure_ascii=False))

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--frames", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--phase", required=True)
    args = parser.parse_args()
    verify(args.frames, args.evidence, args.phase)
