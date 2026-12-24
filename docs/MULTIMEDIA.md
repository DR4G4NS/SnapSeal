# Herramientas de audio y vídeo

La descarga y la decisión de qué pistas combinar se implementan en Kotlin. El procesamiento local usa [FFmpeg y FFprobe 9.1](https://ffmpeg.org/download.html), [LAME 3.100](https://lame.sourceforge.io/) y [Opus 1.6.1](https://opus-codec.org/downloads/). Se empaquetan como ejecutables PIE de Android. La aplicación inicia procesos con argumentos separados, restringe las entradas a los archivos de la tarea y cancela el proceso cuando se cancela la operación. El protocolo de red de FFmpeg se desactiva al compilar. Los protocolos habilitados son `file` y `pipe`.

## Cómo construir el motor local

Se utilizó un espacio de trabajo vacío fuera del repositorio, en una ruta sin espacios, con NDK r28c (28.2.13676358). La receta [build-media-tools.sh](../scripts/build-media-tools.sh) necesita Bash, make, cmp, pkg-config, perl, sed, awk, tar, xz, gzip, curl y sha256sum o shasum. En Windows los comandos siguientes se ejecutan en la terminal de **MSYS2** con las herramientas de UCRT64 y el NDK instalado. La orden `msys-tools.sh` es opcional cuando ya existen make, pkg-config y cmp. Extrae solo las herramientas del entorno de compilación en el directorio de trabajo, sin instalarlas en el sistema.

```bash
repo="$(pwd -P)"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
mkdir -p "$repo/build/media"
cd "$repo/build/media"
bash "$repo/scripts/msys-tools.sh"
JOBS=6 bash "$repo/scripts/build-media-tools.sh" all
cd "$repo"
```

En Linux se omite el paso de MSYS2. Se probó el proceso completo en Windows x86-64. Otros anfitriones pueden requerir ajustes de compilador y herramientas. Para usar archivos locales, cópialos a `build/media/src` antes de ejecutar el script. Se verifican sus SHA-256 en el paso `fetch`. Para obtener una compilación limpia elige un espacio de trabajo nuevo. Un directorio que ya contiene los fuentes extraídos se reutiliza para permitir modificaciones y compilaciones incrementales.

Desde la raíz del proyecto, con PowerShell y JDK 21, se puede elegir una de estas órdenes.

```powershell
.\gradlew.bat assembleDebug -PmediaToolsDir=build/media/build -PnativeOnly=true
.\gradlew.bat assembleDebug -PmediaToolsDir=build/media/build
.\gradlew.bat assembleRelease -PmediaToolsDir=build/media/build -PnativeOnly=true
.\gradlew.bat assembleRelease -PmediaToolsDir=build/media/build
```

El directorio indicado por `mediaToolsDir` contiene `arm64-v8a/SHA256SUMS`, `arm64-v8a/libffmpeg.so` y `arm64-v8a/libffprobe.so`. Gradle rechaza otros ABI, otros tipos de archivo y las sumas discordantes. El manifiesto verifica la copia de una construcción local. La procedencia se comprueba en la descarga de los fuentes. La edición Kotlin omite FFprobe, todos los AAR de ejecución del adaptador, Python, QuickJS y yt-dlp. La edición con compatibilidad conserva FFprobe y el adaptador para los sitios que lo necesitan.

El usuario puede reconstruir y sustituir íntegramente los dos ejecutables sin tener que modificar el código de la app. En una compilación local con `-PlocalSigning=debug` se firma el APK optimizado con el certificado de depuración de ese equipo. Por defecto la versión de lanzamiento queda sin firmar.

## Procedencia y verificación

| Archivo | SHA-256 | Contraste usado |
| --- | --- | --- |
| [ffmpeg-9.1.tar.xz](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) | `1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433` | [Firma de la distribución](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz.asc) verificada al preparar la receta con la [clave de FFmpeg](https://ffmpeg.org/ffmpeg-devel.asc) |
| [lame-3.100.tar.gz](https://distfiles.macports.org/lame/lame-3.100.tar.gz) | `ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e` | [Hash de Buildroot](https://raw.githubusercontent.com/buildroot/buildroot/2025.02/package/lame/lame.hash) |
| [opus-1.6.1.tar.gz](https://ftp.osuosl.org/pub/xiph/releases/opus/opus-1.6.1.tar.gz) | `6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1` | [Registro de Homebrew](https://formulae.brew.sh/api/formula/opus.json) |

El script activa la detección de instrucciones ARM64 en ejecución y la optimización del compilador. Incluye demultiplexores de medios locales, codificadores de audio, subtítulos y filtros de conversión. Se combinan las pistas de vídeo sin recodificarlas. Quedan fuera FFplay, la captura de dispositivos y los componentes de red. FFmpeg informó que la configuración resultante usa LGPL 2.1 o posterior. Los paquetes de los tres proyectos se usaron sin cambios en sus fuentes. Las [licencias](../THIRD_PARTY.md) están disponibles en la app.

## Validación

El APK de desarrollo con herramientas locales superó en el Android las pruebas de unión de pistas DASH, subtítulos, segmentos MPEG-TS, MP3 a 70 kbit/s con caudal medio, edición de audio y conversiones a MP3, M4A y Opus. Véanse los [tiempos de conversión](RENDIMIENTO.md#conversión-local-en-arm64).

La compilación limpia produjo un `libffmpeg.so` de 7 509 192 bytes y un `libffprobe.so` de 7 261 808 bytes. Ambos dependen de `libm.so`, `libz.so` y `libc.so` del sistema. El script comprueba la alineación ELF de 16 KiB de todos los segmentos `LOAD`. Las bibliotecas compiladas con la receta local funcionan sin iniciar el adaptador.

## Páginas de 4 y 16 KiB

La [guía de Android sobre páginas de 16 KiB](https://developer.android.com/guide/practices/page-sizes) distingue el empaquetado, los segmentos ELF y la ejecución en el dispositivo. Las comprobaciones se hicieron por separado.

- La tarea `prepareEngine` verifica los segmentos `PT_LOAD` de FFmpeg y FFprobe locales. Para el adaptador de 64 bits verifica también los lanzadores de Python y QuickJS y los objetos ELF del archivo de módulos. Exige el tipo y la arquitectura esperados, alineación de al menos 16 384 bytes y congruencia de desplazamientos y direcciones virtuales. En ARM64 se comprobaron 140 módulos de `libpython.zip`.
- Los dos APK de esta entrega incorporan el FFmpeg local. La edición con adaptador incluye además FFprobe. El FFmpeg precompilado que se usa al omitir `mediaToolsDir` conserva dependencias que requieren 4 KiB. La inspección de la versión 0.18.1 identificó `libsharpyuv.so`, `libwebp.so`, `libwebpdecoder.so`, `libwebpdemux.so` y `libwebpmux.so`. La app mantiene desactivado ese conversor precompilado si la página del dispositivo no es de 4 KiB.
- En una edición con adaptador y páginas de 16 KiB, `Engine` requiere una compilación con los módulos verificados. En su primer uso invoca la versión del adaptador y ejecuta una expresión constante de QuickJS sin usar la red. Si la comprobación falla, la consulta del adaptador se detiene antes de procesar el enlace. En dispositivos de 4 KiB no se añade este trabajo al arranque normal. La batería de pruebas lo ejecuta explícitamente.
- El teléfono de pruebas tiene páginas de 4 KiB. El emulador local de x86_64 no llegó a iniciar Android con la aceleración por software. Queda pendiente la ejecución en un equipo con páginas de 16 KiB. Para confirmarlo, comprueba que `adb -s SERIAL shell getconf PAGE_SIZE` devuelve `16384` y ejecuta la batería de pruebas, en particular `AdapterRuntimeDeviceTest`, `NativeHlsTsMapDeviceTest` y `NativeDashWebmDeviceTest`.
