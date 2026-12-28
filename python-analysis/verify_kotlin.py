"""Verificación numérica de `SsimGridOptimizer.kt` contra el optimizador Python.

Compila el optimizador Kotlin (puro, sin Android) con `kotlinc`, lo ejecuta sobre
las 5 imágenes de prueba a la misma resolución de trabajo que usa la app
(A4 300 DPI, punto 5 mm -> 372x526 px) y compara los colores elegidos y el SSIM
pintado contra `method_fast` y `method_ideal` de Python.

Requisitos:
- JDK 17 en `JAVA_HOME` o en PATH (`java`).
- Compilador Kotlin 1.9.22 (`kotlinc` en PATH o variable `KOTLINC`, p. ej.
  descargado de https://github.com/JetBrains/kotlin/releases/tag/v1.9.22).
- Dependencias de `requirements.txt` en el Python que ejecuta el script.

Uso:
    .venv/bin/python python-analysis/verify_kotlin.py
    KOTLINC=/ruta/kotlinc/bin/kotlinc .venv/bin/python python-analysis/verify_kotlin.py
"""
from __future__ import annotations

import argparse
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent
sys.path.insert(0, str(ROOT))

from methods import method_fast, method_ideal  # noqa: E402
from optimizer import IncrementalSSIMOptimizer  # noqa: E402
from sim import GridModel, load_cover, make_grid, paint_image, ssim_grid  # noqa: E402

# Parámetros de la app: A4 a 300 DPI con punto de 5 mm.
OUT_W = int(210.0 * 300 / 25.4)
OUT_H = int(297.0 * 300 / 25.4)
DOT_OUT = 5.0 * 300 / 25.4
TARGET_WORK_DOT_PX = 8.858

KOTLIN_HARNESS = r"""
import com.hexapinta.app.SsimGridOptimizer
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.PrintWriter
import kotlin.math.max
import kotlin.math.roundToInt

fun main(args: Array<String>) {
    val input = DataInputStream(BufferedInputStream(FileInputStream(args[0])))
    val outPrefix = args[1]
    val width = input.readInt()
    val height = input.readInt()
    val n = input.readInt()
    val dot = input.readFloat()
    val nodeX = FloatArray(n) { input.readFloat() }
    val nodeY = FloatArray(n) { input.readFloat() }
    val cover = FloatArray(width * height * 3) { input.readFloat() }
    val palCount = input.readInt()
    val palette = List(palCount) { input.readInt() }
    input.close()

    for (method in listOf("fast", "ideal")) {
        val stride = if (method == "ideal") {
            max(1, (dot / 1.5f).roundToInt())
        } else {
            max(1, dot.roundToInt())
        }
        val t0 = System.nanoTime()
        val opt = SsimGridOptimizer(
            width = width,
            height = height,
            dotPx = dot,
            nodeX = nodeX,
            nodeY = nodeY,
            coverRgb = cover,
            paletteArgb = palette,
            stride = stride,
            maxSweeps = 10
        )
        val t1 = System.nanoTime()
        val idx = if (method == "ideal") opt.optimizeIdeal() else opt.optimizeFast()
        val t2 = System.nanoTime()
        PrintWriter("$outPrefix$method.txt").use { out ->
            out.println("init_ms=${(t1 - t0) / 1e6}")
            out.println("opt_ms=${(t2 - t1) / 1e6}")
            out.println("candidates=" + opt.candidateArgb.joinToString(","))
            out.println("white=" + opt.whiteCandidate.joinToString(","))
            out.println(idx.joinToString(","))
        }
    }
}
"""


def app_work_geometry():
    """Geometría de trabajo de HexGridGenerator.computeNewMethodColors."""
    k_scale = min(1.0, TARGET_WORK_DOT_PX / DOT_OUT)
    work_w = max(1, round(OUT_W * k_scale))
    work_h = max(1, round(OUT_H * k_scale))
    kx = work_w / OUT_W
    ky = work_h / OUT_H
    work_dot = DOT_OUT * 0.5 * (kx + ky)
    centers_out = make_grid(OUT_W, OUT_H, DOT_OUT)
    node_x = (centers_out[:, 0] * kx).astype(np.float32)
    node_y = (centers_out[:, 1] * ky).astype(np.float32)
    return work_w, work_h, work_dot, node_x, node_y


def build_model_with_centers(w, h, dot, node_x, node_y):
    """Como sim.build_coverage_model pero con los centros escalados por la app."""
    centers = np.stack([node_x, node_y], axis=1).astype(np.float32)
    n = len(centers)
    r = dot * 0.55
    transparency = np.ones((h, w), dtype=np.float32)
    rows = np.zeros(n, dtype=np.int32)
    row = -1
    last_y = None
    for i in range(n):
        y = float(centers[i, 1])
        if last_y is None or abs(y - last_y) > dot * 0.01:
            row += 1
            last_y = y
        rows[i] = row
    per_idx = [None] * n
    per_coef = [None] * n
    for i in range(n - 1, -1, -1):
        cx, cy = centers[i]
        x0 = max(0, int(math.floor(cx - r - 1)))
        x1 = min(w - 1, int(math.ceil(cx + r + 1)))
        y0 = max(0, int(math.floor(cy - r - 1)))
        y1 = min(h - 1, int(math.ceil(cy + r + 1)))
        if x1 < x0 or y1 < y0:
            per_idx[i] = np.empty(0, np.int32)
            per_coef[i] = np.empty(0, np.float32)
            continue
        yy, xx = np.mgrid[y0:y1 + 1, x0:x1 + 1]
        dist = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
        cov = np.clip(r + 0.5 - dist, 0.0, 1.0).astype(np.float32)
        sel = cov > 0
        wmap = np.zeros_like(transparency[y0:y1 + 1, x0:x1 + 1])
        ww = 0.8 * cov
        wmap[sel] = ww[sel]
        coef = wmap * transparency[y0:y1 + 1, x0:x1 + 1]
        per_idx[i] = (yy[sel] * w + xx[sel]).astype(np.int32)
        per_coef[i] = coef[sel].astype(np.float32)
        transparency[y0:y1 + 1, x0:x1 + 1] *= (1.0 - wmap)
    offsets = np.zeros(n + 1, dtype=np.int64)
    for i in range(n):
        offsets[i + 1] = offsets[i] + len(per_idx[i])
    total = int(offsets[-1])
    pix_idx = np.concatenate([p for p in per_idx if len(p)]) if total else np.empty(0, np.int32)
    pix_coef = np.concatenate([p for p in per_coef if len(p)]) if total else np.empty(0, np.float32)
    return GridModel(
        out_w=w, out_h=h, dot_px=dot, centers=centers, rows=rows,
        base=transparency.reshape(-1).astype(np.float32), offsets=offsets,
        pix_idx=pix_idx, pix_coef=pix_coef,
        coverage_area=np.zeros(n, dtype=np.float32),
    )


def write_case(path, w, h, dot, node_x, node_y, cover, palette_argb):
    with open(path, "wb") as f:
        f.write(struct.pack(">iiif", w, h, len(node_x), dot))
        f.write(node_x.astype(">f4").tobytes())
        f.write(node_y.astype(">f4").tobytes())
        f.write(cover.astype(">f4").tobytes())
        f.write(struct.pack(">i", len(palette_argb)))
        f.write(struct.pack(">" + "I" * len(palette_argb), *palette_argb))


def read_kotlin_output(prefix, method):
    lines = Path(f"{prefix}{method}.txt").read_text().splitlines()
    data = {k: v for k, v in (line.split("=", 1) for line in lines[:4])}
    idx = np.array([int(v) for v in lines[4].split(",")], dtype=np.int64)
    cand = [int(v) & 0xFFFFFFFF for v in data["candidates"].split(",")]
    white = [v == "true" for v in data["white"].split(",")]
    return float(data["init_ms"]), float(data["opt_ms"]), cand, white, idx


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kotlinc", default=os.environ.get("KOTLINC", "kotlinc"))
    parser.add_argument("--keep", action="store_true", help="conservar archivos temporales")
    parser.add_argument("--cases", type=int, default=0, help="limitar a N casos (0 = todos)")
    args = parser.parse_args()

    kotlinc = shutil.which(args.kotlinc) or (args.kotlinc if Path(args.kotlinc).is_file() else None)
    if kotlinc is None:
        print("ERROR: no se encontró kotlinc. Instalá Kotlin 1.9.22 o definí KOTLINC=/ruta/kotlinc/bin/kotlinc.")
        return 2
    java = shutil.which("java")
    if java is None:
        print("ERROR: no se encontró java (JDK 17).")
        return 2

    optimizer_src = REPO / "app/src/main/java/com/hexapinta/app/SsimGridOptimizer.kt"
    work = Path(tempfile.mkdtemp(prefix="hexapinta_ktverify_"))
    print(f"Directorio temporal: {work}")
    try:
        harness_src = work / "Harness.kt"
        harness_src.write_text(KOTLIN_HARNESS)
        jar = work / "harness.jar"
        t_compile = time.time()
        subprocess.run(
            [kotlinc, str(optimizer_src), str(harness_src), "-include-runtime", "-d", str(jar)],
            check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
            env={**os.environ, "JAVA_HOME": os.environ.get("JAVA_HOME", str(Path(java).resolve().parent.parent))},
        )
        print(f"Compilado Kotlin en {time.time() - t_compile:.1f}s")

        w, h, dot, node_x, node_y = app_work_geometry()
        print(f"Resolución de trabajo: {w}x{h}, dot={dot:.4f}px, nodos={len(node_x)}")
        model = build_model_with_centers(w, h, dot, node_x, node_y)
        manifest = json.loads((ROOT / "sets/test_manifest.json").read_text())
        if args.cases > 0:
            manifest = manifest[:args.cases]

        failures = 0
        for n_case, item in enumerate(manifest):
            cover = load_cover(REPO / "test_images" / item["image"], w, h)
            cover = np.asarray(cover, dtype=np.float32)
            palette_rgb = np.asarray(item["palette_rgb"], dtype=np.float32)
            palette_argb = [
                int(0xFF000000 | (int(r) << 16) | (int(g) << 8) | int(b))
                for r, g, b in palette_rgb.astype(np.uint8)
            ]
            case_bin = work / f"case{n_case}.bin"
            write_case(case_bin, w, h, dot, node_x, node_y, cover, palette_argb)
            prefix = str(work / f"case{n_case}_")
            subprocess.run([java, "-Xmx2g", "-jar", str(jar), str(case_bin), prefix], check=True)

            opt = IncrementalSSIMOptimizer(
                model, cover, palette_rgb, sigma_cells=0.5, color="rgb",
                stride=max(1, round(dot)),
            )
            expected_cand = [
                int(0xFF000000 | (int(round(r)) << 16) | (int(round(g)) << 8) | int(round(b)))
                for r, g, b in opt.candidates_rgb
            ]

            for method, stride in [("fast", max(1, round(dot))), ("ideal", max(1, round(dot / 1.5)))]:
                init_ms, opt_ms, cand, white, kt_idx = read_kotlin_output(prefix, method)
                if cand != expected_cand:
                    print(f"FALLA {item['set_name']} {method}: candidatos Kotlin != Python")
                    failures += 1
                    continue
                if white != [((c >> 16) & 255) == 255 and ((c >> 8) & 255) == 255 and (c & 255) == 255 for c in cand]:
                    print(f"FALLA {item['set_name']} {method}: whiteCandidate incoherente")
                    failures += 1
                    continue
                kt_rgb = np.array(
                    [[(cand[k] >> 16) & 255, (cand[k] >> 8) & 255, cand[k] & 255] for k in kt_idx],
                    dtype=np.float32,
                )
                kt_ssim = ssim_grid(cover, paint_image(model, cover, kt_rgb), dot, 0.5, "rgb")

                if method == "fast":
                    res = method_fast(model, cover, palette_rgb, sigma_cells=0.5, color="rgb", stride=stride)
                    py_ssim = res["final_ssim"]
                    lookup = {
                        tuple(int(round(v)) for v in opt.candidates_rgb[k]): k
                        for k in range(len(opt.candidates_rgb))
                    }
                    py_idx = np.array(
                        [lookup[tuple(int(round(v)) for v in c)] for c in res["colors_rgb"]],
                        dtype=np.int64,
                    )
                    py_changes = int(np.sum(py_idx != opt.initial_colors_nearest()))
                else:
                    res = method_ideal(model, cover, palette_rgb, sigma_cells=0.5,
                                       color="rgb", stride=stride, max_sweeps=10)
                    py_ssim = res.final_ssim
                    py_idx = res.color_indices
                    py_changes = int(sum(res.changes_per_sweep))

                agreement = float(np.mean(kt_idx == py_idx))
                ok = abs(kt_ssim - py_ssim) <= 1e-4 and agreement >= 0.98
                status = "OK" if ok else "FALLA"
                if not ok:
                    failures += 1
                print(
                    f"{status:5s} {item['set_name']:12s} {method:5s} "
                    f"Kotlin={kt_ssim:.5f} Python={py_ssim:.5f} "
                    f"acuerdo={agreement * 100:5.1f}% init={init_ms:5.0f}ms opt={opt_ms:5.0f}ms "
                    f"(cambios Python={py_changes})"
                )

        print("RESULTADO:", "OK" if failures == 0 else f"{failures} fallas")
        return 0 if failures == 0 else 1
    finally:
        if args.keep:
            print(f"Archivos conservados en {work}")
        else:
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
