# AGENTS.md — HexaPinta

App Android Kotlin (minSdk 24, compile/target 34, AGP 8.2.0, Kotlin 1.9.22, Gradle 8.2). AndroidX + Material + ViewBinding + Gson. Sin tests automatizados.

## Comandos

- `./gradlew assembleDebug` — APK debug en `app/build/outputs/apk/debug/`.
- `./gradlew lintDebug`.
- `./gradlew installDebug` — requiere dispositivo/emulador con adb.
- `./gradlew clean`.
- Verificación real: build + lint; E2E solo con device/emulador.

## Mapa de código

- `MainActivity`: elige A (`OpenDocument`) y abre `GridPreviewActivity`.
- `GridPreviewActivity`: inputs (mm, DPI, set, método de generación, hexágonos en blanco, símbolos negros), `generateBoth` en `Thread` con barra de progreso, previews, guardado/compartir; botones de guardado deshabilitados hasta generar. Spinner con 5 métodos (índices 3/4 = `SSIM_RAPIDO`/`SSIM_OPTIMO`); en métodos nuevos deshabilita y desmarca `cb_unpainted`.
- `HexGridGenerator.generateBoth`: arma una lista única de nodos row-major (geometría compartida), calcula los colores por nodo y dibuja B (símbolos negros `0.225*dotPx` sobre blanco con leyenda de referencia en esquina inferior derecha) y pintada (A cover-cropped + círculos `0.55*dotPx` a `PAINT_OPACITY = 0.8f`, source-over). Métodos clásicos: por nodo promedia un círculo de A (radio `0.4*dotPx`) y elige color (`NEAREST`, `SSIM_LOCAL` ventana 7x7, `SSIM_GLOBAL` ventana 21x21); `paintUnpainted` deja nodos muy blancos sin símbolo/círculo blanco. Métodos nuevos (`SSIM_RAPIDO`, `SSIM_OPTIMO`): `computeNewMethodColors` baja a resolución de trabajo (`TARGET_WORK_DOT_PX ≈ 8.858`, p. ej. ~372x526 para A4 300 DPI y 5 mm), usa `SsimGridOptimizer` con paleta+blanco (sin duplicar) y mapea nodos blancos a sin símbolo en B + círculo blanco al 80% en pintada; `paintUnpainted` se ignora. Alpha de pintada se aplica con `(drawColor and 0x00FFFFFF) or (paintAlphaInt shl 24)` porque `Paint.setColor` reemplaza el alpha. `progress` 0..1 (optimizador 0..0.6, dibujo 0.6..1 en nuevos). Devuelve `Generated(guide, painted)`; recicla cover y bitmap escalado.
- `SsimGridOptimizer`: Kotlin puro sin imports Android (testeable en JVM). Modelo lineal de cobertura CSR (círculos radio `0.55*dot`, alpha 0.8, orden row-major), kernel gaussiano relativo `sigma = 0.5*dot` truncado a 3σ, subgrilla de evaluación con `stride`, momentos (`W/V/Y`, `muA/muA2/muP/muP2/muAP`) incrementales e ICM 3 canales. `optimizeIdeal` = difusión de error hexagonal + sweeps row-major hasta convergencia (máx. 10); `optimizeFast` = más cercano (incluye blanco) + orden por error local descendente + 1 sweep; `candidateArgb`/`whiteCandidate` exponen candidatos.
- `ColorLibrary`/`ColorSet`: JSON Gson en `filesDir/color_sets.json`; `ColorSet(name, colors: List<Int>)` con colores ARGB; caché en memoria.
- `AddColorSetActivity`/`CircleDetector`: detectan círculos para agregar sets. La detección pasa primero la imagen a escala de grises y expone `DetectionParams` configurable (maxWorkSize, bucketMinCount, maxBuckets, colorDedupeDist, floodTolerance, minPixels, circMin, aspectMin, aspectMax). `AddColorSetActivity` expone sliders para estos parámetros, lista de círculos con "Eliminar" y botón para agregar círculo manual (X/Y/radio en px de la imagen; color muestreado del centro del círculo).
- `ColorLibraryActivity`: lista de sets; agregar permite seleccionar archivo o sacar foto con la cámara (permiso `CAMERA`, `TakePicture` y `FileProvider`), con recorte opcional vía uCrop antes de enviar a la detección.
- `ImageUtils`: decode, `saveBitmapPng` en `getExternalFilesDir(DIRECTORY_DOWNLOADS)/HexaPinta`, `shareFile` vía FileProvider.

## Convenciones / puntos delicados

- Kotlin, ViewBinding (`Activity...Binding`), Material; textos en `res/values/strings.xml` (español).
- Generación en hilo de fondo; actualizar UI con `Handler(Looper.getMainLooper())`.
- `generateBoth` crea dos bitmaps full-res (A4 300 DPI ~2480x3508 cada uno): cuidar memoria y reciclar anteriores/en `onDestroy`; no reciclar `source` durante la generación.
- B y pintada deben mantener la misma geometría/orden de nodos. Si se cambia `PAINT_OPACITY`, fondo, tamaños, símbolos negros o leyenda, actualizar previews y guardados juntos.
- Métodos nuevos: blanco siempre candidato (aunque no esté en el set); nodo blanco = sin símbolo en B + círculo blanco al 80% en pintada; `paintUnpainted` no aplica. Cualquier cambio al modelo de pintado/SSIM debe reflejarse en `python-analysis/` (simulación/benchmark) y en `SsimGridOptimizer`.
- `Paint.setColor` reemplaza el alpha: al pintar círculos con opacidad parcial, incluir el alpha en el color ARGB (no confiar en `Paint.alpha`).
- Guardados: `HexaPinta_A4.png` y `HexaPinta_A4_pintada.png`; nombres/estado en `ImageUtils`/`GridPreviewActivity`.
- No commitear `local.properties`, `build/`, `.gradle/`, `.vscode/`, APKs/AABs; sí `gradlew`, `gradlew.bat` y `gradle/wrapper/gradle-wrapper.jar`.
- No editar `.kilo/agent-manager.json` (estado runtime de Agent Manager).
- Commitear solo si se solicita; mensajes cortos (`feat: ...`, `fix: ...`).

## Verificación

- `./gradlew assembleDebug` y `./gradlew lintDebug` deben pasar.
- Con device/emulador: generar con un set real, revisar las dos previews, guardar/compartir ambas y verificar rutas/mensajes.
- Sin device, indicar que solo se validó compilación/lint.