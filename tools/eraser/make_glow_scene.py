"""
Синтетическая сцена «светящийся логотип на тёмной стене» (как фото владельца, но нарисованная): щит с каймой
и тёплым свечением над надписью. Пишет glow.png (со щитом) и glow_clean.png (та же стена без щита и свечения)
для проверки ластика на эмуляторе (app/src/androidTest/assets/eraser/).
Запуск: python make_glow_scene.py <каталог>
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

W, H = 600, 400


def font(size):
    for p in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf"):
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def main(out):
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(7)
    y = np.linspace(0, 1, H)[:, None, None]
    wall = np.array([52, 57, 66], np.float32) + y * np.array([10, 10, 12], np.float32)
    wall = np.broadcast_to(wall, (H, W, 3)).copy() + rng.normal(0, 1.6, (H, W, 1))
    text = Image.new("L", (W, H), 0)
    ImageDraw.Draw(text).text((W // 2, 300), "PHANTOM VPN", font=font(46), fill=255, anchor="mm")
    t = np.asarray(text.filter(ImageFilter.GaussianBlur(0.6)), np.float32)[..., None] / 255
    clean = wall * (1 - t) + np.array([238, 232, 222], np.float32) * t

    cx, cy, s = 300, 140, 95
    poly = [(cx - s * 0.75, cy - s * 0.75), (cx, cy - s * 0.95), (cx + s * 0.75, cy - s * 0.75),
            (cx + s * 0.68, cy + s * 0.1), (cx, cy + s * 0.95), (cx - s * 0.68, cy + s * 0.1)]
    outer = Image.new("L", (W, H), 0)
    ImageDraw.Draw(outer).polygon(poly, fill=255)
    inner = outer.filter(ImageFilter.MinFilter(13))
    o = np.asarray(outer.filter(ImageFilter.GaussianBlur(0.8)), np.float32)[..., None] / 255
    i = np.asarray(inner.filter(ImageFilter.GaussianBlur(0.8)), np.float32)[..., None] / 255
    glow = np.asarray(outer.filter(ImageFilter.GaussianBlur(16)), np.float32)[..., None] / 255
    img = clean + glow * np.array([70, 38, 22], np.float32)
    rim = np.array([232, 140, 128], np.float32)
    face = np.array([206, 74, 66], np.float32)
    img = img * (1 - o) + rim * o
    img = img * (1 - i) + face * i
    Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).save(os.path.join(out, "glow.png"))
    Image.fromarray(np.clip(clean, 0, 255).astype(np.uint8)).save(os.path.join(out, "glow_clean.png"))


if __name__ == "__main__":
    main(sys.argv[1])
