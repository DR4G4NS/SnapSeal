# MPEG-DASH estático en Kotlin

SnapSeal lee el manifiesto MPD y resuelve pistas de audio y vídeo MP4 y WebM. Admite archivos progresivos y secuencias de fragmentos sin cifrar. El lector admite un único periodo estático. Rechaza manifiestos dinámicos, periodos múltiples, declaraciones de protección y referencias XML externas.

## Referencia funcional

Se comparó el flujo de SnapTube 7.69.1.76903401 en `snaptube-analysis/jadx/sources` con el de SnapSeal. En `p396o/g12.java` se observan la comprobación de la lista, el ensamblado de fragmentos y la notificación del progreso (líneas 166, 284, 337, 371 y 443). En `p396o/l12.java` se identifican la cola de una representación, la comprobación del fragmento local y el reintento del trabajador (52–53, 91–102 y 160). El `DashDownloader.java` de ExoPlayer incluido en la referencia distingue inicialización, índice y fragmentos por tiempo (41–64 y 117–125). El lector de SnapSeal, la ventana de descargas, los registros de recuperación y las comprobaciones EBML se implementaron en Kotlin.

## Selección de pista

`NativeDash.kt` conserva los identificadores `dash-<grupo>-<id>`. El grupo sigue el orden de los elementos `AdaptationSet`. Si el identificador de una representación falta o no sirve como selector, el lector conserva su posición original dentro del grupo. Dos grupos pueden usar el mismo identificador. Dentro de un grupo, dos identificadores declarados iguales o una colisión con una posición de reserva impiden seleccionar una pista de forma inequívoca.

Una pista con un `BaseURL` de archivo y sin lista o plantilla se trata como archivo completo. Con `SegmentBase` se permite el índice interno del mismo MP4 o WebM. El lector no descarga un índice externo para reconstruir una secuencia de fragmentos. Los subtítulos WebVTT y TTML mantienen la asociación con su manifiesto y solo se solicitan al seleccionarlos.

El lector conserva la frecuencia de muestreo, la cadencia de vídeo entera o fraccionaria y los índices de canales del 1 al 6 de la [configuración de audio MPEG declarada en DASH](https://dashif.org/identifiers/audio_source_metadata/). Evita interpretar un índice superior como un recuento de canales. Para el vídeo MP4 se prefiere audio M4A y para vídeo WebM se prefiere audio WebM. Si un programa ofrece estéreo y audio multicanal para el mismo idioma, el selector distingue las opciones y prefiere estéreo. Cuando solo hay una combinación de MP4 con audio WebM o viceversa, la salida se anuncia como MKV. Al renovar la selección se vuelve a comprobar la compatibilidad de las pistas. La interpretación de los MPD incluidos en publicaciones sociales sigue limitada a MP4 independiente.

Si el vídeo y el audio proceden de la misma solicitud DASH, `NativeTransfer` lee el documento una vez y pasa las dos pistas a `NativeDash.downloadTrack` usando esa misma lista de representaciones. El lector comprueba la URL y el selector antes de solicitar cualquier fragmento. La separación por manifiesto de `NativeManifests` se mantiene para las páginas con varias fuentes.

## Duración, tiempos y numeración

`NativeDashClock.kt` calcula la duración disponible del periodo a partir de `Period@duration` o de la diferencia entre `MPD@mediaPresentationDuration` y `Period@start`. Una duración explícita inválida o que exceda el final declarado del documento se rechaza. El inicio dentro de la presentación y el desplazamiento de las muestras de una pista son independientes.

| Declaración | Comportamiento |
| --- | --- |
| `SegmentTemplate@duration` | Usa unidades enteras de `timescale`. El primer tiempo de la plantilla fija parte de `presentationTimeOffset`. Incluye el último fragmento si comienza antes del final del periodo. |
| `SegmentTimeline` | Cada `S` indica su duración en `d`. Puede indicar el tiempo inicial en `t`. En su ausencia continúa desde el tiempo anterior, inicialmente cero. Los tiempos de segmentos anteriores al inicio del periodo se tienen en cuenta al numerar. |
| `r` | Un entero no negativo indica repeticiones adicionales. Con `-1`, el límite procede del siguiente `t` explícito o del final de la secuencia. No admite un solapamiento con el siguiente tiempo explícito. |
| `startNumber` y `endNumber` | El número final es inclusivo. También se reconoce `urn:mpeg:dash:last-segment-number:2016`. Si las dos declaraciones se contradicen, la lectura falla. |
| `$Number$`, `$Time$`, `$Bandwidth$`, `$RepresentationID$` | Expande los campos adyacentes por separado y trata `$$` como dólar literal. Las variables numéricas admiten relleno con ceros y formatos enteros decimales, octales o hexadecimales. |

El lector calcula los límites de presentación con precisión de nanosegundos y convierte a unidades de pista sin multiplicar números grandes antes de dividir. Un fragmento totalmente anterior o posterior al periodo no se solicita. Cuando solo una parte se solapa con el periodo, la duración informada se limita a ese intervalo. El escritor conserva el fragmento completo. No realiza un corte de precisión por fotograma.

## Listas y archivos compartidos

`NativeDashSegments.kt` consulta primero la representación, después la adaptación y por último el periodo. Una lista hija puede heredar la inicialización, los tiempos y la secuencia de direcciones. Una secuencia propia de `SegmentURL` sustituye a la heredada completa. Una lista finita puede omitir las duraciones individuales. Si declara una cronología, debe corresponder con el número de direcciones.

Las direcciones relativas se resuelven sobre los `BaseURL` de cada nivel. Se conserva la primera base en orden documental tras validar las alternativas. Una referencia que solo contiene una consulta mantiene la ruta del recurso original. El lector exige HTTPS público y rechaza la reutilización del propio MPD como fragmento.

Los extremos de `Initialization@range` y `SegmentURL@mediaRange` son inclusivos. Si se omite la dirección, se exige un rango y una base de archivo inequívoca. En un mismo recurso, los rangos deben avanzar sin solaparse. Si se conoce el intervalo de cada fragmento, el tamaño anunciado incluye la inicialización. El transporte compartido con HLS verifica la respuesta parcial, los extremos y la longitud antes de confirmar cada escritura. Al reanudar conserva únicamente el prefijo válido de esa misma secuencia.

## WebM segmentado

`NativeDashWebm` sigue el [formato de segmentos WebM](https://www.w3.org/TR/mse-byte-stream-format-webm/) y lee las longitudes variables definidas en [RFC 8794](https://www.rfc-editor.org/rfc/rfc8794.html). Comprueba la cabecera EBML, el tipo de documento `webm`, el contenedor `Segment`, la información y una sola pista. Acepta Opus o Vorbis en audio y VP8, VP9 o AV1 en vídeo. La inicialización debe corresponder al tipo elegido en el MPD. Los [elementos de codificación de contenido](https://www.matroska.org/technical/elements.html) impiden continuar antes de solicitar los fragmentos de medios.

Cada fragmento necesita al menos un `Cluster` con tiempo y muestras en `SimpleBlock` o `BlockGroup`. Los elementos se recorren en el archivo local, con un búfer fijo de 8192 bytes y hasta 100 000 elementos por fragmento. Se respetan las longitudes declaradas. Se permite un `Segment` inicial de longitud desconocida y un `Cluster` de longitud desconocida al final de una parte. El lector no interpreta los datos de códec de cada muestra. La pista remultiplexada depende de los códecs de FFmpeg y del reproductor del dispositivo.

En la prueba física QA179, `NativeSegmentAudioTest` codificó localmente el audio de prueba en Opus con FFmpeg. Separó la inicialización y cuatro grupos de muestras WebM, los sirvió mediante una conexión simulada y comprobó byte a byte la pista reconstruida. Tras la remultiplexación, MediaExtractor recorrió 151 muestras de Opus en 3,016 segundos. El resultado medido ocupó 30 263 bytes. La [prueba de decodificación](#decodificación-de-webm-en-android) emplea vídeo VP8, VP9 o AV1 y audio Vorbis.

## Subtítulos WebVTT

La ficha de formatos y el reproductor ofrecen las pistas de texto del programa elegido. Cuando el mismo idioma tiene más de una representación se prefiere WebVTT antes que TTML. Dentro de cada tipo se prefiere el documento de texto al MP4. Se mantiene el orden de idiomas de la lista. Al renovar una descarga se busca el mismo idioma en la nueva selección. `NativeCaptionSource` entrega a Media3 el WebVTT convertido en memoria. `NativeTransfer` usa la misma conversión, guarda `text.vtt` en el directorio de trabajo y lo entrega a FFmpeg junto con el audio y el vídeo locales.

El lector de `text/vtt` acepta un documento independiente. Para listas y plantillas admite `SegmentList` y `SegmentTemplate` con intervalos definidos, una dirección distinta por fragmento y cabecera [WebVTT](https://www.w3.org/TR/webvtt1/) en cada documento `.vtt` o `.webvtt`. Se conserva el desplazamiento de presentación y los huecos del reloj. Si las marcas de tiempo de una frase encajan tanto en la cronología global como en la relativa, se elige la global. Los fragmentos de texto tienen un máximo de 1000 por pista. Se excluyen los rangos, las inicializaciones externas y las listas de reproducción anidadas.

## Texto en MP4 fragmentado

`NativeDashWvtt` lee una pista `wvtt` o `stpp` sin cifrar en [MP4 fragmentado](https://www.w3.org/TR/mse-byte-stream-format-isobmff/). La representación distingue dos formas de distribución.

| Declaración en el MPD | Lectura |
| --- | --- |
| `SegmentBase` con `Initialization@range` desde el byte cero | Un archivo entero con una sola pista y sus fragmentos. La inicialización pertenece a ese archivo. |
| `SegmentTemplate` o `SegmentList` con duración o `SegmentTimeline` | Primero se solicita y valida la inicialización independiente. Después se solicita cada fragmento completo en orden. Las direcciones deben ser distintas y se rechazan los rangos. |

El lector valida el identificador de pista, la escala de tiempo y los límites de cada muestra en `mdat`. En archivos separados comprueba que los tiempos de `tfdt` y las duraciones de `trun` queden dentro del intervalo del MPD, redondeado a milisegundos. Mantiene el reloj entre fragmentos y permite pausas. En `wvtt` reconstruye el texto, los identificadores y los ajustes de posición a partir de las [cajas WebVTT](https://validator.unified-streaming.com/docs/available_suites/timed-text-recommendations.html). Une frases idénticas consecutivas y conserva las voces simultáneas.

La descarga conserva dos reintentos compartidos por la pista. Un corte transitorio vuelve a solicitar únicamente el recurso incompleto. Se filtran las cabeceras y se comprueba que cada dirección sea pública antes de pedirla. Con el modo restringido activo, cada petición de subtítulos dirigida a YouTube lleva `YouTube-Restrict: Strict`, incluso si la inicialización pertenecía a otro servidor. Se omiten cookies y credenciales. El lector se detiene al detectar una inicialización protegida, una respuesta de acceso denegado o una muestra incompatible.

La inicialización y los fragmentos se descuentan del mismo presupuesto de 8 000 000 de bytes. Se descarta un cuerpo si la longitud anunciada supera el saldo. Si no hay longitud, el lector admite como máximo un byte adicional para detectar un exceso y abortar la descarga. Los archivos se analizan uno a uno, sin concatenarlos en memoria.

El lector acepta hasta 1000 archivos de medios además de la inicialización, 200 000 cajas, 100 000 muestras y siete días por pista. Quedan fuera los MP4 sin fragmentar, los cambios de inicialización, las listas de edición, los desplazamientos de composición o `presentationTimeOffset` distintos de cero y los recursos auxiliares. Las pistas `wvtt` aceptan hasta 100 000 frases y 8 000 000 de bytes de salida. El texto segmentado y los perfiles nuevos de TTML quedan fuera de los MPD incrustados en publicaciones sociales.

## TTML de texto

Se admite un documento UTF-8 `application/ttml+xml` por periodo o una pista MP4 con muestras XML `stpp`. La asociación de tiempos sigue las [directrices de DASH-IF, apartado 6.4.5](https://dashif.org/docs/DASH-IF-IOP-v4.1-clean.pdf#page=161) y [EBU Tech 3381, apartado 6](https://tech.ebu.ch/docs/tech/tech3381.pdf#page=10). En el documento externo el reloj comienza al principio del periodo. En una muestra MP4 el tiempo de la frase se cuenta desde el inicio de la pista. La conversión recorta la frase al intervalo de esa muestra. Si la siguiente muestra repite la misma frase y sus tiempos originales, se unen los tramos contiguos.

Se reconocen `stpp`, `stpp.ttml` y los sufijos de texto `im1t`, `im2t`, `im3t`, `im4t`, `etd1` y `etd2` del [registro de perfiles TTML](https://www.w3.org/TR/ttml-profile-registry/). El lector verifica el contenido de cada muestra. Solo admite el manejador `subt` y la entrada XML con el espacio de nombres `http://www.w3.org/ns/ttml`, ubicación de esquema vacía y lista de recursos auxiliares vacía. No se solicita ningún esquema externo.

`NativeDashTtml` comparte el intérprete `NativeTtml` con otros orígenes. Del [modelo temporal de TTML](https://www.w3.org/TR/ttml2/) conserva intervalos paralelos, `begin`, `end` y `dur` anidados, horas, minutos, segundos, milisegundos, fotogramas y pulsos. Interpreta párrafos, tramos de texto con tiempo propio y saltos de línea. El resultado es texto escapado para WebVTT. Se omite el diseño de regiones, fuentes, colores y estilos. El lector rechaza recursos externos, declaraciones de entidades, imágenes, relojes SMPTE y secuencias `seq`. No implementa perfiles IMSC completos.

Los límites son 2 000 000 de bytes por XML, 2000 documentos, 120 000 elementos, profundidad de 24 niveles, 128 atributos por elemento, 8192 caracteres y 128 tramos temporales por párrafo. El total por pista admite 12 000 frases antes de reunir duplicados y 3 000 000 de bytes de salida. Una pista sin frases válidas no produce un archivo de subtítulos.

## Límites

- El documento admite hasta 2 000 000 de caracteres durante el análisis. La lectura HTTPS tiene un límite de 2 000 000 de bytes.
- Se admiten hasta 80 pistas de audio o vídeo y 64 referencias de subtítulos. Cada pista segmentada de audio o vídeo admite una inicialización y hasta 19 999 partes de contenido.
- El documento admite hasta 100 000 partes en total y un máximo acumulado de 16 777 216 caracteres de direcciones expandidas. Cada nivel admite hasta 16 bases.
- La duración explícita llega hasta diez días. La escala temporal admite de 1 a 1 000 000 000 de unidades por segundo.
- Los rangos tienen un límite de 512 MiB por parte y 64 GiB por archivo ensamblado. Las sumas y repeticiones se acotan antes de crear las secuencias.
- No se combinan esquemas distintos de segmentación en la misma representación. Una cronología sin fin definido, una inicialización de audio o vídeo ausente o dos segmentos completos que reutilizan el mismo archivo se rechazan. No hay interpretación de licencias, claves ni contenido cifrado.

## Comprobaciones locales

Las pruebas de Kotlin y JUnit usan documentos sintéticos y conexiones en memoria, sin tráfico de red. En `app/src/androidTest/assets/segments` hay tres segundos de referencia de audio y vídeo MP4 y dos segundos por muestra WebM. `NativeDashTransferTest` comprueba el resultado byte a byte, la reanudación después de una interrupción y el rechazo de una respuesta completa cuando se pidió solo un intervalo.

| Clase de prueba | Casos |
| --- | --- |
| `NativeDashTest` | Lectura básica, selección de pistas e incompatibilidades |
| `NativeDashClockTest` | Límites temporales, repeticiones, herencia, numeración y desbordamientos |
| `NativeDashListTest` | Rangos, bases, selectores, límites de tamaño y protección |
| `NativeDashTransferTest` | Archivos separados, rangos de archivo compartido, reanudación y selección por manifiesto |
| `NativeDashWebmTest` | BaseURL, SegmentList y SegmentTemplate, archivo EBML, interrupción, códecs incompatibles y protección |
| `NativeDashTextTest` | Fragmentos WebVTT por tiempo y listas, desplazamiento, huecos, frases solapadas y rechazo de listas inválidas |
| `NativeDashWvttTest` | `wvtt` y `stpp` en un archivo y en varios, tiempos entre fragmentos, límites acumulados, protección, cancelación y reintento |
| `NativeDashTtmlTest` | Selección, renovación de direcciones, intervalos anidados, protección XML, límites y rechazo de contenido externo |
| `NativeSegmentSelectionTest` | Idiomas repetidos, selección por contenedor, audio multicanal, cambio de calidad e identificadores renovados |
| `NativeManifestsTest` y `NativeManifestTextTest` | Asociación de pistas entre manifiestos y subtítulos, modo restringido por dominio |
| `NativeHlsParserTest`, `NativeHlsTest` y `NativeHlsTextTest` | Regresión del transporte compartido y del lector HLS |

La prueba de transferencia conjunta valida que el audio y el vídeo usen una sola lectura del MPD y termina al entregar los dos ficheros locales al paso de multiplexación. El ensayo de Android `NativeSegmentsTest` cubre FFmpeg y la lectura del contenedor en el dispositivo por separado.

[`NativeGroupedSegmentsTest` y `NativeSegmentAudioTest`](MOTOR_HLS.md#pruebas-reproducibles) verifican en Android el ensamblado y la lectura del resultado a partir de fragmentos reales de las muestras locales. El primero cubre vídeo AVC y audio AAC por rangos, con un único MPD y seis peticiones. El segundo cubre WebM Opus y HLS MP3.

### Decodificación de WebM en Android

`NativeDashWebmDeviceTest` divide los archivos de prueba en su inicialización y los elementos `Cluster`. Para vídeo usa `SegmentTemplate` y para audio `SegmentList`. La prueba selecciona el formato desde el MPD, solicita las partes con respuestas HTTP en memoria y compara todos los bytes de cada pista reconstruida con el original. La aplicación une las dos pistas con FFmpeg local. También se comprueba la modalidad de audio sin vídeo.

En la salida final, MediaExtractor identifica los códecs y MediaCodec decodifica los fotogramas. El ensayo prefiere un decodificador de software y registra su nombre. Si el sistema no anuncia uno compatible con AV1 a la resolución de prueba, se omite solo ese caso. Cada fotograma tiene una franja de 16 píxeles que avanza ocho píxeles y un fondo que aumenta nueve niveles de luminancia. El ensayo compara los promedios de luminancia de las dos zonas con el patrón original, con una tolerancia de tres niveles. Comprueba los 16 fotogramas y sus tiempos relativos con una tolerancia de 2 ms.

FFmpeg decodifica el Vorbis original y el de cada resultado a PCM mono de 16 bits a 48 kHz. La prueba exige que ambas secuencias coincidan byte a byte. Cuenta los cruces positivos por cero para comprobar que el tono siga a 440 Hz con una tolerancia de 3 Hz. El número de muestras puede incluir relleno del códec.

En QA240 pasaron los cuatro casos de WebM y la prueba de regresión de Opus. Los tres vídeos de 160 × 96 produjeron 16 fotogramas cada uno. El primero apareció en 0 y el último a los 1,875 s. Las cuatro salidas de Vorbis conservaron las 96 832 muestras PCM y sus 887 cruces positivos por cero, equivalentes a 439,69 Hz. Las peticiones de la tabla incluyen solo las inicializaciones y los fragmentos. Cada caso leyó el MPD una vez más para la transferencia.

| Pistas | Peticiones de medios | Bytes de entrada | Bytes de salida | Decodificador de vídeo |
| --- | ---: | ---: | ---: | --- |
| Vorbis | 6 | 7978 | 7923 | Sin vídeo |
| VP8 y Vorbis | 15 | 10 428 | 10 049 | `c2.android.vp8.decoder` |
| VP9 y Vorbis | 11 | 9737 | 9384 | `c2.android.vp9.decoder` |
| AV1 y Vorbis | 11 | 9747 | 8915 | `c2.android.av1-dav1d.decoder` |

La suite de cinco pruebas tardó 2,291 s en el teléfono con transporte simulado. La medición incluye la verificación del contenido. No permite estimar el rendimiento de una red real, de la decodificación por hardware ni de vídeos de alta resolución. El caso de Opus conserva la comprobación del contenedor y el recuento de muestras de QA179.

```powershell
adb -s $serial shell am instrument -w -r -e class "org.snapseal.nativeapp.NativeDashWebmDeviceTest,org.snapseal.nativeapp.NativeSegmentAudioTest#dashWebmWithRealOpusClustersKeepsAllAudio" org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-dash-webm.tsv
```

#### Origen y reproducción de las muestras

Las cuatro muestras de `app/src/androidTest/assets/segments` son propias. Proceden de una función matemática de luminancia y de una onda sinusoidal de dos segundos. Se distribuyen con la [licencia GPL-3.0-only del proyecto](../LICENSE). Los 13 956 bytes de activos forman parte del APK de pruebas. El APK de usuario no incorpora estas muestras ni los codificadores del PC.

| Archivo | Bytes | Grupos `Cluster` | SHA-256 |
| --- | ---: | ---: | --- |
| `dash-vp8.webm` | 2450 | 8 | `0a97513fbf7feac136591e00ab3f39fef54238b91d192fd473482aa728a4180c` |
| `dash-vp9.webm` | 1759 | 4 | `77bee35eb1c19838f0b10d482fbc426973d2fc5eb8ef6379dd64acbc87a87ff0` |
| `dash-av1.webm` | 1769 | 4 | `b3273723c89af40d6f3d7c1b122cbda9799a0c973d1d5c8dbc773dd5527cb456` |
| `dash-vorbis.webm` | 7978 | 5 | `d02d920eaabedd7aeccc790e1e5e3a5719bfc3918b7587d643da13ab2c2833c6` |

Se usó el ejecutable local `ffmpeg version 7.1-essentials_build-www.gyan.dev` para Windows x86-64, con SHA-256 `2ce797a0f88d7f067180338fb227f7b1928ea727bd9a4d7a1d022f7c52af71a3`. Dos generaciones independientes produjeron archivos idénticos. En el PC se combinó cada vídeo con el audio mediante copia de pistas. Se decodificaron por separado las cuatro pistas originales y las tres salidas. Las huellas del vídeo YUV 4:2:0 y del PCM coincidieron antes y después. Los resultados binarios pueden variar con otras compilaciones de los codificadores.

Para repetir la generación en un directorio nuevo desde la raíz de SnapSeal-Native, se necesita PowerShell y un FFmpeg local con `libvpx`, `libaom-av1` y `libvorbis`.

```powershell
$ffmpeg = (Get-Command ffmpeg -CommandType Application).Source
$output = (New-Item -ItemType Directory -Path ("app/build/webm-" + [guid]::NewGuid())).FullName
$video = "nullsrc=size=160x96:rate=8:duration=2,geq=lum='32+9*N+48*between(X,8*N,8*N+15)':cb=96:cr=176"
$encoders = [ordered]@{ vp8 = "libvpx"; vp9 = "libvpx-vp9"; av1 = "libaom-av1" }
foreach ($key in $encoders.Keys) {
    & $ffmpeg -hide_banner -nostdin -loglevel error -n -filter_threads 1 -f lavfi -i $video -an -pix_fmt yuv420p -c:v $encoders[$key] -threads 1 -g 4 -lag-in-frames 0 -cpu-used 4 -crf 12 -b:v 128k -map_metadata -1 -bitexact -dash 1 -cluster_time_limit 500 -write_crc32 0 "$output/dash-$key.webm"
    if ($LASTEXITCODE -ne 0) { throw "Error al generar $key" }
}
& $ffmpeg -hide_banner -nostdin -loglevel error -n -filter_threads 1 -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=2" -vn -ac 1 -c:a libvorbis -threads 1 -q:a 0 -map_metadata -1 -bitexact -dash 1 -cluster_time_limit 500 -write_crc32 0 "$output/dash-vorbis.webm"
if ($LASTEXITCODE -ne 0) { throw "Error al generar Vorbis" }
Get-ChildItem -LiteralPath $output -Filter "dash-*.webm" | Get-FileHash -Algorithm SHA256
```

### Verificación de subtítulos en Android

`NativeDashCaptionDeviceTest` añade al MPD local de tres segundos tres idiomas sintéticos. Cada idioma emplea un formato distinto. El ensayo genera en memoria los XML y las cajas mínimas de MP4 que consume el lector. Para cada idioma verifica las peticiones al transporte simulado, el WebVTT leído por la fuente de datos de Media3 y la presencia de las dos frases en el archivo creado por FFmpeg. MediaExtractor comprueba el tiempo de la segunda frase. Los archivos temporales se eliminan al terminar.

En QA207 los tres casos devolvieron el mismo WebVTT de 78 bytes y un MP4 de 13 009 bytes con vídeo AVC, audio AAC y texto. La segunda frase comenzó a los 1 600 000 microsegundos en las tres salidas. El documento TTML requirió una petición de subtítulos. Las pistas `wvtt` y `stpp` necesitaron tres cada una, una para la inicialización y dos para los fragmentos. Se comprobó ese orden por separado en la lectura de Media3 y en la descarga. La tabla recoge las solicitudes de subtítulos de una sola pasada. El ensayo verifica los tiempos y los textos de estas muestras sintéticas. La interoperabilidad con otros empaquetadores requiere comprobar sus variantes de MP4 y XML.

```powershell
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativeDashCaptionDeviceTest org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-dash-text.tsv
```

## Transferencia pública de Angel One

La [prueba opcional de red](MOTOR_HLS.md#prueba-opcional-con-red-real) usó el MPD de [Angel One de Shaka Player](https://github.com/shaka-project/shaka-player/blob/main/docs/tutorials/ui.md). El lector seleccionó vídeo VP9 de 144p y audio Opus en español. El manifiesto declaraba archivos WebM independientes mediante `SegmentBase`. Se descargaron dos cuerpos completos de 1 157 250 bytes en total. FFmpeg combinó las pistas en un archivo de 1 156 429 bytes y MediaExtractor identificó ambas con duración entre 58 y 62 segundos.

| Informe | Preparación | Primera lectura | Transferencia | FFmpeg | Inspección |
| --- | ---: | ---: | ---: | ---: | ---: |
| 186 | 450,74 ms | 163,88 ms | 461,67 ms | 135,12 ms | 7,25 ms |
| 187 | 352,85 ms | 57,48 ms | 234,40 ms | 126,47 ms | 13,65 ms |

Son dos ejecuciones del mismo camino de descarga con HTTPS real. El tiempo de primera lectura está incluido en la transferencia. El orden serie o paralelo solo cambió en la parte HLS del ensayo. La diferencia entre estas dos filas refleja la variación observada en condiciones de red distintas. La prueba de `Cluster` segmentados se hizo por separado con las muestras locales de Opus.

En el ensayo MP4 de QA191 se eligieron vídeo AVC de 144p, audio AAC en español y subtítulos ingleses `wvtt`. Las tres respuestas sumaron 1 781 535 bytes. La preparación duró 498,03 ms. La transferencia, incluida la pista de texto, terminó en 531,77 ms y los primeros datos llegaron a los 145,33 ms. El WebVTT generado contenía al menos cinco frases. FFmpeg tardó 33,85 ms en producir el archivo de 1 788 850 bytes. MediaExtractor confirmó las pistas de vídeo, audio y subtítulos en 5,66 ms. Esta prueba verifica la extracción desde un MP4 de texto independiente. Las listas de documentos WebVTT se comprueban con datos sintéticos.
