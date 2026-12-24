# Motor HLS de SnapSeal

El motor descarga vídeo bajo demanda y audio públicos por HTTPS. Interpreta las listas M3U8, separa las variantes y grupos de audio y construye una pista local por descarga. Se escribió en Kotlin a partir del comportamiento observado. La resolución, la transferencia y las comprobaciones de fragmentos no invocan Python, un extractor externo ni el código de la aplicación de referencia. El núcleo de descargas se encarga del empaquetado y la validación final del medio.

## Referencia funcional

Se contrastaron los siguientes elementos de SnapTube 7.69.1.76903401 en `snaptube-analysis/jadx/sources`.

| Referencia | Comportamiento que se contrastó |
| --- | --- |
| `com/wandoujia/m3u8download/model/MasterPlaylist`, `VariantStream`, `p396o/cg6.m72519k` | Resolución, caudal, códecs y cadencia de variantes de una lista maestra. |
| `p396o/qm8.m93047a`, `m93049c`, `m93052f`, `model/MediaPlaylist` y `model/MediaSegment` | Secuencia de medios, duración, inicialización, rangos y final de lista. |
| `com/wandoujia/m3u8download/CallableC5651b.m65572c`, `CallableC5650a.m65535H` y `mo65546b` | Transferencias por fragmentos, orden de ensamblado y transición al empaquetado. |
| `CallableC5651b.java` (121–143, 167–186 y 223) y `CallableC5650a.java` (151 y 250–291) | Fragmentos con una misma dirección, reintento de una parte, notificación del progreso y orden de lectura de la lista. |
| `model/HlsMediaContainerType`, `TaskState` y `MediaRemuxer` | Distinción entre TS y MP4 fragmentado y separación de las fases de descarga y empaquetado. |

SnapSeal escribe los fragmentos secuencialmente. La referencia sirvió para identificar funciones y casos de uso. El registro de reanudación, la comprobación de cada formato y la política de rechazo de contenido protegido son decisiones de esta implementación.

## Flujo

1. `NativeHls.expand(source)` consulta el manifiesto mediante `NativeWeb`. Toma la dirección final después de las redirecciones como base de las rutas relativas. Devuelve formatos para `Metadata.read` con identificadores `hls-`, protocolo `m3u8_native`, URL de pista, dirección del manifiesto y cabeceras permitidas. Los identificadores excluyen los parámetros de consulta para tolerar firmas renovadas durante la selección.
2. En una lista maestra se leen `EXT-X-STREAM-INF` y las pistas externas `EXT-X-MEDIA` de tipo `AUDIO` y `SUBTITLES`. Se conservan grupo, idioma, nombre, canales y pista predeterminada cuando están disponibles. El vídeo con audio separado lleva `acodec=none`. Se elige dentro del grupo correspondiente a la misma lista.
3. Si una lista de segmentos no contiene `EXT-X-ENDLIST`, se marca `is_live` y se impide la descarga. Una lista maestra solo enumera las calidades. Si es la única fuente y faltan duración y estado, `NativeHlsClient.expand` lee una única lista de segmentos para saber si terminó. Da preferencia a la mayor altura hasta 1080p y admite también audio. Al mostrar el selector no se pide ningún segmento. Una referencia circular, una segunda lista maestra o una indicación de protección interrumpen la inspección. La lista de la calidad que se vaya a guardar se comprueba otra vez al iniciar la transferencia.
4. `NativeHls.download(source, dir, key, limitKiB, progress)` interpreta la hoja y obtiene los fragmentos. `NativeHls.downloadPlan` acepta un plan ya analizado, por ejemplo una pista DASH con inicialización y fragmentos MP4. Se validan las direcciones y rangos antes de escribir.
5. La salida en el directorio privado de trabajo usa `main.hls.` seguido de `ts`, `mp4`, `aac`, `mp3`, `ac3` o `eac3`. El mismo escritor genera `webm` para DASH. Para pistas separadas se sustituye `main` por `video` o `audio`. El llamador recibe el archivo de trabajo y realiza la conversión o el empaquetado que corresponda antes de publicarlo.

## Variantes, audio y texto

`NativeManifests` distingue hasta 24 manifiestos por publicación, evita peticiones idénticas y expande como máximo dos a la vez. Cada lector toma el siguiente documento en cuanto termina el suyo. Si una fuente rechaza el acceso, se cancelan las lecturas pendientes. Cada documento conserva su orden y su identificador de programa. El [ensayo de varias listas](RENDIMIENTO.md#varias-listas-en-una-publicación) compara las dos estrategias de planificación. En el caso de una sola fuente se respetan los identificadores de las versiones anteriores. En páginas con varias fuentes, esto evita combinar las pistas de documentos distintos que reutilizan el mismo identificador. La selección de audio respeta además el grupo de cada variante HLS. Si un programa DASH es silencioso se indica en su propia opción de vídeo.

Algunas listas maestras repiten las mismas calidades de vídeo con un grupo por idioma. SnapSeal permite cambiar entre esos grupos solo si coinciden todas las direcciones de vídeo, con sus parámetros, y todos los atributos de variante salvo `AUDIO`. Mantiene los identificadores originales de las opciones guardadas. Si las variantes no nombran ningún grupo de subtítulos, se ofrecen los idiomas de la lista maestra cuando cada uno es único. Una referencia explícita a grupos mantiene las restricciones de cada variante.

[`NativeDash`](MOTOR_DASH.md) admite MPD estático con un periodo y pistas progresivas en BaseURL o fragmentos ISO BMFF y WebM en SegmentList o SegmentTemplate. Maneja SegmentTimeline, rangos, inicialización y tiempos de presentación. Un documento con indicadores de protección se rechaza antes de descargar. Las dos pistas de una misma descarga dividida utilizan una sola lectura del manifiesto en la fase de transferencia.

Las pistas de subtítulos se leen únicamente al seleccionarlas para reproducción o descarga. En HLS, `NativeHlsText` admite WebVTT y una lista terminada de fragmentos WebVTT con reloj continuo. Conserva el orden, interpreta X-TIMESTAMP-MAP y descarta frases repetidas en el solapamiento. Sin mapa prioriza tiempos globales si también podrían ser relativos al fragmento. Una cabecera WebVTT común en `EXT-X-MAP` puede declarar reloj, estilos y regiones. Las frases van en los fragmentos siguientes. Tanto el mapa como los [rangos de texto](MOTOR_TRANSPORTE.md#selección-y-transferencia-de-subtítulos) requieren recursos `.vtt` o `.webvtt`. Los intervalos de cada recurso deben llegar en orden y sin solaparse, con una respuesta 206 válida por intervalo. No se admiten listas anidadas, discontinuidades ni directo. El lector acepta hasta 1000 fragmentos, 8 000 000 de bytes en total, 100 000 frases y siete días. El [lector DASH](MOTOR_DASH.md#subtítulos-webvtt) admite documentos WebVTT, listas de texto y una pista `wvtt` en un MP4 fragmentado independiente.

La selección por idioma se vuelve a asociar al archivo de la nueva calidad. Si ese grupo carece de la pista, el selector avisa y desactiva esa elección. Los subtítulos importados desde Android permanecen independientes. La descarga lleva el WebVTT local al empaquetador. El reproductor lo aporta al lector de texto de Media3.

## Variables de las listas

El lector de `EXT-X-DEFINE` sigue las reglas de nombres, orden e importación del [borrador de HLS, secciones 4.4.2.3 y 6.3.1](https://datatracker.ietf.org/doc/html/draft-pantos-hls-rfc8216bis-22#section-4.4.2.3). Sustituye referencias en rutas y atributos entre comillas. Los nombres distinguen mayúsculas. La lista de medios solo recibe una definición de la lista maestra si la importa explícitamente. Si falta el nombre o se repite, se rechaza el documento.

SnapSeal limita cada documento a 64 nombres, 16 384 caracteres de definiciones y 12 MiB de caracteres sustituidos. `QUERYPARAM` admite un conjunto reducido de opciones públicas de pista e idioma, como `quality` y `lang`, en la dirección final de la lista. Se descartan entradas duplicadas, valores con separadores de ruta y parámetros ajenos a la lista de opciones. Las URL resultantes vuelven a pasar por el control HTTPS. Las variables viajan en la tabla de pistas en memoria y quedan fuera de las cabeceras, el historial y los selectores guardados.

Al reproducir una calidad concreta que hereda definiciones, SnapSeal genera en memoria una lista principal con una sola variante. Así Media3 recibe los mismos nombres sin repetir la petición de la lista principal ni cambiar la calidad elegida. En la ronda 281, `HlsScopeDeviceTest` comparó la ruta de un segmento en Media3 y en Kotlin, con un documento local en Android. `NativeHlsTest` siguió una redirección simulada, leyó la duración y verificó los bytes TS recibidos. `NativeHlsVariablesTest` comprobó también los subtítulos WebVTT, el audio alternativo, los rangos de bytes y los límites de expansión.

## MPEG-TS con tablas de inicialización separadas

En una lista MPEG-TS, las tablas que identifican el programa y sus pistas pueden aparecer en cada segmento o en una sección común `EXT-X-MAP`. El [apartado 3.2 de RFC 8216](https://www.rfc-editor.org/rfc/rfc8216.html#section-3.2) describe ambas opciones. En la referencia, `p396o/qm8.java` (175–181) lee la URI de inicialización y `model/MediaPlaylist.java` (72–96) determina el tipo de segmento por separado. Esas funciones por sí solas no demuestran que la aplicación de referencia empaquete todas las combinaciones.

El descargador de SnapSeal antes intentaba leer cualquier mapa audiovisual HLS como MP4. Ahora reconoce los paquetes TS de 188 bytes por su contenido, aun cuando la URI carece de extensión o el mapa ocupa un intervalo del mismo recurso. [`validateTsMap`](../app/src/main/kotlin/org/snapseal/nativeapp/NativeHlsTsMap.kt) comprueba la tabla de asociación de programas (PAT) y la tabla de pistas (PMT) antes de pedir el primer segmento. Revisa las longitudes, el CRC de cada sección, el número de programa y el identificador de paquete que vincula las tablas. La salida privada es `.hls.ts`. El mapa se escribe una sola vez y vuelve a validarse al reanudar. El empaquetador recibe el flujo completo en el orden de la lista.

Se admite un programa, con una PAT seguida de una PMT y una tabla de servicio (SDT) opcional al principio. Cada tabla debe caber en un paquete. Se rechazan mapas truncados, secciones repartidas entre varios paquetes, cambios de mapa y mezclas con MP4. Las tablas comunes no sustituyen la comprobación final de las muestras de audio y vídeo. Esta detección se limita al descargador HLS. Los planes DASH mantienen el tipo de contenedor que les corresponde.

## Audio empaquetado

El [apartado 3.4 de RFC 8216](https://www.rfc-editor.org/rfc/rfc8216.html#section-3.4) describe cuatro formatos de audio empaquetado. `NativeHlsProbe` identifica sus cabeceras aunque se reciban byte a byte. Exige tramas completas y un formato estable entre partes, también al reanudar. Las etiquetas ID3 se conservan, incluida la marca de tiempo PRIV cuando existe. El escritor valida los tamaños y deja al empaquetador la interpretación de las muestras. No reconstruye el reloj de audio a partir de PRIV ni exige esa etiqueta en todas las listas.

| Audio | Comprobaciones | Salida sin conversión explícita para una pista de audio |
| --- | --- | --- |
| AAC ADTS | Sincronismo, frecuencia, cabecera con o sin CRC y longitud declarada | M4A |
| MP3 | [Cabecera MPEG Layer III](https://samples.ffmpeg.org/A-codecs/sf/mpeg_header.html), versiones 1, 2 y 2.5, tasa variable y relleno por trama | MP3 |
| AC-3 | Identificación de versión y tamaño en palabras para 32, 44,1 y 48 kHz | M4A mediante el empaquetador MP4 |
| E-AC-3 | Versión, tipo de flujo, código de frecuencia y tamaño explícito en palabras | M4A mediante el empaquetador MP4 |

El cálculo de las tramas AC-3 y E-AC-3 sigue [ETSI TS 102 366, apartado 4 y anexo E](https://www.etsi.org/deliver/etsi_TS/102300_102399/102366/01.02.01_60/ts_102366v010201p.pdf). No se decodifica el audio para validar el transporte. Las pruebas JVM de AC-3 y E-AC-3 usan tramas estructurales sintéticas y comprueban los argumentos entregados a FFmpeg. La prueba Android usa muestras codificadas y compara el audio PCM antes y después del empaquetado.

Antes de remultiplexar una pista de audio elemental, `packedMuxInput` consulta los límites de fragmento registrados por el escritor. Si hay etiquetas ID3 al inicio de los fragmentos, prepara una copia temporal sin esas cabeceras. Nunca busca marcadores en el interior de las muestras. El archivo original y su registro de reanudación se mantienen intactos. La copia requiere espacio libre adicional de hasta el tamaño de la pista y se elimina después del empaquetado.

## Descarga y reanudación

- Las conexiones de producción pasan por `NativeWeb.open` para medios y rangos o por `NativeWeb.openDocument` para listas y texto. Ambas validan cada redirección con `publicAsset`. Los documentos admiten gzip con límites antes y después de descomprimir. Durante la descarga, los bytes recibidos cuentan para el presupuesto de velocidad de la tarea. El cliente filtra las cabeceras y genera el rango de cada petición. No propaga credenciales, cookies ni rangos recibidos como cabeceras de origen.
- Un rango declarado requiere HTTP 206 y un `Content-Range` coincidente. La longitud debe corresponder con el número de bytes recibidos. Un rango sin desplazamiento solo continúa el rango anterior del mismo recurso. En las lecturas consecutivas de un recurso por rangos se comparan las huellas del tamaño y el ETag o, cuando falta, Last-Modified. Si hubo redirección se incluye también el destino en la huella. Esto evita combinar tramos de dos recursos con el mismo ETag en destinos distintos.
- `NativeHlsProbe` comprueba paquetes TS de 188 bytes, cabeceras y longitudes ADTS y las cajas de las pistas MP4 fragmentadas. El inicio de MP4 debe incluir `moov` y sus fragmentos `moof` y datos `mdat`. Las etiquetas ID3 que preceden al audio pueden repartirse entre los bloques de lectura.
- El progreso incluye bytes recibidos, velocidad y tamaño cuando se conoce. Si falta la longitud total se usa el avance por fragmentos y las previsiones de bytes se marcan como estimadas. El límite en KiB/s cuenta también los bytes recibidos en reintentos. La descarga alcanza el 99 % y comunica el paso a finalización. El llamador controla la publicación.
- Se comprueba la cancelación durante el análisis, las lecturas y la restauración. Al cancelar una lectura se solicita la desconexión. Una conexión o un proveedor bloqueado pueden tardar en responder. Los errores de socket, fin de entrada prematuro, espera agotada o HTTP 500, 502, 503 y 504 permiten hasta dos reintentos por fragmento y seis por pista. Un HTTP 403 no se reintenta.
- Durante la descarga, la lectura de la lista HLS elegida y la de cada documento DASH admiten hasta dos reintentos si el transporte se interrumpe. Las dos pistas de un mismo MPD comparten esa lectura. La pista de subtítulos seleccionada dispone de dos reintentos en total. Si falla un VTT de una lista, se vuelve a pedir solo ese fragmento.
- `NativeHlsWriter` bloquea el registro de la pista durante la escritura. Mantiene un archivo `.hls.part` y un registro binario `.hls.state` con versión, una huella SHA-256 del plan y registros de 72 bytes. Cada registro contiene la longitud, la huella del contenido y la huella de la revisión del rango. No se escriben enlaces, cabeceras, títulos ni etiquetas ETag originales en ese registro.
- Al reanudar se verifica cada fragmento confirmado en disco, en orden. Si falta un registro, el contenido cambió o quedó una escritura a medias, se vuelve al último límite válido. Cambiar el plan, incluidas sus consultas firmadas, reinicia la pista completa. Un cambio de revisión del mismo recurso por rangos invalida el parcial. Cuando el servidor no aporta un identificador de revisión y mantiene el mismo tamaño, no se puede detectar una sustitución remota por otros bytes del mismo tamaño.

## Peticiones de segmentos y rangos consecutivos

`NativeHlsWindow` comprueba la primera parte de cada origen antes de anticipar las siguientes conexiones. Si la pista empieza con una inicialización, el análisis de sus cajas MP4 o tablas TS termina antes de pedir el primer fragmento de medios. En conexiones sin coste medido y sin límite configurado, el motor puede abrir hasta tres respuestas de la misma pista o dos por pista en una descarga dividida. El escritor procesa cada respuesta en el orden de la lista, aunque la conexión de una parte posterior termine antes.

Al activar un límite de velocidad durante la transferencia, el lector termina las respuestas y el grupo de rangos ya abiertos. Mientras el límite siga activo, solicita los intervalos siguientes de uno en uno y deja de anticipar conexiones. El presupuesto de bytes se comparte con las demás pistas.

Para fragmentos adyacentes de una misma URL exacta, incluidos sus parámetros, se puede pedir un intervalo continuo de hasta 4 MiB. El máximo de partes del grupo coincide con el máximo de respuestas de la pista. La primera petición, la inicialización, los huecos, los cambios de dirección y los reintentos separan grupos. Las descargas en modo serie solicitan cada intervalo original. El lector limita los bytes que recibe cada fragmento y exige un 206 que cubra el grupo completo. Los datos pasan directamente del flujo HTTP al escritor. Cada fragmento mantiene su validación y su registro de reanudación.

Si el servidor rechaza el tamaño agrupado con HTTP 416 antes de recibir el cuerpo, se vuelve a los tamaños de la lista para el resto de la pista. Una negativa de acceso detiene la transferencia. Si el cuerpo se corta después de validar una parte, el reintento empieza por el primer fragmento sin confirmar. Una cancelación libera la conexión y conserva únicamente el prefijo confirmado.

### Medición de QA166

El dispositivo 21121210G usaba Android 17 sobre ARM64 con páginas de 4 KiB. La red del ensayo fue simulada. `NativeGroupedSegmentsTest` leyó 19 364 bytes de vídeo TS local y dividió los datos en diecinueve intervalos alineados con paquetes de 188 bytes. Cada respuesta añadió 20 ms de espera. Después de calentar el proceso, se alternó el orden en siete parejas de mediciones. El cronómetro incluyó la escritura, la validación y la sincronización del archivo. Se compararon todos los bytes de cada salida.

| Modo | Peticiones por archivo | Mediana | Percentil 95 |
| --- | ---: | ---: | ---: |
| Una petición por intervalo | 19 | 750,39 ms | 774,81 ms |
| Hasta tres intervalos consecutivos | 7 | 343,23 ms | 360,16 ms |

La mediana bajó un 54,3 % en este ensayo. El percentil 95 se calculó por rango más próximo y coincide con el valor máximo de las siete repeticiones. Los resultados miden el ahorro de peticiones bajo latencia controlada. La velocidad en una red real depende del servidor, el enlace y el tamaño de los datos.

En una segunda prueba, un solo MPD proporcionó dos pistas locales, cada una con una inicialización y tres fragmentos. Se necesitaron seis peticiones de rangos y una lectura del MPD. FFmpeg combinó el archivo de 12 447 bytes. MediaExtractor verificó vídeo AVC y audio AAC con una duración entre 2,8 y 3,2 segundos por pista.

### Audio en Android con QA179 y QA189

`NativeSegmentAudioTest` usó la muestra de tres segundos incluida en el APK, FFmpeg local, transporte simulado y MediaExtractor en Android. El ensayo HLS generó MP3 a 128 kb/s, añadió una etiqueta ID3 PRIV al comienzo de cada uno de tres fragmentos y procesó la lista sin recodificar el resultado. Se leyó una lista y tres cuerpos de audio. El MP3 final ocupó 49 572 bytes. MediaExtractor recorrió 117 muestras en 3,056326 segundos. [La prueba de Opus](MOTOR_DASH.md#webm-segmentado) usa el mismo audio de origen.

Con AC-3, la prueba QA188 detectó la pérdida de una trama de 1536 muestras en el límite entre dos fragmentos con ID3. Tras preparar la entrada sin esas etiquetas, QA189 conservó las 33 tramas de AC-3 y las 33 de E-AC-3. Cada archivo de origen medía 8448 bytes y se dividió en dos fragmentos. Los M4A ocuparon 9174 y 9176 bytes, respectivamente. Para cada códec se compararon los 101 376 bytes de PCM que devolvió FFmpeg al decodificar el original y el resultado. Coincidieron byte a byte. Esta prueba verifica la conservación del audio con FFmpeg. La reproducción por hardware depende del reproductor y del dispositivo.

## Límites

El analizador admite manifiestos UTF-8 de hasta 4 MiB, 100.000 líneas, 128 variantes, 64 pistas de audio y 64 de texto. El máximo por pista es de 20.000 fragmentos incluida la inicialización, 512 MiB por fragmento y 64 GiB en total. Las listas con huecos, segmentos omitidos, solo fotogramas clave o cambios de inicialización incompatibles se rechazan. Las discontinuidades conservan el orden declarado y el empaquetador decide si la línea temporal es válida.

Las claves distintas de `METHOD=NONE`, las claves de sesión, los indicadores de cifrado del transporte y las cajas de protección reconocidas en MP4 provocan `ProtectedMedia`. El motor no solicita claves, licencias ni credenciales. No descarga directos, no sigue listas maestras anidadas ni concatena una secuencia con una segunda configuración MP4 distinta.

## Pruebas reproducibles

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "*NativeHls*" --tests "*NativeManifest*" --tests "*HlsSelection*" --tests "*NativeDash*"
```

- `NativeHlsParserTest` contiene seis pruebas de selectores estables, grupos e idiomas, rangos implícitos, URL públicas y rechazo de claves o manifiestos incompletos.
- `NativeHlsTest` contiene pruebas con respuestas HTTP en memoria. Incluyen cancelación durante una lectura bloqueada, reparación de un fragmento alterado, cambio de lista o revisión, reintento parcial de listas y subtítulos, rangos incorrectos, AAC con cabecera dividida, límite de velocidad, TS, MP4, plan DASH preanalizado y rechazo de contenido protegido.
- `NativeHlsTest` incluye tres casos para mapas TS. Uno lee los rangos byte a byte, interrumpe la última parte y reanuda sin repetir la inicialización. Otro rechaza once mapas defectuosos antes de abrir los medios. El tercero acepta una PMT con campo de adaptación y relleno e impide usar esas tablas en un plan DASH MP4 o cambiar el contenedor en mitad de una pista.
- `NativeHlsWindowTest` cubre agrupación, huecos, parámetros distintos, cambios de versión, cancelación y corte a mitad de respuesta, rechazos de acceso, rechazo de la inicialización protegida y orden de los fragmentos DASH.
- `NativeHlsAudioTest` cubre límites de trama, cambios de códec, tasas variables y selección del contenedor. `NativeSegmentSelectionTest` comprueba que los cambios de idioma respeten las calidades, el grupo, los canales y el contenedor.
- `NativeHlsTextTest`, `NativeManifestTextTest`, `NativeManifestsTest` y `HlsSelectionTest` comprueban el reloj y los límites del texto, idiomas por grupo, cambios de resolución, caducidad y separación de programas.

Con los dos APK de depuración y pruebas ya instalados se puede repetir el ensayo de intervalos. El parámetro `groupedTiming` activa la medición opcional. La comprobación de ambas pistas usa las herramientas multimedia instaladas con la aplicación.

```powershell
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativeGroupedSegmentsTest -e groupedTiming true org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-grouped.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/performance-grouped.tsv
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativeSegmentAudioTest org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-packed-mp3.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-packed-webm.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-packed-dolby.tsv
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativeHlsTsMapDeviceTest org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-hls-ts-map.tsv
```

En el teléfono se ejecutó `NativeSegmentsTest` con vídeo y audio sintéticos de tres segundos y una lista de dos fragmentos WebVTT. Se verificaron con MediaExtractor las dos frases y el comienzo de la segunda alrededor de 1,6 s. El MP4 de prueba contiene vídeo AVC, audio AAC, texto de subtítulos y una pista de capítulos. La conexión de este ensayo es simulada y los archivos de trabajo se descartan al terminar.

`NativeHlsTsMapDeviceTest` usa los tres archivos sintéticos `seg-0.ts`, `seg-1.ts` y `seg-2.ts` del APK de pruebas. Primero descarga y empaqueta la secuencia original como control. Después retira de cada segmento los tres paquetes iniciales y entrega la PAT y la PMT en el mapa, primero solas y luego precedidas por la SDT. La prueba compara los bytes TS ensamblados con los previstos y usa MediaExtractor para cotejar el tiempo de presentación y los datos de cada muestra de AVC y AAC del MP4 frente al control. Las respuestas se sirven desde memoria.

En QA255 pasaron las 19 pruebas JVM de `NativeHlsTest` y la prueba de mapas TS en Android. El informe del dispositivo registra 19 364 bytes de entrada para el control, 18 048 con PAT y PMT comunes y 18 236 al incluir también la SDT. Los tres MP4 ocuparon 12 771 bytes cada uno. Los tiempos y los datos de las 30 muestras de vídeo y las 95 de audio coincidieron con el control. La comparación comprueba el empaquetado de esas pistas durante tres segundos. No mide la velocidad de la red ni la decodificación por hardware.

### Regenerar las muestras AC-3 y E-AC-3

Las dos muestras de 8448 bytes de `app/src/androidTest/assets/segments` proceden exclusivamente del audio sintético de ese directorio. Van en el APK de pruebas. Se generaron con FFmpeg 7.1 de escritorio en mono a 48 kHz y 64 kb/s. Al vaciar el codificador se obtuvieron 33 tramas de 256 bytes por archivo. Desde la raíz de SnapSeal-Native se pueden generar de nuevo en el directorio de compilación con PowerShell y FFmpeg en el PATH.

```powershell
$assets = (Resolve-Path "app/src/androidTest/assets/segments").Path
$work = (New-Item -ItemType Directory -Force "app/build/transport-qa").FullName
$audio = Join-Path $work "packed-source.m4a"
$stream = [IO.File]::Create($audio)
try {
    foreach ($name in "init-1.m4s","frag-1-1.m4s","frag-1-2.m4s","frag-1-3.m4s") {
        $part = [IO.File]::OpenRead((Join-Path $assets $name))
        try { $part.CopyTo($stream) } finally { $part.Dispose() }
    }
} finally { $stream.Dispose() }
foreach ($codec in "ac3","eac3") {
    ffmpeg -nostdin -y -threads 1 -i $audio -map 0:a:0 -vn -map_metadata -1 -ac 1 -ar 48000 -frames:a 32 -c:a $codec -b:a 64k -threads 1 -f $codec "$work/packed.$codec"
    if ($LASTEXITCODE -ne 0) { throw "Error en $codec" }
    Get-FileHash -Algorithm SHA256 "$work/packed.$codec","$assets/packed.$codec"
}
```

### Prueba opcional con red real

`NativePublicSegmentsTest` usa las rutas públicas de [Angel One documentadas por Shaka Player](https://github.com/shaka-project/shaka-player/blob/main/docs/tutorials/ui.md). Exige una red sin coste medido y una cola inactiva. Restringe también las redirecciones a los dos directorios de prueba. Cada cuerpo de medios debe medir como máximo 2 MB y el límite acumulado de esos cuerpos en cada caso es 8 MB. Los medios se eliminan al salir del directorio de trabajo temporal.

El caso HLS elige 240p, audio alemán y subtítulos ingleses. Lee cinco fragmentos de vídeo y tres de audio, además de las dos inicializaciones. Compara las huellas de ambas pistas en serie y en paralelo. FFmpeg limita el resultado a 29 segundos y MediaExtractor comprueba sus pistas. Los dos casos DASH descargan vídeo de 144p y audio español. El primero combina WebM y Opus. El segundo empaqueta AVC, AAC y subtítulos ingleses de una pista `wvtt` independiente.

Los informes expresan tiempos en nanosegundos. `setup_ns` incluye los manifiestos, la selección y, en HLS, el texto elegido. Se hace una vez y aparece en las dos filas HLS. Las columnas `headers_ns` y `first_read_ns` indican el tiempo hasta las primeras cabeceras y la primera lectura con datos, medidos desde el inicio de las peticiones de medios. Ambos tiempos ya forman parte de `transfer_ns`. Las columnas siguientes separan FFmpeg e inspección con MediaExtractor. Las peticiones y los bytes de entrada se refieren a los cuerpos de medios.

```powershell
adb -s $serial shell am instrument -w -r -e class org.snapseal.nativeapp.NativePublicSegmentsTest -e publicSegments true -e publicFirst serial org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-public-hls.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-public-dash.tsv
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/segments-public-wvtt.tsv
```

Para alternar el orden en otra ejecución se usa `-e publicFirst parallel`. El cronómetro incluye el comportamiento real de la conexión y del servidor. Una pasada aislada no permite estimar una aceleración general.

#### Resultados de Angel One en el dispositivo

En las dos ejecuciones con HTTPS real, cada modalidad HLS leyó 2 694 510 bytes de medios en diez respuestas. Los bytes de ambas pistas coincidieron entre las dos modalidades de cada ejecución. El archivo resultante de 2 625 708 bytes contenía vídeo AVC, audio AAC y subtítulos. Los tiempos de la tabla están en milisegundos.

| Informe | Orden | Preparación compartida | Primeros datos | Transferencia | FFmpeg | Inspección |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 186 | 1.º serie | 683,17 | 184,69 | 3019,86 | 85,25 | 6,59 |
| 186 | 2.º paralelo | 683,17 | 26,47 | 421,67 | 102,77 | 16,92 |
| 187 | 1.º paralelo | 195,45 | 37,75 | 460,83 | 130,74 | 19,25 |
| 187 | 2.º serie | 195,45 | 30,35 | 432,54 | 95,76 | 13,58 |

En la primera ejecución el modo paralelo ahorró 2598,19 ms de transferencia. Al invertir el orden, el modo serie acabó 28,29 ms antes. En ambas pruebas terminó antes el modo que se ejecutó en segundo lugar. La variación de la primera lectura y de la preparación aconseja separar el efecto de la apertura de conexiones, la caché y la red antes de atribuir diferencias al paralelismo. Estas dos parejas verifican la integridad y el funcionamiento con la red real, pero no bastan para afirmar que un modo sea siempre más rápido ni para comparar con SnapTube.

Los [ensayos DASH de la misma muestra](MOTOR_DASH.md#transferencia-pública-de-angel-one) cubren WebM y MP4 con texto en inglés.
