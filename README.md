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
- **SSIM rápido (1 pasada, con blanco)**: elige el color más cercano incluyendo blanco como candidato, ordena los nodos por error local y hace una sola pasada de descenso por coordenadas maximizando el SSIM RGB con ventana gaussiana relativa al tamaño del hexágono.
- **SSIM óptimo (convergente, con blanco)**: inicializa con difusión de error adaptada a la grilla hexagonal y aplica pasadas de descenso por coordenadas hasta convergencia (máximo 10), maximizando el mismo SSIM RGB relativo a la grilla.

Los métodos SSIM rápido y óptimo calculan los colores a una resolución de trabajo reducida (punto de ~9 px; p. ej. ~372×526 px a 300 DPI con punto de 5 mm) y después dibujan B y la pintada a la resolución final. Ambos consideran **siempre blanco** como candidato además de la paleta (sin duplicarlo si ya está en el set); un nodo blanco queda sin símbolo en B y se pinta con un círculo blanco al 80 % de opacidad en la pintada.

Opciones adicionales:
- **Símbolos negros en B**: los símbolos de la grilla B se dibujan en negro en lugar del color de la paleta. Se incluye una leyenda de referencia en la esquina inferior derecha de B con el cuadrado de color y el símbolo negro asociado a cada color de la paleta.
- **Dejar algunos hexágonos en blanco**: disponible para los métodos clásicos (más cercano, SSIM local/global). Los nodos cuyo color promedio es muy cercano al blanco (luminancia ≥ 95%) quedan sin pintar (fondo blanco con símbolo negro). Se deshabilita en los métodos nuevos, que ya optimizan el blanco por nodo.

El análisis de métodos, el modelo de pintado y el benchmark comparativo están en `python-analysis/` (ver `python-analysis/README.md`).

## Requisitos

- **JDK 17** (`JAVA_HOME` apuntando al JDK 17).
- **Android SDK**: Platform 34, Build Tools 34.0.0 y Platform Tools (`adb`).
- **Gradle 8.2**: se descarga automáticamente con el wrapper incluido (`./gradlew`); no hace falta instalarlo aparte.
- **kotlinc 1.9.22** (opcional): solo para ejecutar `python-analysis/verify_kotlin.py`.
- **Python 3** (opcional): solo para el análisis y benchmark de `python-analysis/`.
- Dispositivo/emulador Android con API 24 o superior (target/compile 34).
- Permiso de cámara si se quiere sacar foto al crear un set de colores.

## Instalación para desarrolladores

Los comandos siguientes son para Linux x86_64 y dejan las variables de entorno
solo en la terminal actual. Para persistirlas, agregalas a `~/.bashrc` y abrí
una terminal nueva.

### 1. JDK 17

En Ubuntu/Debian:

```sh
sudo apt update
sudo apt install -y openjdk-17-jdk
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
java -version   # debe mostrar 17.x
```

Alternativa portable (Eclipse Temurin 17, sin permisos de administrador):

```sh
mkdir -p "$HOME/tools/jdk17" && cd "$HOME/tools"
curl -fL -o jdk17.tar.gz \
  "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
tar -xzf jdk17.tar.gz -C "$HOME/tools/jdk17" --strip-components=1
rm jdk17.tar.gz
export JAVA_HOME="$HOME/tools/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
java -version   # debe mostrar 17.x
```

Si usás Android Studio, podés usar el JDK 17 que trae (Gradle JDK en
*Settings → Build, Execution, Deployment → Build Tools → Gradle*) y apuntar
`JAVA_HOME` a esa ruta.

### 2. Android SDK (command-line tools)

Instalar `sdkmanager` y luego Platform 34, Build Tools 34.0.0 y Platform Tools.
Requiere el JDK 17 ya configurado:

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
mkdir -p "$ANDROID_HOME/cmdline-tools"
cd /tmp
curl -fLO "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
unzip -q commandlinetools-linux-11076708_latest.zip -d "$ANDROID_HOME/cmdline-tools"
mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  --sdk_root="$ANDROID_HOME" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  --sdk_root="$ANDROID_HOME" \
  "platform-tools" "platforms;android-34" "build-tools;34.0.0"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
adb version
```

Variables recomendadas para `~/.bashrc`:

```sh
export JAVA_HOME=/ruta/al/jdk17
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
```

Gradle puede encontrar el SDK por `ANDROID_HOME`; si preferís fijarlo en el
proyecto, creá `local.properties` (no se versiona):

```sh
echo "sdk.dir=$ANDROID_HOME" > local.properties
```

Si usás Android Studio, también podés apuntar `ANDROID_HOME` al SDK que
instala el IDE y omitir los pasos de `cmdline-tools`.

### 3. kotlinc 1.9.22 (opcional, verificación JVM)

Solo es necesario para `python-analysis/verify_kotlin.py`; la app se compila
con el plugin de Kotlin de Gradle.

```sh
mkdir -p "$HOME/tools" && cd "$HOME/tools"
curl -fLO "https://github.com/JetBrains/kotlin/releases/download/v1.9.22/kotlin-compiler-1.9.22.zip"
unzip -q kotlin-compiler-1.9.22.zip
export KOTLINC="$HOME/tools/kotlinc/bin/kotlinc"
export PATH="$HOME/tools/kotlinc/bin:$PATH"
kotlinc -version   # debe mostrar 1.9.22
```

El script toma `KOTLINC` del entorno o busca `kotlinc` en `PATH`. Para
ejecutar la verificación:

```sh
.venv/bin/python python-analysis/verify_kotlin.py
```

### 4. Python para análisis (opcional)

```sh
python3 -m venv .venv
.venv/bin/pip install -r python-analysis/requirements.txt
```

## Compilar / instalar

```sh
./gradlew --version      # verifica JDK 17 y Gradle 8.2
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

## Estructura

- `app/src/main/java/com/hexapinta/app/`
  - `MainActivity`: selección de A y navegación.
  - `GridPreviewActivity`: inputs, generación en background con barra de progreso, previews, guardado/compartir.
  - `HexGridGenerator`: `generateBoth` calcula los colores por nodo y dibuja B y la pintada en una sola pasada. Soporta `GenerationMethod.NEAREST`, `SSIM_LOCAL`, `SSIM_GLOBAL`, `SSIM_RAPIDO` y `SSIM_OPTIMO`, símbolos negros, hexágonos en blanco (solo métodos clásicos) y leyenda integrada en B.
  - `SsimGridOptimizer`: optimizador puro Kotlin (sin dependencias de Android) para los métodos SSIM rápido/óptimo; modelo de cobertura, SSIM gaussiano relativo a la grilla, momentos incrementales e ICM.
  - `ColorLibrary` / `ColorSet`: persistencia JSON de sets (`filesDir/color_sets.json`).
  - `AddColorSetActivity` / `CircleDetector`: detección de círculos para agregar sets. La detección convierte primero a escala de grises y expone `DetectionParams` configurable; la actividad muestra sliders, lista de círculos y permite agregar o eliminar círculos manualmente.
  - `ImageUtils`: decodificación, guardado PNG y share vía FileProvider.
  - `ColorLibraryActivity`: lista de sets; agregar permite seleccionar archivo o sacar foto con la cámara (`CAMERA`, `TakePicture` con `FileProvider`), con recorte opcional vía uCrop antes de enviar a la detección.
- Recursos en `app/src/main/res/` (layouts, strings, temas).

## Formatos / rutas

- Sets: JSON `[{"name":"...","colors":[ARGB, ...]}]` en `filesDir/color_sets.json` (Gson).
- Salidas en `Android/data/<pkg>/files/Download/HexaPinta/`: `HexaPinta_A4.png` (B) y `HexaPinta_A4_pintada.png` (pintada).
- A4: 2480x3508 px a 300 DPI; el DPI configurado cambia el tamaño. El diámetro en mm se convierte a px con el DPI.
- B: símbolos negros de radio `0.225 * dotPx` sobre blanco con leyenda de referencia en esquina inferior derecha. Los círculos de la pintada tienen radio `0.55 * dotPx` (superpuestos para cubrir espacios) y para los métodos clásicos se elige el color muestreando una región de `0.4 * dotPx` (hexágono relativamente más chico). La superposición se resuelve con composición source-over. Pintada: A cover-cropped a A4 con círculos al 80% de opacidad (`PAINT_OPACITY` en `HexGridGenerator`; el alpha se aplica explícitamente al color porque `Paint.setColor` lo reemplaza). Los métodos nuevos agregan blanco a la paleta y optimizan el SSIM RGB con ventana gaussiana de `sigma = 0.5 * dotPx` (soporte ~3 hexágonos).

## Verificación

- `./gradlew assembleDebug` y `./gradlew lintDebug` pasan.
- `python-analysis/verify_kotlin.py` (requiere JDK 17 + `kotlinc`) verifica en JVM que `SsimGridOptimizer` produzca los mismos colores/SSIM que el optimizador de referencia Python.
- No hay tests instrumentados; la prueba E2E requiere dispositivo/emulador (generar con un set real, comprobar previews y guardar/compartir ambas).
