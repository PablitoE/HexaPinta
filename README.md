# HexaPinta

App Android en Kotlin que genera una imagen **B** en A4 a partir de una imagen **A** color. B contiene una rejilla hexagonal de símbolos pequeños con colores de una paleta; el usuario pinta círculos de ese diámetro y el resultado se parece a A. La app también genera, muestra y guarda la imagen **pintada**: A (recortada/cover a A4) con los círculos de la paleta superpuestos.

## Funcionamiento

- Seleccionar A desde el dispositivo y configurar diámetro de punto (mm) y DPI (salida A4).
- Elegir un set de colores; la biblioteca empieza vacía y se alimenta detectando círculos en una imagen de referencia.
- Generar B (símbolos sobre blanco) y la pintada (A con círculos al 80% de opacidad, composición source-over; los solapes se mezclan).
- Ver las dos previews y guardar/compartir cada una como PNG.
- Gestión de sets: agregar/detectar o eliminar. Al agregar un set se puede elegir una imagen de archivo o sacar foto con la cámara; al sacar foto se puede recortar antes de detectar círculos. La detección pasa primero la imagen a escala de grises y permite ajustar (sliders) tolerancia de relleno, circularidad mínima, tamaño mínimo, distancia entre colores y máximo de círculos, además de agregar o eliminar círculos manualmente (X/Y/radio en píxeles de la imagen).

## Requisitos

- JDK 17.
- Android SDK Platform 34 + Build Tools 34.0.0 (AGP 8.2.0).
- Gradle 8.2 con wrapper incluido.
- Dispositivo/emulador Android (minSdk 24, target/compile 34).
- Permiso de cámara necesario si se quiere sacar foto al crear un set de colores.

## Compilar / instalar

```sh
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk

./gradlew lintDebug
./gradlew installDebug   # requiere adb y un dispositivo/emulador
```

Si no existe `local.properties`, crearlo con `sdk.dir=/ruta/al/Android/Sdk` (no se versiona) o definir `ANDROID_HOME`.

## Estructura

- `app/src/main/java/com/hexapinta/app/`
  - `MainActivity`: selección de A y navegación.
  - `GridPreviewActivity`: inputs, generación en background, previews, guardado/compartir.
  - `HexGridGenerator`: `generateBoth` calcula los colores por nodo y dibuja B y la pintada en una sola pasada.
  - `ColorLibrary` / `ColorSet`: persistencia JSON de sets (`filesDir/color_sets.json`).
  - `AddColorSetActivity` / `CircleDetector`: detección de círculos para agregar sets. La detección convierte primero a escala de grises y expone `DetectionParams` configurable (tolerancia de relleno, circularidad mínima, tamaño mínimo, distancia entre colores, máximo de círculos); la actividad muestra sliders, lista de círculos y permite agregar o eliminar círculos manualmente.
  - `ImageUtils`: decodificación, guardado PNG y share vía FileProvider.
  - `ColorLibraryActivity`: lista de sets; agregar permite seleccionar archivo o sacar foto con la cámara (`CAMERA`, `TakePicture` con `FileProvider`), con recorte opcional vía uCrop antes de enviar a la detección.
- Recursos en `app/src/main/res/` (layouts, strings, temas).

## Formatos / rutas

- Sets: JSON `[{"name":"...","colors":[ARGB, ...]}]` en `filesDir/color_sets.json` (Gson).
- Salidas en `Android/data/<pkg>/files/Download/HexaPinta/`: `HexaPinta_A4.png` (B) y `HexaPinta_A4_pintada.png` (pintada).
- A4: 2480x3508 px a 300 DPI; el DPI configurado cambia el tamaño. El diámetro en mm se convierte a px con el DPI.
- B: símbolos de radio `0.225 * dotPx` sobre blanco. Pintada: A cover-cropped a A4 con círculos de radio `dotPx/2` al 80% de opacidad (`PAINT_OPACITY` en `HexGridGenerator`).

## Verificación

- `./gradlew assembleDebug` y `./gradlew lintDebug` pasan.
- No hay tests automatizados; la prueba E2E requiere dispositivo/emulador (generar con un set real, comprobar previews y guardar/compartir ambas).