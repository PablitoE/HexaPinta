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
.venv/bin/python python-analysis/run_benchmark.py     # benchmark completo
```

Verificación opcional de la implementación Kotlin (`SsimGridOptimizer.kt`)
contra este modelo Python (requiere JDK 17 y `kotlinc` 1.9.22; no se instala
con `pip`):

```sh
KOTLINC=/ruta/kotlinc/bin/kotlinc .venv/bin/python python-analysis/verify_kotlin.py
```

El benchmark tarda aproximadamente un minuto y regenera:

- `results/benchmark_results.csv` y `.json`: una fila por imagen y método.
- `results/summary.json`: promedios por método.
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
2. Optimizar la métrica con ventana relativa al hexágono (`sigma = 0.5·dotPx`)
   es estable y convergente con ICM determinista; la difusión de error ayuda
   sobre todo en Elsa y Santa tras ICM.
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
