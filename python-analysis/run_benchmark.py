"""Benchmark comparativo de todos los métodos (existentes y nuevos).

- Los métodos existentes de la app se evalúan tomando las decisiones de color
  con la imagen A a resolución real de la app (A4 @ 300 DPI, punto configurable
  con --dot-mm), porque sus ventanas SSIM (7x7 y 21x21 px) son fijas en píxeles.
- Los métodos nuevos usan ventanas relativas al tamaño del hexágono, por lo que
  son invariantes a la escala; se ejecutan a resolución de trabajo 45 DPI
  (372x526 px, misma grilla física que A4 300 DPI).
- La imagen pintada de todos se renderiza con el mismo modelo de compositing a
  45 DPI y se evalúa con las mismas métricas.
"""
from __future__ import annotations

import argparse
import csv
import json
import sys
import time
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))

from sim import (a4_size, build_coverage_model, choose_colors_app, load_cover,
                 make_grid, mm_to_px, paint_image, ssim_grid, ssim_skimage_luma,
                 ssim_skimage_rgb)
import methods as M

EVAL_DPI = 45.0
DOT_MM = 5.0
SIGMA_CELLS = 0.5
APP_DPI = 300.0
SIGMA_SWEEP = (0.5, 0.75, 1.0, 1.5)


def render_and_metrics(model, cover, colors, sigma_cells=SIGMA_CELLS):
    painted = paint_image(model, cover, colors.astype(np.float32))
    dot = model.dot_px
    return painted, {
        "ssim_grid_rgb": round(ssim_grid(cover, painted, dot, sigma_cells, "rgb"), 4),
        "ssim_grid_luma": round(ssim_grid(cover, painted, dot, sigma_cells, "luma"), 4),
        "ssim_grid_rgb_s1": round(ssim_grid(cover, painted, dot, 1.0, "rgb"), 4),
        "ssim_std_luma": round(ssim_skimage_luma(cover, painted), 4),
        "ssim_std_rgb": round(ssim_skimage_rgb(cover, painted), 4),
    }


def make_montage(cover, panels, labels, out_path):
    """panels: lista de imágenes float RGB; labels mismo largo."""
    h, w, _ = cover.shape
    scale = 420.0 / h
    tw, th = int(round(w * scale)), int(round(h * scale))
    pad_top = 44
    margin = 8
    n = len(panels) + 1
    canvas = Image.new("RGB", (n * tw + (n + 1) * margin, th + pad_top + margin), "white")
    dr = ImageDraw.Draw(canvas)
    try:
        font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 12)
        font_b = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 13)
    except Exception:
        font = ImageFont.load_default()
        font_b = font
    imgs = [("A original", cover)] + list(zip(labels, panels))
    for k, (lab, img) in enumerate(imgs):
        arr = np.clip(np.round(img), 0, 255).astype(np.uint8)
        im = Image.fromarray(arr, "RGB").resize((tw, th), Image.Resampling.LANCZOS)
        x = margin + k * (tw + margin)
        canvas.paste(im, (x, pad_top))
        dr.rectangle([x, pad_top, x + tw - 1, pad_top + th - 1], outline="#bbbbbb")
        dr.text((x + 2, 4), lab, fill="black", font=font_b if k == 0 else font)
    canvas.save(out_path)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--dot-mm", type=float, default=DOT_MM,
                    help="tamaño del hexágono en mm (default: 5.0)")
    ap.add_argument("--sigma-cells", type=float, default=SIGMA_CELLS,
                    help="sigma de la ventana SSIM en unidades de dotPx (default: 0.5)")
    ap.add_argument("--manifest", type=Path, default=HERE / "sets" / "test_manifest.json",
                    help="JSON con imagen/set/paleta a evaluar")
    ap.add_argument("--tag", default="",
                    help="subcarpeta de resultados/previews (default: raíz, acceso directo)")
    ap.add_argument("--sigma-sweep", default="",
                    help="barrido de sigmas coma-separados para análisis de sensibilidad "
                         "(p. ej. 0.5,0.75,1.0,1.5); optimiza fast/ideal con cada sigma")
    args = ap.parse_args()

    dot_mm = args.dot_mm
    sigma_cells = args.sigma_cells
    sweep = [float(v) for v in args.sigma_sweep.split(",") if v.strip()]
    out_w, out_h = a4_size(EVAL_DPI)
    dot = mm_to_px(dot_mm, EVAL_DPI)
    model = build_coverage_model(out_w, out_h, dot)
    full_w, full_h = a4_size(APP_DPI)
    full_dot = mm_to_px(dot_mm, APP_DPI)
    print(f"dot_mm={dot_mm} sigma_cells={sigma_cells} "
          f"dotPx@45dpi={dot:.2f} dotPx@300dpi={full_dot:.2f} "
          f"nodos={model.n_nodes}", flush=True)

    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    results_dir = HERE / "results" / args.tag if args.tag else HERE / "results"
    previews_dir = HERE / "previews" / args.tag if args.tag else HERE / "previews"
    results_dir.mkdir(parents=True, exist_ok=True)
    previews_dir.mkdir(parents=True, exist_ok=True)

    rows = []
    sweep_rows = []
    for item in manifest:
        fname = item["image"]
        set_name = item["set_name"]
        pal = np.array(item["palette_rgb"], dtype=np.float32)
        print(f"\n=== {set_name} / {fname} ===", flush=True)

        cover = load_cover(ROOT / "test_images" / fname, out_w, out_h)
        cover_full = load_cover(ROOT / "test_images" / fname, full_w, full_h)

        class DummyModel:
            pass
        full_model = DummyModel()
        full_model.centers = make_grid(full_w, full_h, full_dot)
        full_model.dot_px = full_dot
        full_model.n_nodes = len(full_model.centers)
        assert full_model.n_nodes == model.n_nodes, (full_model.n_nodes, model.n_nodes)

        methods_colors = {}
        timings = {}

        # --- métodos existentes de la app (decisiones a 300 DPI) ---
        for key, meth, unp in [
            ("existing_nearest", "nearest", False),
            ("existing_nearest_unpainted", "nearest", True),
            ("existing_ssim_local", "ssim_local", False),
            ("existing_ssim_local_unpainted", "ssim_local", True),
            ("existing_ssim_global", "ssim_global", False),
            ("existing_ssim_global_unpainted", "ssim_global", True),
        ]:
            t0 = time.time()
            cols = choose_colors_app(full_model, cover_full, pal, method=meth,
                                     paint_unpainted=unp)
            timings[key] = time.time() - t0
            methods_colors[key] = cols

        # --- baseline con blanco siempre candidato (más cercano) ---
        t0 = time.time()
        methods_colors["nearest_white"] = M.method_nearest_white(model, cover, pal)
        timings["nearest_white"] = time.time() - t0

        # --- métodos nuevos con la sigma elegida ---
        t0 = time.time()
        fast = M.method_fast(model, cover, pal, sigma_cells=sigma_cells)
        timings["fast"] = time.time() - t0
        methods_colors["fast"] = fast["colors_rgb"]

        t0 = time.time()
        ideal = M.method_ideal(model, cover, pal, sigma_cells=sigma_cells)
        timings["ideal"] = time.time() - t0
        methods_colors["ideal"] = ideal.colors_rgb

        metrics_by_method = {}
        painted_by_method = {}
        for key, cols in methods_colors.items():
            painted, metrics = render_and_metrics(model, cover, cols, sigma_cells)
            metrics_by_method[key] = metrics
            painted_by_method[key] = painted
            row = {
                "image": fname,
                "set": set_name,
                "method": key,
                **metrics,
                "time_s": round(timings[key], 3),
            }
            rows.append(row)
            print(f"  {key:32s} gridRGB={metrics['ssim_grid_rgb']:.4f} "
                  f"gridLuma={metrics['ssim_grid_luma']:.4f} "
                  f"stdLuma={metrics['ssim_std_luma']:.4f} t={timings[key]:.2f}s",
                  flush=True)

        # --- barrido de sigmas: optimizar y evaluar en todas las sigmas ---
        if sweep:
            variants = [("nearest_white", methods_colors["nearest_white"], 0.0)]
            for s in sweep:
                t0 = time.time()
                f = M.method_fast(model, cover, pal, sigma_cells=s)
                variants.append((f"fast@s{s:g}", f["colors_rgb"], time.time() - t0))
                t0 = time.time()
                id_ = M.method_ideal(model, cover, pal, sigma_cells=s)
                variants.append((f"ideal@s{s:g}", id_.colors_rgb, time.time() - t0))
            for key, cols, elapsed in variants:
                painted = paint_image(model, cover, cols.astype(np.float32))
                ev = {f"eval_s{s:g}": round(ssim_grid(cover, painted, dot, s, "rgb"), 4)
                      for s in sweep}
                sweep_rows.append({
                    "image": fname, "set": set_name, "method": key,
                    **ev, "time_s": round(elapsed, 3),
                })

        # --- previews ---
        panels = [
            painted_by_method["existing_nearest_unpainted"],
            painted_by_method["existing_ssim_global"],
            painted_by_method["nearest_white"],
            painted_by_method["fast"],
            painted_by_method["ideal"],
        ]
        labels = [
            f"App más cercano+blanco umbral ({metrics_by_method['existing_nearest_unpainted']['ssim_grid_rgb']:.3f})",
            f"App SSIM global ({metrics_by_method['existing_ssim_global']['ssim_grid_rgb']:.3f})",
            f"Más cercano+blanco ({metrics_by_method['nearest_white']['ssim_grid_rgb']:.3f})",
            f"Nuevo SSIM rápido ({metrics_by_method['fast']['ssim_grid_rgb']:.3f})",
            f"Nuevo SSIM óptimo ({metrics_by_method['ideal']['ssim_grid_rgb']:.3f})",
        ]
        make_montage(cover, panels, labels,
                     previews_dir / f"{Path(fname).stem}_comparison.png")
        for key in ("nearest_white", "fast", "ideal"):
            arr = np.clip(np.round(painted_by_method[key]), 0, 255).astype(np.uint8)
            Image.fromarray(arr, "RGB").save(previews_dir / f"{Path(fname).stem}_{key}.png")

    # guardar CSV y JSON
    fields = ["image", "set", "method", "ssim_grid_rgb", "ssim_grid_luma",
              "ssim_grid_rgb_s1", "ssim_std_luma", "ssim_std_rgb", "time_s"]
    with open(results_dir / "benchmark_results.csv", "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow({k: r[k] for k in fields})
    (results_dir / "benchmark_results.json").write_text(
        json.dumps(rows, indent=2, ensure_ascii=False), encoding="utf-8")

    # resumen por método (promedio entre las imágenes del manifiesto)
    method_order = [
        "existing_nearest", "existing_nearest_unpainted",
        "existing_ssim_local", "existing_ssim_local_unpainted",
        "existing_ssim_global", "existing_ssim_global_unpainted",
        "nearest_white", "fast", "ideal",
    ]
    summary = []
    for key in method_order:
        sel = [r for r in rows if r["method"] == key]
        avg = {m: float(np.mean([r[m] for r in sel])) for m in
               ("ssim_grid_rgb", "ssim_grid_luma", "ssim_std_luma", "ssim_std_rgb")}
        summary.append({"method": key, **{k: round(v, 4) for k, v in avg.items()},
                        "avg_time_s": round(float(np.mean([r["time_s"] for r in sel])), 3)})
    (results_dir / "summary.json").write_text(
        json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"\n=== RESUMEN PROMEDIO (dot={dot_mm}mm, sigma={sigma_cells}) ===")
    for s in summary:
        print(f"{s['method']:32s} gridRGB={s['ssim_grid_rgb']:.4f} "
              f"gridLuma={s['ssim_grid_luma']:.4f} stdLuma={s['ssim_std_luma']:.4f} "
              f"t={s['avg_time_s']:.3f}s")

    if sweep:
        sweep_summary = []
        for key in ["nearest_white"] + [f"{m}@s{s:g}" for s in sweep
                                        for m in ("fast", "ideal")]:
            sel = [r for r in sweep_rows if r["method"] == key]
            avg = {f"eval_s{s:g}": round(float(np.mean([r[f"eval_s{s:g}"] for r in sel])), 4)
                   for s in sweep}
            sweep_summary.append({
                "method": key, **avg,
                "avg_time_s": round(float(np.mean([r["time_s"] for r in sel])), 3),
            })
        (results_dir / "sigma_sweep.json").write_text(
            json.dumps({"dot_mm": dot_mm, "sweep": sweep,
                        "rows": sweep_rows, "summary": sweep_summary},
                       indent=2, ensure_ascii=False), encoding="utf-8")
        print("\n=== BARRIDO DE SIGMAS (promedio) ===")
        for s in sweep_summary:
            print(f"{s['method']:18s} " + " ".join(
                f"eval_s{g:g}={s[f'eval_s{g:g}']:.4f}" for g in sweep) +
                f" t={s['avg_time_s']:.3f}s")


if __name__ == "__main__":
    main()
