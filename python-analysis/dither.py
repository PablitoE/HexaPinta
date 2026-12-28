"""Pruebas de inicializaciones con patrones (dithering) + optimización SSIM."""
from __future__ import annotations

import json
import sys
import time
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sim import (a4_size, build_coverage_model, choose_colors_app, load_cover,
                 mm_to_px, paint_image, ssim_grid)
from optimizer import IncrementalSSIMOptimizer, add_white_candidates


def node_targets(model, cover, radius_factor=0.4):
    """Color promedio de A en el círculo de muestreo de cada nodo."""
    H, W = model.out_h, model.out_w
    r = model.dot_px * radius_factor
    out = np.zeros((model.n_nodes, 3), dtype=np.float64)
    for i, (cx, cy) in enumerate(model.centers):
        x0 = max(0, int(cx - r) - 1)
        x1 = min(W - 1, int(cx + r) + 1)
        y0 = max(0, int(cy - r) - 1)
        y1 = min(H - 1, int(cy + r) + 1)
        if x1 < x0 or y1 < y0:
            out[i] = 255.0
            continue
        yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
        sel = (xx - cx) ** 2 + (yy - cy) ** 2 <= r * r
        if np.any(sel):
            out[i] = cover[y0:y1 + 1, x0:x1 + 1][sel].mean(axis=0)
        else:
            out[i] = 255.0
    return out


def row_structure(model):
    rows = {}
    for i, r in enumerate(model.rows):
        rows.setdefault(int(r), []).append(i)
    row_starts = {}
    row_len = {}
    for r, ids in rows.items():
        row_starts[r] = ids[0]
        row_len[r] = len(ids)
    return row_starts, row_len


def error_diffusion_init(opt: IncrementalSSIMOptimizer, targets: np.ndarray,
                         weights=(7 / 16, 3 / 16, 5 / 16),
                         candidate_subset: np.ndarray | None = None) -> np.ndarray:
    """Floyd-Steinberg adaptado a la grilla hexagonal (row-major)."""
    model = opt.model
    cand = opt.candidates_rgb if candidate_subset is None else candidate_subset
    row_starts, row_len = row_structure(model)
    n_rows = len(row_starts)
    idx_out = np.zeros(model.n_nodes, dtype=np.int64)
    err = np.zeros((model.n_nodes, 3), dtype=np.float64)
    wr, wbl, wbr = weights
    for r in range(n_rows):
        start = row_starts[r]
        length = row_len[r]
        parity = int(model.rows[start]) % 2
        for c in range(length):
            i = start + c
            wanted = targets[i] + err[i]
            d = ((cand - wanted[None, :]) ** 2).sum(axis=1)
            k = int(np.argmin(d))
            # mapear a índice dentro de opt.candidates_rgb (que incluye blanco)
            if candidate_subset is None:
                idx_out[i] = k
            else:
                dd = ((opt.candidates_rgb - cand[k][None, :]) ** 2).sum(axis=1)
                idx_out[i] = int(np.argmin(dd))
            e = wanted - cand[k]
            # vecinos futuros
            nbrs = []
            if c + 1 < length:
                nbrs.append((i + 1, wr))
            if r + 1 < n_rows:
                ns = row_starts[r + 1]
                nl = row_len[r + 1]
                if parity == 0:
                    # fila actual even -> siguiente odd: abajo-izq c-1, abajo-der c
                    left_c, right_c = c - 1, c
                else:
                    # fila actual odd -> siguiente even: abajo-izq c, abajo-der c+1
                    left_c, right_c = c, c + 1
                if 0 <= left_c < nl:
                    nbrs.append((ns + left_c, wbl))
                if 0 <= right_c < nl:
                    nbrs.append((ns + right_c, wbr))
            wsum = sum(w for _, w in nbrs)
            if wsum > 0:
                for j, w in nbrs:
                    err[j] += e * (w / wsum)
    return idx_out
