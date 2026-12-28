# Análisis y benchmark de métodos de coloración (HexaPinta)

Esta carpeta contiene la simulación fiel del pipeline de pintado de HexaPinta,
los experimentos de optimización de SSIM y el benchmark comparativo entre los
métodos existentes de la app y dos métodos nuevos:

- **SSIM óptimo / ideal** (`GenerationMethod.SSIM_OPTIMO`): difusión de error +
  descenso por coordenadas (ICM) hasta convergencia.
- **SSIM rápido / simple** (`GenerationMethod.SSIM_RAPIDO`): inicialización al
  color más cercano + una sola pasada de optimización local sobre una subgrilla
  gruesa, ordenada por error.

## Cómo ejecutar

Requisitos: Python 3 (probado con 3.14.4) y las dependencias de
`requirements.txt` (probadas: numpy 2.5.5, pillow 13.0.0, scipy 1.18.1,
scikit-image 0.26.0, scikit-learn 1.10.0, numba 0.68.1,
opencv-python-headless 5.1.0.95).

```sh
python -m venv .venv
.venv/bin/pip install -r python-analysis/requirements.txt
.venv/bin/python python-analysis/make_color_sets.py   # regenera sets
.venv/bin/python python-analysis/run_benchmark.py     # benchmark base (5 mm, sigma 0.5)
```

El benchmark acepta parámetros para ensayar otra geometría, paleta o ventana:

```sh
.venv/bin/python python-analysis/run_benchmark.py \
  --dot-mm 8 --sigma-cells 1.0 \
  --manifest python-analysis/sets/cmy_test_manifest.json \
  --tag 8mm_cmy --sigma-sweep 0.5,0.75,1.0,1.5
```

- `--dot-mm`: tamaño del círculo/hexágono en mm (default `5.0`).
- `--sigma-cells`: sigma de la ventana SSIM en unidades de `dotPx` (default
  `0.5`); se usa tanto para optimizar `fast`/`ideal` como para la métrica
  principal `ssim_grid_rgb`/`ssim_grid_luma`.
- `--manifest`: archivo imagen→set (default `sets/test_manifest.json`).
- `--tag`: subcarpeta bajo `results/` y `previews/` para no sobrescribir el
  benchmark base.
- `--sigma-sweep`: barrido de sigmas; optimiza `fast`/`ideal` con cada valor y
  evalúa todos los pintados con todas las sigmas (`results/<tag>/sigma_sweep.json`).

Verificación opcional de la implementación Kotlin (`SsimGridOptimizer.kt`)
contra este modelo Python (requiere JDK 17 y `kotlinc` 1.9.22; no se instala
con `pip`):

```sh
KOTLINC=/ruta/kotlinc/bin/kotlinc .venv/bin/python python-analysis/verify_kotlin.py
```

El benchmark tarda aproximadamente un minuto y regenera:

- `results/benchmark_results.csv` y `.json`: una fila por imagen y método.
- `results/summary.json`: promedios por método.
- `results/sigma_sweep.json`: si se pide `--sigma-sweep`, matriz optimizar×evaluar.
- `previews/<imagen>_comparison.png`: montaje A, app (más cercano + blanco,
  SSIM global), referencia más cercano + blanco, nuevo rápido y nuevo óptimo.
- `previews/<imagen>_<método>.png`: imágenes pintadas individuales.

## Imágenes y sets de colores

Los sets se generan con KMeans sobre los píxeles no casi-blancos de cada imagen
de `test_images/` (`make_color_sets.py`). El blanco puro no se guarda en el set:
los métodos nuevos lo agregan siempre como candidato extra (paleta + blanco,
sin duplicar). `sets/color_sets.json` tiene el formato exacto de
`ColorLibrary` de la app (`[{"name": "...", "colors": [ARGB, ...]}]`).

| Imagen | Set | Colores |
|---|---|---|
| `9f0a36be7ddcb2f462fbf54955a65ddd.jpg` (retrato) | Loro (6 colores) | `#160D08 #E20608 #6E601D #D77817 #AFAE1D #CDCDCB` + blanco |
| `dibujo-Minnie-mouse-paso14.jpg` | Minnie (7 colores) | `#12151E #562C3F #D61F8C #7E5D6C #EA70B6 #A7A19D #EBD2BF` + blanco |
| `estilo-retro-flor-enferma_24908-82233.jpg` | Flor retro (8 colores) | `#573343 #896F70 #EA6C5C #E989B1 #83CEF4 #D1D75D #FEDA61 #F2ECDE` + blanco |
| `il_fullxfull.6657577896_e3fe.jpg` (Elsa) | Elsa (10 colores) | `#1C1B20 #38748F #A37E68 #78B1C7 #C3A58C #A8CDDB #DDC1AB #D2DADE #F2DDC5 #EDECE9` + blanco |
| `istockphoto-2241612467-612x612.jpg` (Santa) | Santa (10 colores) | `#33221C #A50D08 #D61E12 #7D5140 #F14435 #E7977B #B5B3B2 #F7BA23 #DEDEDD #E7E7E7` + blanco |

## Modelo simulado

`sim.py` replica la geometría y el pintado de `HexGridGenerator`:

- Imagen A ajustada con cover-crop a A4.
- Grilla hexagonal: centros cada `dotPx` en X, `0.866·dotPx` en Y, filas impares
  desplazadas `dotPx/2`; nodo inicial en `(-dotPx/2, -dotPx/2)`, orden
  row-major. Para 5 mm de punto, A4 da 2975 nodos tanto a 45 como a 300 DPI.
- Círculos de radio `0.55·dotPx`, opacidad `0.8`, compositing source-over en
  orden row-major. La cobertura antialias se aproxima con
  `clip(r + 0.5 − dist, 0, 1)`.
- El color de cada nodo se eligió con el promedio de A en un círculo de radio
  `0.4·dotPx` (igual que la app).

El pintado es lineal en los colores por nodo:

```text
P(p) = base(p)·A(p) + Σ_i coef_i(p)·C_i
```

donde `coef_i(p)` ya incluye el alpha y la transparencia de las capas dibujadas
después. Esto permite actualizar P, y los momentos locales de SSIM, de forma
exacta al cambiar un solo nodo (ver `optimizer.py`).

## Métrica principal

Se optimiza y evalúa el **SSIM RGB promedio de canales** con ventana gaussiana
relativa a la grilla: `sigma = 0.5·dotPx`, truncada a 3 sigma (soporte ~3
hexágonos de ancho, más grande que un hexágono), bordes con zero-padding
normalizado por la suma de pesos válidos. Constantes estándar
`C1 = (0.01·255)²`, `C2 = (0.03·255)²`. También se reportan SSIM sobre luma,
SSIM con `sigma = 1.0·dotPx` y SSIM estándar de `skimage` (ventana gaussiana
7×7, sigma 1.5).

## Métodos comparados

Métodos existentes de la app (réplica fiel, decisiones de color a **300 DPI**
porque usan ventanas fijas en píxeles de 7×7 y 21×21):

- `existing_nearest`: color de paleta más cercano al promedio del nodo.
- `existing_nearest_unpainted`: igual, pero deja en blanco los nodos con
  luminancia ≥ 95% (sin blanco como candidato general).
- `existing_ssim_local`: ventana 7×7 px, solo luma, sobre un solo nodo pintado
  sobre A.
- `existing_ssim_global`: ídem con ventana 21×21 px.

Referencias y métodos nuevos (ejecutados a 45 DPI, `dotPx = 8.86`; los métodos
nuevos son invariantes a la escala porque la ventana SSIM se mide en unidades
de `dotPx`, y en la app se ejecutan a una resolución de trabajo equivalente):

- `nearest_white`: color más cercano incluyendo blanco, sin ventana SSIM.
- `fast` (`SSIM_RAPIDO`): inicialización al más cercano (paleta + blanco),
  orden de nodos por error local descendente y **una sola pasada** de descenso
  por coordenadas sobre una subgrilla de evaluación gruesa
  (`stride ≈ dotPx`).
- `ideal` (`SSIM_OPTIMO`): inicialización por difusión de error adaptada a la
  grilla hexagonal (Floyd-Steinberg con pesos 7/16, 3/16, 5/16) + descenso por
  coordenadas (ICM) determinista row-major hasta convergencia (máx. 10
  pasadas), sobre subgrilla `stride ≈ dotPx/1.5`.

Todos los métodos nuevos consideran **siempre blanco** como candidato además de
la paleta.

## Resultados

Resumen promedio sobre las 5 imágenes (`results/summary.json`):

| Método | SSIM grilla RGB | SSIM grilla luma | SSIM estándar luma | SSIM estándar RGB |
|---|---:|---:|---:|---:|
| `existing_nearest` | 0.7599 | 0.7761 | 0.7678 | 0.7555 |
| `existing_nearest_unpainted` | 0.7905 | 0.8036 | 0.7777 | 0.7684 |
| `existing_ssim_local` | 0.2604 | 0.2609 | 0.3275 | 0.3341 |
| `existing_ssim_local_unpainted` | 0.4810 | 0.4910 | 0.5230 | 0.5218 |
| `existing_ssim_global` | 0.2816 | 0.2849 | 0.3505 | 0.3560 |
| `existing_ssim_global_unpainted` | 0.5134 | 0.5293 | 0.5502 | 0.5460 |
| `nearest_white` | 0.7893 | 0.8024 | 0.7806 | 0.7713 |
| **`fast` (`SSIM_RAPIDO`)** | **0.8030** | **0.8130** | **0.7831** | **0.7753** |
| **`ideal` (`SSIM_OPTIMO`)** | **0.8057** | **0.8152** | **0.7844** | **0.7768** |

SSIM de grilla RGB por imagen (métrica principal):

| Imagen / set | App más cercano + blanco | `nearest_white` | `fast` | `ideal` |
|---|---:|---:|---:|---:|
| Loro (6 colores) | 0.8333 | 0.8383 | 0.8442 | **0.8442** |
| Minnie (7 colores) | 0.8023 | 0.8036 | 0.8119 | **0.8124** |
| Flor retro (8 colores) | 0.7792 | 0.7792 | 0.7904 | **0.7907** |
| Elsa (10 colores) | 0.6820 | 0.6703 | 0.6954 | **0.7039** |
| Santa (10 colores) | 0.8555 | 0.8551 | 0.8731 | **0.8773** |

`ideal` mejora a `fast` en Elsa (+0.0085) y Santa (+0.0042) y prácticamente
empata en las demás; `fast` ya captura ~99–100 % del resultado de `ideal` con
una sola pasada. El detalle completo, incluidos SSIM con `sigma=1`, SSIM
estándar y tiempos, está en `results/benchmark_results.csv`.

Tiempos de referencia en Python con Numba (no representativos del tiempo en
Android; sirven para comparar costo relativo): el método `fast` es ~4–6× más
barato que `ideal`. En el benchmark el primer método nuevo incluye la
compilación JIT de Numba; por eso los promedios de tiempo de `fast`/`ideal`
quedan inflados y varían entre ejecuciones.

## Ensayo A4 a 8 mm con CMY y ventana con peso en los 6 vecinos

Motivación: con círculos de 8 mm sobre A4 a 300 DPI (`dotPx = 94.49`, 1188
nodos; la evaluación se hace a 45 DPI con `dotPx = 14.17`, la misma grilla
física) la grilla es mucho más gruesa que a 5 mm (2975 nodos), así que la
paleta y la ventana SSIM pesan más. Se ensayó el set **CMY process estándar**
(`#00AEEF`, `#EC008C`, `#FFF200`) más blanco (`sets/cmy_test_manifest.json`) y,
para comparar, los 5 sets anteriores de 6–10 colores (`sets/test_manifest.json`).
La ventana principal es `sigma = 1.0·dotPx` (soporte truncado a 3σ ≈ 3
hexágonos de radio), con un barrido de `0.5, 0.75, 1.0, 1.5`.

Peso relativo de la gaussiana 2D respecto del centro en un vecino inmediato
(distancia `1·dotPx`) y en la corona siguiente (`√3·dotPx`):

| `sigma_cells` | 1 vecino / centro | 6 vecinos / centro | `√3·dot` / centro | radio 3σ |
|---:|---:|---:|---:|---:|
| 0.5 | 0.135 | 0.812 | 0.002 | 1.5·dot |
| 0.75 | 0.411 | 2.467 | 0.069 | 2.25·dot |
| **1.0** | **0.607** | **3.639** | **0.223** | 3·dot |
| 1.5 | 0.801 | 4.804 | 0.513 | 4.5·dot |

Con `sigma = 0.5·dotPx` los 6 vecinos inmediatos pesan en total menos que el
propio nodo (~0.81×) y la segunda corona prácticamente no aporta; con
`sigma = 1.0·dotPx` cada vecino inmediato pesa ~61 % del centro (3.64× en total)
y la ventana abarca varios hexágonos, que es lo buscado.

Promedio de SSIM grilla RGB sobre las 5 imágenes con `dot = 8 mm` y
`sigma = 1.0` (`results/8mm_cmy/summary.json`, `results/8mm_sets/summary.json`):

| Método | CMY (3 colores) | Sets 6–10 colores |
|---|---:|---:|
| `existing_nearest` | 0.3941 | 0.7468 |
| `existing_nearest_unpainted` | 0.5196 | 0.7877 |
| `existing_ssim_local` | 0.1816 | 0.2247 |
| `existing_ssim_global` | 0.1916 | 0.2484 |
| `existing_ssim_global_unpainted` | 0.3977 | 0.4887 |
| `nearest_white` | 0.6373 | 0.7855 |
| **`fast` (`SSIM_RAPIDO`)** | **0.6564** | **0.7996** |
| **`ideal` (`SSIM_OPTIMO`)** | **0.6575** | **0.8018** |

SSIM grilla RGB por imagen con CMY (`sigma = 1.0`):

| Imagen | App más cercano + blanco | `nearest_white` | `fast` | `ideal` |
|---|---:|---:|---:|---:|
| Loro | 0.6311 | 0.6743 | 0.6904 | **0.6917** |
| Minnie | 0.5996 | 0.6533 | 0.6698 | **0.6712** |
| Flor retro | 0.5797 | 0.6204 | 0.6304 | **0.6312** |
| Elsa | 0.3365 | 0.5019 | 0.5460 | **0.5481** |
| Santa | 0.4512 | 0.7364 | 0.7452 | **0.7454** |

Sensibilidad al sigma (promedio de `ideal` evaluado con cada sigma; fila =
sigma usada al optimizar, columna = sigma de evaluación). Se comparan valores
dentro de una misma columna:

| CMY (`results/8mm_cmy/sigma_sweep.json`) | eval 0.5 | eval 0.75 | eval 1.0 | eval 1.5 | tiempo |
|---|---:|---:|---:|---:|---:|
| optimiza σ=0.5 | 0.6439 | 0.6472 | 0.6508 | 0.6563 | 0.417 s |
| optimiza σ=0.75 | 0.6422 | 0.6497 | 0.6562 | 0.6646 | 0.622 s |
| **optimiza σ=1.0** | 0.6392 | 0.6487 | **0.6575** | 0.6682 | 0.840 s |
| optimiza σ=1.5 | 0.6361 | 0.6455 | 0.6559 | 0.6709 | 1.680 s |

| Sets 6–10 colores (`results/8mm_sets/sigma_sweep.json`) | eval 0.5 | eval 0.75 | eval 1.0 | eval 1.5 | tiempo |
|---|---:|---:|---:|---:|---:|
| optimiza σ=0.5 | 0.7606 | 0.7819 | 0.7966 | 0.8162 | 0.376 s |
| optimiza σ=0.75 | 0.7582 | 0.7841 | 0.8006 | 0.8209 | 0.630 s |
| **optimiza σ=1.0** | 0.7558 | 0.7836 | **0.8018** | 0.8233 | 0.989 s |
| optimiza σ=1.5 | 0.7530 | 0.7813 | 0.8012 | 0.8247 | 1.697 s |

Comprobación adicional a 5 mm (`results/5mm_s1/sigma_sweep.json`): al evaluar
con `sigma = 1.0`, optimizar con σ=1.0 da 0.8362 frente a 0.8314 de σ=0.5 (y
0.8535 frente a 0.8469 evaluando con σ=1.5), con ~2× el costo.

Conclusiones del ensayo:

1. `sigma = 1.0·dotPx` es el mejor compromiso: da peso real a los 6 vecinos y
   a la segunda corona, maximiza el SSIM evaluado con esa misma ventana tanto
   en CMY como en los sets de 6–10 colores, y cuesta ~2× σ=0.5 (mientras que
   σ=1.5 cuesta ~4× y solo mejora cuando la evaluación ya usa σ=1.5).
2. Con 8 mm y solo CMY+blanco el SSIM cae a ~0.657 frente a ~0.802 con paletas
   de 6–10 colores: la limitación es la paleta de 3 colores, no la ventana. Aun
   así, los métodos nuevos superan a `nearest_white` en +0.020 de promedio y
   en +0.046 en Elsa (donde la optimización compensa mejor la falta de tonos).
3. El blanco como candidato sigue siendo decisivo: `existing_nearest` (sin
   blanco general) marca 0.3941 en CMY y `nearest_white` 0.6373.
4. `fast` captura ~99.8 % del SSIM de `ideal` con la mitad o menos de tiempo,
   por lo que sigue siendo la opción preferida si el costo en Android importa.
5. La app (`SsimGridOptimizer.kt`) hoy usa `sigma = 0.5·dotPx`; este ensayo
   sugiere subirla a `1.0·dotPx` si se quiere la ventana con más peso vecinal.

## Verificación de la implementación Android

`verify_kotlin.py` compila `app/src/main/java/com/hexapinta/app/SsimGridOptimizer.kt`
(Kotlin puro, sin Android), lo ejecuta sobre las 5 imágenes a la resolución de
trabajo real de la app (A4 300 DPI + punto 5 mm → 372×526 px, 2975 nodos) y
compara contra `method_fast` y `method_ideal` de Python:

- Los candidatos (paleta + blanco) y la marca `whiteCandidate` coinciden.
- El SSIM evaluado coincide hasta 5 decimales en los 10 casos.
- El acuerdo de color por nodo es 100 % (99.9 % en un caso por empates de
  coma flotante).
- Tiempos JVM de referencia (orientativos, no de Android): inicialización
  35–37 ms para el rápido y 200–250 ms para el óptimo; optimización 53–59 ms
  (rápido) y 140–276 ms (óptimo por los sweeps hasta converger).

## Hallazgos

1. Los SSIM local/global existentes rinden muy mal en la práctica (~0.26–0.28
   promedio). Motivos: ventanas fijas en píxeles (7×7/21×21 px) que a 300 DPI
   cubren mucho menos que un hexágono, uso solo de luma, constantes `C1/C2/C3`
   sin elevar al cuadrado y cálculo sobre un disco pintado aislado en vez de la
   imagen compuesta. Agregar blanco al método más cercano ya sube el promedio a
   ~0.79.
2. Optimizar la métrica con ventana relativa al hexágono (`sigma = 0.5·dotPx`
   en el benchmark base) es estable y convergente con ICM determinista; la
   difusión de error ayuda sobre todo en Elsa y Santa tras ICM. El ensayo a 8 mm
   muestra que `sigma = 1.0·dotPx` da mejor resultado al ponderar los 6 vecinos
   (ver sección correspondiente).
3. El stride de la subgrilla puede ser grueso (`dotPx/1.5` para el ideal,
   `dotPx` para el rápido) sin pérdida apreciable (~0.001 o menos), lo que
   reduce mucho el costo de cómputo.
4. El blanco debe ser siempre candidato: en las imágenes con fondos claros
   (Elsa, Minnie, Loro) recupera sobre todo las zonas casi blancas sin obligar
   a usar el color más claro de la paleta.
5. Hay un techo práctico dado por la opacidad 0.8 y la paleta finita: aun con
   colores continuos por nodo el SSIM de grilla ronda 0.81–0.91; los métodos
   nuevos quedan cerca de ese techo con las paletas de 6–10 colores.
6. Para la app se propone implementar ambos métodos: `SSIM_OPTIMO` (ideal,
   difusión de error + ICM) y `SSIM_RAPIDO` (más cercano + 1 pasada ICM sobre
   subgrilla gruesa). Ambos agregan blanco como candidato y lo tratan como
   hexágono sin pintar/sin símbolo en B y círculo blanco al 80 % en la pintada.

## Archivos

- `sim.py`: simulación, modelo de cobertura/pintado, SSIM y réplica de la app.
- `optimizer.py`: optimizador incremental de SSIM con kernel Numba.
- `dither.py`: targets por nodo, estructura de filas y difusión de error.
- `methods.py`: métodos comparados (existentes, referencias, `fast`, `ideal`).
- `make_color_sets.py`: genera sets KMeans y manifiesto imagen→set.
- `run_benchmark.py`: ejecuta el benchmark y genera resultados/previews.
- `verify_kotlin.py`: verifica `SsimGridOptimizer.kt` en JVM contra Python.
- `sets/`, `results/`, `previews/`: datos y salidas generadas.
