"""
Варианты маски удаления вокруг выделенного объекта (то, что потом уходит в LaMa). Объект на фото — это не только
его контур: мягкий край, свечение, тень, отражение. Если маска обнимает контур, LaMa продолжает этот ореол внутрь
и рисует «призрак» объекта (бурое пятно на месте щита на фото владельца). На ровной поверхности широкий запас
ничего не портит — там его и даём; на текстуре и у соседних деталей запас остаётся узким.
"""
import numpy as np
from scipy import ndimage


def dilate(m, px):
    px = int(round(px))
    if px <= 0 or not m.any():
        return m
    return ndimage.distance_transform_edt(~m) <= px


def side(m):
    ys, xs = np.nonzero(m)
    return max(ys.max() - ys.min(), xs.max() - xs.min()) + 1


def local_std(img, r=5, hole=None):
    """Разброс яркости в окне r×r после лёгкого размытия (зерно фото не считается текстурой). Дыра [hole] с полосой
    2 px заполняется медианой фона рядом — край самого объекта не текстура (как InpaintMargin)."""
    f = img.astype(np.float32)
    if hole is not None and hole.any():
        d = ndimage.distance_transform_edt(~hole)
        ring = (d > 2) & (d <= 8)
        if ring.any():
            f = f.copy()
            f[d <= 2] = np.median(f[ring], axis=0)
    lum = ndimage.gaussian_filter(f.mean(-1), 1.0)
    m = ndimage.uniform_filter(lum, r)
    m2 = ndimage.uniform_filter(lum * lum, r)
    return np.sqrt(np.maximum(m2 - m * m, 0))


def grow(mask, allowed, steps):
    """Рост маски по 4 соседям не дальше [steps] шагов только по пикселям [allowed]."""
    if steps < 1:
        return mask
    reach = dilate(mask, steps) & (allowed | mask)
    lab, _ = ndimage.label(reach)
    keep = np.unique(lab[mask])
    return np.isin(lab, keep[keep > 0]) | mask


def app_now(sel):
    """Как в приложении сейчас: запас 1,2 % стороны области (область ≈ 3 стороны маски)."""
    return dilate(sel, max(3, side(sel) * 3 * 0.012))


def uniform(sel, k):
    return dilate(sel, max(3, side(sel) * k))


def smooth(sel, img, k, flat=3.0, base=0.036):
    """Узкий запас везде + широкий (до k стороны объекта) по ровной поверхности, связно с объектом."""
    s = side(sel)
    m = dilate(sel, max(3, s * base))
    ok = local_std(img, hole=m) < flat
    return grow(m, ok, s * k)


def halo(sel, img, k=0.08, tol=28):
    """Прежний рост «по кайме» (ObjectMask.growHalo до 28.10.2026): пиксели, отличные от фона кольца."""
    s = side(sel)
    ring = dilate(sel, s * k + 6) & ~dilate(sel, s * k + 2)
    if not ring.any():
        return sel
    bg = np.median(img[ring].astype(np.float32), axis=0)
    differs = np.abs(img.astype(np.float32) - bg).max(-1) > tol
    return grow(sel, differs, s * k)


def effect(sel, img, k=0.25, tol=10, flat=3.0):
    """Ореол объекта (свечение, тень, отражение): пиксели, отличные от дальнего фона больше [tol], на ровной поверхности,
    связно с объектом, до k его стороны. Дальний фон — медиана кольца за пределом роста."""
    s = side(sel)
    ring = dilate(sel, s * k + 10) & ~dilate(sel, s * k + 4)
    if not ring.any():
        return sel
    f = img.astype(np.float32)
    bg = np.median(f[ring], axis=0)
    differs = np.abs(ndimage.gaussian_filter(f, (1.5, 1.5, 0)) - bg).max(-1) > tol
    return grow(sel, differs & (local_std(img, hole=sel) < flat * 2), s * k)


VARIANTS = {
    "now": lambda sel, img: app_now(sel),
    "uni6": lambda sel, img: uniform(sel, 0.06),
    "uni10": lambda sel, img: uniform(sel, 0.10),
    "uni14": lambda sel, img: uniform(sel, 0.14),
    "smooth10": lambda sel, img: smooth(sel, img, 0.10),
    "smooth14": lambda sel, img: smooth(sel, img, 0.14),
    "smooth20": lambda sel, img: smooth(sel, img, 0.20),
    "smooth14f6": lambda sel, img: smooth(sel, img, 0.14, flat=6.0),
    "halo8": lambda sel, img: app_now(halo(sel, img)),
    "halo8+smooth14": lambda sel, img: smooth(halo(sel, img), img, 0.14),
    "effect+smooth14": lambda sel, img: smooth(effect(sel, img), img, 0.14),
}
