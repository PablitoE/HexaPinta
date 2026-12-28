"""Simulación fiel del pipeline de HexaPinta para experimentos en Python.

Replica:
- cover-crop de A a tamaño A4
- grilla hexagonal (centros cada dotPx en X, 0.866*dotPx en Y, filas impares desplazadas dotPx/2)
- círculos de radio 0.55*dotPx dibujados en orden row-major con alpha 0.8 (source-over)
- selección de color por nodo (métodos de la app y métodos nuevos)
- métricas SSIM (ventana estándar y ventana relativa a la grilla)
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable, Sequence

import cv2
import numpy as np
from PIL import Image
from skimage.metrics import structural_similarity as sk_ssim

PAINT_OPACITY = 0.8
PAINT_ALPHA = PAINT_OPACITY
CIRCLE_FACTOR = 0.55
SAMPLE_FACTOR = 0.40
HEX_V_FACTOR = math.sqrt(3.0) / 2.0
WHITE = (255, 255, 255)


# ---------------------------------------------------------------------------
# Imágenes y grilla
# ---------------------------------------------------------------------------

def load_cover(path: str | Path, out_w: int, out_h: int) -> np.ndarray:
    """carga imagen, cover-crop centrado a (out_h, out_w, 3) float32 RGB 0..255."""
    im = Image.open(path).convert("RGB")
    sw, sh = im.size
    scale = max(out_w / sw, out_h / sh)
    nw, nh = int(sw * scale), int(sh * scale)
    im = im.resize((nw, nh), Image.Resampling.BILINEAR)
    left = (nw - out_w) // 2
    top = (nh - out_h) // 2
    im = im.crop((left, top, left + out_w, top + out_h))
    return np.asarray(im, dtype=np.float32).copy()


def a4_size(dpi: float) -> tuple[int, int]:
    return int(210.0 * dpi / 25.4), int(297.0 * dpi / 25.4)


def mm_to_px(mm: float, dpi: float) -> float:
    return mm * dpi / 25.4


def make_grid(out_w: int, out_h: int, dot_px: float) -> np.ndarray:
    """Centros (x, y) en el orden row-major que usa HexGridGenerator."""
    hex_v = dot_px * HEX_V_FACTOR
    centers = []
    cy = -dot_px / 2.0
    row = 0
    while cy < out_h:
        cx_off = 0.0 if row % 2 == 0 else dot_px / 2.0
        cx = -dot_px / 2.0 + cx_off
        while cx < out_w:
            centers.append((cx, cy))
            cx += dot_px
        cy += hex_v
        row += 1
    return np.asarray(centers, dtype=np.float32)


# ---------------------------------------------------------------------------
# Modelo de pintado (source-over exacto, lineal en los colores de nodo)
# ---------------------------------------------------------------------------

@dataclass
class GridModel:
    out_w: int
    out_h: int
    dot_px: float
    centers: np.ndarray            # (N,2)
    rows: np.ndarray               # (N,) fila de cada nodo
    base: np.ndarray               # (H*W,) peso de A en cada píxel
    offsets: np.ndarray            # (N+1,) CSR offsets de píxeles por nodo
    pix_idx: np.ndarray            # (M,) índice plano de píxel
    pix_coef: np.ndarray           # (M,) coeficiente lineal del color del nodo
    coverage_area: np.ndarray      # (N,) suma de cobertura (para estadísticas)

    @property
    def n_nodes(self) -> int:
        return len(self.centers)


def build_coverage_model(out_w: int, out_h: int, dot_px: float) -> GridModel:
    """Precalcula P(p) = base(p)*A(p) + sum_i coef_i(p)*C_i (por canal).

    Usa cobertura antialias aproximada: cov = clip(r + 0.5 - dist, 0, 1).
    El orden de dibujo es row-major, igual que la app.
    """
    centers = make_grid(out_w, out_h, dot_px)
    n = len(centers)
    r = dot_px * CIRCLE_FACTOR
    h, w = out_h, out_w

    # transparencia acumulada de las capas dibujadas *después* (procesando al revés)
    T = np.ones((h, w), dtype=np.float32)
    offsets = np.zeros(n + 1, dtype=np.int64)
    all_idx: list[np.ndarray] = []
    all_coef: list[np.ndarray] = []
    cov_area = np.zeros(n, dtype=np.float32)
    rows = np.zeros(n, dtype=np.int32)

    hex_v = dot_px * HEX_V_FACTOR
    # reconstruir fila de cada centro
    row = 0
    cy = -dot_px / 2.0
    node_i = 0
    while cy < out_h:
        cx_off = 0.0 if row % 2 == 0 else dot_px / 2.0
        cx = -dot_px / 2.0 + cx_off
        while cx < out_w:
            rows[node_i] = row
            node_i += 1
            cx += dot_px
        cy += hex_v
        row += 1

    # Para cada nodo (de atrás hacia adelante) coef = w * T
    per_node_idx: list[np.ndarray] = [np.empty(0, dtype=np.int32)] * n
    per_node_coef: list[np.ndarray] = [np.empty(0, dtype=np.float32)] * n
    for i in range(n - 1, -1, -1):
        cx, cy_c = centers[i]
        x0 = max(0, int(math.floor(cx - r - 1)))
        x1 = min(w - 1, int(math.ceil(cx + r + 1)))
        y0 = max(0, int(math.floor(cy_c - r - 1)))
        y1 = min(h - 1, int(math.ceil(cy_c + r + 1)))
        if x1 < x0 or y1 < y0:
            continue
        yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
        dx = xx - cx
        dy = yy - cy_c
        dist = np.sqrt(dx * dx + dy * dy)
        cov = np.clip(r + 0.5 - dist, 0.0, 1.0).astype(np.float32)
        if not np.any(cov > 0):
            continue
        sel = cov > 0
        wmap = np.zeros_like(T[y0:y1 + 1, x0:x1 + 1])
        ww = PAINT_ALPHA * cov
        wmap[sel] = ww[sel]
        coef = wmap * T[y0:y1 + 1, x0:x1 + 1]
        idx = ((yy[sel] + 0) * w + (xx[sel] + 0)).astype(np.int32)
        cvals = coef[sel].astype(np.float32)
        per_node_idx[i] = idx
        per_node_coef[i] = cvals
        cov_area[i] = float(cov.sum())
        T[y0:y1 + 1, x0:x1 + 1] *= (1.0 - wmap)

    total = 0
    for i in range(n):
        offsets[i] = total
        total += len(per_node_idx[i])
    offsets[n] = total
    pix_idx = np.empty(total, dtype=np.int32)
    pix_coef = np.empty(total, dtype=np.float32)
    for i in range(n):
        a, b = offsets[i], offsets[i + 1]
        pix_idx[a:b] = per_node_idx[i]
        pix_coef[a:b] = per_node_coef[i]

    return GridModel(
        out_w=out_w, out_h=out_h, dot_px=dot_px, centers=centers, rows=rows,
        base=T.reshape(-1).astype(np.float32), offsets=offsets,
        pix_idx=pix_idx, pix_coef=pix_coef, coverage_area=cov_area,
    )


def paint_image(model: GridModel, cover: np.ndarray, colors: np.ndarray) -> np.ndarray:
    """Pinta a partir de colores por nodo (N,3) RGB 0..255. Devuelve HxWx3 float32."""
    colors = np.asarray(colors, dtype=np.float32)
    h, w = model.out_h, model.out_w
    flat_a = cover.reshape(-1, 3).astype(np.float32)
    p = flat_a * model.base[:, None]
    # acumular contribuciones por nodo
    for i in range(model.n_nodes):
        a, b = model.offsets[i], model.offsets[i + 1]
        if b == a:
            continue
        idx = model.pix_idx[a:b]
        cf = model.pix_coef[a:b]
        p[idx] += colors[i][None, :] * cf[:, None]
    return np.clip(p, 0.0, 255.0).reshape(h, w, 3)


# ---------------------------------------------------------------------------
# SSIM
# ---------------------------------------------------------------------------

def _gauss_kernel(sigma: float, truncate: float = 3.0) -> np.ndarray:
    radius = max(1, int(math.ceil(truncate * sigma)))
    x = np.arange(-radius, radius + 1, dtype=np.float32)
    k = np.exp(-0.5 * (x / sigma) ** 2)
    return k / k.sum()


def gaussian_blur(img: np.ndarray, sigma: float, truncate: float = 3.0) -> np.ndarray:
    k = _gauss_kernel(sigma, truncate)
    return cv2.sepFilter2D(img, -1, k, k, borderType=cv2.BORDER_REFLECT_101)


def _luma(rgb: np.ndarray) -> np.ndarray:
    return (0.299 * rgb[..., 0] + 0.587 * rgb[..., 1] + 0.114 * rgb[..., 2]).astype(np.float32)


def blur_normalized(img: np.ndarray, kernel: np.ndarray) -> np.ndarray:
    """Convolución separable con kernel 1D y borde zero-padding, normalizada por
    la suma de pesos válidos dentro de la imagen (extensión constante 0)."""
    raw = cv2.sepFilter2D(img.astype(np.float32), cv2.CV_32F, kernel, kernel,
                          borderType=cv2.BORDER_CONSTANT)
    ones = np.ones(img.shape[:2], dtype=np.float32)
    sw = cv2.sepFilter2D(ones, cv2.CV_32F, kernel, kernel,
                         borderType=cv2.BORDER_CONSTANT)
    if img.ndim == 3:
        return raw / sw[..., None]
    return raw / sw


def ssim_grid(
    ref: np.ndarray,
    test: np.ndarray,
    dot_px: float,
    sigma_cells: float = 0.5,
    color: str = "rgb",
    truncate: float = 3.0,
    return_map: bool = False,
):
    """SSIM con ventana gaussiana relativa a la grilla.

    sigma_cells: sigma de la gaussiana en unidades de dotPx. Con 0.5 el soporte
    efectivo (truncate=3) abarca ~3 hexágonos de ancho, más grande que un hexágono.
    color: 'rgb' promedia SSIM de R,G,B (y opcionalmente luma si 'rgbluma');
           'luma' usa solo luminancia (como la app).
    """
    sigma = max(0.8, dot_px * sigma_cells)
    k = _gauss_kernel(sigma, truncate)
    c1 = (0.01 * 255.0) ** 2
    c2 = (0.03 * 255.0) ** 2

    def channel_map(a: np.ndarray, b: np.ndarray) -> np.ndarray:
        mu_a = blur_normalized(a, k)
        mu_b = blur_normalized(b, k)
        mu_aa = blur_normalized(a * a, k)
        mu_bb = blur_normalized(b * b, k)
        mu_ab = blur_normalized(a * b, k)
        var_a = np.maximum(mu_aa - mu_a * mu_a, 0.0)
        var_b = np.maximum(mu_bb - mu_b * mu_b, 0.0)
        cov = mu_ab - mu_a * mu_b
        num = (2.0 * mu_a * mu_b + c1) * (2.0 * cov + c2)
        den = (mu_a * mu_a + mu_b * mu_b + c1) * (var_a + var_b + c2)
        return num / den

    ref = np.asarray(ref, dtype=np.float32)
    test = np.asarray(test, dtype=np.float32)
    maps = []
    if color in ("rgb", "rgbluma"):
        for c in range(3):
            maps.append(channel_map(ref[..., c], test[..., c]))
    if color in ("luma", "rgbluma"):
        maps.append(channel_map(_luma(ref), _luma(test)))
    m = np.mean(maps, axis=0)
    if return_map:
        return float(m.mean()), m
    return float(m.mean())


def ssim_skimage_luma(ref: np.ndarray, test: np.ndarray) -> float:
    """SSIM estándar (skimage, ventana gaussiana 7x7 sigma 1.5) sobre luminancia."""
    a = _luma(ref).astype(np.float64)
    b = _luma(test).astype(np.float64)
    return float(sk_ssim(a, b, data_range=255.0, gaussian_weights=True, sigma=1.5,
                         use_sample_covariance=False))


def ssim_skimage_rgb(ref: np.ndarray, test: np.ndarray) -> float:
    vals = []
    for c in range(3):
        a = ref[..., c].astype(np.float64)
        b = test[..., c].astype(np.float64)
        vals.append(sk_ssim(a, b, data_range=255.0, gaussian_weights=True, sigma=1.5,
                            use_sample_covariance=False))
    return float(np.mean(vals))


# ---------------------------------------------------------------------------
# Métodos base de la app (réplica fiel)
# ---------------------------------------------------------------------------

def average_color_in_circle(cover: np.ndarray, cx: float, cy: float, radius: float) -> np.ndarray:
    h, w, _ = cover.shape
    x0 = max(0, int(cx - radius) - 1)
    x1 = min(w - 1, int(cx + radius) + 1)
    y0 = max(0, int(cy - radius) - 1)
    y1 = min(h - 1, int(cy + radius) + 1)
    if x1 < x0 or y1 < y0:
        return np.array(WHITE, dtype=np.float32)
    yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
    dx = xx - cx
    dy = yy - cy
    sel = dx * dx + dy * dy <= radius * radius
    if not np.any(sel):
        return np.array(WHITE, dtype=np.float32)
    return cover[y0:y1 + 1, x0:x1 + 1][sel].mean(axis=0)


def nearest_color(avg: np.ndarray, palette: np.ndarray) -> np.ndarray:
    d = ((palette - avg[None, :]) ** 2).sum(axis=1)
    return palette[int(np.argmin(d))]


def app_choose_ssim(
    cover: np.ndarray, cx: float, cy: float, radius: float,
    palette: np.ndarray, win_size: int, alpha: float = PAINT_OPACITY,
) -> np.ndarray:
    """Réplica de chooseColorBySsim / chooseColorBySsimGlobal de la app."""
    sh, sw, _ = cover.shape
    half = win_size // 2
    min_x = max(0, int(cx - half) - 1)
    max_x = min(sw - 1, int(cx + half) + 1)
    min_y = max(0, int(cy - half) - 1)
    max_y = min(sh - 1, int(cy + half) + 1)
    if min_x > max_x or min_y > max_y:
        return palette[0]
    patch = cover[min_y:max_y + 1, min_x:max_x + 1]
    gray_a = (0.299 * patch[..., 0] + 0.587 * patch[..., 1] + 0.114 * patch[..., 2])
    yy, xx = np.mgrid[min_y:max_y + 1, min_x:max_x + 1]
    cx_i, cy_i = int(cx), int(cy)
    mask = (xx - cx_i) ** 2 + (yy - cy_i) ** 2 <= radius * radius

    c1 = 0.01 * 255.0
    c2 = 0.03 * 255.0
    c3 = c2 / 2.0
    # sums replicando Math.round(a) / Math.round(a*a)
    a_round = np.round(gray_a.astype(np.float64))
    n = gray_a.size
    best = palette[0]
    best_ssim = -np.inf
    # redondeos de Java Math.round(float) = floor(x+0.5)
    a2_val = np.floor(gray_a.astype(np.float64) ** 2 + 0.5)

    for cand in palette:
        p_gray = gray_a.copy()
        if np.any(mask):
            sub = patch[mask]
            pr = alpha * cand[0] + (1 - alpha) * sub[:, 0]
            pg = alpha * cand[1] + (1 - alpha) * sub[:, 1]
            pb = alpha * cand[2] + (1 - alpha) * sub[:, 2]
            p_gray[mask] = 0.299 * pr + 0.587 * pg + 0.114 * pb
        p_round = np.floor(p_gray.astype(np.float64) + 0.5)
        p2_val = np.floor(p_gray.astype(np.float64) ** 2 + 0.5)
        sum_a = a_round.sum()
        sum_a2 = a2_val.sum()
        sum_p = p_round.sum()
        sum_p2 = p2_val.sum()
        sum_ap = np.floor(gray_a.astype(np.float64) * p_gray.astype(np.float64) + 0.5).sum()
        mu_a = sum_a / n
        mu_p = sum_p / n
        sig_a2 = max(sum_a2 / n - mu_a * mu_a, 0.0)
        sig_p2 = max(sum_p2 / n - mu_p * mu_p, 0.0)
        sig_ap = sum_ap / n - mu_a * mu_p
        sig_a = math.sqrt(sig_a2)
        sig_p = math.sqrt(sig_p2)
        lum = (2 * mu_a * mu_p + c1) / (mu_a * mu_a + mu_p * mu_p + c1)
        con = (2 * sig_a * sig_p + c2) / (sig_a2 + sig_p2 + c2)
        strc = (sig_ap + c3) / (sig_a * sig_p + c3)
        s = lum * con * strc
        if s > best_ssim:
            best_ssim = s
            best = cand
    return best


@dataclass
class GenerateParams:
    method: str = "nearest"   # nearest, ssim_local, ssim_global, ...
    paint_unpainted: bool = False
    unpainted_threshold: float = 0.95
    allow_white: bool = True   # en métodos nuevos: blanco siempre candidato


def choose_colors_app(
    model: GridModel, cover: np.ndarray, palette_color: np.ndarray,
    method: str = "nearest", paint_unpainted: bool = False,
    unpainted_threshold: float = 0.95, progress: bool = False,
) -> np.ndarray:
    """Colores elegidos por nodo para los métodos existentes de la app."""
    dot = model.dot_px
    r = dot * CIRCLE_FACTOR
    sample_r = dot * SAMPLE_FACTOR
    n = model.n_nodes
    out = np.zeros((n, 3), dtype=np.float32)
    pal = np.asarray(palette_color, dtype=np.float32)
    for i, (cx, cy) in enumerate(model.centers):
        avg = average_color_in_circle(cover, cx, cy, sample_r)
        lum = (0.299 * avg[0] + 0.587 * avg[1] + 0.114 * avg[2]) / 255.0
        if paint_unpainted and lum >= unpainted_threshold:
            out[i] = WHITE
        elif method == "nearest":
            out[i] = nearest_color(avg, pal)
        elif method == "ssim_local":
            out[i] = app_choose_ssim(cover, cx, cy, r, pal, 7)
        elif method == "ssim_global":
            out[i] = app_choose_ssim(cover, cx, cy, r, pal, 21)
        else:
            raise ValueError(method)
        if progress and i % 500 == 0:
            print(f"  nodo {i}/{n}", flush=True)
    return out


# ---------------------------------------------------------------------------
# Guardado / paletas
# ---------------------------------------------------------------------------

def rgb_to_hex(c: Sequence[float]) -> str:
    return "#{:02X}{:02X}{:02X}".format(*(int(round(v)) for v in c))


def save_rgb(path: str | Path, img: np.ndarray) -> None:
    arr = np.clip(np.round(img), 0, 255).astype(np.uint8)
    Image.fromarray(arr, "RGB").save(path)


def palette_with_white(palette: Sequence[Sequence[int]], alphabet: str = "ABCDEFGHIJKLMNOPQRSTUVWXYZ") -> list[tuple[str, tuple[int, int, int]]]:
    """Devuelve [(letra, rgb)] incluyendo W (blanco) al final."""
    res = []
    for i, c in enumerate(palette):
        res.append((alphabet[i] if i < len(alphabet) else "?", tuple(int(v) for v in c)))
    res.append(("W", WHITE))
    return res
