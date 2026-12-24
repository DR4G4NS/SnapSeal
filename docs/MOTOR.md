# Motor de SnapSeal 0.3

El núcleo está escrito en Kotlin. El proyecto compila sin el APK de SnapTube, los directorios de descompilación, sus complementos, servidores o bibliotecas. Para reproducir usa Media3 y para conversiones y empaquetado usa [FFmpeg, LAME y Opus](MULTIMEDIA.md). La edición de compatibilidad añade un adaptador de yt-dlp que se puede desactivar. El archivo [THIRD_PARTY.md](../THIRD_PARTY.md) identifica las dependencias.

En 0.3 el [transporte](MOTOR_TRANSPORTE.md) reconoce también tablas de pistas del adaptador que pueden transferirse y unirse con el motor local. La [tabla de cobertura](COBERTURA.md) indica en qué muestras se comprobó un archivo terminado y en cuáles intervino el adaptador. Consulta los cambios en [X](MOTOR_X.md), [redes sociales](MOTOR_SOCIAL.md), [Internet Archive y Palco](MOTOR_ARCHIVE.md) y [reproductores de otras regiones](MOTOR_INTERNACIONAL.md).

El arranque [carga la cola por separado](INICIO_COLA.md). Cancelar un trabajo anterior no inicia el motor. La cola diferencia los bytes recibidos, los que se pueden recuperar tras una interrupción y los que realmente se han reutilizado. Las descargas privadas guardan su [progreso cifrado al pausar](PAUSAS_PRIVADAS.md).

## Referencia de comportamiento

Los nombres de la izquierda corresponden a la lectura estática de SnapTube 7.69.1.76903401, bajo `snaptube-analysis/jadx/sources/com/snaptube` salvo donde se indique. El índice local es `snaptube-analysis/README.md`. La columna derecha identifica implementaciones nuevas en [el paquete Kotlin](../app/src/main/kotlin/org/snapseal/nativeapp/). La existencia de una interfaz en la referencia no garantiza acceso al servicio que usa.

| Referencia | Comportamiento observable | Implementación en SnapSeal |
| --- | --- | --- |
| `extractor/pluginlib/ExtractorWrapper.java`, métodos de identificación del dominio y admisión de URL | Elegir un lector por sitio, página o archivo | `NativeResolver`, `NativeProviders`, `PageMedia`, lectores por servicio |
| `extractor/pluginlib/interfaces/IPartialExtractResultListenerWrapper.java`, `models/ExtractResult.java` | Entregar un resultado parcial, un resultado definitivo o una causa de error | `NativeRequests`, `NativeYouTubePreview`, `ChoicePanels`, `QueuedQuality` |
| `extractor/pluginlib/models/VideoInfo.java` y `Format.java` | Título, duración, pistas, calidad, códec, tamaño, URL de reproducción y descarga y caducidad | `Media`, `FormatDetails`, `NativeOffers`, `NativePlan` |
| `video/videoextractor/impl/`, `premium/extractor/BaseVideoUrlExtractor.java` | Selección de publicaciones, lotes, refresco y reutilización de metadatos | `NativeSocial`, `ThreadMedia`, `NativeMature`, `NativeRequests`, `Metadata.post` |
| `taskManager/C5575d.java` líneas 181–185, `taskManager/d$d.java` líneas 20–24 y `jadx/sources/p396o/zs2.java` | Actualizar límites de descarga y condiciones de red | `Downloads`, `DownloadOptions`, `NativeBandwidth` |
| `taskManager/CombinTask.java`, `ffmpeg/FFmpegHelper.java`, `FfmpegTaskScheduler.java` y `task/video/VideoMetaInfoHelper.java` | Separar transferencia, combinación, conversión, metadatos y progreso | `NativeTransfer`, `NativeTrackProgress`, `Engine.localFfmpeg` |
| `taskManager/task/TaskError.java` y `premium/filecheck/FileCheckMonitor.java` | Comprobar el resultado antes de publicarlo y distinguir errores recuperables | `MediaCheck`, `NativeHlsProbe`, `NativeFile`, `Downloads` |

## Del enlace al archivo

1. Se valida el enlace HTTPS y el tipo de contenido. La búsqueda, reproducción, vista de formatos y cola pueden compartir una consulta activa al mismo vídeo. Un enlace breve simple y su URL normal de YouTube comparten trabajo sin perder la dirección que introdujo el usuario. Las listas, los directos y los parámetros de contexto permanecen separados.
2. El lector comprueba la identidad de la publicación y las condiciones de acceso y busca fuentes que el sitio haya expuesto. Para los [vídeos de YouTube](MOTOR_YOUTUBE.md) las opciones tempranas son preferencias. El tamaño aproximado lleva el signo ≈. Al ofrecer un lote o una publicación con varias piezas se conserva su índice. Las fotos incluidas en un álbum se abren en la galería.
3. Se construye una tabla de opciones con el vídeo, audio, subtítulos y capítulos disponibles. Los programas de manifiestos distintos tienen identificadores separados. El reproductor y el selector pueden emplear calidades diferentes. Si una preferencia de descarga exacta desaparece, hay que elegir otra. Los [lotes](LOTES.md) también admiten un máximo de resolución.
4. `NativeOffers` guarda en memoria hasta ocho entradas reutilizables. La vigencia máxima es de tres minutos en YouTube y un minuto en los demás sitios. Se descuenta un margen de diez segundos si una dirección indica un vencimiento anterior. Los ajustes que afectan al resultado invalidan la reutilización. Una descarga consume la entrada. Las tareas conservan la página y la selección, sin la tabla temporal de medios.
5. `NativePlan` vuelve a asociar la selección a las pistas de la publicación. La transferencia emplea HTTPS progresivo, rangos comprobados o [HLS](MOTOR_HLS.md) o [DASH](MOTOR_DASH.md). En red sin coste y sin límite de velocidad se pueden leer dos pistas en paralelo. Una descarga progresiva individual de al menos 4 MiB con respuesta 206 y ETag fuerte admite tres rangos. El tamaño exacto publicado permite solicitar el primer tramo y comprobar los bytes que llegan antes de iniciar los otros dos. Una respuesta completa 200 se aprovecha sin repetir la petición. En DASH las dos pistas comparten el mismo documento ya analizado. Los subtítulos elegidos empiezan a cargarse con los primeros datos en conexiones sin límite ni coste medido. En HLS se anticipa la apertura de hasta tres segmentos o dos por pista separada. El escritor confirma los segmentos en orden.
6. El límite de velocidad de Kotlin es compartido y se actualiza durante la transferencia. Las peticiones esperan por orden de llegada. El adaptador externo, si llega a transferir, recibe su límite al arrancar y lo aplica a su proceso. La cola de Android permite de una a cinco tareas. Puede suspender la actividad por política de datos o a petición del usuario.
7. Los archivos se preparan en almacenamiento de trabajo. Los lectores verifican los datos recibidos y el empaquetador local recibe archivos. El motor puede unir, añadir texto y capítulos y convertir audio. La validación comprueba el resultado antes de entregarlo al destino elegido. La [biblioteca](BIBLIOTECA.md) conserva las operaciones sobre el archivo terminado.

## Respuesta del servicio

Si hay una denegación HTTP, una petición de verificación, una confirmación de Drive o un contenido protegido, el selector explica el motivo y permite cerrar la hoja. Una interrupción de red conserva la opción de reintento. Cuando el lector reconoce un reproductor oficial pero carece de archivo, solo ofrece el enlace como alternativa si la respuesta de compatibilidad confirma la falta de formatos. Nunca sustituye una denegación de acceso por ese resultado. La edición sin adaptador muestra el aviso del lector directamente.

`FormatFailureTest` verifica la clasificación local y que los mensajes no reproduzcan direcciones de la salida de diagnóstico. Los seis casos de `FormatExpansionTest` pasaron en Android en la ronda 255. Incluyen la cancelación al cerrar el aviso, la conservación de una selección y la desactivación de las dos vistas tras una denegación en **Más formatos**.

## Alcance y pruebas

- [X en el navegador y por enlace compartido](MOTOR_X.md) explica la selección de una publicación, los adjuntos y las grabaciones de emisiones.
- [Social y carruseles](MOTOR_SOCIAL.md), [música](MOTOR_MUSICA.md), [fichas de música](MOTOR_FICHAS.md), [vídeo insertado](MOTOR_EMBEDS.md), [reproductores HTML con calidades y subtítulos](MOTOR_EMBEDS.md#reproductores-html-y-subtítulos), [emisiones y reproductores](MOTOR_DIRECTOS.md) y [servicios para adultos](MOTOR_18.md) detallan sus fuentes, condiciones y límites.
- La edición de compatibilidad puede obtener tablas cuando el lector Kotlin carece de una dirección pública utilizable. SnapSeal intenta transferir con su propio plan incluso si la tabla llegó del adaptador. Si una selección de compatibilidad requiere otro transporte, se puede delegar también esa descarga. La edición Kotlin no incorpora ese proceso.
- La disponibilidad del navegador, de un reproductor y de una fuente descargable se comprueban por separado. Las respuestas de acceso limitado y el contenido protegido pueden impedir la operación. No se incluyen los complementos de SnapTube, su servicio de resolución ni un sistema de descifrado de contenido protegido.
- [Cobertura en el teléfono](COBERTURA.md), [mediciones](RENDIMIENTO.md), reproducción de las pruebas y referencia de interfaz permiten distinguir lo comprobado con Internet, lo validado con datos locales y lo pendiente.
