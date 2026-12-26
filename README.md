# HexaPinta

App Android en Kotlin que genera una imagen **B** en A4 a partir de una imagen **A** color. B contiene una rejilla hexagonal de símbolos pequeños con colores de una paleta; el usuario pinta círculos de ese diámetro y el resultado se parece a A. La app también genera, muestra y guarda la imagen **pintada**: A (recortada/cover a A4) con los círculos de la paleta superpuestos.

## Funcionamiento

- Seleccionar A desde el dispositivo y configurar diámetro de punto (mm) y DPI (salida A4).
- Elegir un set de colores; la biblioteca empieza vacía y se alimenta detectando círculos en una imagen de referencia.
- Generar B (símbolos sobre blanco con leyenda de referencia) y la pintada (A con círculos al 80% de opacidad, composición source-over; los solapes se mezclan).
- Ver las dos previews y guardar/compartir cada una como PNG.
- Gestión de sets: agregar/detectar o eliminar. Al agregar un set se puede elegir una imagen de archivo o sacar foto con la cámara; al sacar foto se puede recortar antes de detectar círculos. La detección pasa primero la imagen a escala de grises y permite ajustar (sliders) tolerancia de relleno, circularidad mínima, tamaño mínimo, distancia entre colores y máximo de círculos, además de agregar o eliminar círculos manualmente (X/Y/radio en píxeles de la imagen).

## Generación de B

En la pantalla de vista previa se elige el método de generación:

- **Más cercano (rápido)**: elige el color de paleta más cercano al promedio del nodo. No usa SSIM.
- **SSIM local (ventana 7x7)**: para cada nodo prueba cada color de la paleta y elige el que maximice el índice de similitud estructural (SSIM) en una ventana local de 7×7 alrededor del nodo.
- **SSIM global (ventana 21x21, más lento)**: igual que SSIM local pero con ventana de 21×21, más lento pero mejor para imágenes con detalles finos.

Opciones adicionales:
- **Símbolos negros en B**: los símbolos de la grilla B se dibujan en negro en lugar del color de la paleta. Se incluye una leyenda de referencia en la esquina inferior derecha de B con el cuadrado de color y el símbolo negro asociado a cada color de la paleta.
- **Dejar algunos hexágonos en blanco**: los nodos cuyo color promedio es muy cercano al blanco (luminancia ≥ 95%) quedan sin pintar (fondo blanco con símbolo negro).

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

Depuración por WiFi:
1. En el dispositivo: Opciones de desarrollador → Depuración inalámbrica → activar.
2. Emparejar: `adb pair <ip:puerto_emparejamiento> <codigo_6_digitos>`
3. Conectar: `adb connect <ip:puerto_depuracion>`
4. `./gradlew installDebug`

Si no existe `local.properties`, crearlo con `sdk.dir=/ruta/al/Android/Sdk` (no se versiona) o definir `ANDROID_HOME`.

## Estructura

- `app/src/main/java/com/hexapinta/app/`
  - `MainActivity`: selección de A y navegación.
  - `GridPreviewActivity`: inputs, generación en background con barra de progreso, previews, guardado/compartir.
  - `HexGridGenerator`: `generateBoth` calcula los colores por nodo y dibuja B y la pintada en una sola pasada. Soporta `GenerationMethod.NEAREST`, `SSIM_LOCAL` y `SSIM_GLOBAL`, símbolos negros, hexágonos en blanco y leyenda integrada en B.
  - `ColorLibrary` / `ColorSet`: persistencia JSON de sets (`filesDir/color_sets.json`).
  - `AddColorSetActivity` / `CircleDetector`: detección de círculos para agregar sets. La detección convierte primero a escala de grises y expone `DetectionParams` configurable; la actividad muestra sliders, lista de círculos y permite agregar o eliminar círculos manualmente.
  - `ImageUtils`: decodificación, guardado PNG y share vía FileProvider.
  - `ColorLibraryActivity`: lista de sets; agregar permite seleccionar archivo o sacar foto con la cámara (`CAMERA`, `TakePicture` con `FileProvider`), con recorte opcional vía uCrop antes de enviar a la detección.
- Recursos en `app/src/main/res/` (layouts, strings, temas).

## Formatos / rutas

- Sets: JSON `[{"name":"...","colors":[ARGB, ...]}]` en `filesDir/color_sets.json` (Gson).
- Salidas en `Android/data/<pkg>/files/Download/HexaPinta/`: `HexaPinta_A4.png` (B) y `HexaPinta_A4_pintada.png` (pintada).
- A4: 2480x3508 px a 300 DPI; el DPI configurado cambia el tamaño. El diámetro en mm se convierte a px con el DPI.
- B: símbolos negros de radio `0.225 * dotPx` sobre blanco con leyenda de referencia en esquina inferior derecha. Los círculos de la pintada tienen radio `0.55 * dotPx` (superpuestos para cubrir espacios) y se elige el color muestreando una región de `0.4 * dotPx` (hexágono relativamente más chico). La superposición se resuelve con composición source-over. Pintada: A cover-cropped a A4 con círculos al 80% de opacidad (`PAINT_OPACITY` en `HexGridGenerator`).

## Verificación

- `./gradlew assembleDebug` y `./gradlew lintDebug` pasan.
- No hay tests automatizados; la prueba E2E requiere dispositivo/emulador (generar con un set real, comprobar previews y guardar/compartir ambas).
