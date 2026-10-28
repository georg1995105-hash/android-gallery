"""
VitTrack (OpenCV zoo, Apache-2.0) без OpenCV: тот же расчёт, что modules/video/src/tracking/tracker_vit.cpp,
на ONNX Runtime — образец для переноса в приложение (Kotlin). [set_center] сдвигает область поиска без смены
шаблона (для уточнения рамки другой моделью).
"""
import math

import cv2
import numpy as np
import onnxruntime as ort
from PIL import Image

MEAN = np.array([0.485, 0.456, 0.406], np.float32) * 255
STD = np.array([0.229, 0.224, 0.225], np.float32) * 255


def hann1d(n):
    i = np.arange(n, dtype=np.float32)
    return (0.5 * (1 - np.cos(np.float32(2 * math.pi / (n + 1)) * (i + 1)))).astype(np.float32)


HANN = np.outer(hann1d(16), hann1d(16)).astype(np.float32)


def crop(img, box, factor):
    """Квадрат стороной ceil(sqrt(w·h)·factor) вокруг рамки, за краем кадра — чёрный (как crop_image)."""
    x, y, w, h = box
    size = int(math.ceil(math.sqrt(w * h) * factor))
    x1 = x + (w - size) // 2 if (w - size) >= 0 else x + int((w - size) / 2)
    y1 = y + (h - size) // 2 if (h - size) >= 0 else y + int((h - size) / 2)
    H, W = img.shape[:2]
    out = np.zeros((size, size, 3), np.uint8)
    sx0, sy0 = max(0, x1), max(0, y1)
    sx1, sy1 = min(W - 1, x1 + size), min(H - 1, y1 + size)
    if sx1 > sx0 and sy1 > sy0:
        out[sy0 - y1:sy1 - y1, sx0 - x1:sx1 - x1] = img[sy0:sy1, sx0:sx1]
    return out, size


def blob(img, side, resize="cv2"):
    """Как blobFromImageWithParams в OpenCV: каналы в порядке кадра (OpenCV подаёт BGR), (x − mean)/std."""
    if resize == "cv2":
        r = cv2.resize(img, (side, side)).astype(np.float32)
    else:
        r = np.asarray(Image.fromarray(img).resize((side, side), Image.BILINEAR), np.float32)
    return ((r - MEAN) / STD).transpose(2, 0, 1)[None].astype(np.float32)


class Vit:
    def __init__(self, path, threshold=0.20, resize="cv2"):
        self.s = ort.InferenceSession(path, providers=["CPUExecutionProvider"])
        self.threshold = threshold
        self.resize = resize

    def init(self, rgb, box):
        c, _ = crop(rgb, box, 2)
        self.template = blob(c, 128, self.resize)
        self.rect = list(box)
        self.score = 1.0

    def set_center(self, cx, cy, w=None, h=None):
        w = self.rect[2] if w is None else w
        h = self.rect[3] if h is None else h
        self.rect = [int(cx - w / 2), int(cy - h / 2), int(w), int(h)]

    def update(self, rgb):
        c, size = crop(rgb, self.rect, 4)
        conf, sz, off = self.s.run(["output1", "output2", "output3"], {"template": self.template, "search": blob(c, 256, self.resize)})
        conf = conf.reshape(16, 16) * HANN
        sz = sz.reshape(2, 16, 16)
        off = off.reshape(2, 16, 16)
        y, x = np.unravel_index(int(np.argmax(conf)), conf.shape)
        self.score = float(conf[y, x])
        if self.score < self.threshold:
            return False, tuple(self.rect)
        cx = (x + off[0, y, x]) / 16
        cy = (y + off[1, y, x]) / 16
        w, h = sz[0, y, x], sz[1, y, x]
        x, y0, rw, rh = self.rect
        x0 = x + (rw - size) // 2 if (rw - size) >= 0 else x + int((rw - size) / 2)
        yy0 = y0 + (rh - size) // 2 if (rh - size) >= 0 else y0 + int((rh - size) / 2)
        nr = [math.floor((cx - w / 2) * size + x0), math.floor((cy - h / 2) * size + yy0), math.floor(w * size), math.floor(h * size)]
        H, W = rgb.shape[:2]
        m = 10
        mx, my = min(m, W), min(m, H)
        x1 = min(max(0, nr[0]), W - mx)
        y1 = min(max(0, nr[1]), H - my)
        x2 = min(max(mx, nr[0] + nr[2]), W)
        y2 = min(max(my, nr[1] + nr[3]), H)
        self.rect = [x1, y1, max(mx, x2 - x1), max(my, y2 - y1)]
        return True, tuple(self.rect)
