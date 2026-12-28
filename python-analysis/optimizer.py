"""Optimizador de colores por nodo para maximizar SSIM con ventana > hexágono.

Modelo:
- P(p) = base(p)*A(p) + sum_i coef_i(p)*C_i  (lineal en los colores C_i, exacto
  para el compositing source-over de los círculos).
- SSIM con ventana gaussiana (sigma = sigma_cells * dotPx) calculado sobre una
  subgrilla de puntos de evaluación (stride ~ dotPx/3). En cada punto se mantienen
  los momentos locales (muP, muP2, muAP) por canal; cambiar un nodo actualiza
  esos momentos en los puntos afectados de forma exacta usando W, V, Y, Z.
- Descenso por coordenadas (ICM): recorre nodos, prueba todos los colores de la
  paleta + blanco y elige el que maximiza la suma local de SSIM.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass, field

import cv2
import numpy as np
from numba import njit
from scipy.spatial import cKDTree

from sim import GridModel, paint_image, PAINT_OPACITY, WHITE


# ---------------------------------------------------------------------------
# Utilidades de color / kernel
# ---------------------------------------------------------------------------

def transform_rgb(arr: np.ndarray, mode: str) -> np.ndarray:
    """RGB (...,3) -> canales usados por el objetivo: rgb (3) o luma (1)."""
    a = np.asarray(arr, dtype=np.float64)
    if mode == "rgb":
        return a.copy()
    if mode == "luma":
        y = 0.299 * a[..., 0] + 0.587 * a[..., 1] + 0.114 * a[..., 2]
        return y[..., None]
    raise ValueError(mode)


def gaussian_kernel_1d(sigma: float, truncate: float = 3.0) -> tuple[np.ndarray, int]:
    radius = max(1, int(math.ceil(truncate * sigma)))
    x = np.arange(-radius, radius + 1, dtype=np.float64)
    k = np.exp(-0.5 * (x / sigma) ** 2)
    k /= k.sum()
    return k, radius


def add_white_candidates(palette_rgb: np.ndarray) -> np.ndarray:
    """Paleta RGB + blanco, sin duplicados exactos."""
    pal = [tuple(int(round(v)) for v in c) for c in np.asarray(palette_rgb)]
    if WHITE not in pal:
        pal.append(WHITE)
    return np.asarray(pal, dtype=np.float64)


# ---------------------------------------------------------------------------
# Kernels Numba
# ---------------------------------------------------------------------------

@njit(cache=True, fastmath=True)
def _fill_node_stats(
    n_nodes, qoff, qidx, qxq, qyq, sq,
    g, R, pix_off, pix_idx, pix_x, pix_y, pix_coef,
    A, W_arr, V_arr, Y_arr,
):
    C = A.shape[1]
    for i in range(n_nodes):
        a0 = pix_off[i]
        a1 = pix_off[i + 1]
        l0 = qoff[i]
        l1 = qoff[i + 1]
        for l in range(l0, l1):
            q = qidx[l]
            qx = qxq[q]
            qy = qyq[q]
            inv_s = 1.0 / sq[q]
            sw = 0.0
            sv = 0.0
            for c in range(C):
                Y_arr[l, c] = 0.0
            for a in range(a0, a1):
                dx = qx - pix_x[a]
                if dx < -R or dx > R:
                    continue
                dy = qy - pix_y[a]
                if dy < -R or dy > R:
                    continue
                val = g[R + dx] * g[R + dy] * inv_s
                cf = pix_coef[a]
                wv = val * cf
                sw += wv
                sv += wv * cf
                p = pix_idx[a]
                for c in range(C):
                    Y_arr[l, c] += wv * A[p, c]
            W_arr[l] = sw
            V_arr[l] = sv


@njit(cache=True, fastmath=True)
def _run_sweep(
    order, qoff, qidx, qxq, qyq, sq, g, R,
    pix_off, pix_idx, pix_x, pix_y, pix_coef,
    colors_idx, candidates,
    W_arr, V_arr, Y_arr, Z_scratch,
    P, A_channels,
    muA, muA2, muP, muP2, muAP,
    c1, c2, eps,
):
    """Una pasada de coordinate descent. Devuelve (cambios, ganancia_objetivo)."""
    n_ch = P.shape[1]
    n_cand = candidates.shape[0]
    changes = 0
    total_gain = 0.0
    # buffers de SSIM por candidato (reutilizados por nodo)
    for oi in range(order.shape[0]):
        i = order[oi]
        a0 = pix_off[i]
        a1 = pix_off[i + 1]
        l0 = qoff[i]
        l1 = qoff[i + 1]
        if l1 <= l0:
            continue
        cur_idx = colors_idx[i]

        # 1) Z(l,c) = sum_p G(q-p) * coef_i(p) * P_old(p,c)
        for k in range(l1 - l0):
            for c in range(n_ch):
                Z_scratch[k, c] = 0.0
        for l in range(l0, l1):
            q = qidx[l]
            qx = qxq[q]
            qy = qyq[q]
            inv_s = 1.0 / sq[q]
            k = l - l0
            for a in range(a0, a1):
                dx = qx - pix_x[a]
                if dx < -R or dx > R:
                    continue
                dy = qy - pix_y[a]
                if dy < -R or dy > R:
                    continue
                val = g[R + dx] * g[R + dy] * inv_s * pix_coef[a]
                p = pix_idx[a]
                for c in range(n_ch):
                    Z_scratch[k, c] += val * P[p, c]

        # 2) SSIM actual sumado en los puntos afectados + canales
        old_sum = 0.0
        for l in range(l0, l1):
            q = qidx[l]
            for c in range(n_ch):
                ma = muA[q, c]
                va = muA2[q, c] - ma * ma
                mp = muP[q, c]
                vp = muP2[q, c] - mp * mp
                cov = muAP[q, c] - ma * mp
                old_sum += ((2.0 * ma * mp + c1) * (2.0 * cov + c2)) / (
                    (ma * ma + mp * mp + c1) * (va + vp + c2))

        # 3) probar candidatos
        best_idx = cur_idx
        best_sum = old_sum
        for cand_i in range(n_cand):
            new_sum = 0.0
            for l in range(l0, l1):
                q = qidx[l]
                wl = W_arr[l]
                vl = V_arr[l]
                k = l - l0
                for c in range(n_ch):
                    d = candidates[cand_i, c] - candidates[cur_idx, c]
                    z = Z_scratch[k, c]
                    mp = muP[q, c] + d * wl
                    mp2 = muP2[q, c] + 2.0 * d * z + d * d * vl
                    map_ = muAP[q, c] + d * Y_arr[l, c]
                    ma = muA[q, c]
                    va = muA2[q, c] - ma * ma
                    vp = mp2 - mp * mp
                    cov = map_ - ma * mp
                    new_sum += ((2.0 * ma * mp + c1) * (2.0 * cov + c2)) / (
                        (ma * ma + mp * mp + c1) * (va + vp + c2))
            if new_sum > best_sum + eps:
                best_sum = new_sum
                best_idx = cand_i

        # 4) aplicar si mejoró
        if best_idx != cur_idx:
            changes += 1
            gain = best_sum - old_sum
            total_gain += gain
            for c in range(n_ch):
                d = candidates[best_idx, c] - candidates[cur_idx, c]
                # actualizar P en los píxeles del disco del nodo
                for a in range(a0, a1):
                    p = pix_idx[a]
                    P[p, c] += d * pix_coef[a]
                # actualizar momentos en los puntos afectados
                for l in range(l0, l1):
                    q = qidx[l]
                    wl = W_arr[l]
                    vl = V_arr[l]
                    k = l - l0
                    z = Z_scratch[k, c]
                    muP2[q, c] += 2.0 * d * z + d * d * vl
                    muAP[q, c] += d * Y_arr[l, c]
                    muP[q, c] += d * wl
            colors_idx[i] = best_idx
    return changes, total_gain


# ---------------------------------------------------------------------------
# Clase principal
# ---------------------------------------------------------------------------

@dataclass
class OptimizationResult:
    colors_rgb: np.ndarray          # (N,3) float, colores elegidos (incluye blanco)
    color_indices: np.ndarray       # (N,) índice en candidates_rgb
    candidates_rgb: np.ndarray
    initial_ssim: float
    final_ssim: float
    sweeps: int
    changes_per_sweep: list[int]
    elapsed: float
    sigma_px: float
    stride: int


class IncrementalSSIMOptimizer:
    def __init__(
        self,
        model: GridModel,
        cover: np.ndarray,
        palette_rgb: np.ndarray,
        sigma_cells: float = 0.5,
        color: str = "rgb",
        stride: int | None = None,
        truncate: float = 3.0,
    ):
        self.model = model
        self.cover = cover.astype(np.float64)
        self.palette_rgb = np.asarray(palette_rgb, dtype=np.float64)
        self.color = color
        self.sigma_cells = sigma_cells
        self.stride = stride if stride is not None else max(1, int(round(model.dot_px / 3.0)))
        self.sigma_px = max(0.8, model.dot_px * sigma_cells)
        self.truncate = truncate
        self.g, self.R = gaussian_kernel_1d(self.sigma_px, truncate)
        self.c1 = (0.01 * 255.0) ** 2
        self.c2 = (0.03 * 255.0) ** 2

        self.candidates_rgb = add_white_candidates(self.palette_rgb)
        self.candidates_ch = transform_rgb(self.candidates_rgb, color)

        self._prepare_pixels()
        self._prepare_eval_grid()
        self._prepare_node_stats()

    # -- preparación de píxeles de cada nodo (CSR del modelo) ----------------
    def _prepare_pixels(self):
        m = self.model
        W = m.out_w
        self.pix_idx = m.pix_idx.astype(np.int64)
        self.pix_coef = m.pix_coef.astype(np.float64)
        self.pix_x = (self.pix_idx % W).astype(np.int64)
        self.pix_y = (self.pix_idx // W).astype(np.int64)
        self.pix_off = m.offsets.astype(np.int64)

    # -- grilla de evaluación ------------------------------------------------
    def _prepare_eval_grid(self):
        m = self.model
        W, H = m.out_w, m.out_h
        s = self.stride
        self.qx_arr = np.arange(0, W, s, dtype=np.int64)
        self.qy_arr = np.arange(0, H, s, dtype=np.int64)
        self.QX = len(self.qx_arr)
        self.QY = len(self.qy_arr)
        Q = self.QX * self.QY
        self.Q = Q
        self.qxq = np.tile(self.qx_arr, self.QY).astype(np.int64)
        self.qyq = np.repeat(self.qy_arr, self.QX).astype(np.int64)
        # suma de pesos válidos (zero-padding) en cada punto de la grilla completa
        g, R = self.g, self.R
        sx = np.zeros(W, dtype=np.float64)
        sx_full = np.zeros(W, dtype=np.float64)
        for x in range(W):
            tot = 0.0
            for dx in range(-R, R + 1):
                p = x - dx
                if 0 <= p < W:
                    tot += g[R + dx]
            sx[x] = tot
        sy = np.zeros(H, dtype=np.float64)
        for y in range(H):
            tot = 0.0
            for dy in range(-R, R + 1):
                p = y - dy
                if 0 <= p < H:
                    tot += g[R + dy]
            sy[y] = tot
        self.Sq = (sx[self.qxq] * sy[self.qyq]).astype(np.float64)

        # lista de puntos de evaluación afectados por cada nodo
        qoff = np.zeros(m.n_nodes + 1, dtype=np.int64)
        qids_list = []
        for i in range(m.n_nodes):
            a0, a1 = self.pix_off[i], self.pix_off[i + 1]
            if a1 <= a0:
                qoff[i + 1] = qoff[i]
                continue
            minx = int(self.pix_x[a0:a1].min())
            maxx = int(self.pix_x[a0:a1].max())
            miny = int(self.pix_y[a0:a1].min())
            maxy = int(self.pix_y[a0:a1].max())
            ix0 = int(np.searchsorted(self.qx_arr, minx - R, side="left"))
            ix1 = int(np.searchsorted(self.qx_arr, maxx + R, side="right"))
            iy0 = int(np.searchsorted(self.qy_arr, miny - R, side="left"))
            iy1 = int(np.searchsorted(self.qy_arr, maxy + R, side="right"))
            if ix1 > ix0 and iy1 > iy0:
                rows = []
                for iy in range(iy0, iy1):
                    rows.append(np.arange(iy * self.QX + ix0, iy * self.QX + ix1, dtype=np.int64))
                qids = np.concatenate(rows)
            else:
                qids = np.empty(0, dtype=np.int64)
            qids_list.append(qids)
            qoff[i + 1] = qoff[i] + len(qids)
        self.qoff = qoff.astype(np.int64)
        self.qidx = (np.concatenate(qids_list) if qids_list else np.empty(0, dtype=np.int64)).astype(np.int64)
        self.node_M = int(np.max(np.diff(qoff))) if m.n_nodes else 0

    # -- pesos geométricos W, V, Y por nodo/punto -----------------------------
    def _prepare_node_stats(self):
        m = self.model
        A_ch = transform_rgb(self.cover, self.color).reshape(-1, self.candidates_ch.shape[1])
        self.A_channels = A_ch.astype(np.float64)
        self.W_arr = np.zeros(len(self.qidx), dtype=np.float64)
        self.V_arr = np.zeros(len(self.qidx), dtype=np.float64)
        self.Y_arr = np.zeros((len(self.qidx), A_ch.shape[1]), dtype=np.float64)
        _fill_node_stats(
            m.n_nodes, self.qoff, self.qidx, self.qxq, self.qyq, self.Sq,
            self.g, self.R, self.pix_off, self.pix_idx, self.pix_x, self.pix_y,
            self.pix_coef, self.A_channels, self.W_arr, self.V_arr, self.Y_arr,
        )
        self.Z_scratch = np.zeros((max(1, self.node_M), A_ch.shape[1]), dtype=np.float64)

    # -- momentos iniciales a partir de una imagen pintada --------------------
    def _blur_at_eval(self, img2d: np.ndarray) -> np.ndarray:
        raw = cv2.sepFilter2D(
            img2d.astype(np.float64), cv2.CV_64F, self.g, self.g,
            borderType=cv2.BORDER_CONSTANT,
        )
        return raw[self.qyq, self.qxq] / self.Sq

    def _initial_moments(self, painted_rgb: np.ndarray):
        m = self.model
        H, W = m.out_h, m.out_w
        A_ch = self.A_channels
        P_ch = transform_rgb(painted_rgb.reshape(-1, 3) if painted_rgb.ndim == 3 else painted_rgb,
                             self.color)
        P_ch = P_ch.reshape(H, W, -1)
        C = P_ch.shape[2]
        A_img = A_ch.reshape(H, W, C)
        muA = np.zeros((self.Q, C), dtype=np.float64)
        muA2 = np.zeros((self.Q, C), dtype=np.float64)
        muP = np.zeros((self.Q, C), dtype=np.float64)
        muP2 = np.zeros((self.Q, C), dtype=np.float64)
        muAP = np.zeros((self.Q, C), dtype=np.float64)
        for c in range(C):
            a = A_img[..., c]
            p = P_ch[..., c]
            ma = self._blur_at_eval(a)
            mp = self._blur_at_eval(p)
            maa = self._blur_at_eval(a * a)
            mpp = self._blur_at_eval(p * p)
            map_ = self._blur_at_eval(a * p)
            muA[:, c] = ma
            muA2[:, c] = np.maximum(maa, ma * ma)  # estable numéricamente
            muP[:, c] = mp
            muP2[:, c] = np.maximum(mpp, mp * mp)
            muAP[:, c] = map_
        return P_ch.reshape(-1, C).astype(np.float64), muA, muA2, muP, muP2, muAP

    # -- inicialización de colores -------------------------------------------
    def initial_colors_nearest(self) -> np.ndarray:
        """Cada nodo -> color candidato más cercano al promedio del círculo 0.4*dot."""
        m = self.model
        cover = self.cover
        sample_r = m.dot_px * 0.40
        cand = self.candidates_rgb
        idx = np.zeros(m.n_nodes, dtype=np.int64)
        H, W = m.out_h, m.out_w
        for i, (cx, cy) in enumerate(m.centers):
            x0 = max(0, int(cx - sample_r) - 1)
            x1 = min(W - 1, int(cx + sample_r) + 1)
            y0 = max(0, int(cy - sample_r) - 1)
            y1 = min(H - 1, int(cy + sample_r) + 1)
            if x1 < x0 or y1 < y0:
                avg = np.array(WHITE, dtype=np.float64)
            else:
                yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
                sel = (xx - cx) ** 2 + (yy - cy) ** 2 <= sample_r ** 2
                if np.any(sel):
                    avg = cover[y0:y1 + 1, x0:x1 + 1][sel].mean(axis=0)
                else:
                    avg = np.array(WHITE, dtype=np.float64)
            d = ((cand - avg[None, :]) ** 2).sum(axis=1)
            idx[i] = int(np.argmin(d))
        return idx

    # -- optimización --------------------------------------------------------
    def optimize(
        self,
        init_colors_idx: np.ndarray | None = None,
        max_sweeps: int = 6,
        seed: int = 0,
        verbose: bool = False,
    ) -> OptimizationResult:
        t0 = time.time()
        m = self.model
        if init_colors_idx is None:
            init_colors_idx = self.initial_colors_nearest()
        colors_idx = init_colors_idx.astype(np.int64).copy()
        colors_rgb = self.candidates_rgb[colors_idx]

        # Pintado inicial real (para métrica y momentos)
        painted0 = paint_image(m, self.cover.astype(np.float32),
                               colors_rgb.astype(np.float32))
        from sim import ssim_grid
        initial_ssim = ssim_grid(self.cover, painted0, m.dot_px,
                                 sigma_cells=self.sigma_cells, color=self.color)
        P, muA, muA2, muP, muP2, muAP = self._initial_moments(painted0)

        changes_hist = []
        # Orden determinista row-major en todas las pasadas (reproducible y usado
        # también por la implementación Android).
        order = np.arange(m.n_nodes, dtype=np.int64)
        for sweep in range(max_sweeps):
            changes, gain = _run_sweep(
                order, self.qoff, self.qidx, self.qxq, self.qyq, self.Sq,
                self.g, self.R, self.pix_off, self.pix_idx, self.pix_x,
                self.pix_y, self.pix_coef, colors_idx, self.candidates_ch,
                self.W_arr, self.V_arr, self.Y_arr, self.Z_scratch,
                P, self.A_channels, muA, muA2, muP, muP2, muAP,
                self.c1, self.c2, 1e-12,
            )
            changes_hist.append(int(changes))
            if verbose:
                print(f"  sweep {sweep+1}: cambios={changes} gain={gain:.1f} t={time.time()-t0:.2f}s", flush=True)
            if changes == 0:
                break

        final_rgb_colors = self.candidates_rgb[colors_idx]
        painted = paint_image(m, self.cover.astype(np.float32),
                              final_rgb_colors.astype(np.float32))
        final_ssim = ssim_grid(self.cover, painted, m.dot_px,
                               sigma_cells=self.sigma_cells, color=self.color)
        return OptimizationResult(
            colors_rgb=final_rgb_colors,
            color_indices=colors_idx,
            candidates_rgb=self.candidates_rgb,
            initial_ssim=initial_ssim,
            final_ssim=final_ssim,
            sweeps=len(changes_hist),
            changes_per_sweep=changes_hist,
            elapsed=time.time() - t0,
            sigma_px=self.sigma_px,
            stride=self.stride,
        )


def optimize_ssim(
    model: GridModel,
    cover: np.ndarray,
    palette_rgb: np.ndarray,
    sigma_cells: float = 0.5,
    color: str = "rgb",
    stride: int | None = None,
    max_sweeps: int = 6,
    seed: int = 0,
    verbose: bool = False,
) -> OptimizationResult:
    opt = IncrementalSSIMOptimizer(
        model, cover, palette_rgb, sigma_cells=sigma_cells, color=color,
        stride=stride,
    )
    return opt.optimize(max_sweeps=max_sweeps, seed=seed, verbose=verbose)


# ---------------------------------------------------------------------------
# Variante estocástica (Gibbs / annealing) para escapar de mínimos locales
# ---------------------------------------------------------------------------

@njit(cache=True, fastmath=True)
def _run_sweep_gibbs(
    order, qoff, qidx, qxq, qyq, sq, g, R,
    pix_off, pix_idx, pix_x, pix_y, pix_coef,
    colors_idx, candidates,
    W_arr, V_arr, Y_arr, Z_scratch,
    P, A_channels,
    muA, muA2, muP, muP2, muAP,
    c1, c2, temperature, seed,
):
    """Una pasada de muestreo de Gibbs por nodo (Boltzmann sobre candidatos).

    temperature se expresa en unidades de SSIM medio por punto/canal.
    Devuelve (cambios, semilla_actualizada).
    """
    n_ch = P.shape[1]
    n_cand = candidates.shape[0]
    scores = np.empty(n_cand, dtype=np.float64)
    weights = np.empty(n_cand, dtype=np.float64)
    changes = 0
    rng_state = seed
    for oi in range(order.shape[0]):
        i = order[oi]
        a0 = pix_off[i]
        a1 = pix_off[i + 1]
        l0 = qoff[i]
        l1 = qoff[i + 1]
        if l1 <= l0:
            continue
        cur_idx = colors_idx[i]
        # Z
        for k in range(l1 - l0):
            for c in range(n_ch):
                Z_scratch[k, c] = 0.0
        for l in range(l0, l1):
            q = qidx[l]
            qx = qxq[q]
            qy = qyq[q]
            inv_s = 1.0 / sq[q]
            k = l - l0
            for a in range(a0, a1):
                dx = qx - pix_x[a]
                if dx < -R or dx > R:
                    continue
                dy = qy - pix_y[a]
                if dy < -R or dy > R:
                    continue
                val = g[R + dx] * g[R + dy] * inv_s * pix_coef[a]
                p = pix_idx[a]
                for c in range(n_ch):
                    Z_scratch[k, c] += val * P[p, c]

        old_sum = 0.0
        for l in range(l0, l1):
            q = qidx[l]
            for c in range(n_ch):
                ma = muA[q, c]
                va = muA2[q, c] - ma * ma
                mp = muP[q, c]
                vp = muP2[q, c] - mp * mp
                cov = muAP[q, c] - ma * mp
                old_sum += ((2.0 * ma * mp + c1) * (2.0 * cov + c2)) / (
                    (ma * ma + mp * mp + c1) * (va + vp + c2))

        max_score = -1e300
        for cand_i in range(n_cand):
            new_sum = 0.0
            for l in range(l0, l1):
                q = qidx[l]
                wl = W_arr[l]
                vl = V_arr[l]
                k = l - l0
                for c in range(n_ch):
                    d = candidates[cand_i, c] - candidates[cur_idx, c]
                    z = Z_scratch[k, c]
                    mp = muP[q, c] + d * wl
                    mp2 = muP2[q, c] + 2.0 * d * z + d * d * vl
                    map_ = muAP[q, c] + d * Y_arr[l, c]
                    ma = muA[q, c]
                    va = muA2[q, c] - ma * ma
                    vp = mp2 - mp * mp
                    cov = map_ - ma * mp
                    new_sum += ((2.0 * ma * mp + c1) * (2.0 * cov + c2)) / (
                        (ma * ma + mp * mp + c1) * (va + vp + c2))
            scores[cand_i] = new_sum
            if new_sum > max_score:
                max_score = new_sum

        scale = (l1 - l0) * n_ch
        if temperature > 0.0:
            inv_t = 1.0 / (scale * temperature)
            wsum = 0.0
            for cand_i in range(n_cand):
                w = math.exp((scores[cand_i] - max_score) * inv_t)
                weights[cand_i] = w
                wsum += w
            # xorshift64
            rng_state ^= rng_state << 13
            rng_state &= 0xFFFFFFFFFFFFFFFF
            rng_state ^= rng_state >> 7
            rng_state ^= rng_state << 17
            rng_state &= 0xFFFFFFFFFFFFFFFF
            u = (rng_state & 0xFFFFFFFF) / 4294967296.0 * wsum
            acc = 0.0
            best_idx = n_cand - 1
            for cand_i in range(n_cand):
                acc += weights[cand_i]
                if u <= acc:
                    best_idx = cand_i
                    break
        else:
            best_idx = cur_idx
            best_sum = old_sum
            for cand_i in range(n_cand):
                if scores[cand_i] > best_sum + 1e-12:
                    best_sum = scores[cand_i]
                    best_idx = cand_i

        if best_idx != cur_idx:
            changes += 1
            for c in range(n_ch):
                d = candidates[best_idx, c] - candidates[cur_idx, c]
                for a in range(a0, a1):
                    p = pix_idx[a]
                    P[p, c] += d * pix_coef[a]
                for l in range(l0, l1):
                    q = qidx[l]
                    wl = W_arr[l]
                    vl = V_arr[l]
                    k = l - l0
                    z = Z_scratch[k, c]
                    muP2[q, c] += 2.0 * d * z + d * d * vl
                    muAP[q, c] += d * Y_arr[l, c]
                    muP[q, c] += d * wl
            colors_idx[i] = best_idx
    return changes, rng_state
