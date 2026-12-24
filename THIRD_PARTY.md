# Componentes de terceros

Las versiones, las dependencias de compilación y los hashes de los binarios del motor se encuentran en [app/build.gradle.kts](app/build.gradle.kts). Las licencias incluidas en el APK se pueden consultar en Herramientas → Ajustes → Acerca de SnapSeal → Licencias de código abierto.

| Componente | Uso | Procedencia |
| --- | --- | --- |
| yt-dlp 2026.12.12 | Adaptador opcional de extracción, búsqueda y descarga local | [Versión fijada](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12), [fuentes](https://github.com/yt-dlp/yt-dlp/tree/2026.12.12), [Unlicense](app/src/main/assets/licenses/yt-dlp.txt) |
| youtubedl-android 0.18.1 | Intérprete y dependencias del adaptador, y herramientas precompiladas cuando se omite `mediaToolsDir` | [Proyecto](https://github.com/JunkFood02/youtubedl-android), [library](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/library/0.18.1/), [ffmpeg](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/ffmpeg/0.18.1/), [GPL 3.0](LICENSE) |
| Python 3.12 | Intérprete del extractor | [Fuentes](https://github.com/python/cpython/tree/3.12), [licencia](app/src/main/assets/licenses/python.txt) |
| QuickJS | Procesamiento JavaScript local del extractor | [Proyecto](https://bellard.org/quickjs/), [licencia](app/src/main/assets/licenses/quickjs.txt) |
| FFmpeg y FFprobe 9.1 | Combinación de pistas, conversión y metadatos en la [compilación local](docs/MULTIMEDIA.md) | [Código fuente](https://ffmpeg.org/download.html), [LGPL 2.1](app/src/main/assets/licenses/ffmpeg-lgpl.txt), [condiciones del proyecto](https://ffmpeg.org/legal.html) |
| LAME 3.100 | Codificación MP3 en las herramientas locales | [Proyecto LAME](https://lame.sourceforge.io/), [distribución usada](https://distfiles.macports.org/lame/lame-3.100.tar.gz), [LGPL 2.0](app/src/main/assets/licenses/lame-lgpl.txt) |
| Opus 1.6.1 | Codificación Opus en las herramientas locales | [Proyecto](https://opus-codec.org/), [distribución usada](https://ftp.osuosl.org/pub/xiph/releases/opus/opus-1.6.1.tar.gz), [BSD](app/src/main/assets/licenses/opus.txt) |
| jsoup 1.22.2 | Identificación de archivos multimedia publicados en HTML y lectura de metadatos | [Proyecto](https://jsoup.org/), [MIT](app/src/main/assets/licenses/jsoup.txt) |
| Tink Android 1.24.0 | Cifrado de los archivos de la bóveda | [Fuentes](https://github.com/tink-crypto/tink-java), [Apache 2.0](app/src/main/assets/licenses/Apache-2.0.txt) |
| Kotlin, kotlinx.coroutines, AndroidX y Media3 | Interfaz, corrutinas y reproducción | [Kotlin](https://github.com/JetBrains/kotlin), [corrutinas](https://github.com/Kotlin/kotlinx.coroutines), [AndroidX](https://github.com/androidx/androidx), [Media3](https://github.com/androidx/media), [Apache 2.0](app/src/main/assets/licenses/Apache-2.0.txt) |

El [inventario de licencias de terceros de yt-dlp](app/src/main/assets/licenses/yt-dlp-third-party.txt) incluye también paquetes de otras distribuciones del motor. La edición con compatibilidad usa el ejecutable multiplataforma de yt-dlp con un intérprete separado. Gradle comprueba la [arquitectura y alineación de los programas y módulos de 64 bits](docs/MULTIMEDIA.md#páginas-de-4-y-16-kib). Con `-PnativeOnly=true` se omiten ese ejecutable, el intérprete y QuickJS. Gradle extrae únicamente los componentes de la arquitectura seleccionada del directorio `jni` de los AAR.

El [script de herramientas](scripts/build-media-tools.sh) contiene las versiones, sumas SHA-256, direcciones de los archivos fuente y opciones de enlace de la compilación ARM64. Compila los programas por separado de la aplicación. Las compilaciones con firma de depuración se usan para desarrollo. Antes de redistribuir binarios, revisa la correspondencia de los fuentes, licencias y opciones de compilación de las bibliotecas nativas de terceros para la arquitectura elegida. Este repositorio contiene el código de la app y la receta de integración. No incluye un archivo completo de los fuentes de todas las dependencias nativas.

En la ruta que usa archivos de Maven, la preparación de la ejecución omite los archivos estáticos `libquickjs.a` y `libOpenCL.a`. Su contenido no es necesario para ejecutar los programas nativos ya compilados. Los ejecutables y las bibliotecas de carga dinámica se conservan sin modificar.

Las pruebas locales opcionales (`-PhostTests=true`) usan [Robolectric 4.17](https://github.com/robolectric/robolectric), AndroidX Test y JUnit 4. No se empaquetan en la aplicación.

El [buscador público de LRCLIB](https://lrclib.net/docs#search-for-lyrics-records-v2-beta) es un servicio opcional de letras. Se consulta cuando el usuario envía una búsqueda. El APK no contiene una colección de letras. El lector de CSV de YouTube funciona en el dispositivo y reconoce los campos documentados en el [esquema de exportación de Google](https://developers.google.com/data-portability/schema-reference/youtube).
