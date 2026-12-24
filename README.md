# SnapSeal

[Demostración en DR4 Utilities](https://dr4g4ns.github.io/DR4-Utilities/#snapseal) · [Descargas y sumas SHA-256](https://github.com/DR4G4NS/SnapSeal/releases) · [Compilaciones](https://github.com/DR4G4NS/SnapSeal/actions)

Aplicación Android de código abierto para buscar, reproducir y guardar vídeo, audio e imágenes. Está escrita en Kotlin con vistas nativas. La interfaz toma como referencia SnapTube 7.69.1.76903401. SnapSeal funciona sin la APK original, cuenta de SnapSeal, servidor propio, publicidad integrada, seguimiento ni limpiador.

<p>
  <img src="docs/portada.png" alt="Buscar y pegar un enlace en SnapSeal" width="240">
  <img src="docs/mas.png" alt="Guías de descarga y sitios web" width="240">
  <img src="docs/formatos.png" alt="Calidad, nombre y destino privado" width="240">
</p>

> Las versiones de evaluación para Android 10 o posterior se ofrecen en dos ediciones ARM64. Ambas usan el mismo identificador y la misma firma. Una instalación anterior firmada con otra clave no se puede actualizar directamente.

## Primeros pasos

1. Pega una dirección HTTPS pública en **Buscar** o usa **Compartir → SnapSeal** desde otra aplicación. También puedes escribir una búsqueda, abrir una tarjeta de YouTube o Música, o elegir un sitio en **Más → Ver todos**.
2. Toca la flecha de descarga. Elige vídeo, audio o una imagen según lo que ofrezca la publicación. **Más formatos** permite ver el resto de las opciones. El lápiz cambia el nombre. Si seleccionas varias entradas puedes aplicar un límite de calidad a todo el lote.
3. Confirma con **Descargar**. En **Reproducir → Mis archivos** puedes pausar, reanudar o cancelar tareas y abrir los archivos terminados. El destino público inicial es `Download/SnapSeal`. Puedes cambiarlo en **Herramientas → Ajustes → Descargas**.

En [X](docs/MOTOR_X.md), abre una publicación o el vídeo desde la pestaña de SnapSeal. Toca **Descargar** en la esquina inferior derecha para ver las calidades. El botón amarillo conserva la flecha al ampliar el vídeo. Si hay varios elementos muestra la cantidad. Una pulsación larga permite revisar los vídeos y las fotos detectados. La app también acepta el enlace compartido desde X. Las publicaciones protegidas, los mensajes y las pantallas de acceso quedan excluidos.

Las pestañas normales guardan los cambios de sesión al salir de una página de acceso o pasar a segundo plano. El sitio controla la duración del acceso. La navegación de incógnito tiene un perfil separado. Si falla la red, puedes reintentar sin perder la dirección que ya estaba guardada. Un enlace compartido desde otra app deja en pausa la pestaña abierta y permite volver al mismo documento al cerrar el selector.

Usa material que tengas permiso para guardar. Un sitio accesible en el navegador puede exigir identificación o limitar la entrega de sus archivos. Consulta las [pruebas por sitio](docs/COBERTURA.md) antes de contar con un formato concreto.

## Elegir el motor

El [motor de SnapSeal](docs/MOTOR.md) se escribió en Kotlin a partir del comportamiento observado. Analiza páginas públicas, prepara formatos, organiza la cola, transfiere las pistas y verifica los archivos. No necesita el APK ni bibliotecas de SnapTube. Para editar o combinar medios utiliza [herramientas de código abierto](docs/MULTIMEDIA.md).

| Edición ARM64 | Qué incluye | Cuándo elegirla |
| --- | --- | --- |
| Kotlin | Lectores y transferencias de SnapSeal, Media3 y FFmpeg con LAME y Opus | Para usar solo los lectores propios, sin Python, QuickJS ni yt-dlp. |
| Con compatibilidad | Los mismos lectores y herramientas, FFprobe y un adaptador opcional de yt-dlp | Para ampliar la cobertura de sitios que no exponen sus formatos directamente en la página. Puede desactivarse en Ajustes. |

Las dos ediciones usan el mismo identificador. Si llevan la misma firma, una se puede instalar sobre la otra. Para conservar las descargas y los datos privados, evita desinstalar la aplicación al cambiar de edición. El adaptador se probó en páginas de 4 KiB. Las ediciones de 64 bits verifican su [alineación para 16 KiB](docs/MULTIMEDIA.md#páginas-de-4-y-16-kib) y comprueban su arranque local en el primer uso con ese tamaño de página. La ejecución real en 16 KiB queda pendiente. En el [teléfono de prueba](docs/RENDIMIENTO.md) permitió resolver más formatos, a costa de una espera mayor al abrir un enlace nuevo de YouTube.

## Funciones de la versión 0.3

- **Descargar** reúne búsqueda con filtros, canales, listas, Shorts, música y SoundCloud. El [directorio](docs/SITIOS.md) incluye 42 accesos web, [45 fichas para introducir enlaces](docs/ENLACES.md) y una herramienta local para estados de WhatsApp. Las fichas incluyen [12 servicios para adultos](docs/MOTOR_18.md) con acceso manual. El navegador tiene pestañas, marcadores, historial, revisión de medios y navegación privada en dispositivos compatibles.
- **Descargas** admite [selección por lotes](docs/LOTES.md), trabajos simultáneos, límite de velocidad compartido entre las transferencias Kotlin, política de red, reintentos y notificaciones opcionales. La conversión local, los recortes, la unión de pistas y los subtítulos disponibles dependen de la fuente y del motor incluido. Hay lectores para [HLS](docs/MOTOR_HLS.md) y [DASH estático](docs/MOTOR_DASH.md).
- **[Reproducir](docs/REPRODUCTOR.md)** ofrece una cola, minirreproductor, reproducción en segundo plano, ventana de vídeo, controles multimedia, gestos, capítulos, subtítulos y letras. Se pueden ver emisiones compatibles en directo.
- **[Biblioteca](docs/BIBLIOTECA.md)** permite gestionar archivos y listas, abrir carpetas elegidas en Android, editar datos de pistas, recuperar elementos de la papelera y guardar contenido cifrado en la Bóveda.
- **Herramientas** incluye [estados](docs/ESTADOS.md), Bóveda, ajustes, listas y suscripciones locales de YouTube. En **Cuenta de YouTube → Importar desde YouTube** puedes revisar un CSV antes de añadir suscripciones o una lista. La interfaz se puede usar en [español, inglés y portugués de Brasil](docs/ui_language.md).

<p>
  <img src="docs/guia.png" alt="Instrucciones de una guía social" width="240">
  <img src="docs/lotes.png" alt="Calidad de descarga por lotes" width="240">
  <img src="docs/herramientas.png" alt="Herramientas de SnapSeal" width="240">
</p>

## Compilación

Se probó con JDK 21, [Android SDK Platform 37](https://developer.android.com/about/versions/17/setup-sdk), Build Tools 36, Gradle Wrapper 9.5.1 y Android Gradle Plugin 9.1.1 con Kotlin integrado. Requiere Android 10 o superior. Configura `ANDROID_HOME` o abre la raíz del proyecto en Android Studio. La primera compilación descarga dependencias de Google Maven, Maven Central, Gradle y GitHub.

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat testDebugUnitTest lintDebug assembleDebugAndroidTest
.\gradlew.bat testDebugUnitTest -PhostTests=true
```

En Linux y macOS usa `./gradlew`. El APK de depuración está en `app/build/outputs/apk/debug/app-debug.apk`. Todas las compilaciones de depuración se instalan como **SnapSeal QA** (`org.snapseal.nativeapp.qa`), con datos y navegador independientes. Para actualizar la aplicación de uso diario (`org.snapseal.nativeapp`) utiliza un APK `release` con la misma firma. La configuración predeterminada incluye ARM64. Para un emulador de 64 bits usa `./gradlew assembleDebug -Pabi=x86_64`. Cada APK contiene una arquitectura. `assembleRelease` activa R8 y reduce los recursos. La distribución pública exige una firma propia.

Para reproducir los APK optimizados ARM64, prepara primero [FFmpeg, LAME y Opus desde sus fuentes](docs/MULTIMEDIA.md) y usa una de las órdenes siguientes. Cada orden genera un APK en el mismo directorio de salida. Guarda la primera copia antes de generar la segunda.

```powershell
.\gradlew.bat assembleRelease -PmediaToolsDir=build/media/build -PnativeOnly=true
.\gradlew.bat assembleRelease -PmediaToolsDir=build/media/build
```

Para pruebas locales se puede añadir `-PlocalSigning=debug`. El paquete de lanzamiento se genera sin firmar por defecto. Si omites `mediaToolsDir`, Gradle usa las herramientas de los AAR precompilados. Si eliges `nativeOnly` junto con las herramientas locales se omiten los dos AAR de ejecución. La tarea `prepareEngine` verifica las sumas SHA-256 de los componentes seleccionados. Con las dependencias en caché se puede usar `--offline`. Git excluye compilaciones, firmas y paquetes locales.

## Datos y límites

Las búsquedas y la reproducción en línea se comunican con los servicios seleccionados. Las páginas conservan las reglas, cookies propias y posibles anuncios del sitio. El motor de descarga funciona localmente sin importar las cookies del navegador. No se graban directos ni se descargan contenidos protegidos por DRM. Las listas locales no se sincronizan automáticamente con una cuenta.

La biblioteca usa MediaStore y el selector de Android. La Bóveda cifra los archivos publicados y las tareas privadas protegen sus metadatos con una clave del dispositivo. Al pausar, perder la red o producirse un error controlado, la app prepara una [copia cifrada del progreso](docs/PAUSAS_PRIVADAS.md). Ese paso puede continuar después de mostrar «En pausa». Durante la transferencia, la reanudación o un cierre inesperado pueden quedar fragmentos en claro en el espacio privado de la app. Si aparece «Pausa sin cifrar», conserva los datos de la aplicación y consulta la guía de recuperación.

## Desarrollo

- [Visitas reales, reproducción y archivos verificados por servicio](docs/COBERTURA.md)
- [Carga de la cola al abrir la aplicación](docs/INICIO_COLA.md)
- [Arquitectura de los lectores, los formatos y las transferencias](docs/MOTOR.md)
- [Mediciones de arranque, selector, descargas y conversión](docs/RENDIMIENTO.md)
- [Dependencias y procedencia](THIRD_PARTY.md)

El código propio se distribuye bajo [GPL-3.0-only](LICENSE). SnapSeal es independiente de los servicios y las marcas que aparecen en el directorio.
