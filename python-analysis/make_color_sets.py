"""Genera 5 sets de colores (3-10 colores) a partir de las imágenes de prueba.

Los sets se guardan en formato compatible con ColorLibrary de la app
([{"name": "...", "colors": [ARGB int, ...]}]).
El blanco NO se incluye en los sets: los métodos nuevos siempre lo agregan
como candidato adicional al pintar.
"""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np
from PIL import Image
from sklearn.cluster import KMeans

ROOT = Path(__file__).resolve().parent.parent
TEST_DIR = ROOT / "test_images"
OUT_DIR = Path(__file__).resolve().parent / "sets"

# imagen -> (nombre set, k)
CONFIG = [
    ("9f0a36be7ddcb2f462fbf54955a65ddd.jpg", "Loro (6 colores)", 6),
    ("dibujo-Minnie-mouse-paso14.jpg", "Minnie (7 colores)", 7),
    ("estilo-retro-flor-enferma_24908-82233.jpg", "Flor retro (8 colores)", 8),
    ("il_fullxfull.6657577896_e3fe.jpg", "Elsa (10 colores)", 10),
    ("istockphoto-2241612467-612x612.jpg", "Santa (10 colores)", 10),
]


def argb(rgb) -> int:
    r, g, b = (int(round(float(v))) for v in rgb)
    return (0xFF << 24) | (r << 16) | (g << 8) | b


def extract_palette(path: Path, k: int) -> np.ndarray:
    im = Image.open(path).convert("RGB")
    im.thumbnail((220, 220))
    arr = np.asarray(im, dtype=np.float32).reshape(-1, 3)
    # remover casi-blancos del muestreo: el blanco ya es candidato especial
    nonwhite = arr[np.min(arr, axis=1) < 238]
    if len(nonwhite) > 20000:
        rng = np.random.default_rng(1234)
        nonwhite = nonwhite[rng.choice(len(nonwhite), 20000, replace=False)]
    km = KMeans(n_clusters=k, n_init=8, random_state=42)
    km.fit(nonwhite)
    centers = km.cluster_centers_
    # ordenar por luminancia descendente para colores más legibles
    order = np.argsort(centers @ np.array([0.299, 0.587, 0.114]))
    centers = centers[order]
    return np.clip(np.round(centers), 0, 255).astype(np.uint8)


def main():
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    app_sets = []
    manifest = []
    for fname, name, k in CONFIG:
        palette = extract_palette(TEST_DIR / fname, k)
        colors = [argb(c) for c in palette]
        app_sets.append({"name": name, "colors": colors})
        manifest.append({
            "image": fname,
            "set_name": name,
            "palette_rgb": palette.tolist(),
            "palette_hex": ["#{:02X}{:02X}{:02X}".format(*c) for c in palette],
        })
        print(name, [f"#{r:02X}{g:02X}{b:02X}" for r, g, b in palette])
    (OUT_DIR / "color_sets.json").write_text(
        json.dumps(app_sets, indent=2, ensure_ascii=False), encoding="utf-8")
    (OUT_DIR / "test_manifest.json").write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
