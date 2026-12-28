"""Implementación en Python de todos los métodos comparados.

- Métodos existentes de la app: NEAREST, SSIM_LOCAL (7x7 px), SSIM_GLOBAL (21x21 px).
- Métodos nuevos:
  * SSIM_OPTIMO / ideal: inicialización por difusión de error (patrón) + descenso
    por coordenadas (ICM) hasta convergencia, maximizando SSIM RGB con ventana
    gaussiana sigma = sigma_cells * dotPx (default 0.5; 1.0 da más peso a los
    6 vecinos inmediatos), con blanco siempre como candidato.
  * SSIM_RAPIDO / simple: inicialización al color más cercano (paleta + blanco),
    orden por error local descendente y UNA sola pasada de optimización local
    sobre una subgrilla más gruesa (stride ~ dotPx).
"""
from __future__ import annotations

import numpy as np

from sim import (GridModel, choose_colors_app, paint_image, ssim_grid,
                 WHITE, average_color_in_circle)
from optimizer import (IncrementalSSIMOptimizer, add_white_candidates,
                       gaussian_kernel_1d, _run_sweep)
from dither import node_targets, error_diffusion_init


def method_existing(model: GridModel, cover: np.ndarray, palette_rgb: np.ndarray,
                    method: str = "nearest", paint_unpainted: bool = False,
                    unpainted_threshold: float = 0.95) -> np.ndarray:
    pal = np.asarray(palette_rgb, dtype=np.float32)
    return choose_colors_app(model, cover, pal, method=method,
                             paint_unpainted=paint_unpainted,
                             unpainted_threshold=unpainted_threshold)


def method_nearest_white(model: GridModel, cover: np.ndarray,
                         palette_rgb: np.ndarray) -> np.ndarray:
    """Referencia intermedia: más cercano incluyendo blanco, sin ventana SSIM."""
    pal = add_white_candidates(np.asarray(palette_rgb, dtype=np.float32))
    # nearest a la media del círculo de muestreo (radio 0.4*dot)
    r = model.dot_px * 0.40
    out = np.zeros((model.n_nodes, 3), dtype=np.float32)
    for i, (cx, cy) in enumerate(model.centers):
        avg = average_color_in_circle(cover, cx, cy, r)
        d = ((pal - avg[None, :]) ** 2).sum(axis=1)
        out[i] = pal[int(np.argmin(d))]
    return out


def _optimizer(model, cover, palette_rgb, stride, color="rgb", sigma_cells=0.5):
    return IncrementalSSIMOptimizer(
        model, cover, palette_rgb, sigma_cells=sigma_cells, color=color,
        stride=stride,
    )


def method_ideal(model: GridModel, cover: np.ndarray, palette_rgb: np.ndarray,
                 sigma_cells: float = 0.5, color: str = "rgb",
                 stride: int | None = None, max_sweeps: int = 10):
    """SSIM óptimo: difusión de error + ICM convergente."""
    dot = model.dot_px
    if stride is None:
        stride = max(1, int(round(dot / 1.5)))
    opt = _optimizer(model, cover, palette_rgb, stride, color=color,
                     sigma_cells=sigma_cells)
    targets = node_targets(model, cover, radius_factor=0.40)
    init = error_diffusion_init(opt, targets)
    res = opt.optimize(init_colors_idx=init, max_sweeps=max_sweeps)
    return res


def method_fast(model: GridModel, cover: np.ndarray, palette_rgb: np.ndarray,
                sigma_cells: float = 0.5, color: str = "rgb",
                stride: int | None = None):
    """SSIM rápido: una pasada Gauss-Seidel sobre subgrilla gruesa, ordenada por
    error local descendente, con blanco siempre candidato."""
    dot = model.dot_px
    if stride is None:
        stride = max(1, int(round(dot)))
    opt = _optimizer(model, cover, palette_rgb, stride, color=color,
                     sigma_cells=sigma_cells)
    init_idx = opt.initial_colors_nearest()
    # error local: distancia RGB entre target suavizado y color elegido
    targets = node_targets(model, cover, radius_factor=0.40)
    chosen = opt.candidates_rgb[init_idx]
    err = ((targets - chosen) ** 2).sum(axis=1)
    order = np.argsort(-err).astype(np.int64)

    painted0 = paint_image(model, cover, chosen.astype(np.float32))
    P, muA, muA2, muP, muP2, muAP = opt._initial_moments(painted0)
    colors_idx = init_idx.astype(np.int64).copy()
    _run_sweep(
        order, opt.qoff, opt.qidx, opt.qxq, opt.qyq, opt.Sq, opt.g, opt.R,
        opt.pix_off, opt.pix_idx, opt.pix_x, opt.pix_y, opt.pix_coef,
        colors_idx, opt.candidates_ch, opt.W_arr, opt.V_arr, opt.Y_arr,
        opt.Z_scratch, P, opt.A_channels, muA, muA2, muP, muP2, muAP,
        opt.c1, opt.c2, 1e-12,
    )
    colors_rgb = opt.candidates_rgb[colors_idx]
    painted = paint_image(model, cover, colors_rgb.astype(np.float32))
    sc = ssim_grid(cover, painted, model.dot_px, sigma_cells=sigma_cells, color=color)
    return {
        "colors_rgb": colors_rgb,
        "final_ssim": sc,
        "changes": int(np.sum(colors_idx != init_idx)),
    }
