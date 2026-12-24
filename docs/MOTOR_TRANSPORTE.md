# Transferencia nativa a partir de una tabla de formatos

La edición con compatibilidad puede usar yt-dlp para resolver una publicación y entregar la tabla de formatos. Si la tabla contiene datos suficientes, Kotlin descarga los bytes y el empaquetador local reúne o convierte las pistas. Esto evita iniciar otra extracción para guardar el archivo. La edición sin adaptador sigue dependiendo de sus propios lectores para obtener la tabla inicial.

[`Engine.save`](../app/src/main/kotlin/org/snapseal/nativeapp/Engine.kt) consume la oferta de la publicación elegida o vuelve a consultarla. [`Metadata.post`](../app/src/main/kotlin/org/snapseal/nativeapp/Media.kt) conserva los índices de las entradas. [`Media.nativePlan`](../app/src/main/kotlin/org/snapseal/nativeapp/NativePlan.kt) localiza las pistas elegidas en esa tabla y [`NativeTransfer`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeTransfer.kt) realiza la transferencia. La reproducción mantiene sus propias fuentes. Un identificador del selector puede ser distinto del identificador que figura en el MPD.

## Qué puede guardar Kotlin

| Datos disponibles | Comportamiento |
| --- | --- |
| Archivo HTTPS, contenedor reconocido | `NativeFile` comprueba la cabecera binaria y la respuesta HTTP. Puede iniciar una descarga progresiva sin conversión. Los [rangos en paralelo](RENDIMIENTO.md) requieren un tamaño utilizable, una respuesta 206 y una versión fuerte del recurso. |
| Lista de segmentos HLS terminada | El [lector HLS](MOTOR_HLS.md) valida la lista, descarga el mapa y los segmentos que correspondan y entrega una pista local para empaquetar. |
| MPD estático resuelto por SnapSeal | El [lector DASH](MOTOR_DASH.md) conserva sus propios identificadores y comprueba la representación al descargar. |
| Tabla externa con `http_dash_segments`, MPD público y fragmentos completos | Se cotejan las direcciones de la pista seleccionada con las del MPD en el momento de guardar. Se admiten pistas individuales y parejas de vídeo y audio de la misma solicitud. |
| Subtítulo público marcado como `vtt` | Kotlin acepta tanto el archivo WebVTT como una lista HLS finalizada. Puede combinarlo con vídeo y audio DASH independientes. |
| Audio sin `format_id` que constituye la única fila | El selector y la tabla interna usan la misma clave `bestaudio`. Antes, la tabla guardaba `best`, por lo que la aplicación no localizaba el audio al descargarlo o convertirlo. |
| Conversión a MP3, M4A u Opus | Cuando hay una pista de audio independiente elegible, solo se transfiere esa pista. Si una conversión genérica requiere extraer audio de un vídeo con sonido, se prefiere la menor altura conocida. |

La selección explícita conserva la calidad, el idioma y la entrada. Si la oferta DASH externa describe una pareja de pistas, el plan exige también el audio elegido. Las preferencias generales de lote se resuelven contra las opciones actuales. Un identificador ausente que empiece por `bv` no se interpreta automáticamente como una petición del mejor vídeo. Si desaparece el audio elegido para una conversión, el motor evita sustituirlo por el primero de la lista.

### Archivos AVI y FLV por HTTPS

El lector de archivos reconocía AVI y FLV, pero el plan de transferencia dejaba fuera ambas extensiones. Ahora se pueden guardar directamente. [`NativeFile`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeFile.kt) reconoce la estructura RIFF de AVI con `LIST` y `hdrl` al principio. Para FLV versión 1 verifica los indicadores de pistas, el desplazamiento inicial, el tamaño anterior nulo y el tipo e identificador de la primera etiqueta. Esta cabecera debe caber en los primeros 512 bytes. Se descartan respuestas de texto y cabeceras truncadas.

La copia sin conversión ni metadatos conserva los bytes del servidor y puede funcionar sin FFmpeg. Estas comprobaciones iniciales no demuestran la integridad de cada fotograma ni que todos los dispositivos admitan la reproducción directa de ese contenedor.

## Cotejo de las pistas DASH externas

1. [`NativeDashSelection`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeDashSelection.kt) admite una fila de vídeo o audio con `manifest_url` HTTPS, un contenedor MP4, M4A o WebM y una lista ordenada de entre 2 y 20 000 elementos. Se espera una inicialización y uno o más fragmentos completos. Cada referencia contiene `url` absoluta o `path` relativo a `fragment_base_url` o a la URL de la fila. La duración opcional no se usa para calcular rutas.
2. Se verifican las direcciones públicas y se calcula una huella de las referencias ordenadas, con los parámetros de consulta completos. La tabla comparte los límites del lector DASH. En conjunto admite hasta 100 000 referencias y 16 777 216 caracteres de URL. La huella permanece en memoria. La cola guarda los selectores. El lector no añade direcciones, cabeceras ni el JSON del adaptador al registro de reanudación.
3. Al descargar se vuelve a leer el MPD. Para vídeo y audio de la misma solicitud se lee y analiza un único documento. Antes de abrir los medios, se comprueba que cada pista elegida corresponde a una sola representación admisible. Se cotejan el tipo de pista, el contenedor, el número y el orden de todas las direcciones y las dimensiones físicas del vídeo. Cuando constan en la tabla, se comprueban además códec, idioma, cadencia, canales y frecuencia de muestreo. La cadencia admite una diferencia de hasta 0,1 fotogramas por segundo por redondeo.
4. El escritor toma las direcciones y el orden del manifiesto validado. Conserva los límites, la reanudación, la cancelación y el control de velocidad de las demás descargas segmentadas. Si una pista cambia, desaparece o resulta ambigua, se detiene la operación antes de solicitar la otra pista. FFmpeg recibe rutas de archivos locales.

La ruta de tablas externas excluye las listas sin MPD verificable, los fragmentos parciales o por rangos, las instrucciones adicionales para modificar direcciones o usar credenciales y las parejas de pistas de distintas solicitudes. Los rangos descritos directamente por un MPD del lector Kotlin mantienen su soporte. Una rotación de los parámetros del segmento entre la oferta y el MPD invalida la coincidencia y puede exigir una consulta nueva.

## Selección y transferencia de subtítulos

Un proveedor puede marcar una pista como `vtt` aunque la URL entregue una lista HLS. Antes, el motor intentaba usar el índice como archivo de subtítulos y la operación podía fallar al final de la descarga. Ahora conserva el protocolo `m3u8` o `m3u8_native` para el lector del reproductor, incluso si el enlace carece de extensión. Una dirección que termina en `.m3u8` también activa ese lector.

Al guardar, el motor examina la primera respuesta de la pista elegida. Si una fila `vtt` sin protocolo HLS devuelve `#EXTM3U`, interpreta esa misma respuesta como lista. No necesita un `HEAD` ni una segunda petición de comprobación. Tras una redirección del índice, las referencias relativas se resuelven respecto al destino HTTPS final validado. Si la fila devuelve WebVTT directo, conserva las frases, identificadores, comentarios y estilos originales y retira la marca de orden de bytes inicial. El índice, la cabecera común y los fragmentos comparten un máximo de 8 000 000 bytes de texto. Los límites y el tratamiento del reloj se describen en [el lector HLS](MOTOR_HLS.md#variantes-audio-y-texto).

Una pista puede incluir `EXT-X-MAP` y `EXT-X-BYTERANGE` sobre archivos `.vtt` o `.webvtt`. Antes de pedir los fragmentos, el lector comprueba los tamaños declarados, el orden y la ausencia de solapamientos de cada recurso. Rechaza mezclar un archivo entero con rangos del mismo enlace. Cada tramo requiere HTTP 206, desplazamientos exactos y UTF-8 válido. Se compara la revisión de cada recurso en memoria tal como se hace con los medios. Si el servidor mantiene el tamaño y omite los indicadores de versión, el cliente no puede detectar todos los posibles cambios de contenido.

La reproducción de una URL sin extensión que solo declara `https` y carece de cabeceras propias conserva el lector normal de WebVTT de Media3. La detección por contenido de una lista oculta en esa URL se aplica al guardar. No se admiten listas de subtítulos anidadas, directos, discontinuidades ni contenido cifrado.

### Acceso y límites

El MPD se somete a las comprobaciones habituales de [`NativeDash.parse`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeDash.kt), incluida la detección de protección. Una tabla con DRM, un documento protegido, un directo o una denegación de acceso no autorizan a cambiar la pista ni a reconstruir credenciales. Los formatos que no se pueden convertir en un plan Kotlin pueden seguir necesitando el adaptador en la edición de compatibilidad. Los parciales existentes de ese adaptador conservan su mecanismo de continuación.

Con el modo restringido, `NativeTransfer` conserva la política para cada destino declarado por una lista HLS o un MPD. El filtro de cabeceras añade `YouTube-Restrict` con valor `Strict` a las solicitudes de YouTube. Los servidores de otros dominios no reciben esa cabecera.

[`Metadata.captions`](../app/src/main/kotlin/org/snapseal/nativeapp/Media.kt) mantiene la prioridad de WebVTT y separa pistas manuales y automáticas. Las filas que indican protección, sesión, rangos externos o modificación de los enlaces de fragmentos se excluyen. Las cabeceras de la fila WebVTT se limitan a `Accept`, `Accept-Language`, `User-Agent`, `Origin` y `Referer`. Se vuelven a filtrar en cada destino. El lector de formatos específicos de `/api/timedtext` conserva su comprobación de dominio y su política propia de acceso.

Durante la transferencia, [`NativeHlsClient`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeHls.kt) lee los MPD, las listas y el texto hasta el final. Comprueba `Content-Length` cuando existe, incluso si el prefijo recibido ya forma un documento válido. Para gzip limita tanto la respuesta comprimida como el texto descomprimido y carga los bytes comprimidos al presupuesto de velocidad compartido. También cuentan los bytes de subtítulos binarios y por rangos. La lectura se cancela al cerrar la conexión de la tarea. Una pista de subtítulos dispone de dos reintentos en total por cortes, tiempos de espera y errores HTTP transitorios. Una respuesta 401, 403 o 429 detiene la operación.

## Comprobación con medios sintéticos

`NativeAdapterTransferDeviceTest` usa las pistas sintéticas de tres segundos de `app/src/androidTest/assets/segments`. Construye filas con la estructura del adaptador, entra por `Metadata.post` y usa `Engine(nativeOnly = true)` para el empaquetador local. El dispositivo recibe las respuestas desde memoria. MediaExtractor verifica la duración, los tipos de pista y la presencia de muestras. El último caso sirve por HTTPS el M4A que produjo el caso HLS y compara todos los bytes.

Las dos ejecuciones en el dispositivo Android produjeron los mismos tamaños de archivo y recuentos de muestras.

| Caso | Peticiones simuladas | Bytes de salida | Muestras de vídeo | Muestras de audio | QA316 | QA332 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| MPD con vídeo AVC y audio AAC elegidos, salida MP4 | 9 | 12 447 | 30 | 95 | 98 ms | 138 ms |
| Solo audio del MPD, conversión a MP3 a 128 kb/s | 5 | 49 581 | 0 | 85 | 115 ms | 157 ms |
| HLS de audio con mapa y tres fragmentos, salida M4A | 5 | 10 199 | 0 | 95 | 34 ms | 85 ms |
| Archivo M4A por HTTPS | 1 | 10 199 | 0 | 95 | 12 ms | 37 ms |

La descarga dividida hizo una lectura del MPD, dos de inicialización y seis de medios. La conversión a MP3 evitó las cuatro peticiones de la pista de vídeo. El cronómetro cubre una llamada a `NativeTransfer.save` por caso, con las respuestas preparadas en memoria. Se excluyen la extracción de la publicación y la inspección posterior con MediaExtractor. Dos pasadas locales no acreditan el rendimiento del servicio de origen, el tiempo ahorrado frente al adaptador ni la equivalencia con SnapTube.

El caso `progressiveAviAndFlvPreserveTheOriginalFilesWithoutProcessing` genera temporalmente AVI y FLV con el vídeo H.264 de la misma muestra y audio MP3 a 44,1 kHz. Ejecuta la transferencia sin procesador, exige una sola petición simulada y compara todos los bytes de entrada y salida. Para comprobar ambas pistas, convierte una copia local a MP4 y cuenta sus muestras con MediaExtractor. El archivo descargado permanece en su formato original hasta que se limpia el directorio de la prueba.

| Contenedor en QA332 | Peticiones simuladas | Bytes de entrada | Bytes guardados | Muestras de vídeo en el MP4 de control | Muestras de audio en el MP4 de control |
| --- | ---: | ---: | ---: | ---: | ---: |
| AVI | 1 | 51 636 | 51 636 | 30 | 133 |
| FLV | 1 | 40 722 | 40 722 | 30 | 133 |

En ambos casos los bytes guardados coincidieron con los de entrada. Los recuentos pertenecen a la copia de comprobación preparada para MediaExtractor. El ensayo no evalúa la reproducción directa de AVI ni FLV en el reproductor de la aplicación.

El caso `selectedDashTracksAndRangedHlsCaptionsShareTheLocalMuxer` añadió dos frases en español a las pistas DASH de vídeo y audio. La respuesta del último tramo se interrumpió una vez. Android produjo el mismo resultado en QA345b y QA349. La segunda ejecución ya conservaba el protocolo HLS de la fila de subtítulos.

| Peticiones al MPD y sus pistas | Índice HLS | Rangos de texto solicitados | Bytes de WebVTT | Bytes de MP4 | Muestras de vídeo | Muestras de audio | Segunda frase |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 9 | 1 | 4 | 78 | 13 009 | 30 | 95 | 1 600 000 µs |

Cada ejecución hizo 14 solicitudes en memoria. Las cuatro peticiones de rangos correspondieron a una cabecera, dos fragmentos y la repetición del último. El archivo local WebVTT coincidió byte a byte con el previsto. MediaExtractor comprobó ambas frases, la posición de la segunda y los recuentos de muestras en el MP4.

Después de las dos ejecuciones de Android se corrigió la base de resolución de los subtítulos redirigidos. Las once pruebas JVM de `NativeSubtitleTransportTest` pasaron en QA350. La prueba de redirección simula un cambio de servidor y directorio, comprueba dos referencias relativas y verifica que se rechaza un destino local. Las pruebas físicas anteriores usaban un índice sin redirecciones.

### Repetición

Desde la raíz de SnapSeal-Native, con los APK de depuración y pruebas instalados para la parte de Android, se pueden usar estas órdenes.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*NativeAdapterTransferTest" --tests "*NativeSubtitleTransportTest" --tests "*NativePlanTest" --tests "*NativeDashTransferTest" --tests "*NativeFileTest"
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativeAdapterTransferDeviceTest org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/transport-adapter.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/transport-progressive.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/transport-caption.tsv
```

Las [pruebas JVM de transferencia](../app/src/test/kotlin/org/snapseal/nativeapp/NativeAdapterTransferTest.kt) usan respuestas en memoria y cubren los selectores opacos, la reutilización de fragmentos comprobados, el orden y la identidad de las pistas, la conversión sin vídeo, las cabeceras AVI y FLV, el rechazo de instrucciones incompletas, los cambios de calidad y la separación de cabeceras por destino. Las [pruebas de subtítulos](../app/src/test/kotlin/org/snapseal/nativeapp/NativeSubtitleTransportTest.kt) incluyen gzip, truncado, cancelación durante una lectura bloqueada, límites, restricciones por destino y cambios de versión entre intervalos. Las [pruebas Android](../app/src/androidTest/kotlin/org/snapseal/nativeapp/NativeAdapterTransferDeviceTest.kt) completan el empaquetado y abren los archivos resultantes. No se incluyen datos de cuentas ni fragmentos externos.
